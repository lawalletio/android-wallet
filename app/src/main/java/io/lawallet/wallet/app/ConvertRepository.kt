package io.lawallet.wallet.app

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.lawallet.wallet.LaWalletApp
import io.lawallet.wallet.core.api.InstanceSettings
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertProvider
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.diag.Perf
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.store.SecretStore
import io.lawallet.wallet.core.token.NoAnswerException
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.wallet.InvoicePayment
import io.lawallet.wallet.core.wallet.PaymentUnconfirmedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Swap orders, on this device in their own prefs file like the wallets they move between: logging out keeps them. A
 * provider's order token is Keystore-wrapped under its own key, so [put] and [token] block: off the main thread.
 */
class ConvertStore(context: Context) {
    private val sp = context.getSharedPreferences("convert", Context.MODE_PRIVATE)
    private val json = io.lawallet.wallet.core.relaxedJson
    private val ser = ListSerializer(ConvertOrder.serializer())
    private val _orders = MutableStateFlow(sp.getString("orders", null)?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() }.orEmpty())
    /** Newest first, without their tokens. */
    val orders: StateFlow<List<ConvertOrder>> = _orders

    @Synchronized private fun save(list: List<ConvertOrder>) {
        // The newest [MAX], and any older one still open: it holds the way back to its funds.
        val kept = list.sortedByDescending { it.createdAt }.filterIndexed { i, o -> i < MAX || o.status.open }
        (_orders.value.map { it.id } - kept.map { it.id }.toSet()).forEach { sp.edit { remove("secret:$it") } }
        _orders.value = kept
        sp.edit { putString("orders", json.encodeToString(ser, kept)) }
    }

    @Synchronized fun put(o: ConvertOrder) {
        o.token?.let { sp.edit { putString("secret:${o.id}", SecretStore.encrypt(it)) } }
        save(_orders.value.filter { it.id != o.id } + o.copy(token = null))
    }

    /** A new token for the saved order [id]. */
    @Synchronized fun keep(id: String, token: String) { if (_orders.value.any { it.id == id }) sp.edit(commit = true) { putString("secret:$id", SecretStore.encrypt(token)) } }

    /** Changes the saved order [id]; what it is now, or null if there's none. */
    @Synchronized fun update(id: String, f: (ConvertOrder) -> ConvertOrder): ConvertOrder? {
        val now = _orders.value.firstOrNull { it.id == id }?.let(f) ?: return null
        save(_orders.value.map { if (it.id == id) now else it })
        return now
    }

    /** Drops [id] unless it is paid, or about to be: checked and dropped in one step, a payment may be starting. */
    @Synchronized fun removeUnpaid(id: String) = save(_orders.value.filter { it.id != id || !it.unpaid })

    fun token(id: String): String? = sp.getString("secret:$id", null)?.let { runCatching { SecretStore.decrypt(it) }.getOrNull() }

    private companion object { const val MAX = 100 }
}

/**
 * Swaps between the user's own wallets: quotes from the providers the instance has on, an order saved before any money
 * moves, its deposit paid from the From wallet (exactly what it asks, once), then its status until it lands.
 */
