package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.math.RoundingMode

/**
 * FixedFloat (API v2, https://ff.io/api): an exchange that swaps between every network here, Lightning included, at a
 * fixed price. An order it can't fill as agreed (late, or another amount) stops and asks: a refund, or the market's rate.
 *
 * Each request is signed with the account's secret, which can't be in an app. [call] is the LaWallet instance's side of
 * it: the method's name and body go in, the instance signs them, and FixedFloat's own answer comes back. The deposit
 * still goes from the wallet straight to FixedFloat, and what comes back is checked here as from any other provider.
 *
 * ponytail: fixed price only (1%); the floating one costs half as much and lands whatever it lands, add it if asked for.
 */
class FixedFloatProvider(private val call: suspend (method: String, body: JsonObject) -> JsonObject) : ConvertProvider {
    override val id = "fixedfloat"

    private fun code(rail: Rail) = when (rail) {
        Rail.Onchain -> "BTC"
        Rail.Lightning -> "BTCLN"
        Rail.usdt(TokenNetwork.TRON) -> "USDTTRC"
        Rail.usdt(TokenNetwork.POLYGON) -> "USDTMATIC"
        Rail.gas(TokenNetwork.TRON) -> "TRX"
        Rail.gas(TokenNetwork.POLYGON) -> "POL"
        else -> throw ConvertException(Reason.UNAVAILABLE)
    }

    /** FixedFloat's `data`; a refusal is a `code` other than 0 in a good answer. */
    private suspend fun ask(method: String, body: JsonObject): JsonObject {
        val o = try { call(method, body) } catch (_: ApiException) { throw ConvertException(Reason.UNAVAILABLE) } catch (_: SerializationException) { throw ConvertException(Reason.UNAVAILABLE) }
        if (o.opt("code") != "0") throw ConvertException(Reason.UNAVAILABLE)
        return o
    }

    private fun trade(from: Rail, to: Rail, amount: Long, receiving: Boolean) = buildJsonObject {
        put("type", "fixed"); put("fromCcy", code(from)); put("toCcy", code(to))
        put("direction", if (receiving) "to" else "from"); put("amount", (if (receiving) to else from).decimal(amount))
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        // Nothing or next to nothing is how the app asks for the limits: neither 0 nor 1E-8 is an amount to every reader.
        val q = ask("price", trade(from, to, amount.coerceAtLeast(LEAST), receiving))
        return reading(Reason.UNAVAILABLE) {
            val (a, b) = q.obj("data").let { it.obj("from") to it.obj("to") }
            require(a.str("code") == code(from) && b.str("code") == code(to))
            // Rounded inwards, so they hold.
            val (min, max) = from.units(a.str("min"), RoundingMode.CEILING) to from.units(a.str("max"), RoundingMode.FLOOR)
            val errors = (q.obj("data")["errors"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).contentOrNull }
            when {
                "LIMIT_MIN" in errors -> throw ConvertException(Reason.TOO_SMALL, min, max)
                "LIMIT_MAX" in errors -> throw ConvertException(Reason.TOO_LARGE, min, max)
                errors.isNotEmpty() -> throw ConvertException(Reason.UNAVAILABLE)
            }
            val send = from.units(a.str("amount"), if (receiving) RoundingMode.CEILING else RoundingMode.UNNECESSARY)
            val receive = to.units(b.str("amount"), if (receiving) RoundingMode.UNNECESSARY else RoundingMode.DOWN)
            require((if (receiving) receive else send) == amount)
            // Its percentage and the payout's network fee are inside what arrives.
            ConvertQuote(
                id, from, to, send, receive, providerFee = 0, networkFee = 0, fixed = true, expiresAt = System.currentTimeMillis() + QUOTE_MS,
                etaMinutes = if (Rail.Onchain == from || Rail.Onchain == to) 30 else 5, trust = Trust.EXCHANGE, ref = if (receiving) "to" else "from",
            )
        }
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        if (quote.expiresAt <= System.currentTimeMillis()) throw ConvertException(Reason.EXPIRED)
        // Priced again as it opens. By what is sent, unless an invoice says exactly what has to land.
        val receiving = quote.to == Rail.Lightning && quote.ref == "to"
        val o = ask("create", JsonObject(trade(quote.from, quote.to, if (receiving) quote.receive else quote.send, receiving) + ("toAddress" to JsonPrimitive(payout))))
        return reading(Reason.MISMATCH) {
            val d = o.obj("data")
            val (a, b) = d.obj("from") to d.obj("to")
            // Kept only if it is the order agreed: these coins, paid to this phone, with nothing to attach to the deposit.
            require(d.str("type") == "fixed" && a.str("code") == code(quote.from) && b.str("code") == code(quote.to))
            require(b.str("address").equals(payout, ignoreCase = quote.to != Rail.usdt(TokenNetwork.TRON) && quote.to != Rail.gas(TokenNetwork.TRON)) && a.opt("tag").isNullOrEmpty())
            val (send, receive) = quote.from.units(a.str("amount")) to quote.to.units(b.str("amount"), RoundingMode.DOWN)
            if (send != quote.send || (if (quote.to == Rail.Lightning) receive != quote.receive else moved(quote.receive, receive))) throw ConvertException(Reason.EXPIRED)
            ConvertOrder(d.str("id").also { require(ID.matches(it)) }, quote, quote.from.deposit(a.str("address")), send, d.obj("time").str("expiration").toLong() * 1000, token = d.str("token").also { require(it.isNotEmpty()) })
        }
    }

