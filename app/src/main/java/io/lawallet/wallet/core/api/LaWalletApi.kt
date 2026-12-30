package io.lawallet.wallet.core.api

import io.lawallet.wallet.core.diag.Perf
import io.lawallet.wallet.core.diag.Trail
import java.io.IOException
import io.lawallet.wallet.core.nostr.Signer
import io.lawallet.wallet.core.nostr.nip98Header
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Base64

/** [details]: the error envelope's `error.details` (e.g. `{ reason: RECOVERY_MERGE_REQUIRED }`). */
class ApiException(val status: Int, message: String, val code: String? = null, val details: JsonElement? = null) : Exception(message) {
    /** `error.details.reason`, when the server sent one. */
    val reason: String? get() = (details as? JsonObject)?.get("reason")?.jsonPrimitive?.contentOrNull

    /** What a refused account deletion asks to confirm; empty for any other error. */
    val heldWallets: List<HeldWallet> get() {
        if (status != 409 || reason != "BALANCE_NOT_CONFIRMED") return emptyList()
        val wallets = (details as? JsonObject)?.get("wallets") ?: return emptyList()
        return runCatching { LaWalletApi.json.decodeFromJsonElement(ListSerializer(HeldWallet.serializer()), wallets) }.getOrDefault(emptyList())
    }

    /** [wallet] with the balance its refused removal asks to confirm; null for any other error. */
    fun heldWallet(wallet: RemoteWallet): HeldWallet? =
        if (status != 409 || reason != "BALANCE_NOT_CONFIRMED") null
        else HeldWallet(wallet.id, wallet.name, ((details as? JsonObject)?.get("balanceSats") as? JsonPrimitive)?.longOrNull)
}

/** A wallet whose sats would be lost by deleting it, alone or with the account. [balanceSats] is null when it did not answer: it may still hold sats. */
@Serializable
data class HeldWallet(val id: String, val name: String, val balanceSats: Long? = null)

/** Asked for the credentials of a [Custody.BACKEND] wallet: they stay on the LaWallet instance. */
class BackendCustodyException(val walletId: String) : IllegalStateException("This wallet's credentials stay on LaWallet: it can't pay from this phone")

/**
 * LaWallet REST client for one instance. Auth = NIP-98-signed `POST /api/jwt` → Bearer.
 * There is no refresh endpoint: the session is re-minted ~5 min before `exp`, and once on a 401.
 */
