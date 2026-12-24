package io.lawallet.wallet.app

import io.lawallet.wallet.isLanHost
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.CurrentUser
import io.lawallet.wallet.core.api.InstanceSettings
import io.lawallet.wallet.core.api.LaWalletApi
import io.lawallet.wallet.core.auth.AmberSigner
import io.lawallet.wallet.core.auth.Nip46Client
import io.lawallet.wallet.core.auth.Nip46Signer
import io.lawallet.wallet.core.nostr.Blossom
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.Kind0
import io.lawallet.wallet.core.nostr.Profiles
import io.lawallet.wallet.core.nostr.LocalSigner
import io.lawallet.wallet.core.nostr.Signer
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.core.store.ProfileCache
import io.lawallet.wallet.core.store.SecretStore
import io.lawallet.wallet.core.diag.Trail
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

enum class AuthState { Loading, LoggedOut, LoggedIn }

/** Instance + identity + API session. One instance at a time; switching keeps the key. */
class Session(
    private val prefs: Prefs,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val amber: AmberSigner.Factory,
    private val avatars: Avatars,
    /** Opens a remote signer's `auth_url` approval page. */
    private val openUrl: (String) -> Unit = {},
) {
    /** The instance API is unreachable: screens are showing cached data. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline

    private val _signer = MutableStateFlow<Signer?>(null)
    val signer: StateFlow<Signer?> = _signer

    private val _jwt = MutableStateFlow(prefs.jwt)

    /** Whose profile this session shows: the account's primary pubkey, which a passkey signer may not be. */
    val accountPubkey: StateFlow<String?> = combine(_signer, _jwt, ::accountPubkeyOf).stateIn(scope, SharingStarted.Eagerly, null)
    private fun accountPubkey() = accountPubkeyOf(_signer.value, _jwt.value)
    private fun accountPubkeyOf(s: Signer?, jwt: String?) = s?.pubkey?.let { pk -> jwt?.let { LaWalletApi.accountPubkey(it, pk) } ?: pk }

    private val _api = MutableStateFlow(buildApi(prefs.instanceUrl))
    val api: StateFlow<LaWalletApi> = _api

    private val _settings = MutableStateFlow(prefs.settingsCache?.let { runCatching { LaWalletApi.json.decodeFromString(InstanceSettings.serializer(), it) }.getOrNull() })
    val settings: StateFlow<InstanceSettings?> = _settings

    private val _me = MutableStateFlow<CurrentUser?>(null)
    val me: StateFlow<CurrentUser?> = _me

    /** Kind-0 pictures, from disk on the first frame; refetched at most once per TTL. */
    val profiles = ProfileCache({ prefs.profileCache }, { prefs.profileCache = it })

    /** Our full kind-0 from relays (about, banner…); null until a relay has answered. */
    private val _nostrProfile = MutableStateFlow<Kind0?>(null)
    val nostrProfile: StateFlow<Kind0?> = _nostrProfile
    internal var profileRelays = Profiles.RELAYS // tests point it at a fake

    private val _auth = MutableStateFlow(if (prefs.loginMethod == null) AuthState.LoggedOut else AuthState.Loading)
    val auth: StateFlow<AuthState> = _auth

    val loginMethod get() = prefs.loginMethod
    val instanceUrl get() = prefs.instanceUrl
    val instanceHost: String get() = prefs.instanceUrl.toHttpUrlOrNull()?.let { if (it.port == okhttp3.HttpUrl.defaultPort(it.scheme)) it.host else "${it.host}:${it.port}" } ?: ""

    /** Hosts that identify this community: the URL we talk to plus its advertised endpoint. */
    val instanceHosts: Set<String>
        get() = setOfNotNull(instanceHost, _settings.value?.endpoint?.toHttpUrlOrNull()?.let { if (it.port == okhttp3.HttpUrl.defaultPort(it.scheme)) it.host else "${it.host}:${it.port}" })

    /** Local secret (nsec/passkey logins) — what Security → backup reveals. */
    fun secretHex(): String? = (_signer.value as? LocalSigner)?.keys?.secretHex

    private val _originPrompt = MutableStateFlow<OriginPrompt?>(null)
    /** Shown over everything (LaWalletRoot); the login waits for [OriginPrompt.answer]. */
    val originPrompt: StateFlow<OriginPrompt?> = _originPrompt
    /** Declined: not asked again until the next login, instance switch or app start. */
    private var declinedOrigin: String? = null

    @Volatile private var meAskedAt = 0L

    /** [refreshSettings] calls so far, and the latest one whose answer is in use. Under [prefs]' lock. */
    private var settingsAsked = 0
    private var settingsUsed = 0

    private val profileLock = Mutex()

    // Below every field: what it launches may run before the constructor is done.
    init {
        scope.launch { refreshSettings() }
        // Every login, and an app start once the cached avatar is old.
        scope.launch { accountPubkey.filterNotNull().distinctUntilChanged().collectLatest { refreshProfile() } }
        // Offline: poll until the server answers, then refetch `me` (which refreshes the wallet).
        scope.launch {
            _offline.drop(1).collectLatest { off ->
                if (off) {
                    var foregroundPolls = 0
                    while (true) {
                        delay(15_000)
                        // Not in background: nothing there needs the server (payments go over NWC), and coming back
                        // to the foreground retries at once (retryIfOffline).
                        if (!inForeground()) continue
                        refreshSettings()
                        // A minute offline on screen: report it now, with the trail of failing calls as
                        // breadcrumbs — an exit event would only bring them once the process dies.
                        if (inForeground() && ++foregroundPolls == 4) Diagnostics.event("api.offline")
                    }
                } else if (_signer.value != null) runCatching { refreshMe() }
            }
        }
        if (prefs.loginMethod != null) scope.launch {
            // Keystore unwrap is IPC — keep it off the main thread during cold start.
            val (signer, cachedMe) = withContext(Dispatchers.IO) {
                loadSigner() to prefs.secretCached("me")?.let { runCatching { LaWalletApi.json.decodeFromString(CurrentUser.serializer(), it) }.getOrNull() }
            }
            if (signer == null) { _auth.value = AuthState.LoggedOut; return@launch }
            _signer.value = signer
            _me.value = cachedMe
            // Optimistic restore: show the wallet now (cached balance/activity), validate in the
            // background. Only an explicit 401/403 ends the session.
            _auth.value = AuthState.LoggedIn
            runCatching { refreshMe() }.onFailure { if (it is ApiException && it.status in 401..403) logout() }
        }
    }

    private fun loadSigner(): Signer? = when (prefs.loginMethod) {
        "amber" -> prefs.externalSigner?.let { (pk, pkg) -> amber.create(pk, pkg) }
        "bunker" -> prefs.bunker?.let { b -> prefs.signerSecretBlob?.let { runCatching { Nip46Signer.restore(Keys.fromHex(SecretStore.decrypt(it)), b, http, scope, openUrl) }.getOrNull() } }
        null -> null
        else -> prefs.signerSecretBlob?.let { runCatching { LocalSigner(Keys.fromHex(SecretStore.decrypt(it))) }.getOrNull() }
    }

    /** [probe]: a candidate instance being validated, whose reachability says nothing about ours. */
    private fun buildApi(url: String, probe: Boolean = false): LaWalletApi {
        lateinit var api: LaWalletApi
        api = buildApi(url, probe, { _signer.value }, object : LaWalletApi.TokenStore {
            override fun load() = prefs.jwt
            // A mint still in flight at logout or a switch must not store a token for the account that comes next.
            override fun save(token: String?) { ifCurrent(api) { prefs.jwt = token; _jwt.value = token } }
        })
        return api
    }

    private fun buildApi(url: String, probe: Boolean, signer: () -> Signer?, tokens: LaWalletApi.TokenStore) =
        LaWalletApi(url, http, signer, tokens, { trustedOrigin(url) }, { confirmOrigin(url) }, { reachable ->
            if (!probe) {
                if (reachable && _offline.value) Trail.add("api", "reachable again")
                _offline.value = !reachable
            }
        })

    /**
     * Stores an answer of [api] only while it's still the session's: signed in, same instance, no logout in between
     * ([logout] and [switchInstance] replace [_api] under the same lock). False when it came too late.
     */
    private inline fun ifCurrent(api: LaWalletApi, store: () -> Unit): Boolean = synchronized(prefs) {
        (_signer.value != null && _api.value === api).also { if (it) store() }
    }

    /** The origin the instance at [url] says it lives at, when it isn't [url] itself. */
    private fun advertisedOrigin(url: String) = _settings.value?.endpoint?.let(::normalizeUrl)?.takeIf { it != url }

    /**
     * Logins are signed for the server we talk to. For the origin it advertises instead only when it's a server on the
     * local network (development, a home node: its public address differs from the one we reach it at) or the user agreed.
     */
    private fun trustedOrigin(url: String) = advertisedOrigin(url)?.takeIf { isLocal(url) || prefs.trustedOrigin == "$url $it" }

    private fun isLocal(url: String) = url.toHttpUrlOrNull()?.host == "localhost" || isLanHost(url)

    /** Asks before signing logins to [instance] for another [origin]. */
    class OriginPrompt(val instance: String, val origin: String) {
        internal val reply = CompletableDeferred<Boolean>()
        fun answer(trust: Boolean) { reply.complete(trust) }
    }

    /** The user didn't let the instance have its login. Not an [ApiException]: a refusal must not sign the account out. */
    class OriginDeclinedException : Exception()

    private suspend fun confirmOrigin(url: String): String? {
        refreshSettings() // the cached endpoint may predate the refusal
        val origin = advertisedOrigin(url) ?: return null
        val pair = "$url $origin"
        if (declinedOrigin != pair) {
            val prompt = OriginPrompt(url, origin)
            _originPrompt.value = prompt
            val trusted = try { prompt.reply.await() } finally { _originPrompt.value = null }
            if (trusted) { prefs.trustedOrigin = pair; return origin }
            declinedOrigin = pair
        }
        throw OriginDeclinedException()
    }

    /**
     * The app came to the foreground. A process started in the background (the update's install
     * broadcast, boot) has its network blocked, so it starts offline; retry now, not at the next poll.
     */
    fun retryIfOffline() {
        if (_offline.value) scope.launch { refreshSettings() }
    }

    private fun inForeground() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    suspend fun refreshSettings(): InstanceSettings? {
        val api = _api.value
        val asked = synchronized(prefs) { ++settingsAsked }
        val s = runCatching { api.settings() }.getOrNull() ?: return null
        // Public, so a logout in between doesn't matter; another instance's would.
        synchronized(prefs) {
            if (api.baseUrl != _api.value.baseUrl) return null
            if (asked < settingsUsed) return _settings.value // a later question was answered first
            settingsUsed = asked
            _settings.value = s
            prefs.settingsCache = LaWalletApi.json.encodeToString(InstanceSettings.serializer(), s)
        }
        return s
    }

    /** For opening a screen, not for after a change: skipped when `/me` was asked for just now (the app's start does). */
    suspend fun refreshMeIfOld() { if (System.currentTimeMillis() - meAskedAt > 10_000) refreshMe() }

    /** Re-reads /api/users/me — also creates the account + courtesy wallet on first call. */
    suspend fun refreshMe(): CurrentUser {
        val api = _api.value
        meAskedAt = System.currentTimeMillis()
        val me = try { api.me() } catch (e: Exception) { meAskedAt = 0; throw e }
        // Holds the NWC string: Keystore-wrapped.
        val stored = withContext(Dispatchers.IO) {
            ifCurrent(api) { _me.value = me; prefs.setSecretCached("me", LaWalletApi.json.encodeToString(CurrentUser.serializer(), me)) }
        }
        // Thrown, not returned: callers open the wallet of whatever account they get.
        check(stored) { "The session changed" }
        return me
    }

    /** Own avatar: background refresh past the TTL. */
    suspend fun refreshProfile() = profileLock.withLock {
        val pk = accountPubkey() ?: return@withLock
        if (profiles.isFresh(pk)) return@withLock
        // Relays first. The server's cache can lag behind an edit (it refreshes after answering,
        // and ignores `force` for wallet users), so asking it first would flash the old avatar back.
        if (loadNostrProfile()) return@withLock
        runCatching<Unit> { profiles.refresh(pk) { _api.value.profiles(listOf(it)).firstOrNull()?.picture } }
    }

    /** Fetches our kind-0 from relays. False when none answered: editing must wait, or a save would wipe the profile. */
    suspend fun loadNostrProfile(): Boolean {
        val pk = accountPubkey() ?: return false
        val k = Profiles.fetch(http, pk, profileRelays) ?: return false
        if (accountPubkey() != pk) return false
        if (k.createdAt >= (_nostrProfile.value?.createdAt ?: 0)) _nostrProfile.value = k
        // The newest we know (a relay may still lag behind our own save); also restarts the avatar's TTL.
        profiles.put(pk, _nostrProfile.value?.picture)
        return true
    }

    /** Uploads a profile image to the instance's Blossom servers; returns its URL. */
    suspend fun uploadImage(bytes: ByteArray, onProgress: (Float) -> Unit): String =
        Blossom.upload(http, _signer.value ?: error("Not signed in"), Blossom.servers(_settings.value?.blossom_servers), bytes, "image/jpeg", onProgress)

    /** Publishes our kind-0 with [patch] over every existing key (blank removes one). */
    suspend fun saveProfile(patch: Map<String, String?>) {
        val signer = _signer.value ?: error("Not signed in")
        check(signer.pubkey == accountPubkey()) { "This key can't sign the account's profile" }
        val base = _nostrProfile.value ?: error("Profile not loaded")
        val saved = Kind0.of(Profiles.publish(http, signer, base.merged(patch), profileRelays))
        _nostrProfile.value = saved
        profiles.put(signer.pubkey, saved.picture)
    }

    /**
     * nsec / passkey login. Mints the JWT and materializes the account before returning — unless
     * [loadMe] is false: a card-recovery claim must be the account's first sight of a brand-new key,
     * or `/me` would mint a courtesy wallet the recovered wallets then sit next to. Call
     * [refreshMe] after the claim.
     */
    suspend fun loginWithSecret(secretHex: String, method: String, loadMe: Boolean = true) {
        val keys = Keys.fromHex(secretHex)
        val blob = withContext(Dispatchers.IO) { SecretStore.encrypt(keys.secretHex) }
        login(LocalSigner(keys), method, loadMe) { prefs.signerSecretBlob = blob }
    }

    suspend fun loginWithAmber(pubkey: String, pkg: String) = login(amber.create(pubkey, pkg), "amber") {
        prefs.externalSigner = pubkey to pkg
    }

    /** A fresh [Nip46Client] for the login screen, wired to open `auth_url` pages. */
    fun newBunkerClient(relays: List<String>, clientKeys: Keys = Keys.generate()) = Nip46Client(clientKeys, relays, http, scope, openUrl)

    /** NIP-46 login: [signer] is already connected; the JWT's NIP-98 event is its first remote signature. */
    suspend fun loginWithBunker(signer: Nip46Signer) {
        val blob = withContext(Dispatchers.IO) { SecretStore.encrypt(signer.client.clientKeys.secretHex) }
        login(signer, "bunker") { prefs.signerSecretBlob = blob; prefs.bunker = signer.session }
    }

    /**
     * Signs in as [signer], replacing whoever is here. The server lets it in first, apart from the session: until it
     * has, and if it never does, the account here stays as it was. [persist] only writes prefs: nothing in it may fail.
     */
    private suspend fun login(signer: Signer, method: String, loadMe: Boolean = true, persist: () -> Unit) {
        declinedOrigin = null
        val url = prefs.instanceUrl
        var token: String? = null
        val apart = buildApi(url, false, { signer }, object : LaWalletApi.TokenStore {
            override fun load() = token
            override fun save(t: String?) { token = t }
        })
        apart.login()
        val me = if (loadMe) apart.me() else null
        withContext(Dispatchers.IO) {
            synchronized(prefs) {
                check(prefs.instanceUrl == url) { "The session changed" }
                if (_signer.value != null) { forgetAccount(); avatars.clear() }
                _api.value = buildApi(url)
                prefs.jwt = token; _jwt.value = token
                persist()
                prefs.loginMethod = method
                _signer.value = signer
                _me.value = me
                meAskedAt = if (me != null) System.currentTimeMillis() else 0
                // Holds the NWC string: Keystore-wrapped. Only a cache, so a failure here doesn't undo the login.
                if (me != null) runCatching { prefs.setSecretCached("me", LaWalletApi.json.encodeToString(CurrentUser.serializer(), me)) }
                _auth.value = AuthState.LoggedIn
            }
        }
    }

    fun logout() {
        synchronized(prefs) { forgetAccount() }
        scope.launch(Dispatchers.IO) { avatars.clear() }
        _auth.value = AuthState.LoggedOut
    }

    /** Nothing of the account here stays, in memory or on disk (but the avatars' files). Under the lock of [ifCurrent]. */
    private fun forgetAccount() {
        (_signer.value as? Nip46Signer)?.close()
        // Signer first: a request starting now can't mint, one finishing can't save.
        _signer.value = null
        meAskedAt = 0
        _api.value = buildApi(prefs.instanceUrl)
        prefs.clearSession()
        _me.value = null
        _nostrProfile.value = null
        profiles.clear()
    }

    /**
     * Validates [rawUrl] as a LaWallet instance (public settings + version), then switches to it.
     * Requests keep going to [rawUrl]; so do logins, unless the user trusts its `endpoint` ([trustedOrigin]).
     */
    suspend fun switchInstance(rawUrl: String): String {
        val candidate = normalizeUrl(rawUrl) ?: throw IllegalArgumentException("Enter a valid URL")
        val probe = buildApi(candidate, probe = true)
        val settings = probe.settings()
        probe.version()
        val url = candidate
        declinedOrigin = null
        synchronized(prefs) {
            prefs.instanceUrl = url
            prefs.clearInstanceCaches()
            _settings.value = settings
            _api.value = buildApi(url)
            prefs.settingsCache = LaWalletApi.json.encodeToString(InstanceSettings.serializer(), settings)
            _me.value = null
        }
        profiles.clear()
        if (_signer.value != null) {
            _auth.value = AuthState.Loading
            // Loading takes the screen that asked away, and its scope with it: the sign-in must still finish.
            withContext(NonCancellable) {
                runCatching { _api.value.login(); refreshMe() }
                _auth.value = AuthState.LoggedIn
            }
        }
        return url
    }

    companion object {
        fun normalizeUrl(raw: String): String? {
            val t = raw.trim().trimEnd('/')
            if (t.isEmpty()) return null
            val withScheme = if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
            val u = withScheme.toHttpUrlOrNull() ?: return null
            return "${u.scheme}://${u.host}" + if (u.port == okhttp3.HttpUrl.defaultPort(u.scheme)) "" else ":${u.port}"
        }

    }
}
