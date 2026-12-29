package io.lawallet.wallet.testing

import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.CurrentUser
import io.lawallet.wallet.core.api.NostrProfile
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.api.SwapQuote
import io.lawallet.wallet.core.api.UsdtQuote
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.core.api.WalletCard
import io.lawallet.wallet.core.apiJson
import io.lawallet.wallet.core.nostr.Bech32
import io.lawallet.wallet.core.nostr.NostrEvent
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.io.Closeable
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A LaWallet instance on a local [MockWebServer], for JVM (Robolectric) and on-device tests alike: no real account,
 * key or wallet is ever involved.
 *
 * Out of the box it answers like a fresh account on a community with cash-out on: `/api/jwt` mints a JWT for whoever
 * signs the NIP-98 header, `/api/users/me` returns the primary address `satoshi@<host>` whose NWC connection is
 * [wallet] (a [FakeNwcWallet]: relay + NIP-47 service, so balance, payments and invoices really work), one remote
 * wallet `w1` backed by that same wallet, and the ARS cash-out endpoints (quotes at [arsPerBtc], [bankAccounts] for the
 * CBU/alias lookup, [swaps]).
 *
 * Everything is a plain `var`: change it between steps. [offline] makes every request fail at the socket (the app's
 * "offline mode"); [requests] records what the app asked for.
 *
 * ```
 * val instance = FakeInstance().start()
 * val c = TestContainer.create(context, instance)
 * runBlocking { c.loginThrowaway() }
 * assertTrue(instance.requests.any { it.path == "/api/users/me" })
 * instance.close()
 * ```
 */
class FakeInstance(nip44: Boolean = true) : Closeable {
    /** A request the app made: method, path (no query), query string, body and Authorization header. */
    data class Req(val method: String, val path: String, val query: String?, val body: String, val auth: String?, val confirmedBalance: String? = null)

    val server = MockWebServer()
    /** The account's wallet: its relay and NIP-47 service. Set [FakeNwcWallet.balanceMsat] to change the balance. */
    val wallet = FakeNwcWallet(nip44)

    /** Every request, in order. */
    val requests = CopyOnWriteArrayList<Req>()

    /** True: every request is dropped at the socket, like an unreachable server. */
    @Volatile var offline = false
    /** How long `/api/jwt` holds its answer, to keep a mint in flight. */
    @Volatile var jwtDelayMs = 0L
    /** The same for `/api/users/me`. */
    @Volatile var meDelayMs = 0L
    /** The only origin a login may be signed for, like a server with its `endpoint` configured; null = any. */
    @Volatile var acceptedOrigin: String? = null
    /** The origins logins were signed for, in order (the NIP-98 `u` tag). */
    val loginOrigins = CopyOnWriteArrayList<String>()

    @Volatile var username = "satoshi"
    /** The JWT's `pubkey` claim; null = the signer's own key. Set it to simulate a passkey (secondary key) login. */
    @Volatile var accountPubkey: String? = null
    /** `/api/settings` keys (InstanceSettings field names). */
    @Volatile var settings: Map<String, String> = mapOf("community_name" to "Test Community", "integration_bullbitcoin" to "true", "integration_alias" to "true")
    /** False: `me` carries no NWC string (a new account), so the app falls back to the default remote wallet. */
    @Volatile var nwcInMe = true
    /** Anything else `me` should carry (card recovery, a transferred account…). */
    @Volatile var adjustMe: (CurrentUser) -> CurrentUser = { it }
    @Volatile var addresses: List<WalletAddress> = listOf(WalletAddress(username, mode = "CUSTOM_NWC", remoteWalletId = "w1", remoteWalletName = "Main", isPrimary = true))
    @Volatile var remoteWallets: List<RemoteWallet> = listOf(RemoteWallet("w1", "Main", isDefault = true))
    /** NWC connection per remote wallet id (`w1` → [wallet]). */
    @Volatile var connections: Map<String, String> = emptyMap()
    /** What each remote wallet holds; one not here has [wallet]'s balance. */
    @Volatile var walletSats: Map<String, Long> = emptyMap()
    /** The account's cards. */
    @Volatile var cards: List<WalletCard> = emptyList()
    /** Kind-0 profiles `/api/nostr/profiles` knows, by pubkey. */
    @Volatile var profiles: Map<String, NostrProfile> = emptyMap()

