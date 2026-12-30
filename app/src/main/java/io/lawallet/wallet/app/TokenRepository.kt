package io.lawallet.wallet.app

import android.content.Context
import androidx.core.content.edit
import io.lawallet.wallet.core.diag.Perf
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.token.Family
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.LOST_MS
import io.lawallet.wallet.core.token.NoAnswerException
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.Status
import io.lawallet.wallet.core.token.TokenChain
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.chain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import java.io.IOException
import java.math.BigInteger

/** A USDT wallet as last seen: balances, fee model ("transfers left"), activity. */
data class TokenState(
    val usdt: Long = 0,
    val native: BigInteger = BigInteger.ZERO,
    val fees: FeeModel? = null,
    val txs: List<TokenTx> = emptyList(),
    val cursor: Long? = null,
    val synced: Boolean = false,
    val syncing: Boolean = false,
    val error: String? = null,
) {
    /** Null until the fee model is known. */
    val transfersLeft: Int? get() = fees?.transfersLeft(native)
}

/**
 * A wallet being emptied to [to]: all its USDT, and once that is confirmed, what is left of the coin that paid for it.
 * [usdt], [native]: what goes out, in each one's own units. Stopped by [error], the same again goes on from there.
 */
data class Sweep(val to: String, val usdt: Long, val native: BigInteger = BigInteger.ZERO, val step: Step = Step.USDT, val running: Boolean = true, val error: Exception? = null) {
    enum class Step { USDT, CONFIRMING, GAS, DONE }
}

@Serializable
private data class Cached(val usdt: Long, val native: String, val per: String? = null, val free: Int = 0, val price: String? = null, val txs: List<TokenTx> = emptyList(), val cursor: Long? = null)

/**
 * Keeps every [TokenWallet] synced by polling its network (no node pushes to us): every [FOREGROUND_MS] while the app is
 * open, every [BACKGROUND_MS] while only the payment listener keeps the process alive. New incoming USDT and fee
 * top-ups go out on [received] / [toppedUp], never for what the first sync finds.
 */
class TokenRepository(context: Context, private val store: TokenStore, private val scope: CoroutineScope, private val http: OkHttpClient) {
    private val cache = context.getSharedPreferences("tokens-cache", Context.MODE_PRIVATE)
    private val json = io.lawallet.wallet.core.relaxedJson

    /** How a network's client is made; tests swap in a fake. */
    var chainFactory: (TokenNetwork, String, String?) -> TokenChain = { n, rpc, key -> n.chain(rpc, key, http) }
    private val chains = java.util.concurrent.ConcurrentHashMap<TokenNetwork, Pair<List<String?>, TokenChain>>()
    /** [n]'s client, kept (with what it has cached) until its node or key changes. */
    fun chain(n: TokenNetwork): TokenChain {
        val rpc = store.rpc(n).value
        val key = store.apiKey(n).value
        return chains.compute(n) { _, now -> now?.takeIf { it.first == listOf(rpc, key) } ?: (listOf(rpc, key) to chainFactory(n, rpc, key)) }!!.second
    }

    private val _states = MutableStateFlow(store.wallets.value.associate { it.id to load(it.id) })
    val states: StateFlow<Map<String, TokenState>> = _states
    fun state(id: String) = _states.value[id] ?: TokenState()

    private val _received = MutableSharedFlow<Pair<TokenWallet, TokenTx>>(extraBufferCapacity = 16)
    val received: SharedFlow<Pair<TokenWallet, TokenTx>> = _received
    private val _toppedUp = MutableSharedFlow<Pair<TokenWallet, BigInteger>>(extraBufferCapacity = 16)
    /** A wallet's fee balance went up by this much (a top-up arrived). */
    val toppedUp: SharedFlow<Pair<TokenWallet, BigInteger>> = _toppedUp

    /** The fee coins' USD prices (for fees in the user's currency); tests swap the source. */
    var priceSource: suspend () -> Map<TokenNetwork, Double> = { io.lawallet.wallet.core.token.nativeUsd(http) }
    private val _nativeUsd = MutableStateFlow<Map<TokenNetwork, Double>>(emptyMap())
    val nativeUsd: StateFlow<Map<TokenNetwork, Double>> = _nativeUsd
    @Volatile private var pricedAt = 0L

