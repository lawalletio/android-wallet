package io.lawallet.wallet.app

import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.FeelessService
import io.lawallet.wallet.core.convert.FeelessTransfer
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.gasFor
import io.lawallet.wallet.core.convert.gasUnits
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TxState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.math.BigInteger

/** How a USDT transfer pays the network. */
sealed interface Way {
    /** With the wallet's own fee coin: the cheapest, and nobody else takes part. */
    data object Own : Way
    /** A service puts it on the chain and pays for it. */
    class Free(val service: FeelessService) : Way
    /** [quote] first turns a little of the USDT into the fee coin, for [transfers] sends: this one, and what is left stays. */
    class TopUp(val quote: ConvertQuote, val transfers: Int) : Way {
        /** Whether it is a considerable part of sending [amount]: more than a twentieth. */
        fun heavy(amount: Long) = quote.send * 20 > amount
    }
}

/** A transfer, priced, and how it goes out. No [way]: the wallet needs its fee coin from somewhere else first. */
class UsdtPlan(val quote: Quote, val way: Way?)

/**
 * Sending USDT also from a wallet without the coin for the fee. On Polygon a free service sends it; when none can, a
 * little of the USDT buys the coin (by signature too) and it goes out as any other.
 * ponytail: every service here is free, so the first that can is the cheapest; one that charges has to be weighed against the top-up.
 */
class UsdtSends(private val prefs: Prefs, private val tokens: TokenStore, private val tokenWallets: TokenRepository, private val convert: ConvertRepository, @Volatile var transfer: FeelessTransfer) {
    /** Best first. The user says which are on. */
    @Volatile var services: List<FeelessService> = emptyList()
    private fun on() = services.filter { it.id !in prefs.swapProvidersOff.value }

    private val _toppingUp = MutableStateFlow<String?>(null)
    /** The wallet buying its fee coin right now, before its transfer. */
    val toppingUp: StateFlow<String?> = _toppingUp

    init { tokenWallets.freeStatus = { from, ref -> transfer.status(from, ref) } }

    suspend fun plan(id: String, to: String, amount: Long): UsdtPlan {
        val q = tokenWallets.quote(id, to, amount)
        if (q.enough) return UsdtPlan(q, Way.Own)
        if (tokens.wallet(id)?.network != TokenNetwork.POLYGON) return UsdtPlan(q, null)
        free(q.to)?.let { return UsdtPlan(q.copy(fee = BigInteger.ZERO), Way.Free(it)) }
        return UsdtPlan(q, topUp(id, q))
    }

    private suspend fun free(to: String): FeelessService? = on().ifEmpty { null }?.let { l ->
        val time = try { transfer.time() } catch (_: IOException) { return null } catch (_: TokenException) { return null }
        l.firstOrNull { it.takes(to, time) }
    }

    private suspend fun topUp(id: String, q: Quote): Way.TopUp? {
        val n = TokenNetwork.POLYGON
        // The only seller that takes a signature: any other would need the fee coin to be paid.
        val cow = convert.enabled().firstOrNull { it.id == SIGNED } ?: return null
        return try {
            val need = (q.missing * BigInteger.valueOf(6) / BigInteger.valueOf(5) / n.gasUnits(1)).toLong() + 1
            val buy = cow.quote(Rail.usdt(n), Rail.gas(n), maxOf(need, gasFor(n, TRANSFERS, tokenWallets.chain(n).feeModel(q.from))), receiving = true)
            Way.TopUp(buy, TRANSFERS).takeIf { q.amount + buy.send <= tokenWallets.chain(n).balances(q.from).usdt }
        } catch (_: ConvertException) { null } catch (_: IOException) { null } catch (_: TokenException) { null }
    }

    /** Sends [plan] from [id]: what it ended up costing, and its transaction. */
    suspend fun send(id: String, plan: UsdtPlan): Pair<Quote, String> {
        val q = plan.quote
        return when (val way = plan.way) {
            null -> throw TokenException(TokenException.Reason.NO_FEE)
            Way.Own -> q to tokenWallets.send(id, q)
            is Way.Free -> q to sendFree(id, q)
            is Way.TopUp -> {
                _toppingUp.value = id
                try { buy(id, way, q) } finally { _toppingUp.value = null }
                val now = tokenWallets.quote(id, q.to, q.amount)
                now to tokenWallets.send(id, now)
            }
        }
    }

    private suspend fun sendFree(id: String, q: Quote): String {
        val t = transfer.signed(q.from, q.to, q.amount)
        val txid = tokenWallets.sendFree(id, t.ref, q) {
            // The same transfer to each: only one can be made.
            on().firstNotNullOfOrNull { it.send(t) } ?: ended(q.from, t)
        } ?: throw TokenException(TokenException.Reason.NOT_SENT)
        Trail.add("usdt", "sent for free")
        return txid
    }

    /** Nobody says it was sent, but whoever has it still could until it runs out: null only once that is certain. */
    private suspend fun ended(from: String, t: FeelessTransfer.Signed): String? {
        while (true) {
            try {
                when (transfer.status(from, t.ref).state) { TxState.CONFIRMED -> return t.ref; TxState.FAILED -> return null; TxState.PENDING -> {} }
            } catch (_: IOException) {} catch (_: TokenException) {}
            // The chain can't be asked: it stays pending, and a later sync settles it.
            if (System.currentTimeMillis() > t.giveUp + UNKNOWN_MS) return t.ref
            delay(POLL_MS)
        }
    }

    /** Buys [way]'s coins into [id] and waits until they pay for [q]. They stay there whatever happens next. */
    private suspend fun buy(id: String, way: Way.TopUp, q: Quote) {
        val o = convert.create(way.quote, id, id)
        // Without a clear answer the order may be in: it is followed like any other.
        try { convert.pay(o.id) } catch (e: Exception) { if (e is CancellationException || convert.order(o.id)?.maybePaid != true) throw e }
        val chain = tokenWallets.chain(TokenNetwork.POLYGON)
        var ended = 0L
        while (true) {
            try {
                if (chain.quote(q.from, q.to, q.amount).enough) { tokenWallets.refresh(id); return }
                convert.refresh(o.id)
            } catch (_: IOException) {} catch (_: ConvertException) {} catch (e: TokenException) { if (e.reason != TokenException.Reason.RPC) throw e }
            val s = convert.order(o.id)?.status
            if (s == null || !s.open) {
                if (s != ConvertOrder.Status.DONE) throw TokenException(TokenException.Reason.NO_FEE)
                // Bought: a node may be a little behind.
                if (ended == 0L) ended = System.currentTimeMillis() else if (System.currentTimeMillis() - ended > UNKNOWN_MS) throw TokenException(TokenException.Reason.NO_FEE)
            }
            delay(POLL_MS)
        }
    }

    companion object {
        /** The swap provider that sells the fee coin for a signature. */
        const val SIGNED = "cow"
        const val TRANSFERS = 5
        private const val POLL_MS = 3_000L
        private const val UNKNOWN_MS = 60_000L
    }
}
