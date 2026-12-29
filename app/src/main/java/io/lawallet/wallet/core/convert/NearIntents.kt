package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.math.BigInteger
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * NEAR Intents through its 1Click API (https://docs.near-intents.org), no account needed: solvers compete for the swap
 * and a bridge moves the funds. No Lightning. A price is only a price: the order asks again with the real addresses,
 * and what it can't fill goes back to the refund address by itself.
 */
class NearIntentsProvider(http: OkHttpClient, base: String = "https://1click.chaindefuser.com/v0") : ConvertProvider {
    override val id = "nearintents"
    private val api = ProviderApi(http, base)

    /** Its id there, and its decimals there: POL has 18, more than the app counts gas in. */
    private class Asset(val id: String, val decimals: Int)

    private fun asset(rail: Rail) = when (rail) {
        Rail.Onchain -> Asset("nep141:btc.omft.near", 8)
        Rail.usdt(TokenNetwork.TRON) -> Asset("nep141:tron-d28a265909efecdcee7c5028585214ea0b96f015.omft.near", 6)
        Rail.usdt(TokenNetwork.POLYGON) -> Asset("nep141:pol-0xc2132d05d31c914a87c6611c10748aeb04b58e8f.omdep.near", 6)
        Rail.gas(TokenNetwork.TRON) -> Asset("nep141:tron.omft.near", 6)
        Rail.gas(TokenNetwork.POLYGON) -> Asset("nep141:pol.omdep.near", 18)
        else -> throw ConvertException(Reason.UNAVAILABLE)
    }
    private fun Rail.theirs(units: Long) = (BigInteger.valueOf(units) * BigInteger.TEN.pow(asset(this).decimals - decimals)).toString()
    /** Rounded down: what doesn't make a unit isn't counted as landing. */
    private fun Rail.ours(amount: String): Long {
        require(WHOLE.matches(amount))
        return (BigInteger(amount) / BigInteger.TEN.pow(asset(this).decimals - decimals)).longValueExact()
    }

    private suspend fun ask(from: Rail, to: Rail, amount: Long, receiving: Boolean, recipient: String, refund: String, dry: Boolean): JsonObject {
        // Deposits after this come back. A block can take hours, a USDT transfer can't.
        val deadline = Instant.now().plus(if (from == Rail.Onchain) 24L else 2L, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
        return api.call("/quote", buildJsonObject {
            put("dry", dry); put("swapType", if (receiving) "EXACT_OUTPUT" else "EXACT_INPUT"); put("slippageTolerance", SLIPPAGE)
            put("originAsset", asset(from).id); put("depositType", "ORIGIN_CHAIN"); put("destinationAsset", asset(to).id)
            put("amount", if (receiving) to.theirs(amount) else from.theirs(amount))
            put("refundTo", refund); put("refundType", "ORIGIN_CHAIN"); put("recipient", recipient); put("recipientType", "DESTINATION_CHAIN")
            put("deadline", deadline.toString())
        }) { answer ->
            val why = answer?.opt("message").orEmpty()
            // "…minimum swap amount is $100", "Amount is too low for bridge, try at least 1234": one in dollars, one in its own units.
            val min = runCatching { DOLLARS.find(why)?.let { Rail.usdt(TokenNetwork.TRON).units(it.groupValues[1]) }?.takeIf { from.kind == Rail.Kind.USDT } ?: LEAST.find(why)?.let { from.ours(it.groupValues[1]) }?.takeIf { !receiving } }.getOrNull()
            if (min != null && (receiving || min > amount)) ConvertException(Reason.TOO_SMALL, min) else ConvertException(Reason.UNAVAILABLE)
        }
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        asset(from); asset(to)
        val q = ask(from, to, amount, receiving, to.anyAddress, from.anyAddress, dry = true)
        return reading(Reason.UNAVAILABLE) {
            val p = q.obj("quote")
            val send = if (receiving) from.ours(p.str("amountIn")) else amount.also { require(from.ours(p.str("amountIn")) == amount) }
            ConvertQuote(
                id, from, to, send, if (receiving) amount else to.ours(p.str("amountOut")), providerFee = 0, networkFee = 0, fixed = false,
                expiresAt = System.currentTimeMillis() + QUOTE_MS, etaMinutes = eta(p, from), trust = Trust.BRIDGE,
            )
        }
    }

    private fun eta(p: JsonObject, from: Rail) = maxOf(((p.opt("timeEstimate")?.toDoubleOrNull() ?: 0.0) / 60).toInt() + 1, if (from == Rail.Onchain) 15 else 2)

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        if (refund == null) throw ConvertException(Reason.UNAVAILABLE)
        if (quote.expiresAt <= System.currentTimeMillis()) throw ConvertException(Reason.EXPIRED)
        val answer = ask(quote.from, quote.to, quote.send, receiving = false, payout, refund, dry = false)
        return reading(Reason.MISMATCH) {
            val p = answer.obj("quote")
            val asked = answer.obj("quoteRequest")
            require(asked.str("recipient").equals(payout, ignoreCase = true) && asked.str("refundTo").equals(refund, ignoreCase = true))
            require(asked.str("originAsset") == asset(quote.from).id && asked.str("destinationAsset") == asset(quote.to).id)
            require(p.opt("depositMemo").isNullOrEmpty())
            if (moved(quote.receive, quote.to.ours(p.str("amountOut")))) throw ConvertException(Reason.EXPIRED)
            // The deposit address is the order's only name there.
            val deposit = quote.from.deposit(p.str("depositAddress"))
            ConvertOrder(deposit, quote, deposit, quote.from.ours(p.str("amountIn")), System.currentTimeMillis() + PAY_MS)
        }
    }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        val o = api.call("/status?depositAddress=${order.id}")
        return reading(Reason.UNAVAILABLE) {
            val status = STATUS[o.str("status")] ?: return@reading order
            val d = o["swapDetails"] as? JsonObject
            order.copy(
                status = status,
                received = if (status == Status.DONE) d?.opt("amountOut")?.let { order.quote.to.ours(it) } else null,
                payoutTx = ((d?.get("destinationChainTxHashes") as? JsonArray)?.firstOrNull() as? JsonObject)?.opt("hash")?.takeIf { HASH.matches(it) },
            )
        }
    }

    /** It never asks: what it can't fill goes back to the refund address. */
    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder = throw ConvertException(Reason.UNAVAILABLE)

    private companion object {
        /** Hundredths of a percent: past 1% worse than its price, the swap is refunded instead. */
        const val SLIPPAGE = 100
        const val QUOTE_MS = 120_000L
        const val PAY_MS = 15 * 60_000L
        val WHOLE = Regex("[0-9]{1,30}")
        val DOLLARS = Regex("minimum swap amount is \\$([0-9]{1,9})")
        val LEAST = Regex("at least ([0-9]{1,30})")
        val STATUS = mapOf(
            "PENDING_DEPOSIT" to Status.AWAITING, "KNOWN_DEPOSIT_TX" to Status.CONFIRMING, "PROCESSING" to Status.EXCHANGING, "SUCCESS" to Status.DONE,
            // Less than it asked for: it is sent back once the deadline passes.
            "INCOMPLETE_DEPOSIT" to Status.REFUNDING, "REFUNDED" to Status.REFUNDED, "FAILED" to Status.FAILED,
        )
    }
}