    /** Fetches the fee coins' prices, at most every [PRICE_MS]. */
    suspend fun refreshPrices() {
        if (System.currentTimeMillis() - pricedAt < PRICE_MS && _nativeUsd.value.isNotEmpty()) return
        _nativeUsd.value = priceSource()
        pricedAt = System.currentTimeMillis()
    }

    private val lock = Mutex()
    private var loop: Job? = null
    /** Only the listener keeps us running: poll slowly. */
    @Volatile var background = false

    init {
        scope.launch {
            store.wallets.collect { list ->
                val ids = list.map { it.id }.toSet()
                _states.update { m -> m.filterKeys { it in ids } + list.filter { it.id !in m }.associate { it.id to TokenState() } }
                cache.edit { cache.all.keys.filter { it.removePrefix("state:") !in ids }.forEach { remove(it) } }
                if (loop != null) list.filter { !state(it.id).synced }.forEach { scope.launch { refresh(it.id) } }
            }
        }
        // A new node: the next poll asks it, and fee models are re-read from it.
        scope.launch {
            merge(*TokenNetwork.entries.flatMap { listOf(store.rpc(it).drop(1), store.apiKey(it).drop(1)) }.toTypedArray()).collect {
                if (loop != null) refreshAll()
            }
        }
    }

    fun start() {
        // Back in front: sync now, not when the slow poll comes round.
        val resumed = background
        background = false
        if (loop?.isActive == true && !resumed) return
        loop?.cancel()
        loop = scope.launch {
            while (true) {
                refreshAll()
                delay(if (background) BACKGROUND_MS else FOREGROUND_MS)
            }
        }
    }

    fun stop() { loop?.cancel(); loop = null }

    suspend fun refreshAll() = store.wallets.value.forEach { refresh(it.id) }

