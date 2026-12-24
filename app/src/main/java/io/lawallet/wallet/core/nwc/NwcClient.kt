package io.lawallet.wallet.core.nwc

import io.lawallet.wallet.core.diag.Perf
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.nostr.Nip04
import io.lawallet.wallet.core.nostr.Nip44
import io.lawallet.wallet.core.nostr.NostrEvent
import io.lawallet.wallet.core.nostr.randomBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.core.wallet.Wallet
import io.sentry.Sentry
import io.sentry.SpanStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient

/**
 * NIP-47 client — the Kotlin counterpart of @getalby/sdk `NWCClient` the web wallet uses.
 * Talks straight to the wallet's relay; the LaWallet server is never in the payment path.
 */
class NwcClient(val uri: NwcUri, http: OkHttpClient, private val infoTimeoutMs: Long = 10_000, private val okTimeoutMs: Long = 15_000) : Wallet {
    // ponytail: first relay only (same as the web SDK default); fan out if wallets start listing several.
    // Shared socket (RelayPool): switching wallets swaps subscriptions, never the connection.
    val relay = RelayPool.get(uri.relays.first(), http)
    private val keys = uri.secret
    val clientPubkey: String get() = keys.pubkey

    private enum class Enc { NIP04, NIP44 }
    /** One lookup at a time per wallet and relay: whoever asks meanwhile (another client of this wallet too) gets its answer. */
    private val infoLock = infoLocks.getOrPut(relay.url + uri.walletPubkey) { Mutex() }
    private val conversationKey by lazy { Nip44.conversationKey(keys, uri.walletPubkey) }
    private val nip04Secret by lazy { keys.sharedX(uri.walletPubkey) }

    override val connected get() = relay.connected
    override val lastError get() = relay.lastError

    override suspend fun request(method: String, params: JsonObject, timeoutMs: Long): JsonElement = requestRaw(method, params, timeoutMs)

    /**
     * payment_received / payment_sent notifications, on the one kind matching the negotiated
     * encryption (23197 NIP-44, else 23196 NIP-04) like @getalby/sdk: a wallet that publishes
     * every notification on both kinds would otherwise deliver each payment twice. Throws when the relay closes the
     * subscription: nothing would arrive on it any more, so the collector has to start over.
     */
    override fun notifications(): Flow<NwcNotification> {
        // Same wallet + client key → same id: a second collector shares the REQ (refcounted) instead of opening another.
        val subId = "ntf-" + keys.pubkey.take(8) + uri.walletPubkey.take(8)
        return flow {
            val kind = if (encryption() == Enc.NIP44) 23197 else 23196
            // onSubscription, not onStart: an answer to the REQ can't slip in before we're listening.
            emitAll(relay.messages.onSubscription {
                relay.subscribe(subId, buildJsonObject {
                    putJsonArray("kinds") { add(JsonPrimitive(kind)) }
                    putJsonArray("authors") { add(JsonPrimitive(uri.walletPubkey)) }
                    putJsonArray("#p") { add(JsonPrimitive(keys.pubkey)) }
                    // Live only: missed payments come from list_transactions catch-up, not a replay of stored events.
                    put("since", System.currentTimeMillis() / 1000 - 60)
                })
            }
            .onEach { if (it is Relay.Msg.Closed && it.subId == subId) throw RelayException("The relay closed the subscription") }
            // Closed by the relay: it's gone already, and a collector that started over may hold a new one by this id.
            .onCompletion { if (it !is RelayException) relay.unsubscribe(subId) })
        }
            .filterIsInstance<Relay.Msg.Event>()
            .mapNotNull { msg ->
                if (msg.subId != subId || msg.event.pubkey != uri.walletPubkey) return@mapNotNull null
                runCatching {
                    val plain = decrypt(msg.event.content, if (msg.event.kind == 23197) Enc.NIP44 else Enc.NIP04)
                    json.decodeFromString(NotificationEnvelope.serializer(), plain)
                        .takeIf { it.type == "payment_received" || it.type == "payment_sent" }
                        ?.let { NwcNotification(it.type, it.notification) }
                }.getOrNull()?.also {
                    Trail.add("nwc", "notify ${it.type} kind=${msg.event.kind} ev=${msg.event.id.take(8)} hash=${it.tx.paymentHash.take(8)}")
                }
            }
            .flowOn(Dispatchers.Default)
    }

