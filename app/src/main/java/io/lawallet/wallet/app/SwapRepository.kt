package io.lawallet.wallet.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.lawallet.wallet.LaWalletApp
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.LaWalletApi
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.api.SwapQuote
import io.lawallet.wallet.core.ln.BankDestination
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.wallet.InvoicePayment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.TimeUnit

/** A bank account paid before, with the name the user confirmed for it. */
@Serializable data class BankRecipient(val account: BankAccount, val holderName: String, val usedAt: Long)

/**
 * The transaction this phone sent to an onchain order's deposit address: bitcoin from an onchain wallet, or USDT from
 * a USDT wallet ([walletId] says which). [joined]: null when payjoin wasn't tried.
 */
@Serializable data class OnchainPayin(val txid: String, val walletId: String, val joined: Boolean? = null)

/**
 * ARS cash-out orders (lawallet-nwc swaps): the account's orders, saved bank recipients, CBU/alias lookups, and the
 * status polling that turns a PENDING order into a notice. Polls every 5 s while an order is on screen, every 30 s
 * while the app is in front with one pending, and through [SwapWorker] (15 min) when the app is gone.
 */
class SwapRepository(
    private val context: Context,
    private val session: Session,
    private val prefs: io.lawallet.wallet.core.store.Prefs,
    private val wallet: WalletRepository,
    scope: CoroutineScope,
) {
    /** Goes up when the account goes away (see [clear]). */
    @Volatile private var account = 0

    /** An API call whose answer is dropped (it throws) if the account that asked is gone by then. */
    private suspend fun <T> api(call: suspend LaWalletApi.() -> T): T {
        val asker = account
        return session.api.value.call().also { check(asker == account) { "The account changed" } }
    }

    val lookupEnabled: Boolean get() = session.settings.value?.bankLookupEnabled == true

    private val _swaps = MutableStateFlow(prefs.cached(SWAPS, SWAP_LIST).orEmpty())
    /** Newest first. */
    val swaps: StateFlow<List<Swap>> = _swaps

    private val _recipients = MutableStateFlow(prefs.cached(RECIPIENTS, RECIPIENT_LIST).orEmpty())
    val recipients: StateFlow<List<BankRecipient>> = _recipients

    private val _payins = MutableStateFlow(prefs.cached(PAYINS, PAYIN_MAP).orEmpty())
    /** Onchain orders paid from here, by order id: Bull Bitcoin only says so once it sees the transaction. */
    val payins: StateFlow<Map<String, OnchainPayin>> = _payins

    private val _notices = MutableSharedFlow<Swap>(extraBufferCapacity = 8)
    /** An order that left PENDING after its sats were sent: delivered or failed. */
    val notices: SharedFlow<Swap> = _notices

    /** The order on screen, polled fast. */
    val watching = MutableStateFlow<String?>(null)

    /** Preimages whose `paid` report failed; retried on the next poll (the provider finds the payment anyway). */
    private val unreported = mutableMapOf<String, String>()
    /** Orders being paid, by id: a retry first asks the wallet how the last try ended. */
    private val payments = mutableMapOf<String, InvoicePayment>()
    private val lookups = mutableMapOf<String, BankAccount?>()
    private var lookupsBlockedUntil = 0L

    init {
        scope.launch {
            var had: String? = null
            session.me.collect { m ->
                // Another account can take this one's place without a logout in between.
                if (had != null && m?.userId != had) { clear(); if (m != null) launch { refresh() } }
                had = m?.userId
            }
        }
        // History from the server once the instance says cash-out is on (and on every login).
        scope.launch {
            combine(session.settings, session.auth) { st, a -> st?.swapsEnabled == true && a == AuthState.LoggedIn }.distinctUntilChanged()
                .collect { if (it) refresh() }
        }
        scope.launch {
            combine(watching, wallet.active, _swaps.map { l -> l.any { it.status == "PENDING" } }.distinctUntilChanged()) { w, active, pending -> Triple(w, active, pending) }
                .collectLatest { (w, active, pending) ->
                    if (pending) scheduleWorker() else cancelWorker()
                    if (w == null && !(active && pending)) return@collectLatest
                    while (true) {
                        runCatching { refreshPending() }
                        delay(if (w != null) 5_000 else 30_000)
                    }
                }
        }
    }

    /** Logout, an instance switch or another account: nothing of this account stays in memory (its copy on disk is already gone). */
    private fun clear() {
        account++
        _swaps.value = emptyList(); _recipients.value = emptyList(); _payins.value = emptyMap()
        watching.value = null
        unreported.clear(); payments.clear(); lookups.clear()
    }

    fun byId(id: String) = _swaps.value.firstOrNull { it.id == id }
    /** The order a Lightning payment ([hash]) or an onchain send of ours (its txid) paid. */
    fun byHash(hash: String) = hash.takeIf { it.isNotEmpty() }?.let { h ->
        _swaps.value.firstOrNull { it.paymentHash == h } ?: _payins.value.entries.firstOrNull { it.value.txid == h }?.let { byId(it.key) }
    }

    /** The account's orders from the server (any device), newest 50. */
    suspend fun refresh() {
        if (session.settings.value?.swapsEnabled != true) return
        val remote = runCatching { api { swaps() } }.getOrNull() ?: return
        val ids = remote.map { it.id }.toSet()
        save(remote + _swaps.value.filter { it.id !in ids })
    }

    /** Re-reads every PENDING order; true while any is still pending. */
    suspend fun refreshPending(): Boolean {
        val pending = _swaps.value.filter { it.status == "PENDING" }
        for (s in pending) {
            unreported[s.id]?.let { pre -> runCatching { api { swapPaid(s.id, pre) } }.onSuccess { unreported.remove(s.id); put(it) } }
            runCatching { api { swap(s.id) } }.onSuccess { put(it) }.onFailure { if (it is ApiException && it.status == 404) remove(s.id) }
        }
        return _swaps.value.any { it.status == "PENDING" }
    }

    suspend fun refresh(id: String): Swap = api { swap(id) }.also { put(it) }

    suspend fun quote(amountArs: Double): List<SwapQuote> = api { swapQuote(amountArs) }

    /** Wapu's USDT quote as a provider row; empty when Wapu is off (404). */
    suspend fun quoteUsdt(amountArs: Double, network: io.lawallet.wallet.core.token.TokenNetwork): List<SwapQuote> = try {
        val q = api { usdtSwapQuote(amountArs, network.name.lowercase()) }
        listOf(SwapQuote(WAPU, usdt = q.usdt, arsPerUsdt = q.arsPerUsdt, minArs = q.minArs))
    } catch (e: ApiException) {
        if (e.status == 404) emptyList() else listOf(SwapQuote(WAPU, error = e.message))
    }

    /**
     * Owner and bank of a CBU/CVU or alias; null when unknown or the lookup is off. Answers (misses too) are kept for
     * the session: the upstream allows 30 lookups a minute for the whole server.
     */
    suspend fun lookup(query: String): BankAccount? {
        val key = query.trim().lowercase()
        if (!lookupEnabled || BankDestination.kind(key) == null) return null
        if (key in lookups) return lookups[key]
        _recipients.value.firstOrNull { it.account.owners.isNotEmpty() && (it.account.cvu == key || it.account.alias?.lowercase() == key) }?.let { return it.account }
        if (System.currentTimeMillis() < lookupsBlockedUntil) throw ApiException(429, "rate limited")
        return try {
            api { bankAccount(key) }.also { lookups[key] = it }
        } catch (e: ApiException) {
            when (e.status) {
                404, 400 -> { lookups[key] = null; null }
                429 -> { lookupsBlockedUntil = System.currentTimeMillis() + 60_000; throw e }
                else -> throw e
            }
        }
    }

    /** Saved recipients whose CBU, alias or name contains [input]; all of them when it's blank. */
    fun matching(input: String): List<BankRecipient> {
        val q = input.trim().lowercase()
        return if (q.isEmpty()) _recipients.value
        else _recipients.value.filter { r -> r.account.cvu.contains(q) || r.account.alias?.lowercase()?.contains(q) == true || r.holderName.lowercase().contains(q) }
    }

    fun recipientFor(destination: String) = _recipients.value.firstOrNull { it.account.cvu == destination || it.account.alias.equals(destination, true) }

    /** Locks a rate with [provider]: the order's invoice to pay. The recipient is saved for next time. */
    suspend fun create(provider: String, amountArs: Double, account: BankAccount, holderName: String?): Swap {
        return placed(api { createSwap(provider, amountArs, destination(account), holderName) }, account, holderName)
    }

    /** An onchain order: Bull Bitcoin's deposit address to pay from an onchain wallet. */
    suspend fun createOnchain(amountArs: Double, account: BankAccount, holderName: String?, payjoin: Boolean): Swap {
        return placed(api { createOnchainSwap(amountArs, destination(account), holderName, payjoin) }, account, holderName)
    }

    /** A USDT order: Wapu's deposit address on [network] and the exact USDT to send there from a USDT wallet. */
    suspend fun createUsdt(amountArs: Double, account: BankAccount, holderName: String?, network: io.lawallet.wallet.core.token.TokenNetwork): Swap {
        val swap = api { createUsdtSwap(amountArs, destination(account), holderName, network.name.lowercase()) }
        // Never shown half-built: without its address and amount there's nothing to pay.
        if (swap.payinAddress == null || BankDestination.usdtMicro(swap) == null) throw ApiException(503, "Wapu returned no deposit")
        return placed(swap, account, holderName)
    }

    private fun destination(account: BankAccount) = account.cvu.takeIf { it.length == 22 } ?: account.alias ?: account.cvu

    /** A new order: kept, and its recipient saved for next time. */
    private fun placed(swap: Swap, account: BankAccount, holderName: String?): Swap {
        remember(BankRecipient(account, holderName ?: swap.holderName.orEmpty(), System.currentTimeMillis()))
        put(swap, notify = false)
        return swap
    }

    /** [txid] went out to [id]'s deposit address: the order is on its way, before Bull Bitcoin sees it. */
    fun paidOnchain(id: String, payin: OnchainPayin) = savePayins(_payins.value + (id to payin))

    /** A sped-up (replaced) send keeps its order. */
    fun replaced(txid: String, newTxid: String) =
        _payins.value.entries.firstOrNull { it.value.txid == txid }?.let { (id, p) -> savePayins(_payins.value + (id to p.copy(txid = newTxid))) }

    private fun savePayins(next: Map<String, OnchainPayin>) {
        _payins.value = next
        prefs.setCached(PAYINS, PAYIN_MAP, next)
    }

    /** Pays the order's invoice from the wallet in use and tells the server (best effort; polling catches up). */
    suspend fun pay(swap: Swap): Swap {
        // The server rounds the invoice's msats down to the sats it shows: up to one sat more is the same order.
        Bolt11.requireAmount(swap.bolt11, swap.amountSats * 1000, slackMsat = 999)
        val payer = account
        val client = wallet.freshClient() ?: throw IllegalStateException("No wallet connected")
        val res = payments.getOrPut(swap.id) { InvoicePayment(swap.bolt11) }.pay(client)
        val pre = res.preimage
        val paid = runCatching { api { swapPaid(swap.id, pre) } }.getOrElse {
            if (payer != account) return swap // signed out while it was paying: not the next account's order
            if (pre.isNotBlank()) unreported[swap.id] = pre
            swap.copy(paidAt = java.time.Instant.now().toString())
        }
        put(paid, notify = false)
        wallet.refreshBalance(); wallet.refreshActivity()
        return paid
    }

    /** Drops an unpaid order (409 once paid: then it stays). */
    suspend fun cancel(id: String) {
        runCatching { api { cancelSwap(id) } }.onSuccess { put(it, notify = false) }
    }

    suspend fun receipt(id: String, share: Boolean) = api { swapReceipt(id, share) }

    /** Takes a saved account off Send's suggestions. */
    fun forget(r: BankRecipient) = saveRecipients(_recipients.value.filter { it != r })

    private fun saveRecipients(next: List<BankRecipient>) {
        _recipients.value = next
        prefs.setCached(RECIPIENTS, RECIPIENT_LIST, next)
    }

    private fun remember(r: BankRecipient) {
        fun key(x: BankRecipient) = x.account.cvu.ifEmpty { x.account.alias.orEmpty() }
        saveRecipients((listOf(r) + _recipients.value.filter { key(it) != key(r) }).take(12))
    }

    private fun put(s: Swap, notify: Boolean = true) {
        val old = byId(s.id)
        if (notify && old?.status == "PENDING" && s.status in DONE && (s.paidAt != null || old.paidAt != null || s.id in _payins.value)) _notices.tryEmit(s)
        save(listOf(s) + _swaps.value.filter { it.id != s.id })
    }

    private fun remove(id: String) = save(_swaps.value.filter { it.id != id })

    private fun save(list: List<Swap>) {
        // An answer asked for before the order ended can land after: a finished order never goes back to pending.
        val known = _swaps.value.associateBy { it.id }
        val latest = list.map { s -> known[s.id]?.takeIf { s.status == "PENDING" && it.status in DONE } ?: s }
        val sorted = latest.sortedByDescending { it.createdAt ?: "" }.take(100)
        _swaps.value = sorted
        prefs.setCached(SWAPS, SWAP_LIST, sorted)
    }

    private fun scheduleWorker() = runCatching {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            SwapWorker.NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SwapWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
        )
    }

    private fun cancelWorker() = runCatching { WorkManager.getInstance(context).cancelUniqueWork(SwapWorker.NAME) }

    private companion object {
        const val SWAPS = "swaps"
        const val RECIPIENTS = "bank-recipients"
        const val PAYINS = "swap-payins"
        val PAYIN_MAP = MapSerializer(String.serializer(), OnchainPayin.serializer())
        val SWAP_LIST = ListSerializer(Swap.serializer())
        val RECIPIENT_LIST = ListSerializer(BankRecipient.serializer())
        val DONE = setOf("COMPLETED", "FAILED")
        const val WAPU = "wapu"
    }
}

/** Checks pending cash-out orders while the app is closed; a delivered one posts its notification. */
class SwapWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as LaWalletApp).container
        if (c.prefs.loginMethod == null) return Result.success()
        // An external signer (Amber, bunker) can't approve a new session from here: wait for the app instead.
        val jwt = c.prefs.jwt
        if (c.prefs.loginMethod in setOf("amber", "bunker") && (jwt == null || LaWalletApi.expiresSoon(jwt))) return Result.success()
        c.swaps.refreshPending()
        delay(1_000) // the notice collector runs on the main thread
        return Result.success()
    }

    companion object { const val NAME = "swap-status" }
}
