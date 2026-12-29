package io.lawallet.wallet.core.store

import android.content.Context
import androidx.core.content.edit
import io.lawallet.wallet.BuildConfig
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** [autoUsd]: USD was added because a USDT wallet needed it, so it leaves with the last one. */
@Serializable data class CurrencyState(val active: List<String> = Currencies.DEFAULT_ACTIVE, val selected: String = Currencies.DEFAULT_SELECTED, val localEdit: Boolean = false, val autoUsd: Boolean = false) {
    /** USD is mandatory while there's a USDT wallet ([required]): added right after SAT, and removed with the last wallet only if we added it. */
    fun requireUsd(required: Boolean): CurrencyState = when {
        required && "USD" !in active -> copy(active = active.take(1) + "USD" + active.drop(1), autoUsd = true)
        !required && autoUsd -> copy(active = active - "USD", selected = selected.takeIf { it != "USD" } ?: "SAT", autoUsd = false)
        else -> this
    }
}
/** What we knew about a Lightning Address send at pay time (payment-destinations.ts) — NWC only returns the invoice description. */
@Serializable data class PaymentDestination(val address: String, val name: String? = null, val comment: String? = null, val savedAt: Long = 0)
/** Settings → Locking. [onStartup]: cold start only; [onAccess]: every time the app comes to the front. [paymentsMinSats]: payments from this amount up ask for the device lock (0 = all). */
@Serializable data class LockPrefs(val onStartup: Boolean = false, val onAccess: Boolean = false, val sensitive: Boolean = false, val payments: Boolean = false, val paymentsMinSats: Long = 0)
/** Payments → NFC taps: an invoice tapped by NFC under [maxSats] pays without the swipe. */
@Serializable data class NfcAutoPay(val enabled: Boolean = false, val maxSats: Long = 1000) {
    /** What a day's taps can add up to without a swipe (the setting's text says it too). */
    val dailySats get() = maxSats * 5
}
@Serializable data class Contact(val address: String, val name: String? = null, val picture: String? = null, val savedAt: Long = 0)