class ConvertRepository(
    private val context: Context,
    private val store: ConvertStore,
    private val session: Session,
    private val wallet: WalletRepository,
    private val onchain: OnchainRepository,
    private val tokens: TokenStore,
    private val tokenWallets: TokenRepository,
    private val scope: CoroutineScope,
) {
    /** Every provider the app can talk to; the instance's settings and the user say which are on ([enabled]). */
    @Volatile var providers: List<ConvertProvider> = emptyList()

    val orders: StateFlow<List<ConvertOrder>> = store.orders

    private val _notices = MutableSharedFlow<ConvertOrder>(extraBufferCapacity = 8)
    /** A paid order that landed, stopped for an answer or a review, was refunded, failed or was closed without its payment seen. */
    val notices: SharedFlow<ConvertOrder> = _notices

    /** The order on screen, polled fast. */
    val watching = MutableStateFlow<String?>(null)

    /** Lightning deposits being paid, by order: a retry first asks the wallet how the last try ended. */
    private val payments = ConcurrentHashMap<String, InvoicePayment>()
    private val paying = Mutex()
    /** One at a time: a status can also take the swap's next step, which must not be taken twice. */
    private val refreshing = Mutex()
    private val _sending = MutableStateFlow<String?>(null)
    /** The order whose payment is on its way out right now: not one nobody can account for. */
    val sending: StateFlow<String?> = _sending
    private val _refused = MutableStateFlow<Pair<String, Exception>?>(null)
    /** The last payment that surely didn't go out: its order, and why. */
    val refused: StateFlow<Pair<String, Exception>?> = _refused

    init {
        scope.launch {
            combine(watching, wallet.active, orders.map { l -> l.any { it.status.open } }.distinctUntilChanged()) { w, active, pending -> Triple(w, active, pending) }
                .collectLatest { (w, active, pending) ->
                    if (pending) scheduleWorker() else cancelWorker()
                    if (w == null && !(active && pending)) return@collectLatest
                    while (true) {
                        refreshPending()
                        delay(if (w != null) 5_000 else 30_000)
                    }
                }
        }
    }

    /** The providers the instance offers: Settings lists them. */
    fun available(settings: InstanceSettings? = session.settings.value) = providers.filter { settings?.convertOn(it.id) == true }
    /** Those a new swap can use: [available] without what the user switched off. One already paid is followed either way. */
    fun enabled(settings: InstanceSettings? = session.settings.value) = available(settings).filter { it.id !in session.prefs.swapProvidersOff.value }

    fun order(id: String?) = orders.value.firstOrNull { it.id == id }

    /** The order that [ref] (a txid or a Lightning payment hash) paid, or that paid it, for its activity row to show and open. */
    fun byTx(ref: String) = orders.value.firstOrNull { it.moved(ref) }

    private val limits = ConcurrentHashMap<Triple<String, Rail, Rail>, Pair<Long, LongRange>>()

    /**
     * What [provider] takes in one swap, in From units, as it answers to the smallest amount there is: 0 and
     * [Long.MAX_VALUE] where it names no least or most. Null when it doesn't swap these two right now.
     */
    suspend fun limits(provider: String, from: Rail, to: Rail): LongRange? {
        val key = Triple(provider, from, to)
        limits[key]?.takeIf { (at, _) -> System.currentTimeMillis() - at in 0..LIMITS_MS }?.let { return it.second }
        val p = providers.firstOrNull { it.id == provider } ?: return null
        suspend fun ask(amount: Long): LongRange? = try { p.quote(from, to, amount); 0..Long.MAX_VALUE } catch (e: ConvertException) {
            if (e.reason == ConvertException.Reason.TOO_SMALL) (e.min ?: 0)..(e.max ?: Long.MAX_VALUE) else null
        }
        // Some just fail on so little, without a word on the least: an everyday amount tells whether they swap at all.
        val range = ask(1) ?: ask(if (from.kind == Rail.Kind.USDT) 150_000_000 else 200_000) ?: return null
        limits[key] = System.currentTimeMillis() to range
        return range
    }

    /**
     * Every enabled provider's answer for sending [amount] on this pair, or with [receiving] for getting it: the best
     * first (the most received, the least sent), then those that couldn't. A slow one doesn't hold the rest back: from
     * [TOGETHER_MS] on, [early] gets what there is each time another answers, once there is an offer; after [ANSWER_MS]
     * the silent ones count as offline.
     */
    suspend fun quotes(from: Rail, to: Rail, amount: Long, receiving: Boolean = false, early: (List<Result<ConvertQuote>>) -> Unit = {}): List<Result<ConvertQuote>> {
        fun ranked(answers: List<Result<ConvertQuote>>) = answers.sortedByDescending { r -> r.getOrNull()?.let { if (receiving) -it.send else it.receive } ?: Long.MIN_VALUE }
        val asked = enabled().map { p ->
            // Not the caller's children: a blocked call can't be cancelled, and the caller would wait for it.
            scope.async {
                // Only an answer to what was asked: this provider's, for this pair and amount, exact where an invoice needs it.
                runCatching { p.quote(from, to, amount, receiving).also { require(it.provider == p.id && it.from == from && it.to == to && (if (receiving) it.receive else it.send) == amount && it.send > 0 && it.receive > 0 && (it.fixed || to.kind != Rail.Kind.LIGHTNING)) } }
                    .onFailure { currentCoroutineContext().ensureActive() }
            }
        }
        try {
            withTimeoutOrNull(ANSWER_MS) {
                withTimeoutOrNull(TOGETHER_MS) { asked.joinAll() }
                while (true) {
                    val waiting = asked.filter { !it.isCompleted }
                    if (waiting.isEmpty()) break
                    ranked((asked - waiting.toSet()).awaitAll()).takeIf { l -> l.any { it.isSuccess } }?.let(early)
                    select { waiting.forEach { it.onJoin {} } }
                }
            }
            return ranked(asked.map { if (it.isCompleted) it.await() else Result.failure(SocketTimeoutException("no answer")) })
        } finally { asked.forEach { it.cancel() } }
    }

    /**
     * Opens [quote]'s order between [fromWallet] and [toWallet] (null: the Lightning wallet in use) and saves it. Where
     * it lands and where a refund goes are made here; a deposit that isn't the quoted amount is refused.
     */
    suspend fun create(quote: ConvertQuote, fromWallet: String?, toWallet: String?): ConvertOrder {
        val p = enabled().firstOrNull { it.id == quote.provider } ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        val payout = target(quote.to, toWallet, quote.receive)
        // A refund rarely comes: on bitcoin it goes to the address in use, since a wallet only has so many unused ones to give.
        val refund = when (quote.from.kind) {
            Rail.Kind.LIGHTNING -> null
            Rail.Kind.ONCHAIN -> fromWallet?.let { onchain.address(it) } ?: target(quote.from, fromWallet, 0)
            Rail.Kind.USDT -> target(quote.from, fromWallet, 0)
            Rail.Kind.GAS -> throw ConvertException(ConvertException.Reason.UNAVAILABLE) // only ever bought
        }
        val o = p.create(quote, payout, refund).copy(quote = quote, fromWallet = fromWallet, toWallet = toWallet, payout = payout, refund = refund, status = Status.AWAITING, payin = null, maybePaid = false, payoutTx = if (quote.to.kind == Rail.Kind.LIGHTNING) hash(payout) else null)
        // The provider's answer is checked before it is kept: the quoted amount, an id safe in a route, never an order already here.
        if (o.depositAmount != quote.send || !ID.matches(o.id) || order(o.id) != null) throw ConvertException(ConvertException.Reason.MISMATCH)
        if (quote.from.kind == Rail.Kind.LIGHTNING) Bolt11.requireAmount(o.deposit, o.depositAmount * 1000, slackMsat = 999)
        withContext(Dispatchers.IO) { store.put(o) }
        Trail.add("convert", "created")
        return o
    }

    /** An address of [walletId] on [rail]; on Lightning, an invoice of the wallet in use for [amount] sats. */
    private suspend fun target(rail: Rail, walletId: String?, amount: Long): String = when (rail.kind) {
        Rail.Kind.LIGHTNING -> (wallet.client.value ?: wallet.freshClient())?.makeInvoice(amount * 1000, null, INVOICE_SECS)?.invoice
        Rail.Kind.ONCHAIN -> walletId?.let { id ->
            // Without a new one to give (too many unused, or a wallet that is a single address): the one it has.
            (try { onchain.newAddress(id) } catch (e: OnchainException) { if (e.reason != OnchainException.Reason.GAP) throw e; null }) ?: onchain.address(id)
        }
        // Gas is paid by the wallet that holds the USDT: one address for both.
        Rail.Kind.USDT, Rail.Kind.GAS -> tokens.wallet(walletId.orEmpty())?.takeIf { it.network == rail.network }?.address
    } ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)

    /**
     * Pays order [id]'s deposit from its From wallet: exactly its amount, to its own deposit, and never twice. The order
     * is marked [ConvertOrder.maybePaid] before anything is sent and unmarked only by a refusal that is certain: after a
     * crash or a send nobody could confirm it is never paid again, and the provider's status tells the rest.
     * [satVb]: an onchain deposit's fee rate.
     */
    suspend fun pay(id: String, satVb: Double? = null) = paying.withLock {
        val o = order(id) ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        if (!o.unpaid) return@withLock
        if (o.statusAt(System.currentTimeMillis() + SEND_MS) != Status.AWAITING) throw ConvertException(ConvertException.Reason.EXPIRED)
        suspend fun <T> sending(certain: (Exception) -> Boolean, send: suspend () -> T): T {
            // Dropped, closed or out of time while the payment was being prepared: nothing goes out without an open order behind it.
            val marked = withContext(Dispatchers.IO) { store.update(id) { if (it.statusAt(System.currentTimeMillis() + SEND_MS) == Status.AWAITING) it.copy(maybePaid = true) else it } }
                ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)
            if (!marked.maybePaid) throw ConvertException(ConvertException.Reason.EXPIRED)
            _refused.value = null
            _sending.value = id
            return try { send() } catch (e: Exception) {
                if (e !is CancellationException && certain(e)) { store.update(id) { it.copy(maybePaid = false) }; _refused.value = id to e }
                throw e
            } finally { _sending.value = null }
        }
        val ref = when (o.quote.from.kind) {
            Rail.Kind.LIGHTNING -> {
                Bolt11.requireAmount(o.deposit, o.depositAmount * 1000, slackMsat = 999)
                val client = wallet.freshClient() ?: throw IOException("no wallet")
                val pay = payments.getOrPut(id) { InvoicePayment(o.deposit) }
                sending({ it !is PaymentUnconfirmedException }) {
                    if (o.quote.trust != Trust.ATOMIC) pay.pay(client)
                    // Its payment is only held until this phone claims the other side: that can't wait for the payment to end.
                    else coroutineScope {
                        val claim = launch { while (true) { delay(CLAIM_POLL_MS); try { refresh(id) } catch (e: Exception) { ensureActive(); if (e !is IOException && e !is ConvertException) Diagnostics.nonFatal(e) } } }
                        try { pay.pay(client) } finally { claim.cancel() }
                    }
                }
                scope.launch { wallet.refreshBalance() }
                pay.paymentHash.orEmpty()
            }
            Rail.Kind.ONCHAIN -> {
                val d = onchain.draft(o.fromWallet.orEmpty(), o.deposit, o.depositAmount, satVb ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE))
                if (!o.exactDeposit(d.address, d.amount)) throw ConvertException(ConvertException.Reason.MISMATCH)
                // Only the wallet's own refusals come before the broadcast: after any other error the transaction may be out.
                sending({ it is OnchainException }) { (onchain.send(d) as SendOutcome.Sent).txid }
            }
            Rail.Kind.USDT -> if (o.deposit.isEmpty()) {
                val p = providers.firstOrNull { it.id == o.quote.provider } ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)
                // Its refusals are certain; without an answer the signed order may be in.
                sending({ it is ConvertException }) { p.pay(o.copy(token = store.token(id))) }
            } else {
                val q = tokenWallets.quote(o.fromWallet.orEmpty(), o.deposit, o.depositAmount)
                if (!o.exactDeposit(q.to, q.amount)) throw ConvertException(ConvertException.Reason.MISMATCH)
                if (!q.enough) throw TokenException(TokenException.Reason.NO_FEE)
                sending({ it is TokenException && it !is NoAnswerException }) { tokenWallets.send(o.fromWallet.orEmpty(), q) }
            }
            Rail.Kind.GAS -> throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        }
        store.update(id) { it.copy(payin = ref, maybePaid = false) }
        Trail.add("convert", "paid")
    }

    /** A sped-up (replaced) deposit keeps its order. */
    fun replaced(txid: String, newTxid: String) { orders.value.firstOrNull { it.payin == txid }?.let { o -> store.update(o.id) { it.copy(payin = newTxid) } } }

    /** Drops an order nobody paid (the user backed out of its review); the provider lets it expire. */
    fun abandon(id: String) { if (!paying.isLocked) store.removeUnpaid(id) }

    // Off the main thread whole: held there, the lock would wait on whatever the main thread waits for.
    suspend fun refresh(id: String) = withContext(Dispatchers.IO) {
        refreshing.withLock {
            val o = order(id) ?: return@withLock
            val p = providers.firstOrNull { it.id == o.quote.provider } ?: return@withLock
            val token = store.token(id)
            val fresh = p.status(o.copy(token = token))
            if (fresh.token != null && fresh.token != token) store.keep(id, fresh.token)
            merge(id, fresh)
        }
    }

    /** The provider's side of [fresh] onto the saved order; a paid order that leaves its way is announced. */
    private fun merge(id: String, fresh: ConvertOrder) {
        val before = order(id) ?: return
        val now = store.update(id) {
            it.copy(
                status = fresh.status, received = fresh.received ?: it.received, expiresAt = fresh.expiresAt,
                // Our invoice's own hash is the one the wallet lists it by, whatever the provider calls that payment.
                payoutTx = if (it.quote.to.kind == Rail.Kind.LIGHTNING) it.payoutTx else fresh.payoutTx ?: it.payoutTx,
                // Delivered, so it was paid, even if the app was closed before the payment ended.
                payin = it.payin ?: if (fresh.status == Status.DONE && it.maybePaid && it.quote.from.kind == Rail.Kind.LIGHTNING) hash(it.deposit) else null,
            )
        } ?: return
        if (now.status == before.status) return
        Trail.add("convert", now.status.name)
        if (now.status == Status.DONE) Perf.record("convert", mapOf("provider" to now.quote.provider, "pair" to "${now.quote.from.key}>${now.quote.to.key}", "ms" to System.currentTimeMillis() - now.createdAt))
        if (!before.unpaid && now.status in ANNOUNCED) _notices.tryEmit(now)
        // It landed, or came back: that wallet shows it now, not at its next poll.
        if (now.status == Status.DONE) refreshWallet(now.quote.to, now.toWallet)
        if (now.status == Status.REFUNDED) refreshWallet(now.quote.from, now.fromWallet)
    }

    private fun hash(invoice: String) = runCatching { Bolt11.decode(invoice).paymentHash }.getOrNull()

    private fun refreshWallet(rail: Rail, id: String?) = scope.launch {
        when (rail.kind) {
            Rail.Kind.LIGHTNING -> wallet.refreshBalance()
            Rail.Kind.ONCHAIN -> onchain.refresh(id.orEmpty())
            Rail.Kind.USDT, Rail.Kind.GAS -> tokenWallets.refresh(id.orEmpty())
        }
    }

    /** Asks about every order still moving. One nobody paid in time is closed here: its deposit is never sent late. */
    suspend fun refreshPending() {
        orders.value.filter { it.status.open }.forEach { o ->
            if (o.unpaid && o.expiresAt <= System.currentTimeMillis()) { if (!paying.isLocked) store.update(o.id) { if (it.unpaid) it.copy(status = Status.EXPIRED) else it } }
            else try { refresh(o.id) } catch (e: Exception) { currentCoroutineContext().ensureActive(); if (e !is IOException && e !is ConvertException) Diagnostics.nonFatal(e) }
        }
    }

    /** Answers a stopped order: [refund] to the From wallet, else go on at the market rate. */
    suspend fun resolve(id: String, refund: Boolean) {
        val o = order(id) ?: return
        // A Lightning refund needs its own invoice, for what was paid.
        val to = if (!refund) null else o.refund ?: target(o.quote.from, o.fromWallet, o.depositAmount)
        val p = providers.firstOrNull { it.id == o.quote.provider } ?: throw ConvertException(ConvertException.Reason.UNAVAILABLE)
        val fresh = withContext(Dispatchers.IO) { p.resolve(o.copy(token = store.token(id)), to) }
        if (to != null) store.update(id) { it.copy(refund = to) }
        merge(id, fresh)
    }

    private fun scheduleWorker() = runCatching {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            ConvertWorker.NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ConvertWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
        )
    }

    private fun cancelWorker() = runCatching { WorkManager.getInstance(context).cancelUniqueWork(ConvertWorker.NAME) }

    private companion object {
        /** What a deposit gets to reach the network before its order runs out: a late one only comes back, less its fees. */
        const val SEND_MS = 10_000L
        const val LIMITS_MS = 10 * 60_000L
        /** Quotes that take less show at once, already in order. */
        const val TOGETHER_MS = 1_500L
        /** Under the screens' REQUOTE_MS: a silent provider is asked again with the rest. */
        const val ANSWER_MS = 10_000L
        const val CLAIM_POLL_MS = 2_000L
        /** A payout invoice outlives the slowest deposit: an onchain one can take hours to confirm. */
        const val INVOICE_SECS = 24 * 3600L
        val ANNOUNCED = setOf(Status.DONE, Status.EMERGENCY, Status.REVIEW, Status.REFUNDED, Status.FAILED, Status.EXPIRED)
        val ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

/** Checks swaps still moving while the app is closed; one that lands or stops posts its notification. */
class ConvertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as LaWalletApp).container.convert.refreshPending()
        delay(1_000) // the notice collector runs on the main thread
        return Result.success()
    }

    companion object { const val NAME = "convert-status" }
}
