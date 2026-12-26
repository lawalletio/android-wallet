package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/**
 * SideShift.ai (API v2, https://docs.sideshift.ai), called straight from the phone as it asks of integrations: an
 * exchange service that swaps between Bitcoin onchain and USDT on Tron at a fixed price. A price holds for 15 minutes
 * and the order opened from it shares that deadline; a deposit that is late or not the exact amount goes back to the
 * refund address by itself. It has no Lightning.
 *
 * Orders are credited to [affiliate], the account's public id: without one nothing is offered. The account's secret
 * and signing key give full access to it and never belong in the app.
 */
class SideShiftProvider(
    private val http: OkHttpClient,
    private val base: String = "https://sideshift.ai/api/v2",
    private val affiliate: () -> String?,
) : ConvertProvider {
    override val id = "sideshift"

    private class Coin(val coin: String, val network: String, val decimals: Int) {
        fun text(units: Long): String = BigDecimal.valueOf(units, decimals).stripTrailingZeros().toPlainString()

        /** Base units of a decimal amount: exact, unless [mode] says which way a fraction of a unit goes. */
        fun units(amount: String, mode: RoundingMode = RoundingMode.UNNECESSARY): Long {
            require(AMOUNT.matches(amount))
            return BigDecimal(amount).movePointRight(decimals).setScale(0, mode).longValueExact()
        }

        fun named(o: JsonObject, side: String) = o.str("${side}Coin").equals(coin, ignoreCase = true) && o.str("${side}Network").equals(network, ignoreCase = true)
    }

    // ponytail: fixed-price pairs only. SideShift pays USDT out on Polygon on variable shifts alone (/shifts/variable,
    // the price set when the deposit lands) and takes no Polygon deposits: add it when a third Polygon offer is worth it.
    private fun coin(rail: Rail) = when (rail) {
        Rail.Onchain -> Coin("BTC", "bitcoin", 8)
        Rail.usdt(TokenNetwork.TRON) -> Coin("USDT", "tron", 6)
        else -> null
    }

    private fun account() = affiliate()?.trim()?.takeIf { ACCOUNT.matches(it) }

    /** Whether SideShift serves the country this connection comes from: asked again every ten minutes. */
    @Volatile private var permit: Pair<Long, Boolean>? = null

    private suspend fun permitted(): Boolean {
        permit?.takeIf { System.currentTimeMillis() - it.first < PERMIT_MS }?.let { return it.second }
        val ok = (call("/permissions")["createShift"] as? JsonPrimitive)?.booleanOrNull == true
        permit = System.currentTimeMillis() to ok
        return ok
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        val account = account() ?: throw ConvertException(Reason.UNAVAILABLE)
        if (coin(from) == null || coin(to) == null || !permitted()) throw ConvertException(Reason.UNAVAILABLE)
        return price(from, to, amount, account, receiving)
    }

    /** SideShift's fixed quote for sending exactly [amount], or for getting it. Only the live check leaves [account] out. */
    internal suspend fun price(from: Rail, to: Rail, amount: Long, account: String?, receiving: Boolean = false): ConvertQuote {
        val d = coin(from) ?: throw ConvertException(Reason.UNAVAILABLE)
        val s = coin(to) ?: throw ConvertException(Reason.UNAVAILABLE)
        val body = buildJsonObject {
            put("depositCoin", d.coin); put("depositNetwork", d.network); put("settleCoin", s.coin); put("settleNetwork", s.network)
            put("depositAmount", if (receiving) JsonNull else JsonPrimitive(d.text(amount))); put("settleAmount", if (receiving) JsonPrimitive(s.text(amount)) else JsonNull)
            account?.let { put("affiliateId", it) }
        }
        val q = call("/quotes", body) { error ->
            // Outside the pair's limits SideShift names them, in the coin sent. Rounded inwards, so they hold.
            val min = runCatching { d.units(error!!.str("depositRangeMin"), RoundingMode.CEILING) }.getOrNull()
            val max = runCatching { d.units(error!!.str("depositRangeMax"), RoundingMode.FLOOR) }.getOrNull()
            // Asked by what lands, only its words say which limit it was.
            fun says(words: String) = receiving && error?.opt("message")?.contains(words, ignoreCase = true) == true
            when {
                min != null && (says("too low") || !receiving && amount < min) -> ConvertException(Reason.TOO_SMALL, min, max)
                max != null && (says("too high") || !receiving && amount > max) -> ConvertException(Reason.TOO_LARGE, min, max)
                else -> ConvertException(Reason.UNAVAILABLE)
            }
        }
        return reading(Reason.UNAVAILABLE) {
            val send = d.units(q.str("depositAmount"))
            val receive = s.units(q.str("settleAmount"), RoundingMode.DOWN)
            require(d.named(q, "deposit") && s.named(q, "settle") && (if (receiving) receive else send) == amount)
            val expires = Instant.parse(q.str("expiresAt")).toEpochMilli()
            require(expires > System.currentTimeMillis())
            // Its fees are inside the price: there is no figure for them, only what arrives.
            ConvertQuote(
                id, from, to, send, receive, providerFee = 0, networkFee = 0, fixed = true,
                expiresAt = expires, etaMinutes = ETA_MIN, trust = Trust.EXCHANGE, ref = q.str("id").also { require(REF.matches(it)) },
            )
        }
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        val account = account()
        val ref = quote.ref
        val d = coin(quote.from)
        val s = coin(quote.to)
        if (account == null || ref == null || refund == null || d == null || s == null) throw ConvertException(Reason.UNAVAILABLE)
        if (quote.expiresAt <= System.currentTimeMillis()) throw ConvertException(Reason.EXPIRED)
        val o = call("/shifts/fixed", buildJsonObject { put("quoteId", ref); put("settleAddress", payout); put("refundAddress", refund); put("affiliateId", account) }) { error ->
            ConvertException(if (error?.opt("message")?.contains("expired", ignoreCase = true) == true) Reason.EXPIRED else Reason.UNAVAILABLE)
        }
        // SideShift opened an order. It is kept only if it is the one agreed: this price, these coins, this phone's own
        // addresses, and nothing extra to attach to the deposit (a memo is something the wallets here can't send).
        return reading(Reason.MISMATCH) {
            require(o.str("type") == "fixed" && o.str("quoteId") == ref && d.named(o, "deposit") && s.named(o, "settle"))
            require(o.str("settleAddress").equals(payout, ignoreCase = true) && o.str("refundAddress").equals(refund, ignoreCase = true))
            require(o.opt("depositMemo").isNullOrEmpty() && s.units(o.str("settleAmount"), RoundingMode.DOWN) == quote.receive)
            ConvertOrder(o.str("id"), quote, o.str("depositAddress").also { require(ADDRESS.matches(it)) }, d.units(o.str("depositAmount")), Instant.parse(o.str("expiresAt")).toEpochMilli())
        }
    }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val shift = call("/shifts/${order.id}")
        return reading(Reason.UNAVAILABLE) {
            require(shift.str("id") == order.id)
            // Several deposits reached one order: the first is the swap, the others SideShift sends back.
            val o = if (shift.str("status") == "multiple") (shift["deposits"] as JsonArray).first().jsonObject else shift
            // A state this app doesn't know says nothing new.
            val status = STATUS[o.str("status")] ?: return@reading order
            order.copy(
                status = status,
                received = if (status == Status.DONE) coin(order.quote.to)!!.units(o.str("settleAmount"), RoundingMode.DOWN) else null,
                payoutTx = o.opt("settleHash")?.takeIf { HASH.matches(it) },
                expiresAt = shift.opt("expiresAt")?.let { Instant.parse(it).toEpochMilli() } ?: order.expiresAt,
            )
        }
    }

    /** SideShift never asks: what it can't swap goes back to the refund address the order was opened with. */
    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    /** GET, or POST with [body]. A refusal comes as `{"error": {"code", "message", …}}`: [refused] says what it means here. */
    private suspend fun call(path: String, body: JsonObject? = null, refused: (JsonObject?) -> ConvertException = { ConvertException(Reason.UNAVAILABLE) }): JsonObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(base + path).header("accept", "application/json").apply { if (body != null) post(body.toString().toRequestBody(JSON)) }.build()
            http.newCall(request).execute().use { res ->
                val text = res.body.string()
                val answer = runCatching { lenientJson.parseToJsonElement(text).jsonObject }.getOrNull()
                if (!res.isSuccessful) throw refused(answer?.get("error") as? JsonObject)
                answer ?: throw ConvertException(Reason.UNAVAILABLE)
            }
        }

    /** Reads an answer from SideShift: anything not as documented is [reason], never a crash and never a guess. */
    private fun <T> reading(reason: Reason, block: () -> T): T =
        try { block() } catch (e: RuntimeException) { throw e as? ConvertException ?: ConvertException(reason) }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val PERMIT_MS = 600_000L
        /** One Bitcoin confirmation either way, and SideShift's own minute. */
        const val ETA_MIN = 20
        val AMOUNT = Regex("[0-9]{1,18}(\\.[0-9]{1,18})?")
        val ACCOUNT = Regex("[A-Za-z0-9_-]{1,40}")
        val REF = Regex("[A-Za-z0-9-]{1,64}")
        val ADDRESS = Regex("[A-Za-z0-9]{14,90}")
        val HASH = Regex("[A-Za-z0-9]{1,128}")
        val STATUS = mapOf(
            "waiting" to Status.AWAITING, "pending" to Status.CONFIRMING, "processing" to Status.EXCHANGING, "review" to Status.REVIEW,
            "settling" to Status.SENDING, "settled" to Status.DONE, "refund" to Status.REFUNDING, "refunding" to Status.REFUNDING,
            "refunded" to Status.REFUNDED, "expired" to Status.EXPIRED,
        )

        fun JsonObject.opt(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.str(key: String) = opt(key) ?: throw IllegalArgumentException(key)
    }
}
