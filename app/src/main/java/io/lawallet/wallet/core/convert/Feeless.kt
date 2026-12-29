package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.token.NoAnswerException
import io.lawallet.wallet.core.token.Status
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.keccak256
import io.lawallet.wallet.core.token.word
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.io.IOException
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * USDT on Polygon sent by a signature, with no POL: someone else puts it on the chain and pays the network. The wallet
 * signs two things: an approval for exactly this amount, and where it goes. The contract that moves it (x402's, on
 * Permit2) can only pay that address that amount, once, until [Signed.until]: whoever sends it can't change a thing.
 *
 * USDT's contract on Polygon has no signed transfer of its own (EIP-3009), only the signed approval (EIP-2612).
 *
 * [read]: a contract call answered by a Polygon node. [sign]: a hash signed by the USDT wallet at an address (r ‖ s, recovery id).
 */
class FeelessTransfer(
    private val read: suspend (String, ByteArray) -> ByteArray,
    private val sign: suspend (String, ByteArray) -> Pair<ByteArray, Int>,
) {
    /** A transfer whoever holds it can make, until [until] (the network's clock, in seconds). [giveUp]: when this phone's clock says it surely ran out. */
    class Signed(val ref: String, val until: Long, val giveUp: Long, val body: JsonObject)

    suspend fun signed(from: String, to: String, amount: Long): Signed {
        val now = time()
        val until = now + VALID_S
        val nonce = BigInteger(256, SecureRandom())
        val permitNonce = BigInteger(1, answer(USDT, NONCES + address(from)))
        val permit = signature(from, CowProvider.permitDigest(from, amount, permitNonce, until, PERMIT2))
        val transfer = signature(from, transferDigest(to, amount, nonce, until, now - EARLY_S))
        return Signed("${TokenTx.FREE}${nonce.toString(16)}-$until", until, System.currentTimeMillis() + (VALID_S + 10) * 1000, body(from, to, amount, nonce, permitNonce, until, now - EARLY_S, permit, transfer))
    }

    /** The network's clock, in seconds: a phone's may be wrong, and these transfers last two minutes. */
    suspend fun time() = BigInteger(1, answer(MULTICALL, TIMESTAMP)).toLong()

    /** How the transfer [ref] of [from]'s went, by the chain alone. FAILED: it wasn't made and nobody can make it any more. */
    suspend fun status(from: String, ref: String): Status {
        val (nonce, until) = ref.removePrefix(TokenTx.FREE).split('-').let { BigInteger(it[0], 16) to it[1].toLong() }
        // Asked in this order: made after the first answer would still be seen by the second.
        val over = time() > until + LATE_S
        val used = BigInteger(1, answer(PERMIT2, NONCE_BITMAP + address(from) + word(nonce.shiftRight(8)))).testBit(nonce.toInt() and 255)
        return Status(if (used) TxState.CONFIRMED else if (over) TxState.FAILED else TxState.PENDING)
    }

    private suspend fun answer(contract: String, data: ByteArray) = read(contract, data).also { if (it.size != 32) throw NoAnswerException("contract") }

    private suspend fun signature(owner: String, hash: ByteArray) = sign(owner, hash).let { (sig, recid) -> sig + (27 + recid).toByte() }

    companion object {
        const val NETWORK = "eip155:137"
        private val USDT = TokenNetwork.POLYGON.contract
        private const val PERMIT2 = "0x000000000022D473030F116dDEE9F6B43aC78BA3"
        /** x402ExactPermit2Proxy: it takes nothing for itself, and pays only the address signed for. */
        private const val MOVER = "0x402085c248EeA27D92E8b30b2C58ed07f9E20001"
        private val NONCES = "7ecebe00".hexToBytes()
        private val NONCE_BITMAP = "4fe02b44".hexToBytes()
        /** Multicall3: the same address on every chain. */
        private const val MULTICALL = "0xcA11bde05977b3631167028862bE2a173976CA11"
        private val TIMESTAMP = "0f28c97d".hexToBytes()
        /** Short: until it runs out, a transfer someone refused to send could still be made. */
        internal const val VALID_S = 120L
        private const val EARLY_S = 600L
        /** Two nodes may answer, one a few blocks behind the other. */
        private const val LATE_S = 30L

        /** What Permit2 signs under on Polygon, as it answered on 2026-12-29. */
        internal val permit2Domain = "f033048cb2764f596bc4d98e089fa38bb84b4be3d5da2e77f9bfac0e4d6c68ca".hexToBytes()

        private fun address(a: String) = word(EvmAddress.decode(a)!!)
        private fun num(n: Long) = word(BigInteger.valueOf(n))
        private fun keccak(s: String) = keccak256(s.toByteArray())
        private const val PERMITTED = "TokenPermissions(address token,uint256 amount)"
        private const val WITNESS = "Witness(address to,uint256 validAfter)"

        internal fun body(from: String, to: String, amount: Long, nonce: BigInteger, permitNonce: BigInteger, until: Long, after: Long, permit: ByteArray, transfer: ByteArray): JsonObject {
            val terms = buildJsonObject {
                put("scheme", "exact"); put("network", NETWORK); put("amount", amount.toString()); put("asset", USDT); put("payTo", to); put("maxTimeoutSeconds", VALID_S)
                putJsonObject("extra") { put("assetTransferMethod", "permit2"); put("name", "USDT0"); put("version", "1") }
            }
            return buildJsonObject {
                put("x402Version", 2)
                putJsonObject("paymentPayload") {
                    put("x402Version", 2); put("accepted", terms)
                    putJsonObject("payload") {
                        put("signature", "0x" + transfer.toHex())
                        putJsonObject("permit2Authorization") {
                            putJsonObject("permitted") { put("token", USDT); put("amount", amount.toString()) }
                            put("from", from); put("spender", MOVER); put("nonce", nonce.toString()); put("deadline", until.toString())
                            putJsonObject("witness") { put("to", to); put("validAfter", after.toString()) }
                        }
                    }
                    putJsonObject("extensions") {
                        putJsonObject("eip2612GasSponsoring") {
                            putJsonObject("info") {
                                put("from", from); put("asset", USDT); put("spender", PERMIT2); put("amount", amount.toString()); put("nonce", permitNonce.toString())
                                put("deadline", until.toString()); put("signature", "0x" + permit.toHex()); put("version", "1")
                            }
                        }
                    }
                }
                put("paymentRequirements", terms)
            }
        }

        internal fun transferDigest(to: String, amount: Long, nonce: BigInteger, until: Long, after: Long) = keccak256(
            byteArrayOf(0x19, 0x01) + permit2Domain + keccak256(
                keccak("PermitWitnessTransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline,Witness witness)$PERMITTED$WITNESS") +
                    keccak256(keccak(PERMITTED) + address(USDT) + num(amount)) + address(MOVER) + word(nonce) + num(until) + keccak256(keccak(WITNESS) + address(to) + num(after)),
            ),
        )
    }
}