class LaWalletApi(
    baseUrl: String,
    private val http: OkHttpClient,
    private val signerProvider: () -> Signer?,
    private val tokenStore: TokenStore,
    /** Another origin than [baseUrl] to sign the login (the NIP-98 `u` tag) for, once it's trusted. */
    private val authOrigin: () -> String? = { null },
    /** The server refused a login signed for [baseUrl]: the origin to sign for instead if the user agrees, null when there is none. */
    private val confirmOrigin: suspend () -> String? = { null },
    /** Called with false when the server can't be reached, true on any HTTP response. */
    private val onReachable: (Boolean) -> Unit = {},
) {
    interface TokenStore {
        fun load(): String?
        fun save(token: String?)
    }

    val baseUrl: String = baseUrl.trimEnd('/')
    private val mintLock = Mutex()
    /** The renewal on its way, whoever asked: it outlives them, so a signer slow to answer (a person, maybe) is asked once. Under [mintLock]. */
    private var renewal: Deferred<String>? = null
    private val renewals = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jsonType = "application/json".toMediaType()

    // ---------- public ----------
    suspend fun settings() = get("/api/settings", InstanceSettings.serializer(), auth = false)
    suspend fun version() = get("/api/version", VersionInfo.serializer(), auth = false)
    suspend fun checkUsername(username: String) =
        get("/api/lightning-addresses/check?username=${enc(username)}", UsernameAvailability.serializer(), auth = false)
    suspend fun activationPreview(id: String) = get("/api/activation-tokens/${enc(id)}", ActivationPreview.serializer(), auth = false)
    /** Emails a magic link (`/wallet/auth/email#token=…`). Known address → sign in, unknown → sign up; same answer either way. */
    suspend fun requestEmailLogin(email: String, locale: String) =
        send("POST", "/api/auth/email/request", buildJsonObject { put("email", email); put("locale", locale); put("context", "wallet") }, JsonElement.serializer(), auth = false)
    /** Who the link signs in as, without consuming it. */
    suspend fun emailLoginPreview(token: String) =
        send("POST", "/api/auth/email/preview", buildJsonObject { put("token", token) }, EmailLoginPreview.serializer(), auth = false)
    /** Consumes the link: the account's hosted secret key (the account is created first for a new email). */
    suspend fun emailLoginVerify(token: String) =
        send("POST", "/api/auth/email/verify", buildJsonObject { put("token", token) }, EmailLoginVerify.serializer(), auth = false)
    suspend fun passkeyRegistrationOptions(label: String?) =
        send("POST", "/api/auth/passkey/registration/options", buildJsonObject { if (label != null) put("label", label) }, PasskeyOptions.serializer(), auth = false)

    // ---------- session ----------
    /** Mints a fresh 24h JWT with the current signer. */
    suspend fun login(): String = mintLock.withLock { mint() }


    private suspend fun mint(): String {
        val signer = signerProvider() ?: throw ApiException(401, "Not signed in")
        val origin = authOrigin() ?: baseUrl
        return try { mint(signer, origin) } catch (e: ApiException) {
            if (e.status != 401 || origin != baseUrl) throw e
            mint(signer, confirmOrigin() ?: throw e)
        }
    }

    private suspend fun mint(signer: Signer, origin: String): String {
        val url = "$baseUrl/api/jwt"
        val body = """{"expiresIn":"24h"}""".toByteArray()
        val auth = signer.nip98Header("$origin/api/jwt", "POST", body)
        val res = execute(Request.Builder().url(url).header("Authorization", auth).post(body.toRequestBody(jsonType)).build())
        val token = json.decodeFromString(JwtResponse.serializer(), res).token
        tokenStore.save(token)
        return token
    }

    /** The session's token, renewed when it is about to expire, or the server [refused] it. */
    private suspend fun token(refused: Boolean = false): String = mintLock.withLock {
        tokenStore.load()?.takeIf { !refused && !expiresSoon(it) }?.let { return it }
        renewal?.takeIf { it.isActive } ?: renewals.async { mint() }.also { renewal = it }
    }.await()

    // ---------- account ----------
    /** Also materializes the user + courtesy wallet on first call, and revives dead LNCurl wallets. */
    suspend fun me() = get("/api/users/me", CurrentUser.serializer())
    suspend fun setCurrencyPrefs(prefs: CurrencyPrefs) =
        send("PUT", "/api/users/me/currency-prefs", buildJsonObject {
            putJsonObject("currencyPrefs") {
                putJsonArray("active") { prefs.active.forEach { add(JsonPrimitive(it)) } }
                put("selected", prefs.selected)
            }
        }, JsonElement.serializer())
    suspend fun jwtInfo() = get("/api/jwt", JwtInfo.serializer())
    suspend fun setCardRecovery(enabled: Boolean) =
        send("PUT", "/api/users/me/card-recovery", buildJsonObject { put("enabled", enabled) }, CardRecoverySetting.serializer()).cardRecoveryEnabled
    suspend fun dismissAccountTransfer() =
        send("POST", "/api/users/me/account-transfer/dismiss", null, JsonElement.serializer())
    /**
     * Permanently deletes the account (addresses released, cards unpaired). Returns false on 404/405: the
     * instance predates the endpoint, so deletion goes through the email process in PRIVACY.md.
     *
     * Refused with a 409 while a wallet holds sats or does not answer: [ApiException.heldWallets] lists them. Pass that
     * list as [accepting] once the user agrees to lose them; if an amount changed since, it is refused with the new ones.
     */
    suspend fun deleteAccount(accepting: List<HeldWallet> = emptyList()): Boolean = try {
        send("DELETE", "/api/account", buildJsonObject { put("confirm", "DELETE") }, JsonElement.serializer(), headers = confirming(accepting))
        true
    } catch (e: ApiException) {
        if (e.status == 404 || e.status == 405) false else throw e
    }
    suspend fun profiles(pubkeys: List<String>) =
        send("POST", "/api/nostr/profiles", buildJsonObject { putJsonArray("pubkeys") { pubkeys.forEach { add(JsonPrimitive(it)) } } }, NostrProfiles.serializer()).profiles

    // ---------- addresses ----------
    suspend fun addresses() = get("/api/wallet/addresses", ListSerializer(WalletAddress.serializer()))
    /** Throws ApiException(402) when the instance charges for addresses. */
    /** [mode]: how a non-primary address starts (IDLE = free); the server ignores it for the first address, which gets its own. */
    suspend fun createAddress(username: String, mode: String? = null) =
        send("POST", "/api/wallet/addresses", buildJsonObject { put("username", username); if (mode != null) put("mode", mode) }, WalletAddress.serializer())
    suspend fun setPrimaryAddress(username: String) = send("POST", "/api/wallet/addresses/${enc(username)}/primary", null, JsonElement.serializer())
    suspend fun createAddressInvoice(username: String) =
        send("POST", "/api/invoices", buildJsonObject {
            put("purpose", "wallet-address")
            putJsonObject("metadata") { put("username", username) }
        }, RegistrationInvoice.serializer())
    suspend fun claimInvoice(id: String, preimage: String) =
        send("POST", "/api/invoices/${enc(id)}/claim", buildJsonObject { put("preimage", preimage) }, ClaimInvoiceResult.serializer())

    // ---------- remote wallets ----------
    // ---------- addresses: routing and removal (list / create / primary are above) ----------
    /** Routes the address's payments into one of the user's remote wallets. */
    suspend fun routeAddressToWallet(username: String, walletId: String) =
        send("PUT", "/api/wallet/addresses/${enc(username)}", buildJsonObject { put("mode", "CUSTOM_NWC"); put("remoteWalletId", walletId) }, JsonElement.serializer())
    /** Forwards the address to another lightning address (the server probes it on save). */
    suspend fun redirectAddress(username: String, target: String) =
        send("PUT", "/api/wallet/addresses/${enc(username)}", buildJsonObject { put("mode", "ALIAS"); put("redirect", target) }, JsonElement.serializer())
    /** Frees the address: no wallet, no alias (the server clears both). */
    suspend fun freeAddress(username: String) =
        send("PUT", "/api/wallet/addresses/${enc(username)}", buildJsonObject { put("mode", "IDLE") }, JsonElement.serializer())
    suspend fun deleteAddress(username: String) = send("DELETE", "/api/wallet/addresses/${enc(username)}", null, JsonElement.serializer())

    suspend fun remoteWallets() = get("/api/remote-wallets", ListSerializer(RemoteWallet.serializer()))
    suspend fun remoteWallet(id: String) = get("/api/remote-wallets/${enc(id)}", RemoteWallet.serializer())
    /** [lncurlServerUrl]: the wallet was minted there, tagged LNCurl like the server's own (so it can be regenerated). */
    suspend fun createNwcWallet(name: String, connectionString: String, mode: String, isDefault: Boolean, lncurlServerUrl: String? = null) =
        send("POST", "/api/remote-wallets", buildJsonObject {
            put("name", name)
            put("type", "NWC")
            putJsonObject("config") {
                put("connectionString", connectionString); put("mode", mode)
                if (lncurlServerUrl != null) { put("provider", "lncurl"); put("lncurlServerUrl", lncurlServerUrl) }
            }
            put("isDefault", isDefault)
        }, RemoteWallet.serializer())
    suspend fun createLncurlWallet(name: String? = null, isDefault: Boolean? = null) =
        send("POST", "/api/remote-wallets/lncurl", buildJsonObject {
            if (name != null) put("name", name)
            if (isDefault != null) put("isDefault", isDefault)
        }, RemoteWallet.serializer())
    suspend fun updateRemoteWallet(id: String, name: String? = null, isDefault: Boolean? = null, status: String? = null) =
        send("PATCH", "/api/remote-wallets/${enc(id)}", buildJsonObject {
            if (name != null) put("name", name)
            if (isDefault != null) put("isDefault", isDefault)
            if (status != null) put("status", status)
        }, RemoteWallet.serializer())
    /**
     * Refused with a 409 while the wallet holds sats or does not answer: [ApiException.heldWallet] says what it holds.
     * Pass that as [accepting] once the user agrees to lose it.
     */
    suspend fun deleteRemoteWallet(id: String, permanent: Boolean = false, accepting: HeldWallet? = null) =
        send("DELETE", "/api/remote-wallets/${enc(id)}" + if (permanent) "?permanent=true" else "", null, JsonElement.serializer(), headers = confirming(listOfNotNull(accepting)))

    private fun confirming(held: List<HeldWallet>) =
        if (held.isEmpty()) emptyMap() else mapOf("x-confirm-balance" to held.joinToString(",") { it.balanceSats?.toString() ?: "unknown" })
    /**
     * A remote wallet's NWC connection: the one way its credentials reach the phone. A [Custody.BACKEND] wallet's never
     * do, so this asks for the wallet first and refuses it (the instance should refuse it too).
     */
    suspend fun remoteWalletConnectionString(id: String): String {
        if (remoteWallet(id).custody == Custody.BACKEND) throw BackendCustodyException(id)
        return get("/api/remote-wallets/${enc(id)}/connection-string", ConnectionString.serializer()).connectionString
    }
    suspend fun remoteWalletBalance(id: String) = get("/api/remote-wallets/${enc(id)}/balance", WalletBalance.serializer()).balanceSats
    suspend fun remoteWalletNotifications(id: String) =
        get("/api/remote-wallets/${enc(id)}/notifications", JsonElement.serializer()).let { el ->
            val arr = (el as? JsonObject)?.get("notifications") ?: el
            json.decodeFromJsonElement(ListSerializer(WalletNotification.serializer()), arr)
        }
    suspend fun createWebhookNotification(id: String, name: String, action: String, webhookUrl: String) =
        send("POST", "/api/remote-wallets/${enc(id)}/notifications", buildJsonObject {
            put("name", name); put("channel", "WEBHOOK"); put("action", action); put("webhookUrl", webhookUrl)
        }, JsonElement.serializer())
    suspend fun setNotificationEnabled(id: String, notificationId: String, enabled: Boolean) =
        send("PATCH", "/api/remote-wallets/${enc(id)}/notifications/${enc(notificationId)}", buildJsonObject { put("enabled", enabled) }, JsonElement.serializer())

    suspend fun receiveAction(id: String) = get("/api/remote-wallets/${enc(id)}/receive-action", ReceiveAction.serializer())
    suspend fun saveReceiveAction(id: String, feeBps: Int, baseFeeSats: Long, destinations: List<ForwardDestination>) =
        send("PUT", "/api/remote-wallets/${enc(id)}/receive-action", buildJsonObject {
            put("feeBps", feeBps); put("baseFeeSats", baseFeeSats); put("enabled", true)
            putJsonArray("destinations") { destinations.forEach { d -> add(buildJsonObject { put("address", d.address); put("allocationBps", d.allocationBps) }) } }
        }, JsonElement.serializer())
    suspend fun toggleReceiveAction(id: String, enabled: Boolean) =
        send("PATCH", "/api/remote-wallets/${enc(id)}/receive-action", buildJsonObject { put("enabled", enabled) }, JsonElement.serializer())

    // ---------- cards ----------
    suspend fun cards() = get("/api/wallet/cards", ListSerializer(WalletCard.serializer()))
    suspend fun setCardEnabled(id: String, enabled: Boolean) =
        send("PATCH", "/api/wallet/cards/${enc(id)}", buildJsonObject { put("enabled", enabled) }, WalletCard.serializer())
    suspend fun bindCardToWallet(id: String, walletId: String) =
        send("PATCH", "/api/wallet/cards/${enc(id)}", buildJsonObject { put("remoteWalletId", walletId) }, WalletCard.serializer())
    suspend fun linkCardToDefaultWallet(id: String) =
        send("PATCH", "/api/wallet/cards/${enc(id)}", buildJsonObject { put("linkDefaultWallet", true) }, WalletCard.serializer())
    suspend fun claimActivation(id: String, confirmMerge: Boolean? = null) =
        send("POST", "/api/activation-tokens/${enc(id)}/claim", buildJsonObject {
            put("remoteWalletId", JsonNull)
            if (confirmMerge != null) put("confirmMerge", confirmMerge)
        }, ActivationClaim.serializer())
    /** RECOVER QRs: whether the claim needs a merge prompt, or the card is already this account's. */
    suspend fun recoveryCheck(id: String) = get("/api/activation-tokens/${enc(id)}/recovery-check", RecoveryCheck.serializer())

    // ---------- polls ----------
    /** 404 when the instance has no such poll (or predates polls). */
    suspend fun poll(slug: String) = get("/api/polls/${enc(slug)}", PollState.serializer())
    /** [choices]: option ids (ranked best first) or `custom:<text>`. 409 `POLL_LOCKED` / `POLL_CLOSED`. */
    suspend fun submitPoll(slug: String, choices: List<String>) =
        send("PUT", "/api/polls/${enc(slug)}/response", buildJsonObject {
            putJsonArray("choices") { choices.forEach { add(JsonPrimitive(it)) } }
        }, PollSubmitted.serializer()).response

    // ---------- ARS cash-out ----------
    /** Only enabled providers; `[]` when none. */
    suspend fun swapQuote(amountArs: Double) = get("/api/wallet/swaps/quote?amountArs=${amountPlain(amountArs)}", ListSerializer(SwapQuote.serializer()))
    /** Owner and bank of a CBU/CVU or alias. 404 unknown or lookup off, 429 shared rate limit. */
    suspend fun bankAccount(query: String) = get("/api/wallet/alias/${enc(query.trim().lowercase())}", BankAccount.serializer())
    /** [holderName] null: the server fills it from the alias lookup when it can. */
    suspend fun createSwap(provider: String, amountArs: Double, destination: String, holderName: String?) =
        send("POST", "/api/wallet/swaps", buildJsonObject {
            put("provider", provider); put("amountArs", amountArs); put("destination", destination); if (holderName != null) put("holderName", holderName)
        }, Swap.serializer())
    /** A Bull Bitcoin onchain order: its deposit address and `bitcoin:` URI ([payjoin]: with a BIP-77 endpoint). */
    suspend fun createOnchainSwap(amountArs: Double, destination: String, holderName: String?, payjoin: Boolean) =
        send("POST", "/api/wallet/swaps/onchain", buildJsonObject {
            put("amountArs", amountArs); put("destination", destination); put("payjoin", payjoin); if (holderName != null) put("holderName", holderName)
        }, Swap.serializer())
    /** Wapu's fee-included USDT for [amountArs] from a [network] deposit; 404 when Wapu is off. */
    suspend fun usdtSwapQuote(amountArs: Double, network: String) =
        get("/api/wallet/swaps/usdt/quote?amountArs=${amountPlain(amountArs)}&network=${enc(network)}", UsdtQuote.serializer())
    /** A Wapu USDT order: its deposit address and the exact USDT to send there on [network]. */
    suspend fun createUsdtSwap(amountArs: Double, destination: String, holderName: String?, network: String) =
        send("POST", "/api/wallet/swaps/usdt", buildJsonObject {
            put("amountArs", amountArs); put("destination", destination); put("network", network); if (holderName != null) put("holderName", holderName)
        }, Swap.serializer())
    /** Refreshes a PENDING order from the provider (at most once per 10 s server-side). */
    /** Has the instance sign and pass on a FixedFloat API call ([method]: price, create, order or emergency): its account's secret stays there. FixedFloat's own answer. */
    suspend fun fixedFloat(method: String, body: JsonObject) = send("POST", "/api/wallet/convert/fixedfloat/$method", body, JsonObject.serializer())
    suspend fun swap(id: String) = get("/api/wallet/swaps/${enc(id)}", Swap.serializer())
    suspend fun swapPaid(id: String, preimage: String) =
        send("POST", "/api/wallet/swaps/${enc(id)}/paid", buildJsonObject { put("preimage", preimage) }, Swap.serializer())
    /** 409 once paid. */
    suspend fun cancelSwap(id: String) = send("POST", "/api/wallet/swaps/${enc(id)}/cancel", buildJsonObject { }, Swap.serializer())
    suspend fun swaps(pageSize: Int = 50) = get("/api/wallet/swaps?page=1&pageSize=$pageSize", SwapPage.serializer()).items
    /** Bull Bitcoin PDF receipt, once COMPLETED. [share] = the variant without sats and Lightning details. */
    suspend fun swapReceipt(id: String, share: Boolean = false): ByteArray {
        val path = "/api/wallet/swaps/${enc(id)}/receipt?variant=${if (share) "share" else "full"}"
        fun build(token: String) = Request.Builder().url(baseUrl + path).header("Authorization", "Bearer $token").build()
        return try { executeBytes(build(token())) } catch (e: ApiException) {
            if (e.status != 401) throw e
            executeBytes(build(token(refused = true)))
        }
    }

    // ---------- passkeys / oauth ----------
    suspend fun passkeyRegistrationVerify(body: JsonObject, authenticated: Boolean) =
        send("POST", "/api/auth/passkey/registration/verify", body, JsonElement.serializer(), auth = authenticated)
    suspend fun passkeys() = get("/api/auth/passkey/credentials", PasskeyCredentials.serializer()).credentials
    suspend fun renamePasskey(id: String, label: String) =
        send("PATCH", "/api/auth/passkey/credentials/${enc(id)}", buildJsonObject { put("label", label) }, JsonElement.serializer())
    suspend fun deletePasskey(id: String) = send("DELETE", "/api/auth/passkey/credentials/${enc(id)}", null, JsonElement.serializer())
    suspend fun oauthGrants() = get("/api/oauth/grants", OAuthGrants.serializer()).grants
    suspend fun revokeGrant(id: String) = send("DELETE", "/api/oauth/grants/${enc(id)}", null, JsonElement.serializer())

    // ---------- plumbing ----------
    private suspend fun <T> get(path: String, ser: KSerializer<T>, auth: Boolean = true): T = send("GET", path, null, ser, auth)

    private suspend fun <T> send(method: String, path: String, body: JsonObject?, ser: KSerializer<T>, auth: Boolean = true, headers: Map<String, String> = emptyMap()): T {
        val bytes = body?.toString()?.toByteArray()
        fun build(token: String?): Request {
            val b = Request.Builder().url(baseUrl + path).header("accept", "application/json")
            if (token != null) b.header("Authorization", "Bearer $token")
            headers.forEach { (name, value) -> b.header(name, value) }
            return b.method(method, bytes?.toRequestBody(jsonType) ?: if (method == "GET" || method == "DELETE") null else ByteArray(0).toRequestBody(jsonType)).build()
        }
        val text = if (!auth) execute(build(null)) else try {
            execute(build(token()))
        } catch (e: ApiException) {
            if (e.status != 401) throw e
            execute(build(token(refused = true)))
        }
        val el = if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
        return json.decodeFromJsonElement(ser, el)
    }

    private suspend fun executeBytes(request: Request): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { res ->
            if (!res.isSuccessful) throw ApiException(res.code, "Request failed (${res.code})")
            res.body.bytes()
        }
    }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        val path = request.url.pathSegments.joinToString("/", "/") { if (it in PATH_WORDS) it else ":id" }
        val started = android.os.SystemClock.elapsedRealtime()
        val call = try { http.newCall(request).execute() } catch (e: IOException) {
            Perf.api(request.method, path, android.os.SystemClock.elapsedRealtime() - started, e.javaClass.simpleName)
            Trail.add("api", "${request.method} $path failed ${e.javaClass.simpleName}", error = true)
            onReachable(false)
            throw e
        }
        onReachable(true)
        call.use { res ->
            val text = res.body.string()
            Perf.api(request.method, path, android.os.SystemClock.elapsedRealtime() - started, res.code.toString())
            if (!res.isSuccessful) {
                val err = runCatching { json.parseToJsonElement(text).jsonObject["error"] }.getOrNull()
                val message = when (err) {
                    is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull
                    is JsonPrimitive -> err.contentOrNull
                    else -> null
                } ?: "Request failed (${res.code})"
                val code = (err as? JsonObject)?.get("code")?.jsonPrimitive?.contentOrNull
                android.util.Log.w("LaWalletApi", "${request.method} $path -> ${res.code}") // never the raw path: it carries usernames and ids
                Trail.add("api", "${request.method} $path -> ${res.code}${code?.let { " $it" } ?: ""}", error = true)
                throw ApiException(res.code, message, code, (err as? JsonObject)?.get("details"))
            }
            text
        }
    }

    companion object {
        val json = io.lawallet.wallet.core.apiJson
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun amountPlain(v: Double) = java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
        /** The API's own path words; any other segment (ids, usernames, keys) is logged as `:id`. */
        private val PATH_WORDS = setOf(
            "account", "account-transfer", "activation-tokens", "addresses", "alias", "api", "auth", "balance", "cancel", "card-recovery", "cards",
            "check", "claim", "connection-string", "convert", "create", "credentials", "currency-prefs", "dismiss", "email", "emergency", "fixedfloat", "preview", "price", "request", "grants", "invoices", "jwt",
            "lightning-addresses", "lncurl", "me", "nostr", "notifications", "oauth", "onchain", "options", "order", "paid", "passkey", "polls", "quote", "receipt", "primary", "profiles",
            "receive-action", "recovery-check", "registration", "remote-wallets", "response", "settings", "swaps", "usdt", "users", "verify", "version", "wallet",
        )

        /** True when the JWT's `exp` is < 5 min away (jwt-expiry.ts). Unparseable tokens count as expired. */
        fun expiresSoon(token: String, nowMs: Long = System.currentTimeMillis()): Boolean = runCatching {
            val exp = claims(token)["exp"]!!.jsonPrimitive.content.toLong()
            exp * 1000 - nowMs < 5 * 60_000
        }.getOrDefault(true)

        /**
         * The account's primary pubkey when [token] was minted by [signerPubkey]. A passkey added to a
         * nostr account is a secondary key: the server puts the primary in `pubkey`, the signer in `authPubkey`.
         */
        fun accountPubkey(token: String, signerPubkey: String): String? = runCatching {
            val c = claims(token)
            c["pubkey"]!!.jsonPrimitive.content.takeIf { c["authPubkey"]?.jsonPrimitive?.content == signerPubkey }
        }.getOrNull()

        private fun claims(token: String) = token.split('.')[1].let { p ->
            json.parseToJsonElement(String(Base64.getUrlDecoder().decode(p.padEnd((p.length + 3) / 4 * 4, '=')))).jsonObject
        }
    }
}