    suspend fun refresh(id: String) {
        val w = store.wallet(id) ?: return
        lock.withLock {
            val before = state(id)
            set(id) { it.copy(syncing = true) }
            val started = System.currentTimeMillis()
            try {
                val chain = chain(w.network)
                val bal = chain.balances(w.address)
                // In background the balance tells whether there's anything to look up.
                // ponytail: money in and out between two polls that adds up to nothing waits for the app to open.
                if (background && before.synced && bal.usdt == before.usdt && bal.native == before.native && before.txs.none { it.state == TxState.PENDING }) {
                    set(id) { it.copy(syncing = false, error = null) }
                    return
                }
                val fees = runCatching { chain.feeModel(w.address) }.getOrElse { if (it is CancellationException) throw it; before.fees }
                val hist = chain.history(w.address, before.cursor)
                val pending = before.txs.filter { it.state == TxState.PENDING }.associate { tx ->
                    tx.txid to runCatching { status(chain, w, tx.txid) }.getOrNull()
                }
                // Never made it to the network: failed, and nothing was charged.
                val lost = before.txs.filter { tx ->
                    pending[tx.txid]?.state == TxState.PENDING && !tx.handed && started - tx.time > LOST_MS && runCatching { chain.lost(tx.txid, tx.time) }.getOrDefault(false)
                }.map { it.txid }.toSet()
                val found = hist.txs.associateBy { it.txid }
                val known = before.txs.map { it.txid }.toSet()
                /** Transfers handed to a free service, with the transaction each turned out to be. */
                val shown = before.txs.filter { it.handed }.mapNotNull { h ->
                    hist.txs.firstOrNull { it.txid !in known && it.amount == h.amount && it.counterpart.equals(h.counterpart, ignoreCase = true) && it.time > h.time - LOST_MS }?.let { it.txid to h.txid }
                }.toMap()
                val kept = before.txs.filter { it.txid !in found && it.txid !in shown.values }.map { tx ->
                    // One sent for free costs its sender nothing, whatever its receipt says someone paid.
                    if (tx.txid in lost) tx.copy(state = TxState.FAILED, fee = null) else pending[tx.txid]?.let { s -> tx.copy(state = s.state, fee = if (tx.fee == "0" && w.network.family == Family.EVM) "0" else s.fee?.toString() ?: tx.fee) } ?: tx
                }
                // History doesn't know our fee; keep the one the receipt told.
                // Networks without indexed top-ups (plain EVM RPC): a fee balance rise since the last look is one.
                // ponytail: the amount is net of any fee paid in between, timed when seen; an explorer API would give the real txs.
                val baseline = before.synced || cache.contains("state:$id")
                val inferred = if (!chain.indexesNative && baseline && bal.native > before.native) {
                    val now = System.currentTimeMillis()
                    listOf(TokenTx(TokenTx.INFERRED + now, 0, "", now, native = (bal.native - before.native).toString()))
                } else emptyList()
                val merged = (kept + inferred + hist.txs.map { t -> before.txs.firstOrNull { it.txid == t.txid }?.let { t.copy(fee = it.fee) } ?: if (t.txid in shown) t.copy(fee = "0") else t })
                    .sortedByDescending { it.time }.take(MAX_TXS)
                val next = TokenState(bal.usdt, bal.native, fees, merged, hist.next ?: before.cursor, synced = true)
                // A send recorded while this was asking the network stays.
                set(id) { now -> next.copy(txs = now.txs.filter { it.txid !in known && it.txid !in found } + merged) }
                save(id)
                if (before.synced) {
                    merged.filter { it.incoming && !it.topUp && it.txid !in known }.forEach { _received.tryEmit(w to it) }
                    if (bal.native > before.native) _toppedUp.tryEmit(w to (bal.native - before.native))
                }
                Perf.record("token_sync", mapOf("net" to w.network.name, "ms" to System.currentTimeMillis() - started, "ok" to true))
            } catch (e: CancellationException) {
                set(id) { it.copy(syncing = false) }
                throw e
            } catch (e: Exception) {
                set(id) { it.copy(syncing = false, error = e.message ?: e.javaClass.simpleName) }
                Perf.record("token_sync", mapOf("net" to w.network.name, "ms" to System.currentTimeMillis() - started, "ok" to false))
                Trail.add("usdt", "sync ${w.network.name} failed ${e.javaClass.simpleName}", error = true)
                if (e !is IOException && e !is TokenException) Diagnostics.nonFatal(e)
            }
        }
    }

    /** The exact fee of sending [amount] micro-USDT from [id] to [to]. */
    suspend fun quote(id: String, to: String, amount: Long): Quote {
        val w = store.wallet(id) ?: throw TokenException(TokenException.Reason.RPC, "no wallet")
        return chain(w.network).quote(w.address, to.trim(), amount)
    }

    /** Withdrawing the fee coin: [amount] in native units, null for all of it less the fee. */
    suspend fun quoteNative(id: String, to: String, amount: java.math.BigInteger?): Quote {
        val w = store.wallet(id) ?: throw TokenException(TokenException.Reason.RPC, "no wallet")
        return chain(w.network).quoteNative(w.address, to.trim(), amount)
    }

    /** Signs and broadcasts [quote]; it shows pending at once and settles on a later poll. */
    suspend fun send(id: String, quote: Quote): String {
        val w = store.wallet(id) ?: throw TokenException(TokenException.Reason.RPC, "no wallet")
        val key = withContext(Dispatchers.Default) { signingKey(w) } ?: throw TokenException(TokenException.Reason.REJECTED, "no key")
        // Once broadcasting starts it's always recorded, even if whoever asked is gone.
        val txid = withContext(NonCancellable) {
            val txid = try { chain(w.network).send(key, quote) } finally { key.fill(0) }
            val tx = TokenTx(txid, -quote.amount, quote.to, System.currentTimeMillis(), TxState.PENDING, quote.fee.toString(), quote.value?.negate()?.toString())
            set(id) { it.copy(txs = listOf(tx) + it.txs) }
            save(id)
            txid
        }
        Trail.add("usdt", "sent on ${w.network.name}")
        scope.launch { delay(STATUS_MS); refresh(id) }
        return txid
    }