    private fun key(order: ConvertOrder) = buildJsonObject { put("id", order.id); put("token", order.token ?: throw ConvertException(Reason.UNAVAILABLE)) }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val o = ask("order", key(order))
        return reading(Reason.UNAVAILABLE) {
            val d = o.obj("data")
            require(d.str("id") == order.id)
            fun tx(side: String) = (d[side] as? JsonObject)?.get("tx") as? JsonObject
            val status = when ((d["emergency"] as? JsonObject)?.opt("choice")) {
                "REFUND" -> if (tx("back")?.opt("id") != null) Status.REFUNDED else Status.REFUNDING
                // Answered already: it goes on.
                "EXCHANGE" -> STATUS[d.str("status")].let { if (it == Status.EMERGENCY) Status.EXCHANGING else it }
                else -> STATUS[d.str("status")]
            } ?: return@reading order // a state this app doesn't know says nothing new
            // A deposit that went out can still land on an order that ran out: FixedFloat then stops and asks, so it is followed until it can't.
            if (status == Status.EXPIRED && order.payin != null && System.currentTimeMillis() < order.expiresAt + LATE_MS) return@reading order
            order.copy(
                status = status,
                received = if (status == Status.DONE) order.quote.to.units(tx("to")?.opt("amount") ?: d.obj("to").str("amount"), RoundingMode.DOWN) else null,
                payoutTx = tx("to")?.opt("id")?.takeIf { HASH.matches(it) },
            )
        }
    }

    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder {
        ask("emergency", JsonObject(key(order) + ("choice" to JsonPrimitive(if (refundTo != null) "REFUND" else "EXCHANGE")) + (if (refundTo != null) mapOf("address" to JsonPrimitive(refundTo)) else emptyMap())))
        return order.copy(status = if (refundTo != null) Status.REFUNDING else Status.EXCHANGING)
    }

    private companion object {
        const val QUOTE_MS = 60_000L
        /** What a slow onchain deposit gets to confirm after its order ran out. */
        const val LATE_MS = 3 * 24 * 3600_000L
        /** Units: a millionth of a bitcoin, under every pair's least. */
        const val LEAST = 100L
        val ID = Regex("[A-Za-z0-9]{4,32}")
        val STATUS = mapOf(
            "NEW" to Status.AWAITING, "PENDING" to Status.CONFIRMING, "EXCHANGE" to Status.EXCHANGING, "WITHDRAW" to Status.SENDING,
            "DONE" to Status.DONE, "EXPIRED" to Status.EXPIRED, "EMERGENCY" to Status.EMERGENCY,
        )
    }
}