    /**
     * One NIP-47 round trip, recorded in the [Trail] by method, outcome and duration (balance polls only when slow).
     * A payment may take a while to route; anything else a live wallet answers in seconds, so one that stays silent
     * (offline, or no longer knows this connection) fails while the user is still looking at the spinner.
     */
    suspend fun requestRaw(method: String, params: JsonObject, timeoutMs: Long = Wallet.defaultTimeout(method)): JsonElement {
        val started = System.currentTimeMillis()
        // Child of the current screen's transaction (Diagnostics.screen), if one is open: op + method only.
        val span = Sentry.getSpan()?.startChild("nwc.request", method)
        return try {
            send(method, params, timeoutMs).also {
                span?.finish(SpanStatus.OK)
                val ms = System.currentTimeMillis() - started
                Perf.nwc(method, ms, "ok")
                if (method != "get_balance" || ms > 5_000) Trail.add("nwc", "$method ok ${ms}ms")
            }
        } catch (e: Exception) {
            // A cancelled caller isn't a wallet failure; a timeout is.
            val cancelled = e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException
            span?.finish(if (cancelled) SpanStatus.CANCELLED else SpanStatus.INTERNAL_ERROR)
            Perf.nwc(method, System.currentTimeMillis() - started, if (cancelled) "cancelled" else ((e as? NwcException)?.code ?: e.javaClass.simpleName))
            if (cancelled) throw e
            Trail.add("nwc", "$method failed ${(e as? NwcException)?.code ?: e.javaClass.simpleName} ${System.currentTimeMillis() - started}ms", error = true)
            throw e
        }
    }

    // Signing, NIP-44/04 and JSON are CPU work; callers sit on the main scope, mid screen transition.
    private suspend fun send(method: String, params: JsonObject, timeoutMs: Long): JsonElement = withContext(Dispatchers.Default) {
        val enc = encryption()
        val body = buildJsonObject { put("method", method); put("params", params) }.toString()
        val tags = buildList {
            add(listOf("p", uri.walletPubkey))
            if (enc == Enc.NIP44) add(listOf("encryption", "nip44_v2"))
        }
        val request = NostrEvent.sign(keys, 23194, encrypt(body, enc), tags)
        val subId = "rsp-" + request.id.take(12)
        kotlinx.coroutines.coroutineScope {
            val response = async(start = CoroutineStart.UNDISPATCHED) {
                relay.messages.filterIsInstance<Relay.Msg.Event>()
                    .first { it.subId == subId && it.event.pubkey == uri.walletPubkey && it.event.tag("e") == request.id }
            }
            var publish: Job? = null
            try {
                relay.subscribe(subId, buildJsonObject {
                    putJsonArray("kinds") { add(JsonPrimitive(23195)) }
                    putJsonArray("authors") { add(JsonPrimitive(uri.walletPubkey)) }
                    putJsonArray("#e") { add(JsonPrimitive(request.id)) }
                })
                // The answer is what counts: once the request is out, a relay that never sends its OK may still have passed
                // it on. A rejection (or never reaching the relay) fails the request through the scope.
                val written = CompletableDeferred<Unit>()
                var confirmed = false
                publish = launch {
                    try { relay.publish(request, okTimeoutMs) { written.complete(Unit) }; confirmed = true } catch (_: RelayNoOkException) { Trail.add("nwc", "no OK from the relay", error = true) }
                }
                written.await()
                val ev = withTimeoutOrNull(timeoutMs) { response.await() }?.event
                    ?: run {
                        if (!confirmed) throw RelayNoOkException() // the relay's silence, not (known to be) the wallet's
                        // A wallet that ignores us may be one we're speaking the wrong encryption to: ask again next time.
                        encryptionCache.remove(uri.walletPubkey)
                        prefs?.setNwcEncryption(uri.walletPubkey, null)
                        throw NwcException("TIMEOUT", "The wallet did not answer in time")
                    }
                val reply = json.decodeFromString(Response.serializer(), decrypt(ev.content, null))
                reply.error?.let { throw NwcException(it.code, it.message) }
                reply.result ?: JsonNull
            } finally {
                publish?.cancel()
                response.cancel()
                relay.unsubscribe(subId)
            }
        }
    }

