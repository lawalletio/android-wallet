package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.math.RoundingMode

/**
 * Exolix (https://exolix.com/developers), an exchange service whose API works without an account: Lightning, onchain,
 * USDT on Tron and TRX, from about $50. Its rate isn't tied to an order: the order says what it pays, and one that
 * moved is refused here. Nothing on Polygon.
 */
class ExolixProvider(http: OkHttpClient, base: String = "https://exolix.com/api/v2") : ConvertProvider {
    override val id = "exolix"
    private val api = ProviderApi(http, base)

    private fun coin(rail: Rail) = when (rail) {
        Rail.Onchain -> "BTC" to "BTC"
        Rail.Lightning -> "BTC" to "LIGHTNING"
        Rail.usdt(TokenNetwork.TRON) -> "USDT" to "TRX"
        Rail.gas(TokenNetwork.TRON) -> "TRX" to "TRX"
        else -> throw ConvertException(Reason.UNAVAILABLE)
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        val (coinFrom, networkFrom) = coin(from)
        val (coinTo, networkTo) = coin(to)
        val asked = if (receiving) "withdrawalAmount=${to.decimal(amount).toPlainString()}" else "amount=${from.decimal(amount).toPlainString()}"
        val r = api.call("/rate?coinFrom=$coinFrom&networkFrom=$networkFrom&coinTo=$coinTo&networkTo=$networkTo&$asked&rateType=fixed") { it.outside(from, to, amount, receiving) }
        return reading(Reason.UNAVAILABLE) {
            val send = from.units(r.str("fromAmount"), RoundingMode.CEILING)
            val receive = to.units(r.str("toAmount"), RoundingMode.DOWN)
            require((if (receiving) receive else send) == amount)
            ConvertQuote(
                // Only an invoice holds it to the exact figure: anywhere else the order may pay a touch more or less.
                id, from, to, send, receive, providerFee = 0, networkFee = 0, fixed = to == Rail.Lightning,
                expiresAt = System.currentTimeMillis() + QUOTE_MS, etaMinutes = if (Rail.Onchain == from || Rail.Onchain == to) 30 else 10, trust = Trust.EXCHANGE,
            )
        }
    }

    /** Outside its limits it answers with them; [receiving], only the least it pays out says which side the amount fell on. */
    private fun JsonObject?.outside(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertException {
        val min = runCatching { from.units(this!!.str("minAmount"), RoundingMode.CEILING) }.getOrNull()
        val max = runCatching { from.units(this!!.str("maxAmount"), RoundingMode.FLOOR) }.getOrNull()
        val least = if (receiving) runCatching { to.units(this!!.str("withdrawMin"), RoundingMode.CEILING) }.getOrNull() else min
        return when {
            min != null && least != null && amount < least -> ConvertException(Reason.TOO_SMALL, min, max)
            max != null && !receiving && amount > max -> ConvertException(Reason.TOO_LARGE, min, max)
            else -> ConvertException(Reason.UNAVAILABLE)
        }
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        if (quote.expiresAt <= System.currentTimeMillis()) throw ConvertException(Reason.EXPIRED)
        val (coinFrom, networkFrom) = coin(quote.from)
        val (coinTo, networkTo) = coin(quote.to)
        val o = api.call("/transactions", buildJsonObject {
            put("coinFrom", coinFrom); put("networkFrom", networkFrom); put("coinTo", coinTo); put("networkTo", networkTo)
            put("amount", quote.from.decimal(quote.send)); put("withdrawalAddress", payout); refund?.let { put("refundAddress", it) }; put("rateType", "fixed")
        })
        return reading(Reason.MISMATCH) {
            require(o.str("withdrawalAddress").equals(payout, ignoreCase = true) && o.opt("depositExtraId").isNullOrEmpty())
            require(refund == null || o.str("refundAddress").equals(refund, ignoreCase = true))
            val pays = quote.to.units(o.str("amountTo"), RoundingMode.DOWN)
            if (if (quote.to == Rail.Lightning) pays != quote.receive else moved(quote.receive, pays)) throw ConvertException(Reason.EXPIRED)
            ConvertOrder(o.str("id").also { require(ID.matches(it)) }, quote, quote.from.deposit(o.str("depositAddress")), quote.from.units(o.str("amount")), System.currentTimeMillis() + PAY_MS)
        }
    }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val o = api.call("/transactions/${order.id}")
        return reading(Reason.UNAVAILABLE) {
            require(o.str("id") == order.id)
            val status = STATUS[o.str("status")] ?: return@reading order
            order.copy(
                status = status,
                received = if (status == Status.DONE) order.quote.to.units(o.str("amountTo"), RoundingMode.DOWN) else null,
                payoutTx = (o["hashOut"] as? JsonObject)?.opt("hash")?.takeIf { HASH.matches(it) },
            )
        }
    }

    /** It never asks: what it can't swap goes back to the refund address. */
    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    private companion object {
        const val QUOTE_MS = 120_000L
        const val PAY_MS = 10 * 60_000L
        val ID = Regex("[A-Za-z0-9_-]{1,64}")
        val STATUS = mapOf(
            "wait" to Status.AWAITING, "confirmation" to Status.CONFIRMING, "confirmed" to Status.CONFIRMING, "exchanging" to Status.EXCHANGING,
            "sending" to Status.SENDING, "success" to Status.DONE, "overdue" to Status.EXPIRED, "refund" to Status.REFUNDING, "refunded" to Status.REFUNDED,
        )
    }
}
