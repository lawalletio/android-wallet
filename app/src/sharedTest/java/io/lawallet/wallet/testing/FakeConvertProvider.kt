package io.lawallet.wallet.testing

import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertProvider
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.awaitCancellation
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ceil

/**
 * A swap provider in memory: a price from a fixed rate and its [fee], orders whose deposit is a real invoice or a
 * made-up address, and a status tests move by hand ([statuses]). Tests only: nothing it sells exists, so it never ships
 * where real funds could pay it. [id]: a real provider's, so screens show its name. [lightning] false: no Lightning
 * pairs, like a bridge.
 */
class FakeConvertProvider(
    override val id: String = "fixedfloat",
    private val trust: Trust = Trust.EXCHANGE,
    @Volatile var fee: Double = 0.01,
    private val lightning: Boolean = true,
    /** Only the wallet's signature is needed: no deposit, and only dollars on Polygon for its coin. */
    private val signed: Boolean = false,
    /** The pairs it swaps. */
    private val pairs: (Rail, Rail) -> Boolean = { from, to -> !signed || from == Rail.usdt(TokenNetwork.POLYGON) && to == Rail.gas(TokenNetwork.POLYGON) },
) : ConvertProvider {
    /** Sats a dollar buys: 1,000 at $100,000 a bitcoin. */
    @Volatile var satsPerUsd = 1_000.0
    /** Every call fails as if offline. */
    @Volatile var down = false
    /** Its prices never come: neither an answer nor an error. */
    @Volatile var silent = false
    /** How long a price and an order hold. */
    @Volatile var quoteMs = 60_000L
    @Volatile var orderMs = 600_000L
    /** False: prices float until the deposit lands (never to Lightning, whose invoice needs the amount). */
    @Volatile var fixed = true
    /** Added to what an order asks for: a deposit the app must refuse. */
    @Volatile var depositExtra = 0L
    /** The id of the next order, when a test needs a bad one. */
    @Volatile var nextId: String? = null

    val created = CopyOnWriteArrayList<ConvertOrder>()
    /** Where each order pays out and refunds, as the app gave them. */
    val payouts = ConcurrentHashMap<String, String>()
    val refunds = ConcurrentHashMap<String, String>()
    val statuses = ConcurrentHashMap<String, ConvertOrder.Status>()
    /** Order tokens the app handed back with a status or an answer. */
    val tokens = CopyOnWriteArrayList<String?>()
    /** Stopped orders answered: the order, and where to refund (null: go on). */
    val resolved = CopyOnWriteArrayList<Pair<String, String?>>()

    /** Min and max of what is sent, in its own units: 10,000 sats to 0.05 BTC, 5 to 10,000 USDT. */
    fun limits(from: Rail) = if (from.kind == Rail.Kind.USDT) 5_000_000L to 10_000_000_000L else 10_000L to 5_000_000L

    /** A dollar buys 3 TRX or 10 POL. */
    private fun coins(gas: Rail) = if (gas.network == TokenNetwork.TRON) 3.0 else 10.0

    private fun change(from: Rail, to: Rail, amount: Long): Double = when {
        to.kind == Rail.Kind.GAS -> change(from, Rail.usdt(to.network!!), amount) * coins(to)
        from.kind == Rail.Kind.GAS -> change(Rail.usdt(from.network!!), to, (amount / coins(from)).toLong())
        (from.kind == Rail.Kind.USDT) == (to.kind == Rail.Kind.USDT) -> amount.toDouble()
        from.kind == Rail.Kind.USDT -> amount / 1e6 * satsPerUsd
        else -> amount / satsPerUsd * 1e6
    }

    override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
        if (silent) awaitCancellation()
        if (down) throw IOException("fake provider down")
        if (!lightning && Rail.Kind.LIGHTNING in listOf(from.kind, to.kind)) throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        if (!pairs(from, to)) throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        // What the payout's network takes: nothing on Lightning, 500 sats onchain, 1 USDT on Tron, 0.10 on Polygon.
        val network = when (to.kind) { Rail.Kind.LIGHTNING -> 0L; Rail.Kind.ONCHAIN -> 500L; Rail.Kind.USDT -> if (to.network == TokenNetwork.TRON) 1_000_000L else 100_000L; Rail.Kind.GAS -> 0L }
        // For what has to land, the price backwards: the least to send that gives it.
        val needs = if (receiving) ceil(change(to, from, amount + network) / (1 - fee) - 1e-6).toLong() else amount
        val (min, max) = if (signed) 1L to 10_000_000_000L else if (trust == Trust.ATOMIC) 356L to 10_000_000L else limits(from)
        // A little gas over Lightning, as Satora sells it: its least is paid, and what the gas doesn't take stays dollars.
        val change = receiving && trust == Trust.ATOMIC && to.kind == Rail.Kind.GAS && needs < min
        val send = if (change) min else needs
        if (send < min) throw ConvertException(ConvertException.Reason.TOO_SMALL, min, max)
        if (send > max) throw ConvertException(ConvertException.Reason.TOO_LARGE, min, max)
        val cut = (send * fee).toLong()
        return ConvertQuote(
            id, from, to, send, if (receiving) amount else (change(from, to, send - cut).toLong() - network).coerceAtLeast(1), cut, network,
            fixed = fixed || to.kind == Rail.Kind.LIGHTNING, expiresAt = System.currentTimeMillis() + quoteMs,
            etaMinutes = if (Rail.Kind.ONCHAIN in listOf(from.kind, to.kind)) 30 else 5, trust = trust,
            extra = if (change) change(from, Rail.usdt(to.network!!), min - needs).toLong() else 0,
        )
    }

    override suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder {
        if (down) throw IOException("fake provider down")
        val n = created.size + 1
        val amount = quote.send + depositExtra
        val deposit = if (signed) "" else when (quote.from.kind) {
            Rail.Kind.LIGHTNING -> FakeInstance.invoice(amount, "swap")
            Rail.Kind.ONCHAIN -> ONCHAIN_DEPOSIT
            Rail.Kind.USDT -> if (quote.from.network == TokenNetwork.TRON) TRON_DEPOSIT else EVM_DEPOSIT
            Rail.Kind.GAS -> error("gas is only bought")
        }
        val o = ConvertOrder(nextId ?: "FAKE$n", quote, deposit, amount, System.currentTimeMillis() + orderMs, token = "token-$n")
        created += o
        payouts[o.id] = payout
        refund?.let { refunds[o.id] = it }
        return o
    }

    override suspend fun pay(order: ConvertOrder): String { if (down) throw IOException("fake provider down"); tokens += order.token; return order.id }

    override suspend fun status(order: ConvertOrder): ConvertOrder {
        if (down) throw IOException("fake provider down")
        tokens += order.token
        val s = statuses[order.id] ?: order.status
        val done = s == ConvertOrder.Status.DONE
        return order.copy(status = s, received = order.quote.receive.takeIf { done }, payoutTx = payoutOf(order.id).takeIf { done })
    }

    override suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder {
        resolved += order.id to refundTo
        statuses[order.id] = if (refundTo != null) ConvertOrder.Status.REFUNDED else ConvertOrder.Status.EXCHANGING
        return status(order)
    }

    companion object {
        /** The transaction that pays out order [id], as each network's explorer writes one. */
        fun payoutOf(id: String) = "fa" + id.filter(Char::isDigit).padStart(62, '0')

        /** BIP-173's example address, and two made-up ones: nobody's deposit. */
        const val ONCHAIN_DEPOSIT = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        const val TRON_DEPOSIT = "TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7"
        const val EVM_DEPOSIT = "0x000000000000000000000000000000000000dEaD"
    }
}