    /** How a transfer handed to a free service went, by its sender and [TokenTx.txid]. */
    @Volatile var freeStatus: suspend (String, String) -> Status = { _, _ -> Status(TxState.PENDING) }

    private suspend fun status(chain: TokenChain, w: TokenWallet, txid: String) = if (txid.startsWith(TokenTx.FREE)) freeStatus(w.address, txid) else chain.status(txid)

    /**
     * Records [quote]'s transfer from [id] as [ref] and has [hand] give it to whoever sends it: from then on it may be made,
     * so it is there before, even if the app dies in between. Its transaction, [ref] while nobody knows it, or null (and
     * forgotten) when [hand] is certain it never will be.
     */
    suspend fun sendFree(id: String, ref: String, quote: Quote, hand: suspend () -> String?): String? = withContext(NonCancellable) {
        val tx = TokenTx(ref, -quote.amount, quote.to, System.currentTimeMillis(), TxState.PENDING, "0")
        set(id) { it.copy(txs = listOf(tx) + it.txs) }
        save(id)
        val txid = hand()
        // Not while a sync is putting together what it saw before.
        lock.withLock {
            set(id) { s -> s.copy(txs = if (txid == null || s.txs.any { it.txid == txid && txid != ref }) s.txs.filter { it.txid != ref } else s.txs.map { if (it.txid == ref) it.copy(txid = txid) else it }) }
            save(id)
        }
        scope.launch { delay(STATUS_MS); refresh(id) }
        txid
    }

    private val _sweeps = MutableStateFlow<Map<String, Sweep>>(emptyMap())
    /** Wallets being emptied, and how it ended until [endSweep]. */
    val sweeps: StateFlow<Map<String, Sweep>> = _sweeps
    fun endSweep(id: String) = _sweeps.update { m -> if (m[id]?.running == true) m else m - id }

    /** Sends everything [id] holds to [to], on the app's scope: leaving the screen doesn't stop it. One at a time per wallet. */
    fun sweep(id: String, to: String) {
        val w = store.wallet(id) ?: return
        var mine = false
        var moved = 0L
        _sweeps.update { m ->
            val last = m[id]
            mine = last?.running != true
            // Another go at one that stopped on the fee coin keeps count of the USDT that left.
            moved = last?.takeIf { it.to == to && it.step == Sweep.Step.GAS }?.usdt ?: 0
            if (!mine) m else m + (id to Sweep(to, if (moved > 0) moved else state(id).usdt))
        }
        if (!mine) return
        scope.launch {
            fun step(f: (Sweep) -> Sweep) = _sweeps.update { m -> m[id]?.let { m + (id to f(it)) } ?: m }
            try {
                empty(w, to, moved, ::step)
                step { it.copy(step = Sweep.Step.DONE, running = false) }
                Trail.add("usdt", "swept on ${w.network.name}")
            } catch (e: Exception) {
                step { it.copy(running = false, error = e) }
                if (e is CancellationException) throw e
                if (e !is IOException && e !is TokenException) Diagnostics.nonFatal(e)
            }
            (listOf(id) + store.wallets.value.filter { it.network == w.network && it.address.equals(to, ignoreCase = true) }.map { it.id }).forEach { refresh(it) }
        }
    }