/**
 * Who puts a [FeelessTransfer] on the chain for nothing: an x402 facilitator (https://docs.x402.org), no key and no account.
 * [credits]: it does so many for each receiving address, and says when they are used up.
 */
class FeelessService(val id: String, http: OkHttpClient, base: String, private val credits: Boolean = false, private val now: () -> Long = System::currentTimeMillis) {
    private val api = ProviderApi(http, base)
    /** Sending answers once it is on the chain. */
    private val slow = ProviderApi(http.newBuilder().readTimeout(110, TimeUnit.SECONDS).build(), base)
    /** It failed: not asked again for a while. */
    @Volatile private var restUntil = 0L

    /**
     * Whether it would send USDT to [to] now, at the network's [time]. Asked before anything is signed, with a transfer
     * of nobody's: one that works says its signature is wrong, one that lost its node (seen on 2026-12-29) can't say.
     */
    suspend fun takes(to: String, time: Long): Boolean = coroutineScope {
        if (now() < restUntil) return@coroutineScope false
        suspend fun ask(path: String, body: JsonObject? = null) = try { api.call(path, body) } catch (_: ConvertException) { null } catch (_: IOException) { null }
        val nobody = Rail.usdt(TokenNetwork.POLYGON).anyAddress
        val sig = ByteArray(64) { 1 } + 27
        val supported = async { ask("/supported") }
        val works = async { ask("/verify", FeelessTransfer.body(nobody, nobody, 1_000_000, BigInteger.ONE, BigInteger.ZERO, time + FeelessTransfer.VALID_S, 0, sig, sig)) }
        val left = async { !credits || ask("/free-credits?payTo=$to&network=${FeelessTransfer.NETWORK}")?.opt("status") in listOf("available", "low") }
        val s = supported.await()
        (s?.get("kinds") as? JsonArray).orEmpty().any { it is JsonObject && it.opt("x402Version") == "2" && it.opt("scheme") == "exact" && it.opt("network") == FeelessTransfer.NETWORK } &&
            (s?.get("extensions") as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == "eip2612GasSponsoring" } &&
            works.await()?.opt("invalidReason")?.contains("signature") == true && left.await()
    }

    /**
     * Has [t] sent: its transaction, or null when it says no or nothing clear until [t] ran out. The same one again is the
     * same transfer, never a second. Null doesn't mean it wasn't made: only [FeelessTransfer.status] tells.
     */
    suspend fun send(t: FeelessTransfer.Signed): String? {
        while (true) {
            var why: String? = null
            val o = try {
                slow.call("/settle", t.body) { e -> why = e?.opt("errorReason") ?: e?.opt("error"); ConvertException(ConvertException.Reason.UNAVAILABLE) }
            } catch (_: ConvertException) { null } catch (_: IOException) { null }
            val done = o?.opt("success") == "true"
            if (o != null && !done) why = o.opt("errorReason")
            val txid = o?.opt("transaction")?.takeIf { TXID.matches(it) }
            if (txid != null && (done || why in UNSURE)) return txid
            // Without a reason it isn't an answer: asked again, the same.
            if (!done && why != null && why !in UNSURE || now() > t.giveUp) { restUntil = now() + REST_MS; return null }
            delay(RETRY_MS)
        }
    }

    private companion object {
        val TXID = Regex("0x[0-9a-fA-F]{64}")
        /** Its own words for "it may still land". */
        val UNSURE = setOf("settlement_pending", "duplicate_settlement")
        const val RETRY_MS = 3_000L
        const val REST_MS = 10 * 60_000L
    }
}
