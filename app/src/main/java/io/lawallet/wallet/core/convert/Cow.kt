package io.lawallet.wallet.core.convert

import java.io.IOException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.keccak256
import io.lawallet.wallet.core.token.word
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.math.BigInteger

/**
 * CoW Protocol (https://docs.cow.fi) on Polygon: a few cents of USDT into POL, from a wallet with no POL at all. The
 * wallet signs what it gives and the least it takes, whoever fills it pays the network, and the contract moves both
 * sides at once or neither. There is no deposit: [pay] hands the signed order over.
 *
 * [read]: a contract call answered by a Polygon node. [sign]: a hash signed by the USDT wallet at an address (r ‖ s, recovery id).
 */
class CowProvider(
    http: OkHttpClient,
    base: String = "https://api.cow.fi/polygon",
    private val now: () -> Long = System::currentTimeMillis,
    private val read: suspend (String, ByteArray) -> ByteArray,
    private val sign: suspend (String, ByteArray) -> Pair<ByteArray, Int>,
) : ConvertProvider {
    override val id = "cow"
    private val api = ProviderApi(http, base)

    /** [least]: what the order must get at the very least, in millionths of a POL; the price and the network's fee move until it is filled. */
    internal class Price(val sell: Long, val buy: Long, val least: Long)

    /** What selling exactly [amount] micro-USDT gets, or with [receiving] what getting exactly [amount] takes at the most. */
    internal suspend fun price(amount: Long, receiving: Boolean): Price {
        val anyone = Rail.usdt(TokenNetwork.POLYGON).anyAddress
        val q = api.call("/api/v1/quote", buildJsonObject {
            put("sellToken", USDT); put("buyToken", POL); put("from", anyone); put("receiver", anyone); put("validFor", VALID_S)
            // The approval's gas counts too: the same data an order carries, unsigned.
            val app = appData(permit(anyone, 0, 0, ByteArray(65))); put("appData", app); put("appDataHash", "0x" + keccak256(app.toByteArray()).toHex())
            put("signingScheme", "eip712"); put("partiallyFillable", false); put("sellTokenBalance", "erc20"); put("buyTokenBalance", "erc20")
            if (receiving) { put("kind", "buy"); put("buyAmountAfterFee", wei(amount).toString()) } else { put("kind", "sell"); put("sellAmountBeforeFee", amount.toString()) }
        }) { e -> if (e?.opt("errorType") == "SellAmountDoesNotCoverFee") ConvertException(Reason.TOO_SMALL, MIN) else ConvertException(Reason.UNAVAILABLE) }
        return reading(Reason.UNAVAILABLE) {
            val a = q.obj("quote")
            val (sell, fee) = a.str("sellAmount").toLong() to a.str("feeAmount").toLong()
            val buy = (BigInteger(a.str("buyAmount")) / WEI).longValueExact()
            require(sell > 0 && fee >= 0 && buy > 0)
            // The fee is most of a tiny order: it gets room to double. What isn't needed never leaves the wallet.
            if (receiving) { require(buy == amount); Price(sell + sell / 100 + fee * 2 + 1, buy, buy) }
            else { require(sell + fee == amount); Price(amount, buy, maxOf(buy / 2, (buy * (0.97 - 0.5 * fee / sell)).toLong())) }
        }
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        if (from != Rail.usdt(TokenNetwork.POLYGON) || to != Rail.gas(TokenNetwork.POLYGON)) throw ConvertException(Reason.UNAVAILABLE)
        val p = price(amount, receiving)
        return ConvertQuote(id, from, to, p.sell, p.buy, providerFee = 0, networkFee = 0, fixed = receiving, expiresAt = now() + QUOTE_MS, etaMinutes = 1, trust = Trust.ATOMIC, ref = p.least.toString())
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        val least = quote.ref?.toLongOrNull() ?: throw ConvertException(Reason.UNAVAILABLE)
        val until = now() / 1000 + VALID_S
        val (uid, body) = order(refund ?: throw ConvertException(Reason.UNAVAILABLE), payout, quote.send, least, buying = quote.fixed, until)
        return ConvertOrder(uid, quote, deposit = "", quote.send, until * 1000, token = body)
    }

    /** Hands [order] over, as signed: the same one again is the same order, never a second. */
    override suspend fun pay(order: ConvertOrder): String { post(order.token ?: throw ConvertException(Reason.UNAVAILABLE)); return order.id }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        if (order.unpaid) return order
        val (status, got) = follow(order.id, order.token ?: return order, order.expiresAt)
        return order.copy(status = status, received = got, payoutTx = if (status == Status.DONE) filled(order.id) else null)
    }

    /** The transaction that filled the order [uid]: only for its link, so null where it can't be had. */
    internal suspend fun filled(uid: String): String? =
        try { api.call("/api/v1/trades?orderUid=$uid").opt("txHash")?.takeIf { HASH.matches(it) } } catch (_: IOException) { null } catch (_: ConvertException) { null }

    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    /** How the signed order [uid] is going, and what it got: handed over again if it isn't there. Past [until] nobody can fill it. */
    internal suspend fun follow(uid: String, body: String, until: Long): Pair<Status, Long?> {
        val o = try { api.call("/api/v1/orders/$uid") { e -> ConvertException(if (e?.opt("errorType") == "NotFound") Reason.EXPIRED else Reason.UNAVAILABLE) } } catch (e: ConvertException) {
            if (e.reason != Reason.EXPIRED) throw e
            if (now() > until + LATE_MS) return Status.EXPIRED to null
            post(body)
            return Status.EXCHANGING to null
        }
        return reading(Reason.UNAVAILABLE) {
            require(o.str("uid").equals(uid, ignoreCase = true))
            when (o.str("status")) {
                "fulfilled" -> Status.DONE to (BigInteger(o.str("executedBuyAmount")) / WEI).longValueExact()
                "expired", "cancelled" -> Status.EXPIRED to null
                else -> Status.EXCHANGING to null
            }
        }
    }

    private suspend fun post(body: String) {
        try { api.call("/api/v1/orders", lenientJson.parseToJsonElement(body).jsonObject, text = true) { e -> ConvertException(if (e?.opt("errorType") == "DuplicatedOrder") Reason.EXPIRED else Reason.UNAVAILABLE) } }
        catch (e: ConvertException) { if (e.reason != Reason.EXPIRED) throw e } // already there
    }

    /**
     * Signs an order of [owner]'s: at most [sell] micro-USDT for at least [buy] millionths of a POL to [receiver], until
     * [until]. It carries the approval for exactly [sell], good once: two orders signed one after the other can't both be
     * filled. Its id and its JSON.
     */
    internal suspend fun order(owner: String, receiver: String, sell: Long, buy: Long, buying: Boolean, until: Long): Pair<String, String> {
        val nonce = try { read(USDT, NONCES + address(owner)) } catch (_: TokenException) { throw ConvertException(Reason.UNAVAILABLE) }
        if (nonce.size != 32) throw ConvertException(Reason.UNAVAILABLE)
        val app = appData(permit(owner, sell, until, signature(owner, permitDigest(owner, sell, BigInteger(1, nonce), until))))
        val appHash = keccak256(app.toByteArray())
        val kind = if (buying) "buy" else "sell"
        val digest = orderDigest(receiver, sell, wei(buy), until, appHash, kind)
        val body = buildJsonObject {
            put("sellToken", USDT); put("buyToken", POL); put("receiver", receiver); put("sellAmount", sell.toString()); put("buyAmount", wei(buy).toString())
            put("validTo", until); put("feeAmount", "0"); put("kind", kind); put("partiallyFillable", false); put("sellTokenBalance", "erc20"); put("buyTokenBalance", "erc20")
            put("signingScheme", "eip712"); put("signature", "0x" + signature(owner, digest).toHex()); put("from", owner); put("appData", app); put("appDataHash", "0x" + appHash.toHex())
        }
        return "0x" + (digest + EvmAddress.decode(owner)!! + word(BigInteger.valueOf(until)).copyOfRange(28, 32)).toHex() to body.toString()
    }

    /** r ‖ s ‖ v. */
    private suspend fun signature(owner: String, hash: ByteArray): ByteArray =
        try { sign(owner, hash).let { (sig, recid) -> sig + (27 + recid).toByte() } } catch (_: TokenException) { throw ConvertException(Reason.UNAVAILABLE) }

    companion object {
        private val USDT = TokenNetwork.POLYGON.contract
        /** How the protocol writes the network's own coin. */
        private const val POL = "0xEeeeeEeeeEeEeeEeEeEeeEEEeeeeEeeeeeeeEEeE"
        /** The only one the approval is for: it moves funds for the settlement contract (0x9008D19f58AAbD9eD0D60971565AA8510560ab41), against a signed order. */
        private const val RELAYER = "0xC92E8bdf79f0507f65a392b0ab4667716BFE0110"
        private val WEI = BigInteger.TEN.pow(12)
        private val NONCES = "7ecebe00".hexToBytes()
        private const val MIN = 20_000L
        private const val VALID_S = 10 * 60L
        private const val LATE_MS = 60_000L
        private const val QUOTE_MS = 60_000L

        private fun wei(millionths: Long) = BigInteger.valueOf(millionths) * WEI
        private fun address(a: String) = word(EvmAddress.decode(a)!!)
        private fun num(n: Long) = word(BigInteger.valueOf(n))
        private fun keccak(s: String) = keccak256(s.toByteArray())

        /** What each contract signs under, as both answered on 2026-12-29: the USDT one's own form doesn't add up to it, so it is kept as is. */
        internal val usdtDomain = "7b43b7deae87806d0ace67d6c8e9e347fc85db8ad198e756e5c17d126fef9a05".hexToBytes()
        internal val cowDomain = "132e0e39721b0cb53216fc42764f69c300d4d21e0caf24e0713b1e3e11120dc2".hexToBytes()

        /** An approval for [spender] to move exactly [value], signed instead of sent. */
        internal fun permitDigest(owner: String, value: Long, nonce: BigInteger, until: Long, spender: String = RELAYER) = keccak256(
            byteArrayOf(0x19, 0x01) + usdtDomain + keccak256(keccak("Permit(address owner,address spender,uint256 value,uint256 nonce,uint256 deadline)") + address(owner) + address(spender) + num(value) + word(nonce) + num(until)),
        )

        /** permit(owner, spender, value, deadline, v, r, s) */
        internal fun permit(owner: String, value: Long, until: Long, sig: ByteArray) =
            "d505accf".hexToBytes() + address(owner) + address(RELAYER) + num(value) + num(until) + num(sig[64].toLong()) + sig.copyOfRange(0, 64)

        /** What an order carries along: the approval, run just before it is filled. */
        private fun appData(permit: ByteArray) =
            """{"appCode":"mobile-wallet","metadata":{"hooks":{"pre":[{"callData":"0x${permit.toHex()}","gasLimit":"80000","target":"$USDT"}],"version":"0.1.0"}},"version":"1.3.0"}"""

        private fun orderDigest(receiver: String, sell: Long, buyWei: BigInteger, until: Long, app: ByteArray, kind: String) = keccak256(
            byteArrayOf(0x19, 0x01) + cowDomain + keccak256(
                keccak("Order(address sellToken,address buyToken,address receiver,uint256 sellAmount,uint256 buyAmount,uint32 validTo,bytes32 appData,uint256 feeAmount,string kind,bool partiallyFillable,string sellTokenBalance,string buyTokenBalance)") +
                    address(USDT) + address(POL) + address(receiver) + num(sell) + word(buyWei) + num(until) + app + num(0) + keccak(kind) + num(0) + keccak("erc20") + keccak("erc20"),
            ),
        )
    }
}