    /** Cash-out: the providers' rate (default 1 ARS = 1 sat) and minimum. */
    @Volatile var arsPerBtc = 100_000_000.0
    @Volatile var minArs = 100.0
    /** CBU/CVU/alias lookup, by the lower-cased query. Unknown → 404. */
    @Volatile var bankAccounts: Map<String, BankAccount> = emptyMap()
    /** Cash-out orders, newest first. A created one is PENDING; `/paid` completes it. */
    @Volatile var swaps: List<Swap> = emptyList()
    /** Exchanges that quote, at the same rate. */
    @Volatile var quoteProviders: List<String> = listOf("bullbitcoin")
    /** Wapu's USDT price, fee included: pesos per USDT. Quoted only while "wapu" is in [quoteProviders]. */
    @Volatile var arsPerUsdt = 1_500.0
    /** False: `/paid` only records the payment (PENDING, transferring) and the test completes the order itself. */
    @Volatile var completeOnPaid = true
    /** The invoice of a paid username (POST /api/invoices); null: addresses can't be bought. */
    @Volatile var registration: io.lawallet.wallet.core.api.RegistrationInvoice? = null
    /** An order's invoice for this much more than the sats it shows. */
    @Volatile var swapInvoiceExtraSats = 0L
    /** Asked first: a test's own answer to a request (a refusal, a route this doesn't have), or null for the usual one. */
    @Volatile var answer: (Req) -> MockResponse? = { null }
    private val swapIds = AtomicInteger()
    private val walletIds = AtomicInteger()

    val url: String get() = server.url("/").toString().trimEnd('/')
    val host: String get() = server.url("/").let { "${it.host}:${it.port}" }

