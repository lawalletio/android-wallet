package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.math.RoundingMode
import java.time.OffsetDateTime

/**
 * BitcoinVN (https://bitcoinvn.io/api/doc), an exchange service with a public API that needs no account: every pair of
 * Lightning, onchain, USDT and the coins that pay its fees, at a price held for 15 minutes. It takes no refund address:
 * a swap it can't complete comes back only through its support ([ConvertQuote.refunds]).
 */
class BitcoinVnProvider(http: OkHttpClient, base: String = "https://bitcoinvn.io/api") : ConvertProvider {
    override val id = "bitcoinvn"
    private val api = ProviderApi(http, base)

    private fun method(rail: Rail) = when (rail) {
        Rail.Onchain -> "btc"
        Rail.Lightning -> "btcln"
        Rail.usdt(TokenNetwork.TRON) -> "usdttrc20"
        Rail.usdt(TokenNetwork.POLYGON) -> "usdtpolygon"
        Rail.gas(TokenNetwork.TRON) -> "trx"
        Rail.gas(TokenNetwork.POLYGON) -> "matic"
        else -> throw ConvertException(Reason.UNAVAILABLE)
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        val body = buildJsonObject {
            put("depositMethod", method(from)); put("settleMethod", method(to))
            if (receiving) put("settleAmount", to.decimal(amount)) else put("depositAmount", from.decimal(amount))
        }
        val q = try {
            // "Minimum order size is 9.65 USDT.", under the amount it is about.
            api.call("/quotes", body) { answer ->
                val why = answer?.toString().orEmpty()
                ConvertException(when { "Minimum order size" in why -> Reason.TOO_SMALL; "Maximum order size" in why -> Reason.TOO_LARGE; else -> Reason.UNAVAILABLE })
            }
        } catch (e: ConvertException) {
            if (e.reason == Reason.UNAVAILABLE) throw e
            val pair = api.call("/pairs/${method(from)}/${method(to)}")
            // Rounded inwards, so they hold.
            throw reading(Reason.UNAVAILABLE) { ConvertException(e.reason, from.units(pair.str("min"), RoundingMode.CEILING), from.units(pair.str("max"), RoundingMode.FLOOR)) }
        }
        return reading(Reason.UNAVAILABLE) {
            require(q.str("depositMethod") == method(from) && q.str("settleMethod") == method(to))
            val send = from.units(q.str("depositAmount"), if (receiving) RoundingMode.CEILING else RoundingMode.HALF_EVEN)
            val receive = to.units(q.str("settleAmount"), if (receiving) RoundingMode.HALF_EVEN else RoundingMode.DOWN)
            val expires = time(q.str("expiresAt"))
            require((if (receiving) receive else send) == amount && expires > System.currentTimeMillis())
            // Its percentage is inside the rate: there is no figure for it, only what arrives.
            ConvertQuote(
                id, from, to, send, receive, providerFee = 0, networkFee = 0, fixed = true, expiresAt = expires,
                etaMinutes = if (Rail.Onchain == from || Rail.Onchain == to) 30 else 5, trust = Trust.EXCHANGE, ref = q.str("id").also { require(REF.matches(it)) }, refunds = false,
            )
        }
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        val ref = quote.ref ?: throw ConvertException(Reason.UNAVAILABLE)
        if (quote.expiresAt <= System.currentTimeMillis()) throw ConvertException(Reason.EXPIRED)
        val to = if (quote.to == Rail.Lightning) "invoice" else "address"
        val o = api.call("/orders", buildJsonObject { put("quote", ref); putJsonObject("settleData") { put(to, payout) } }) { answer ->
            ConvertException(if (answer?.toString()?.contains("expired", ignoreCase = true) == true) Reason.EXPIRED else Reason.UNAVAILABLE)
        }
        // Kept only if it is the order agreed: these coins and amounts, paid to this phone, with nothing to attach to the deposit.
        return reading(Reason.MISMATCH) {
            require(o.str("depositMethod") == method(quote.from) && o.str("settleMethod") == method(quote.to))
            require(o.obj("settleData").str(to).equals(payout, ignoreCase = true) && quote.to.units(o.str("settleAmount"), RoundingMode.HALF_EVEN) >= quote.receive)
            val data = o.obj("depositData")
            require(data.opt("memo").isNullOrEmpty() && data.opt("destinationTag").isNullOrEmpty())
            // Undocumented for Lightning: the invoice goes by its own name on the way out, by "address" for every other coin.
            val deposit = quote.from.deposit(data.opt("invoice")?.takeIf { quote.from == Rail.Lightning } ?: data.str("address"))
            ConvertOrder(o.str("shortId").also { require(ID.matches(it)) }, quote, deposit, quote.from.units(o.str("depositAmount"), RoundingMode.HALF_EVEN), minOf(time(o.str("expiresAt")), quote.expiresAt))
        }
    }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val o = api.call("/orders/${order.id}")
        return reading(Reason.UNAVAILABLE) {
            require(o.str("shortId") == order.id)
            // Closed with money in it, it is for their support; closed without, it only ran out.
            val status = if (o.str("status") == "canceled") (if (order.unpaid) Status.EXPIRED else Status.FAILED) else STATUS[o.str("status")] ?: return@reading order
            order.copy(
                status = status,
                received = if (status == Status.DONE) order.quote.to.units(o.str("settleAmount"), RoundingMode.DOWN) else null,
                payoutTx = ((o["settleTxns"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { HASH.matches(it) },
            )
        }
    }

    /** It never asks: what stops is settled with its support. */
    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    private fun time(iso: String) = runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrElse { throw IllegalArgumentException("time") }

    private companion object {
        val REF = Regex("[A-Za-z0-9-]{1,64}")
        val ID = Regex("[A-Za-z0-9]{4,32}")
        val STATUS = mapOf(
            "new" to Status.AWAITING, "pending" to Status.CONFIRMING, "processing" to Status.EXCHANGING, "completed" to Status.DONE,
            "on_hold" to Status.REVIEW, "settle_data_error" to Status.REVIEW,
        )
    }
}