    private suspend fun empty(w: TokenWallet, to: String, already: Long, step: ((Sweep) -> Sweep) -> Unit) {
        val chain = chain(w.network)
        // A send still on its way is in the balance too: sent twice, the second one only burns its fee.
        state(w.id).txs.filter { it.state == TxState.PENDING && !it.incoming }.forEach { settled(chain, w, it.txid, it.time) }
        var moved = already
        // What arrives meanwhile goes too: without the fee coin it would be stuck here.
        while (true) {
            val usdt = chain.balances(w.address).usdt
            if (usdt == 0L) break
            step { it.copy(usdt = moved + usdt, step = Sweep.Step.USDT) }
            val q = quote(w.id, to, usdt)
            if (!q.enough) throw TokenException(TokenException.Reason.NO_FEE)
            val txid = send(w.id, q)
            step { it.copy(step = Sweep.Step.CONFIRMING) }
            if (settled(chain, w, txid, System.currentTimeMillis()) == TxState.FAILED) throw TokenException(TokenException.Reason.REJECTED, "USDT")
            moved += usdt
            // The node may still answer with the balance from before.
            var tries = 0
            while (chain.balances(w.address).usdt == usdt) if (++tries < LAGS) delay(SWEEP_MS) else throw NoAnswerException("behind")
        }
        step { it.copy(usdt = moved, step = Sweep.Step.GAS) }
        var tries = 0
        while (true) try {
            val q = quoteNative(w.id, to, null)
            // Less than its own fee: there is nothing to move.
            if (!q.enough || (q.value?.signum() ?: 0) <= 0) return
            val txid = send(w.id, q)
            step { it.copy(native = q.value!!) }
            if (settled(chain, w, txid, System.currentTimeMillis()) == TxState.FAILED) throw TokenException(TokenException.Reason.REJECTED, w.network.native)
            return
        } catch (e: TokenException) {
            // Priced on what a node remembered: a refused one never went out, so it is asked again.
            step { it.copy(native = BigInteger.ZERO) }
            if (++tries >= 3) throw e
            delay(SWEEP_MS)
        }
    }

    /** How [txid] ended, sent at [sentAt]: waits for as long as the network may still take it. */
    private suspend fun settled(chain: TokenChain, w: TokenWallet, txid: String, sentAt: Long): TxState {
        while (true) {
            try {
                val s = status(chain, w, txid).state
                if (s != TxState.PENDING) return s
                if (!txid.startsWith(TokenTx.FREE) && System.currentTimeMillis() - sentAt > LOST_MS && chain.lost(txid, sentAt)) return TxState.FAILED
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (e !is IOException && e !is TokenException) throw e } // asked again
            delay(SWEEP_MS)
        }
    }

    /** [hash] signed by the wallet at [address] on [network] (r ‖ s, recovery id), for a transfer someone else puts on the chain. */
    suspend fun sign(network: TokenNetwork, address: String, hash: ByteArray): Pair<ByteArray, Int> = withContext(Dispatchers.Default) {
        val key = store.wallets.value.firstOrNull { it.network == network && it.address.equals(address, ignoreCase = true) }?.let { signingKey(it) } ?: throw TokenException(TokenException.Reason.REJECTED, "no key")
        try { TokenKeys.sign(hash, key) } finally { key.fill(0) }
    }

    /** The wallet's private key, from its phrase or the imported key. Blocking (Keystore, key stretching). */
    fun signingKey(w: TokenWallet): ByteArray? =
        store.secret(w.id)?.let { (words, pass) -> TokenKeys.derive(words, pass, w.network) }
            ?: store.privateKey(w.id)?.let { TokenKeys.parsePrivate(it) }

    private fun set(id: String, f: (TokenState) -> TokenState) = _states.update { it + (id to f(it[id] ?: TokenState())) }

    @Synchronized private fun save(id: String) {
        val s = state(id)
        cache.edit { putString("state:$id", json.encodeToString(Cached.serializer(), Cached(s.usdt, s.native.toString(), s.fees?.perTransfer?.toString(), s.fees?.free ?: 0, s.fees?.price?.toString(), s.txs, s.cursor))) }
    }

    private fun load(id: String): TokenState = cache.getString("state:$id", null)?.let { raw ->
        runCatching { json.decodeFromString(Cached.serializer(), raw) }.getOrNull()?.let { c ->
            // Shown at once; synced stays false so the first poll this run doesn't notify what came in meanwhile.
            TokenState(c.usdt, BigInteger(c.native), c.per?.let { FeeModel(BigInteger(it), c.free, c.price?.toBigIntegerOrNull() ?: BigInteger.ZERO) }, c.txs, c.cursor)
        }
    } ?: TokenState()

    companion object {
        const val FOREGROUND_MS = 15_000L
        const val BACKGROUND_MS = 60_000L
        const val STATUS_MS = 4_000L
        private const val SWEEP_MS = 3_000L
        private const val LAGS = 20
        const val MAX_TXS = 200
        const val PRICE_MS = 5 * 60_000L
    }
}