/** Small typed wrapper over SharedPreferences — the Android twin of the web wallet's localStorage keys. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("lawallet", Context.MODE_PRIVATE)
    private val json = io.lawallet.wallet.core.relaxedJson

    /** What is big or rewritten every minute has its own file: a write rewrites all of a file, and [sp] holds the login. */
    private val cache = context.getSharedPreferences("lawallet-cache", Context.MODE_PRIVATE).also { cache ->
        // These used to be in [sp]. Copied and on disk before they leave it, so a crash in between loses nothing.
        val old = sp.all.filterKeys { k -> k in CACHE_KEYS || CACHE_PREFIXES.any(k::startsWith) }
        if (old.isEmpty()) return@also
        val copied = cache.edit().apply {
            old.filterKeys { !cache.contains(it) }.forEach { (k, v) -> if (v is Long) putLong(k, v) else putString(k, v as String) }
        }.commit()
        if (copied) sp.edit { old.keys.forEach(::remove) }
    }

    var instanceUrl: String
        get() = sp.getString("instance", null) ?: BuildConfig.DEFAULT_INSTANCE
        set(v) = sp.edit { putString("instance", v) }

    /** "<instance> <origin>": the other origin the user lets logins to that instance be signed for. */
    var trustedOrigin: String?
        get() = sp.getString("trusted-origin", null)
        set(v) = sp.edit { putString("trusted-origin", v) }

    var loginMethod: String?
        get() = sp.getString("login-method", null)
        set(v) = sp.edit { putString("login-method", v) }

    /** Keystore-encrypted signer secret (hex). */
    var signerSecretBlob: String?
        get() = sp.getString("signer-secret", null)
        set(v) = sp.edit { putString("signer-secret", v) }

    /** NIP-55 external signer (Amber): pubkey + package. */
    var externalSigner: Pair<String, String>?
        get() = sp.getString("ext-signer-pubkey", null)?.let { it to (sp.getString("ext-signer-pkg", null) ?: "") }
        set(v) = sp.edit { putString("ext-signer-pubkey", v?.first); putString("ext-signer-pkg", v?.second) }

    /** NIP-46 bunker session (remote signer, user pubkey, relays); its client key is in [signerSecretBlob]. */
    var bunker: io.lawallet.wallet.core.auth.BunkerSession?
        get() = sp.getString("bunker", null)?.let { runCatching { json.decodeFromString(io.lawallet.wallet.core.auth.BunkerSession.serializer(), it) }.getOrNull() }
        set(v) = sp.edit { putString("bunker", v?.let { json.encodeToString(io.lawallet.wallet.core.auth.BunkerSession.serializer(), it) }) }

    /**
     * Lightning addresses being bought (app/AddressPurchases), Keystore-wrapped. Goes with the session; an instance
     * switch keeps it, each entry knows its own. On disk when the set returns: the payment comes next. Blocking.
     */
    var addressPurchases: String?
        get() = sp.getString("address-purchases", null)?.let { runCatching { SecretStore.decrypt(it) }.getOrNull() }
        set(v) = sp.edit(commit = true) { putString("address-purchases", v?.let(SecretStore::encrypt)) }

    /** Relays the nostrconnect:// QR lists — a device preference, kept across logouts. */
    var bunkerRelays: List<String>?
        get() = sp.getString("bunker-relays", null)?.let { runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }
        set(v) = sp.edit { putString("bunker-relays", v?.let { json.encodeToString(ListSerializer(String.serializer()), it) }) }

    var jwt: String?
        get() = sp.getString("jwt", null)
        set(v) = sp.edit { putString("jwt", v) }

    var settingsCache: String?
        get() = sp.getString("settings:$instanceUrl", null)
        set(v) = sp.edit { putString("settings:$instanceUrl", v) }

    private val _currencies = MutableStateFlow(
        sp.getString("currencies", null)?.let { runCatching { json.decodeFromString(CurrencyState.serializer(), it) }.getOrNull() } ?: CurrencyState(),
    )
    val currencies: StateFlow<CurrencyState> = _currencies
    fun setCurrencies(state: CurrencyState) {
        _currencies.value = state
        sp.edit { putString("currencies", json.encodeToString(CurrencyState.serializer(), state)) }
    }

    var ratesJson: String?
        get() = cache.getString("rates", null)
        set(v) = cache.edit { putString("rates", v) }

    private val _sound = MutableStateFlow(sp.getString("payment-sound", "off") ?: "off")
    val paymentSound: StateFlow<String> = _sound
    fun setPaymentSound(v: String) { _sound.value = v; sp.edit { putString("payment-sound", v) } }

    private val _hideBalance = MutableStateFlow(sp.getBoolean("hide-balance", false))
    val hideBalance: StateFlow<Boolean> = _hideBalance
    fun setHideBalance(v: Boolean) { _hideBalance.value = v; sp.edit { putBoolean("hide-balance", v) } }

    /** Addresses locked to their wallet (usernames): Home's wallet list shows only that wallet, so it can't be switched by accident. */
    private val _lockedAddresses = MutableStateFlow(sp.getStringSet("locked-addresses", null)?.toSet().orEmpty())
    val lockedAddresses: StateFlow<Set<String>> = _lockedAddresses
    fun setAddressLocked(username: String, locked: Boolean) {
        val s = if (locked) _lockedAddresses.value + username else _lockedAddresses.value - username
        _lockedAddresses.value = s; sp.edit { putStringSet("locked-addresses", s) }
    }

    /** Swap providers the user switched off (ids): no new swap uses them. */
    private val _swapProvidersOff = MutableStateFlow(sp.getStringSet("swap-providers-off", null)?.toSet().orEmpty())
    val swapProvidersOff: StateFlow<Set<String>> = _swapProvidersOff
    fun setSwapProvider(id: String, on: Boolean) {
        val s = if (on) _swapProvidersOff.value - id else _swapProvidersOff.value + id
        _swapProvidersOff.value = s; sp.edit { putStringSet("swap-providers-off", s) }
    }

    /** The wallets Home rested on, the last first (`usdt-polygon|id`): a swap offers to land in the one before. */
    var recentWallets: List<String>
        get() = sp.getString("recent-wallets", null)?.split('\n').orEmpty()
        set(v) = sp.edit { putString("recent-wallets", v.joinToString("\n")) }

    private val _bgListener = MutableStateFlow(sp.getBoolean("bg-listener", true))
    val backgroundListener: StateFlow<Boolean> = _bgListener
    fun setBackgroundListener(v: Boolean) { _bgListener.value = v; sp.edit { putBoolean("bg-listener", v) } }

    /** Send preview: swipe to pay (default) or Confirm / Cancel buttons. */
    private val _slideToPay = MutableStateFlow(sp.getBoolean("slide-to-pay", true))
    val slideToPay: StateFlow<Boolean> = _slideToPay
    fun setSlideToPay(v: Boolean) { _slideToPay.value = v; sp.edit { putBoolean("slide-to-pay", v) } }

    private val _lock = MutableStateFlow(
        sp.getString("lock", null)?.let { runCatching { json.decodeFromString(LockPrefs.serializer(), it) }.getOrNull() } ?: LockPrefs(),
    )
    val lock: StateFlow<LockPrefs> = _lock
    fun setLock(v: LockPrefs) { _lock.value = v; sp.edit { putString("lock", json.encodeToString(LockPrefs.serializer(), v)) } }

    private val _nfcAutoPay = MutableStateFlow(
        sp.getString("nfc-autopay", null)?.let { runCatching { json.decodeFromString(NfcAutoPay.serializer(), it) }.getOrNull() } ?: NfcAutoPay(),
    )
    val nfcAutoPay: StateFlow<NfcAutoPay> = _nfcAutoPay
    /** Counts [sats] towards [day]'s auto-pays; false (nothing counted) when they'd go past [NfcAutoPay.dailySats]. */
    @Synchronized fun reserveNfcAutoPay(sats: Long, day: Long = java.time.LocalDate.now().toEpochDay()): Boolean {
        val spent = sp.getString("nfc-autopay-spent", null)?.split(':')?.takeIf { it[0] == "$day" }?.get(1)?.toLongOrNull() ?: 0L
        if (spent + sats > _nfcAutoPay.value.dailySats) return false
        sp.edit { putString("nfc-autopay-spent", "$day:${spent + sats}") }
        return true
    }
    fun setNfcAutoPay(v: NfcAutoPay) { _nfcAutoPay.value = v; sp.edit { putString("nfc-autopay", json.encodeToString(NfcAutoPay.serializer(), v)) } }

    /** Opt-in crash reporting (docs/monitoring-plan.md). Device-level: survives logout. Forced on in beta builds;
     *  the stored choice is untouched, so it applies again once BETA is off. */
    private val _crashReports = MutableStateFlow(BuildConfig.BETA || sp.getBoolean("crash-reports", false))
    val crashReports: StateFlow<Boolean> = _crashReports
    fun setCrashReports(v: Boolean) { if (BuildConfig.BETA) return; _crashReports.value = v; sp.edit { putBoolean("crash-reports", v) } }

    var crashPromptDeclined: Boolean
        get() = sp.getBoolean("crash-prompt-declined", false)
        set(v) = sp.edit { putBoolean("crash-prompt-declined", v) }

    /** Newest ApplicationExitInfo timestamp already recorded. */
    var lastExitTs: Long
        get() = sp.getLong("last-exit-ts", 0)
        set(v) = sp.edit { putLong("last-exit-ts", v) }

    /** On-device exit history (Diagnostics.ExitRecord lines), newest last. */
    var exitLog: List<String>
        get() = sp.getString("exit-log", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit { putString("exit-log", v.takeLast(20).joinToString("\n")) }

    /** Main-thread stack of the newest ANR, redacted — the part of the trace worth copying. */
    var lastAnrTrace: String?
        get() = sp.getString("last-anr-trace", null)
        set(v) = sp.edit { putString("last-anr-trace", v) }

    var contacts: List<Contact>
        get() = sp.getString("contacts", null)?.let { runCatching { json.decodeFromString(ListSerializer(Contact.serializer()), it) }.getOrNull() } ?: emptyList()
        set(v) = sp.edit { putString("contacts", json.encodeToString(ListSerializer(Contact.serializer()), v.take(12))) }

    /** Last good server response per screen ("cache:" keys go with the session), so it opens filled offline. */
    fun <T> cached(name: String, ser: KSerializer<T>): T? = cache.getString("cache:$name", null)?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() }
    fun <T> setCached(name: String, ser: KSerializer<T>, v: T) = cache.edit { putString("cache:$name", json.encodeToString(ser, v)) }

    /** Same, Keystore-wrapped — for responses carrying an NWC secret. Blocking (Keystore IPC): call off the main thread. */
    fun secretCached(name: String): String? = cache.getString("cache:$name", null)?.let { runCatching { SecretStore.decrypt(it) }.getOrNull() }
    fun setSecretCached(name: String, v: String) = cache.edit { putString("cache:$name", SecretStore.encrypt(v)) }
    fun clearSecretCached(name: String) = cache.edit { remove("cache:$name") }

    private val _destinations = MutableStateFlow(
        cache.getString("payment-destinations", null)?.let { runCatching { json.decodeFromString(DESTINATIONS, it) }.getOrNull() } ?: emptyMap(),
    )
    /** By payment hash, newest 500. */
    val paymentDestinations: StateFlow<Map<String, PaymentDestination>> = _destinations
    fun rememberDestination(paymentHash: String, d: PaymentDestination) {
        val next = (_destinations.value + (paymentHash to d)).entries.sortedByDescending { it.value.savedAt }.take(500).associate { it.toPair() }
        _destinations.value = next
        cache.edit { putString("payment-destinations", json.encodeToString(DESTINATIONS, next)) }
    }

    fun cachedBalance(nwcKey: String): Long? = cache.getLong("balance:$nwcKey", -1).takeIf { it >= 0 }
    fun setCachedBalance(nwcKey: String, sats: Long) = cache.edit { putLong("balance:$nwcKey", sats) }

    fun activityCache(nwcKey: String): String? = cache.getString("activity:$nwcKey", null)
    fun setActivityCache(nwcKey: String, v: String) = cache.edit { putString("activity:$nwcKey", v) }

    /** The encryption a wallet service (its pubkey, stored hashed) said it speaks; null forgets it. */
    fun nwcEncryption(walletPubkey: String): String? = cache.getString(encKey(walletPubkey), null)
    fun setNwcEncryption(walletPubkey: String, v: String?) = cache.edit { putString(encKey(walletPubkey), v) }
    private fun encKey(walletPubkey: String) = "enc:" + sha256(walletPubkey.toByteArray()).toHex().take(16)

    /** Last settled payment we've notified about (seconds), so a reconnect can catch up via list_transactions. */
    fun lastSeen(nwcKey: String): Long = sp.getLong("last-seen:$nwcKey", 0)
    fun setLastSeen(nwcKey: String, s: Long) = sp.edit { putLong("last-seen:$nwcKey", s) }

    fun seen(nwcKey: String): List<String> = sp.getString("seen:$nwcKey", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
    fun setSeen(nwcKey: String, keys: List<String>) = sp.edit { putString("seen:$nwcKey", keys.takeLast(200).joinToString("\n")) }

    var pendingActivation: Pair<String, Long>?
        get() = sp.getString("pending-activation", null)?.let { it to sp.getLong("pending-activation-at", 0) }
        set(v) = sp.edit { putString("pending-activation", v?.first); putLong("pending-activation-at", v?.second ?: 0) }

    /** Remote wallets that were primary, most recent first: who takes over when the primary goes away. */
    val primaryHistory: List<String> get() = sp.getString("primary-history", null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
    fun notePrimary(id: String) {
        val h = primaryHistory
        if (h.firstOrNull() != id) sp.edit { putString("primary-history", (listOf(id) + h.filter { it != id }).take(20).joinToString(",")) }
    }

    var bonusSats: Long
        get() = sp.getLong("bonus-sats", 0)
        set(v) = sp.edit { putLong("bonus-sats", v) }

    private val profilesSer = MapSerializer(String.serializer(), ProfileCache.Entry.serializer())
    var profileCache: Map<String, ProfileCache.Entry>
        get() = cache.getString("profile-cache", null)?.let { runCatching { json.decodeFromString(profilesSer, it) }.getOrNull() } ?: emptyMap()
        set(v) = cache.edit { putString("profile-cache", json.encodeToString(profilesSer, v)) }

    /** Last LNCurl provider picked on Add wallet (an https origin); kept across logout. */
    var lncurlProvider: String?
        get() = sp.getString("lncurl-provider", null)
        set(v) = sp.edit { putString("lncurl-provider", v) }

    /** Home's selected Lightning address (username); local only, never the server's primary. */
    var selectedAddress: String?
        get() = sp.getString("selected-address", null)
        set(v) = sp.edit { if (v == null) remove("selected-address") else putString("selected-address", v) }

    /** Logout: wipes everything except the instance and display preferences (session-cache.ts). */
    fun clearSession() {
        val keep = setOf("instance", "trusted-origin", "payment-sound", "currencies", "bg-listener", "slide-to-pay", "swap-providers-off", "bunker-relays", "lncurl-provider") + DIAGNOSTICS_KEYS
        // First: writes reach the disk in order, so a kill in between can't leave them for the account that comes next.
        cache.edit { clear() }
        sp.edit { sp.all.keys.filter { it !in keep }.forEach { remove(it) } }
        _destinations.value = emptyMap()
        _lockedAddresses.value = emptySet()
        _lock.value = LockPrefs()
        _nfcAutoPay.value = NfcAutoPay()
    }

    /** Instance switch: the session and every per-instance cache go; the key stays. */
    fun clearInstanceCaches() {
        val keep = setOf("instance", "payment-sound", "currencies", "bg-listener", "slide-to-pay", "swap-providers-off", "login-method", "signer-secret", "ext-signer-pubkey", "ext-signer-pkg", "bunker", "bunker-relays", "lock", "nfc-autopay", "nfc-autopay-spent", "lncurl-provider", "address-purchases") + DIAGNOSTICS_KEYS
        cache.edit { clear() }
        sp.edit { sp.all.keys.filter { it !in keep && !it.startsWith("settings:") }.forEach { remove(it) } }
        _destinations.value = emptyMap()
        _lockedAddresses.value = emptySet()
    }

    private companion object {
        val CACHE_KEYS = setOf("rates", "payment-destinations", "profile-cache")
        val CACHE_PREFIXES = listOf("cache:", "activity:", "balance:")
        val DESTINATIONS = MapSerializer(String.serializer(), PaymentDestination.serializer())
        val DIAGNOSTICS_KEYS = setOf("crash-reports", "crash-prompt-declined", "last-exit-ts", "exit-log", "last-anr-trace")
    }
}
