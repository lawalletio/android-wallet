package io.lawallet.wallet.core.convert

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.addressOf
import io.lawallet.wallet.core.token.keccak256
import io.lawallet.wallet.core.token.word
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Satora (https://docs.satora.io): Lightning to USDT on Polygon from a few hundred sats, as an atomic swap. The phone
 * makes the secret its invoice is locked to, so the payment is only held; Satora locks the bitcoin's worth in a contract
 * under the same secret, and [status] claims it: the claim turns it into USDT at the wallet's own address and lets the
 * payment through. Nothing claimed, and the payment comes back by itself.
 *
 * It sells no gas, so POL takes one more step: the USDT lands in the wallet that wants it and [cow] sells it from there.
 * If that second step can't be done, the USDT is simply the wallet's.
 *
 * [read]: a contract call answered by a Polygon node (contract, data), so the lock is seen on the chain and not taken on
 * Satora's word before the secret leaves the phone.
 * ponytail: direct Polygon swaps end on 2027-01-15 and [quote] then has no price; after it they go through Arbitrum and a bridge.
 */
class SatoraProvider(
    http: OkHttpClient,
    private val cow: CowProvider,
    base: String = "https://api.satora.io",
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether [cow] may be used for a new swap. */
    private val sells: () -> Boolean = { true },
    private val read: suspend (String, ByteArray) -> ByteArray,
) : ConvertProvider {
    override val id = "satora"
    private val api = ProviderApi(http, base, mapOf("X-Lendaswap-Client" to "mobile-wallet/1.0.0", "x-satora-lightning-version" to "1", "x-satora-evm-erc20-htlc-version" to "2"))

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        if (from == Rail.Lightning && to == Rail.gas(TokenNetwork.POLYGON)) return gas(amount, receiving)
        if (from != Rail.Lightning || to != DOLLARS) throw ConvertException(Reason.UNAVAILABLE)
        suspend fun ask(amount: String) = api.call("/quote?source_chain=Lightning&source_token=btc&target_chain=$CHAIN&target_token=$USDT&$amount")
        val q = if (!receiving) ask("source_amount=$amount") else try { ask("target_amount=$amount") } catch (e: ConvertException) {
            // It has no price for a few cents, and doesn't say they are too few: a price it does have tells.
            val p = ask("source_amount=$PROBE")
            val few = reading(Reason.UNAVAILABLE) { ConvertException(Reason.TOO_SMALL, p.str("min_amount").toLong(), p.str("max_amount").toLong()).takeIf { amount * PROBE / p.str("net_target_amount").toLong() < it.min!! } }
            throw few ?: e
        }
        return reading(Reason.UNAVAILABLE) {
            val send = q.str("net_source_amount").toLong()
            val receive = q.str("net_target_amount").toLong()
            val (min, max) = q.str("min_amount").toLong() to q.str("max_amount").toLong()
            // It prices any amount, and refuses the order.
            if (send < min) throw ConvertException(Reason.TOO_SMALL, min, max)
            if (send > max) throw ConvertException(Reason.TOO_LARGE, min, max)
            require((if (receiving) receive else send) == amount)
            // The bitcoin becomes USDT when it is claimed, at that moment's price.
            ConvertQuote(
                id, from, to, send, receive, providerFee = q.str("protocol_fee").toLong() + q.str("network_fee").toLong(), networkFee = 0,
                fixed = false, expiresAt = now() + QUOTE_MS, etaMinutes = 1, trust = Trust.ATOMIC,
            )
        }
    }

    /**
     * [ConvertQuote.ref]: the USDT in between. What is sold is the least the claim can bring, so it never takes any the
     * wallet had. Gas for a few transfers costs less than the least Satora takes: that is paid, and only what the gas
     * takes is sold ([ConvertQuote.extra] is the rest).
     */
    private suspend fun gas(amount: Long, receiving: Boolean): ConvertQuote {
        if (!sells()) throw ConvertException(Reason.UNAVAILABLE)
        val to = Rail.gas(TokenNetwork.POLYGON)
        if (!receiving) return quote(Rail.Lightning, DOLLARS, amount, false).let { it.copy(to = to, receive = cow.price(least(it.receive), false).buy, etaMinutes = 2, ref = it.receive.toString()) }
        val sell = cow.price(amount, true).sell
        val q = try { quote(Rail.Lightning, DOLLARS, sell * 100 / (100 - SLIP_PCT) + 1, true) } catch (e: ConvertException) {
            quote(Rail.Lightning, DOLLARS, e.min?.takeIf { e.reason == Reason.TOO_SMALL } ?: throw e, false)
        }
        // A rest too small to matter is sold too.
        return q.copy(to = to, receive = amount, etaMinutes = 2, ref = q.receive.toString(), extra = (q.receive - sell).takeIf { it > sell / 4 } ?: 0)
    }

    /** The USDT a swap brings: what lands, or what is turned into gas. */
    private val ConvertQuote.dollars get() = if (to.kind == Rail.Kind.GAS) ref?.toLongOrNull() ?: throw ConvertException(Reason.UNAVAILABLE) else receive
    private fun least(dollars: Long) = dollars - dollars * SLIP_PCT / 100

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        val secret = random()
        val key = random()
        val hash = MessageDigest.getInstance("SHA-256").digest(secret).toHex()
        val claimer = TokenNetwork.POLYGON.addressOf(key)
        val o = api.call("/swap/lightning/evm", buildJsonObject {
            put("hash_lock", "0x$hash"); put("claiming_address", claimer); put("target_address", payout)
            put("user_id", Secp256k1.pubKeyCompress(TokenKeys.publicKey(key)).toHex())
            put("evm_chain_id", CHAIN); put("token_address", USDT); put("amount_in", quote.send); put("gasless", true)
        })
        // An invoice on any other hash could be collected without ever paying out.
        return reading(Reason.MISMATCH) {
            val invoice = quote.from.deposit(o.str("bolt11_invoice"))
            require(Bolt11.decode(invoice).paymentHash.equals(hash, ignoreCase = true))
            require(o.str("client_evm_address").equals(claimer, ignoreCase = true))
            lock(o) // refused before anything is paid, if it couldn't be claimed after
            if (moved(quote.dollars, o.str("target_amount").toLong())) throw ConvertException(Reason.EXPIRED)
            // The lock runs out an hour after the order: a late payment would leave no time to claim it.
            val expires = minOf(now() + PAY_MS, o.str("invoice_expires_at").toLong() * 1000)
            ConvertOrder(o.str("id"), quote, invoice, o.str("source_amount").toLong(), expires, token = "${secret.toHex()}:${key.toHex()}")
        }
    }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val o = api.call("/swap/${order.id}")
        val state = reading(Reason.UNAVAILABLE) { require(o.str("id") == order.id); o.str("status").replace("_", "").lowercase() }
        if (state == "serverfunded") return order.copy(status = Status.SENDING, payoutTx = claim(order, reading(Reason.MISMATCH) { lock(o) }))
        if (STATUS[state] == Status.DONE && order.quote.to.kind == Rail.Kind.GAS) return convert(order)
        return order.copy(status = STATUS[state] ?: return order, payoutTx = o.opt("evm_claim_txid")?.takeIf { HASH.matches(it) })
    }

    /**
     * The second step of buying gas: the claimed USDT, sold from the wallet it landed in. Signed and kept first, handed
     * over the next time: whatever happens in between, it is the same order. Signed again at a new price if nobody fills it.
     */
    private suspend fun convert(order: ConvertOrder): ConvertOrder {
        val (keys, uid, until, body) = order.token.orEmpty().split("|", limit = 4).let { it + List(4 - it.size) { "" } }
        val moving = order.copy(status = Status.SENDING)
        if (uid.isNotEmpty()) {
            val (status, got) = cow.follow(uid, body, until.toLong())
            return when (status) { Status.DONE -> order.copy(status = status, received = got, payoutTx = cow.filled(uid)); Status.EXPIRED -> moving.copy(token = keys); else -> moving }
        }
        if (now() > order.createdAt + GAS_MS) return order.copy(status = Status.FAILED)
        val all = least(order.quote.dollars)
        // Whatever the market says now, not for much less than was agreed.
        val buying = order.quote.extra > 0
        val p = if (buying) cow.price(order.quote.receive, true) else cow.price(all, false)
        if (if (buying) p.sell > minOf(all, (order.quote.dollars - order.quote.extra) * 3 / 2) else p.buy < order.quote.receive * 85 / 100) return moving
        val end = now() / 1000 + 10 * 60
        val (id, signed) = cow.order(order.payout, order.payout, p.sell, p.least, buying, end)
        return moving.copy(token = "$keys|$id|${end * 1000}|$signed")
    }

    /** What Satora locked for this order: how much wrapped bitcoin, by whom and until when. Only ever in the contract and for the coins known here. */
    private class Lock(val amount: BigInteger, val sender: ByteArray, val until: Long)

    private fun lock(o: kotlinx.serialization.json.JsonObject): Lock {
        require(o.str("evm_chain_id").toLong() == CHAIN && o.str("evm_htlc_version") == VERSION && o.str("evm_htlc_kind") == "erc20")
        require(o.str("evm_htlc_address").equals(HTLC, true) && o.str("evm_coordinator_address").equals(COORDINATOR, true) && o.str("wbtc_address").equals(WBTC, true))
        return Lock(BigInteger(o.str("evm_expected_sats")), EvmAddress.decode(o.str("server_evm_address"))!!, o.str("evm_refund_locktime").toLong())
    }

    /** Trades the secret for the USDT: only once the chain shows the lock, with time left, and for what was agreed. The transaction, or null if it isn't known yet. */
    private suspend fun claim(order: ConvertOrder, lock: Lock): String? {
        val (secret, key) = order.token?.substringBefore('|')?.split(":")?.takeIf { it.size == 2 }?.map { it.hexToBytes() } ?: throw ConvertException(Reason.UNAVAILABLE)
        // Too late to be sure the claim lands first: the payment comes back instead.
        if (lock.until * 1000 - now() < CLAIM_MS) throw ConvertException(Reason.EXPIRED)
        val hash = MessageDigest.getInstance("SHA-256").digest(secret)
        val claimer = EvmAddress.decode(TokenNetwork.POLYGON.addressOf(key))!!
        val held = try {
            read(HTLC, IS_ACTIVE + hash + word(lock.amount) + address(WBTC) + word(lock.sender) + word(claimer) + word(BigInteger.valueOf(lock.until)))
        } catch (_: TokenException) { throw ConvertException(Reason.UNAVAILABLE) }
        if (held.size != 32 || BigInteger(1, held) != BigInteger.ONE) throw ConvertException(Reason.UNAVAILABLE)
        val terms = api.call("/swap/${order.id}/redeem-and-swap-calldata?destination=${order.payout}")
        val (floor, calls) = reading(Reason.MISMATCH) { BigInteger(terms.str("min_amount_out")) to terms.str("calls_hash").removePrefix("0x").hexToBytes().also { require(it.size == 32) } }
        // The contract pays at least this, whatever its calls do. The price may have moved a little; not further.
        if (floor < BigInteger.valueOf(least(order.quote.dollars))) throw ConvertException(Reason.MISMATCH)
        val (sig, recid) = TokenKeys.sign(claimDigest(secret, lock.amount, lock.sender, lock.until, order.payout, floor, calls), key)
        val done = api.call("/swap/${order.id}/claim-gasless", buildJsonObject {
            put("secret", "0x" + secret.toHex()); put("destination", order.payout)
            put("v", 27 + recid); put("r", "0x" + sig.copyOfRange(0, 32).toHex()); put("s", "0x" + sig.copyOfRange(32, 64).toHex())
            terms["dex_calldata"]?.let { put("dex_calldata", it) }
        })
        return done.opt("tx_hash")?.takeIf { HASH.matches(it) }
    }

    /** A stopped swap undoes itself: there is nothing to answer. */
    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    companion object {
        private const val CHAIN = 137L
        private val DOLLARS = Rail.usdt(TokenNetwork.POLYGON)
        /** How long the USDT is tried to be turned into gas before it is left as it is. */
        private const val GAS_MS = 60 * 60_000L
        private val USDT = TokenNetwork.POLYGON.contract
        private const val WBTC = "0x1BFD67037B42Cf73acF2047067bd4F2C47D9BfD6"
        /** Satora's contracts on Polygon, checked there on 2026-12-29; any other is refused. */
        private const val HTLC = "0x6C38bF44A327bf36BfbeFcedc514c0FB3Fec6748"
        private const val COORDINATOR = "0xb79118233552d4b7eD5c8D2d1E2BbA7e8eecb71f"
        private const val VERSION = "7"
        private val IS_ACTIVE = "160c723c".hexToBytes()
        private const val QUOTE_MS = 60_000L
        private const val PAY_MS = 10 * 60_000L
        private const val CLAIM_MS = 5 * 60_000L
        private const val PROBE = 1_000L
        private const val SLIP_PCT = 3

        private val STATUS = mapOf(
            "pending" to Status.AWAITING, "clientfundingseen" to Status.CONFIRMING, "clientfunded" to Status.EXCHANGING,
            "clientredeeming" to Status.SENDING, "clientredeemed" to Status.DONE, "serverredeemed" to Status.DONE, "expired" to Status.EXPIRED,
            // Closed without a claim: a held payment goes back to whoever made it.
            "clientrefunded" to Status.REFUNDED, "clientfundedserverrefunded" to Status.REFUNDED, "clientrefundedserverrefunded" to Status.REFUNDED,
            "clientrefundedserverfunded" to Status.REFUNDED, "clientfundedtoolate" to Status.REFUNDED, "clientinvalidfunded" to Status.REFUNDED,
        )

        private fun random() = ByteArray(32).also { SecureRandom().nextBytes(it) }
        private fun address(a: String) = word(EvmAddress.decode(a)!!)
        private fun keccak(s: String) = keccak256(s.toByteArray())

        /** The contract's EIP-712 domain, as its own DOMAIN_SEPARATOR() answers. */
        internal val domain = keccak256(
            keccak("EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)") + keccak("HTLCErc20") + keccak(VERSION) + word(BigInteger.valueOf(CHAIN)) + address(HTLC),
        )
        private val REDEEM = keccak("Redeem(bytes32 preimage,uint256 amount,address token,address sender,uint256 timelock,address caller,address destination,address sweepToken,uint256 minAmountOut,bytes32 callsHash)")

        /** What a claim signs (EIP-712): these funds, to [to] and nowhere else, at least [least] of USDT. */
        internal fun claimDigest(secret: ByteArray, amount: BigInteger, sender: ByteArray, until: Long, to: String, least: BigInteger, calls: ByteArray): ByteArray = keccak256(
            byteArrayOf(0x19, 0x01) + domain + keccak256(
                REDEEM + secret + word(amount) + address(WBTC) + word(sender) + word(BigInteger.valueOf(until)) + address(COORDINATOR) + address(to) + address(USDT) + word(least) + calls,
            ),
        )
    }
}