    fun start(): FakeInstance {
        wallet.start()
        connections = mapOf("w1" to wallet.connectionString)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                val req = Req(request.method.orEmpty(), path, request.requestUrl?.encodedQuery, request.body.readUtf8(), request.getHeader("Authorization"), request.getHeader("x-confirm-balance"))
                requests += req
                if (offline) return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                return runCatching { answer(req) ?: respond(req.method, path, req) }.getOrElse { error(500, it.toString()) }
            }
        }
        server.start()
        return this
    }

    override fun close() {
        runCatching { wallet.dropConnections(); wallet.server.shutdown() }
        runCatching { server.shutdown() }
    }

    fun paths(): List<String> = requests.map { "${it.method} ${it.path}" }

    private fun respond(method: String, path: String, req: Req): MockResponse {
        val seg = path.split('/').filter { it.isNotEmpty() }
        return when {
            path == "/api/settings" -> ok(JsonObject(settings.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString())
            path == "/api/version" -> ok("""{"currentVersion":"test"}""")
            path == "/api/jwt" && method == "POST" && signedOrigin(req).also { loginOrigins += it } != (acceptedOrigin ?: loginOrigins.last()) -> error(401, "Invalid URL")
            path == "/api/jwt" && method == "POST" -> ok("""{"token":"${jwtFor(req)}"}""").setBodyDelay(jwtDelayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            path == "/api/users/me" -> ok(apiJson.encodeToString(CurrentUser.serializer(), adjustMe(me()))).setHeadersDelay(meDelayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            path == "/api/nostr/profiles" -> {
                val wanted = apiJson.parseToJsonElement(req.body).jsonObject["pubkeys"]?.let { apiJson.decodeFromJsonElement(ListSerializer(kotlinx.serialization.serializer<String>()), it) }.orEmpty()
                ok(buildJsonObject { put("profiles", apiJson.encodeToJsonElement(ListSerializer(NostrProfile.serializer()), wanted.mapNotNull { profiles[it] })) }.toString())
            }
            path == "/api/wallet/addresses" && method == "GET" -> ok(apiJson.encodeToString(ListSerializer(WalletAddress.serializer()), addresses))
            seg.size in 4..5 && seg[1] == "wallet" && seg[2] == "addresses" -> changeAddress(method, seg[3], req)
            path == "/api/wallet/cards" -> ok(apiJson.encodeToString(ListSerializer(WalletCard.serializer()), cards))
            seg.size == 4 && seg[2] == "cards" && method == "PATCH" -> changeCard(seg[3], req)
            path == "/withdraw" -> ok("""{"status":"OK"}""") // an LNURL withdraw callback
            path.startsWith("/api/lightning-addresses/check") -> ok("""{"available":true}""")
            path == "/api/wallet/addresses" && method == "POST" && registration != null -> error(402, "Payment required")
            path == "/api/invoices" && method == "POST" -> registration?.let { ok(apiJson.encodeToString(io.lawallet.wallet.core.api.RegistrationInvoice.serializer(), it)) } ?: error(404, "not found")
            seg.size == 4 && seg[1] == "invoices" && seg[3] == "claim" -> ok("""{"lightningAddress":"ana@$host"}""")
            path == "/api/remote-wallets" && method == "GET" -> ok(apiJson.encodeToString(ListSerializer(RemoteWallet.serializer()), remoteWallets.filter { it.status != "REVOKED" }))
            (path == "/api/remote-wallets" || path == "/api/remote-wallets/lncurl") && method == "POST" -> createWallet(req)
            seg.size == 3 && seg[1] == "remote-wallets" && method != "GET" -> changeWallet(method, seg[2], req)
            seg.size == 3 && seg[1] == "remote-wallets" ->
                remoteWallets.find { it.id == seg[2] }?.let { ok(apiJson.encodeToString(RemoteWallet.serializer(), it)) } ?: error(404, "not found")
            seg.size == 4 && seg[1] == "remote-wallets" && seg[3] == "connection-string" ->
                connections[seg[2]]?.let { ok(buildJsonObject { put("connectionString", it) }.toString()) } ?: error(404, "not found")
            seg.size == 4 && seg[1] == "remote-wallets" && seg[3] == "balance" -> ok("""{"balanceSats":${walletSats[seg[2]] ?: (wallet.balanceMsat / 1000)}}""")
            seg.size == 4 && seg[1] == "remote-wallets" && seg[3] == "notifications" -> ok("[]")
            path == "/api/users/me/currency-prefs" -> ok("{}")
            path == "/api/wallet/swaps/quote" -> {
                val ars = Regex("amountArs=([0-9.]+)").find(req.query.orEmpty())?.groupValues?.get(1)?.toDouble() ?: 0.0
                ok(apiJson.encodeToString(ListSerializer(SwapQuote.serializer()), quoteProviders.map { SwapQuote(it, sats = satsFor(ars), arsPerBtc = arsPerBtc, minArs = minArs) }))
            }
            path == "/api/wallet/swaps/usdt/quote" -> if ("wapu" !in quoteProviders) error(404, "Wapu is not available") else {
                val ars = Regex("amountArs=([0-9.]+)").find(req.query.orEmpty())?.groupValues?.get(1)?.toDouble() ?: 0.0
                ok(apiJson.encodeToString(UsdtQuote.serializer(), UsdtQuote(usdtFor(ars), arsPerUsdt, minArs)))
            }
            path == "/api/wallet/swaps/usdt" && method == "POST" -> {
                val b = apiJson.parseToJsonElement(req.body).jsonObject
                val ars = b["amountArs"]!!.jsonPrimitive.double
                val swap = Swap(
                    id = "swap-${swapIds.incrementAndGet()}", provider = "wapu", destination = b["destination"]!!.jsonPrimitive.content,
                    holderName = b["holderName"]?.jsonPrimitive?.content, amountArs = ars, network = b["network"]!!.jsonPrimitive.content,
                    // Made up: a burn-style address, not a real deposit.
                    payinAddress = "0x000000000000000000000000000000000000dEaD", amountUsdt = usdtFor(ars),
                    createdAt = java.time.Instant.now().toString(), expiresAt = java.time.Instant.now().plusSeconds(900).toString(),
                )
                swaps = listOf(swap) + swaps
                ok(apiJson.encodeToString(Swap.serializer(), swap))
            }
            path == "/api/wallet/swaps/onchain" && method == "POST" -> {
                val b = apiJson.parseToJsonElement(req.body).jsonObject
                val ars = b["amountArs"]!!.jsonPrimitive.double
                val sats = satsFor(ars)
                // Made up: a well-known test vector address, not a real deposit.
                val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
                val pj = if (b["payjoin"]?.jsonPrimitive?.content == "true") "&pj=HTTPS://PAYJO.IN/TESTMAILBOX%23RK1TEST" else ""
                val swap = Swap(
                    id = "swap-${swapIds.incrementAndGet()}", provider = "bullbitcoin", destination = b["destination"]!!.jsonPrimitive.content,
                    holderName = b["holderName"]?.jsonPrimitive?.content, amountArs = ars, amountSats = sats, network = "bitcoin",
                    payinAddress = address, bip21 = "bitcoin:$address?amount=${java.math.BigDecimal.valueOf(sats, 8).stripTrailingZeros().toPlainString()}$pj",
                    createdAt = java.time.Instant.now().toString(), expiresAt = java.time.Instant.now().plusSeconds(600).toString(),
                )
                swaps = listOf(swap) + swaps
                ok(apiJson.encodeToString(Swap.serializer(), swap))
            }
            path == "/api/wallet/swaps" && method == "POST" -> {
                val b = apiJson.parseToJsonElement(req.body).jsonObject
                val ars = b["amountArs"]!!.jsonPrimitive.double
                val sats = satsFor(ars)
                val swap = Swap(
                    id = "swap-${swapIds.incrementAndGet()}", provider = b["provider"]!!.jsonPrimitive.content, destination = b["destination"]!!.jsonPrimitive.content,
                    holderName = b["holderName"]?.jsonPrimitive?.content, amountArs = ars, amountSats = sats, bolt11 = invoice(sats + swapInvoiceExtraSats),
                    createdAt = java.time.Instant.now().toString(), expiresAt = java.time.Instant.now().plusSeconds(600).toString(),
                )
                swaps = listOf(swap) + swaps
                ok(apiJson.encodeToString(Swap.serializer(), swap))
            }
            path == "/api/wallet/swaps" -> ok(buildJsonObject {
                put("items", apiJson.encodeToJsonElement(ListSerializer(Swap.serializer()), swaps)); put("total", swaps.size)
            }.toString())
            seg.size == 4 && seg[2] == "swaps" -> swaps.find { it.id == seg[3] }?.let { ok(apiJson.encodeToString(Swap.serializer(), it)) } ?: error(404, "not found")
            seg.size == 5 && seg[2] == "swaps" && (seg[4] == "paid" || seg[4] == "cancel") -> {
                val now = java.time.Instant.now().toString()
                swaps = swaps.map { if (it.id != seg[3]) it else if (seg[4] == "paid") it.copy(status = if (completeOnPaid) "COMPLETED" else it.status, paidAt = now, updatedAt = now) else it.copy(status = "CANCELED", updatedAt = now) }
                swaps.find { it.id == seg[3] }?.let { ok(apiJson.encodeToString(Swap.serializer(), it)) } ?: error(404, "not found")
            }
            seg.size == 4 && seg[2] == "alias" -> bankAccounts[java.net.URLDecoder.decode(seg[3], "UTF-8")]
                ?.let { ok(apiJson.encodeToString(BankAccount.serializer(), it)) } ?: error(404, "Account not found")
            else -> error(404, "not found")
        }
    }

    private fun json(req: Req) = req.body.ifEmpty { "{}" }.let { apiJson.parseToJsonElement(it).jsonObject }
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content

    /** Names are unique per account; the first wallet, or one asked to be, is the primary. A made one's connection is [wallet]'s. */
    private fun createWallet(req: Req): MockResponse {
        val b = json(req)
        val config = b["config"]?.jsonObject
        val lncurl = req.path.endsWith("lncurl") || config?.text("provider") == "lncurl"
        val name = b.text("name") ?: "lncurl.lol"
        if (remoteWallets.any { it.name == name }) return error(409, "A wallet with that name already exists")
        val id = "made-${walletIds.incrementAndGet()}"
        val w = RemoteWallet(id, name, provider = if (lncurl) "lncurl" else null, lncurlServerUrl = if (lncurl) config?.text("lncurlServerUrl") ?: "https://lncurl.lol" else null)
        remoteWallets += w
        connections += id to (config?.text("connectionString") ?: wallet.connectionString)
        if (b.text("isDefault") == "true") primaryWallet(id)
        return ok(apiJson.encodeToString(RemoteWallet.serializer(), remoteWallets.last()))
    }

    private fun primaryWallet(id: String) { remoteWallets = remoteWallets.map { it.copy(isDefault = it.id == id) } }

    /** PATCH: name, status and primary. DELETE: an active wallet is only revoked; `permanent` takes a stopped one away. */
    private fun changeWallet(method: String, id: String, req: Req): MockResponse {
        val w = remoteWallets.find { it.id == id } ?: return error(404, "not found")
        if (method == "DELETE") {
            val permanent = req.query == "permanent=true"
            if (permanent && w.isActive) return error(409, "Disable or delete the wallet before removing it permanently")
            remoteWallets = if (permanent) remoteWallets - w else remoteWallets.map { if (it.id == id) it.copy(status = "REVOKED", isDefault = false) else it }
            return MockResponse().setResponseCode(204)
        }
        val b = json(req)
        if (remoteWallets.any { it.id != id && it.name == b.text("name") }) return error(409, "A wallet with that name already exists")
        remoteWallets = remoteWallets.map { if (it.id == id) it.copy(name = b.text("name") ?: it.name, status = b.text("status") ?: it.status) else it }
        if (b.text("isDefault") == "true") primaryWallet(id)
        return ok(apiJson.encodeToString(RemoteWallet.serializer(), remoteWallets.first { it.id == id }))
    }

    private fun changeAddress(method: String, name: String, req: Req): MockResponse {
        if (addresses.none { it.username == name }) return error(404, "not found")
        val b = json(req)
        when {
            method == "DELETE" -> addresses = addresses.filter { it.username != name }
            req.path.endsWith("/primary") -> addresses = addresses.map { it.copy(isPrimary = it.username == name) }
            else -> addresses = addresses.map { a ->
                if (a.username != name) a
                else b.text("remoteWalletId").let { id -> a.copy(mode = b.text("mode")!!, redirect = b.text("redirect"), remoteWalletId = id, remoteWalletName = remoteWallets.find { it.id == id }?.name) }
            }
        }
        return ok("{}")
    }

    private fun changeCard(id: String, req: Req): MockResponse {
        val b = json(req)
        cards = cards.map { if (it.id != id) it else it.copy(disabled = b.text("enabled")?.let { on -> on == "false" } ?: it.disabled, remoteWalletId = b.text("remoteWalletId") ?: it.remoteWalletId) }
        return cards.find { it.id == id }?.let { ok(apiJson.encodeToString(WalletCard.serializer(), it)) } ?: error(404, "not found")
    }

    private fun satsFor(ars: Double) = Math.round(ars / arsPerBtc * 100_000_000)
    /** USDT to 6 decimals, as Wapu prices it. */
    private fun usdtFor(ars: Double) = java.math.BigDecimal(ars / arsPerUsdt).setScale(6, java.math.RoundingMode.UP).toDouble()

    private fun me() = CurrentUser(
        userId = "user-1", lightningAddress = "$username@${server.hostName}", nwcString = if (nwcInMe) wallet.connectionString else null,
        primaryUsername = username, primaryAddressMode = "CUSTOM_NWC",
    )

    private fun nip98(req: Req) = req.auth?.let { NostrEvent.json.decodeFromString(NostrEvent.serializer(), String(Base64.getDecoder().decode(it.removePrefix("Nostr ")))) }
    private fun signedOrigin(req: Req) = nip98(req)?.tag("u").orEmpty().removeSuffix("/api/jwt")

    /** A JWT (`exp` 2100) for the key that signed the NIP-98 header; [accountPubkey] makes it a secondary key's. */
    private fun jwtFor(req: Req): String {
        val signer = req.auth?.let { NostrEvent.json.parseToJsonElement(String(Base64.getDecoder().decode(it.removePrefix("Nostr ")))).jsonObject["pubkey"]?.jsonPrimitive?.content }
        val primary = accountPubkey ?: signer
        return "${b64("""{"alg":"none"}""")}.${b64("""{"exp":4102444800,"pubkey":"$primary","authPubkey":"$signer"}""")}.x"
    }

    fun ok(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    fun error(code: Int, message: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json")
        .setBody(buildJsonObject { put("success", false); put("error", buildJsonObject { put("message", message) }) }.toString())

    companion object {
        private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        private fun randomHex() = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        /** A throwaway Nostr secret key (hex, which the login screen accepts): never a real account's. */
        fun throwawaySecret() = randomHex()

        /**
         * A syntactically valid mainnet BOLT11 invoice for [sats] (0 = no amount) plus [extraMsat], created now. Its signature is zeros:
         * the app only decodes invoices, the (fake) wallet pays them.
         */
        fun invoice(sats: Long, description: String = "test", expirySeconds: Long = 3600, extraMsat: Long = 0, hash: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }): String {
            val words = ArrayList<Int>()
            fun num(v: Long, n: Int) = (n - 1 downTo 0).map { ((v ushr (5 * it)) and 31).toInt() }
            fun tag(type: Int, data: List<Int>) { words += type; words += num(data.size.toLong(), 2); words += data }
            fun bytes(b: ByteArray) = Bech32.convertBits(b.map { it.toInt() and 0xff }.toIntArray(), 8, 5, true).toList()
            words += num(System.currentTimeMillis() / 1000, 7)
            tag(1, bytes(hash))
            tag(13, bytes(description.toByteArray()))
            tag(6, num(expirySeconds, 4))
            words += List(104) { 0 }
            return Bech32.encode(when { extraMsat > 0 -> "lnbc${(sats * 1000 + extraMsat) * 10}p"; sats > 0 -> "lnbc${sats * 10}n"; else -> "lnbc" }, words.toIntArray())
        }
    }
}