    /**
     * Reads the wallet's kind-13194 info event: nip44 when it advertises `nip44_v2`, else nip04. Only an answer is
     * cached (the event, or the relay's EOSE without one). No answer (relay down or flapping) guesses nip04 for this
     * request only: cached, that guess would talk nip04 to a nip44-only wallet for the rest of the process, and every
     * request to it would go unanswered. What the event says also outlives the process ([prefs]).
     */
    private suspend fun encryption(): Enc = infoLock.withLock {
        encryptionCache[uri.walletPubkey]?.let { return it }
        prefs?.nwcEncryption(uri.walletPubkey)?.let { saved -> Enc.entries.find { it.name == saved } }?.let { encryptionCache[uri.walletPubkey] = it; return it }
        val subId = "info-" + randomBytes(6).toHex()
        val msg = kotlinx.coroutines.coroutineScope {
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                relay.messages.first { (it is Relay.Msg.Event && it.subId == subId) || (it is Relay.Msg.Eose && it.subId == subId) }
            }
            relay.subscribe(subId, buildJsonObject {
                putJsonArray("kinds") { add(JsonPrimitive(13194)) }
                putJsonArray("authors") { add(JsonPrimitive(uri.walletPubkey)) }
                put("limit", 1)
            })
            try {
                withTimeoutOrNull(infoTimeoutMs) { first.await() }
            } finally {
                // Also when a wallet switch cancels us mid-wait: a leaked sub would be replayed forever.
                first.cancel()
                relay.unsubscribe(subId)
            }
        } ?: return Enc.NIP04.also { Trail.add("nwc", "info lookup unanswered, nip04 for now", error = true) }
        val tag = (msg as? Relay.Msg.Event)?.event?.tag("encryption")
        (if (tag != null && tag.split(' ').contains("nip44_v2")) Enc.NIP44 else Enc.NIP04).also {
            encryptionCache[uri.walletPubkey] = it
            // A relay without the event isn't the wallet's word: ask again in the next process.
            if (msg is Relay.Msg.Event) prefs?.setNwcEncryption(uri.walletPubkey, it.name)
        }
    }

    private fun encrypt(plain: String, enc: Enc) =
        if (enc == Enc.NIP44) Nip44.encrypt(plain, conversationKey) else Nip04.encrypt(plain, nip04Secret)

    /** NIP-04 payloads carry `?iv=`; anything else is NIP-44. */
    private fun decrypt(content: String, hint: Enc?): String {
        val enc = hint ?: if (content.contains("?iv=")) Enc.NIP04 else Enc.NIP44
        return if (enc == Enc.NIP44) Nip44.decrypt(content, conversationKey) else Nip04.decrypt(content, nip04Secret)
    }

    companion object {
        /** Per wallet pubkey: switching back to a wallet skips its kind-13194 lookup. */
        private val encryptionCache = java.util.concurrent.ConcurrentHashMap<String, Enc>()
        private val infoLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
        /** Where the negotiated encryption is kept between processes; set once by AppContainer. */
        @Volatile internal var prefs: Prefs? = null
        /** Tests: as a new process would start. */
        internal fun forgetEncryptions() = encryptionCache.clear()
        val json = io.lawallet.wallet.core.apiJson
    }

    @Serializable private data class Response(@SerialName("result_type") val resultType: String? = null, val error: NwcError? = null, val result: JsonElement? = null)
    @Serializable private data class NwcError(val code: String = "INTERNAL", val message: String = "Wallet error")
    @Serializable private data class NotificationEnvelope(@SerialName("notification_type") val type: String, val notification: NwcTransaction)
}

@Serializable
data class PayResult(val preimage: String = "", @SerialName("fees_paid") val feesPaid: Long? = null)

@Serializable
data class NwcTransaction(
    val type: String = "incoming",
    val state: String? = null,
    val invoice: String? = null,
    val description: String? = null,
    @SerialName("payment_hash") val paymentHash: String = "",
    val preimage: String? = null,
    val amount: Long = 0,
    @SerialName("fees_paid") val feesPaid: Long? = null,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("settled_at") val settledAt: Long? = null,
    @SerialName("expires_at") val expiresAt: Long? = null,
) {
    /** By its state; wallets that send none say so with the settlement time. */
    val settled get() = state == "settled" || (state == null && (settledAt ?: 0) > 0)
    val failed get() = state == "failed"
}

data class NwcNotification(val type: String, val tx: NwcTransaction)

class NwcException(val code: String, message: String) : Exception(message)
