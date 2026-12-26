package io.lawallet.wallet.core

import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.Nip04
import io.lawallet.wallet.core.nostr.Nip44
import io.lawallet.wallet.core.nostr.NostrEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.CopyOnWriteArrayList

/** A relay + NIP-47 wallet service in one, for tests. Holds a msat balance and pays/creates invoices. */
class FakeNwcWallet(private val nip44: Boolean) : WebSocketListener() {
    val server = MockWebServer()
    val walletKeys = Keys.generate()
    val clientKeys = Keys.generate()
    var balanceMsat = 21_000_000L
    /** False: the relay never answers the kind-13194 info lookup (no event, no EOSE), like one that's flapping. */
    @Volatile var answerInfo = true
    /** How many times the info event was asked for. */
    val infoLookups = java.util.concurrent.atomic.AtomicInteger()
    /** Null: make_invoice answers with a fixed string (the same QR in every screenshot); set: a real invoice, for this much more than it was asked. */
    @Volatile var invoiceExtraMsat: Long? = null
    /** What the relay says to a published event: OK true or false; null: nothing at all (the event still gets through). */
    @Volatile var relayOk: Boolean? = true
    /** pay_invoice pays, then answers with this error code: the client can't tell. */
    @Volatile var payError: String? = null
    /** get_balance answers with an error once something has been paid. */
    @Volatile var hideBalanceAfterPaying = false
    /** The provider removed the wallet: get_balance only answers with an error. */
    @Volatile var gone = false
    /** Its payments, newest first, served a page at a time; null: two old ones, whatever is asked. */
    @Volatile var history: List<JsonObject>? = null
    /** How lookup_invoice describes a payment: a NIP-47 state, or null for [lookupError]. */
    @Volatile var lookupState: String? = "settled"
    /** The payment hash a paid invoice is recorded under: a fixed one, unless a test needs the invoice's own. */
    @Volatile var paidHash: (invoice: String) -> String = { "paid-hash" }
    /** What a paid invoice takes from the balance: 1,000 sats, unless a session somebody watches needs the invoice's own. */
    @Volatile var paidMsat: (invoice: String) -> Long = { 1_000_000 }
    /** What list_transactions answers, the newest first. */
    val ledger = CopyOnWriteArrayList(listOf(tx("incoming", 1000, "h1"), tx("outgoing", 2000, "h2")))
    @Volatile var lookupError = "NOT_FOUND"
    /** Every invoice pay_invoice was asked to pay, in order. */
    val payRequests = CopyOnWriteArrayList<String>()
    /** True: pay_invoice pays, but its answers wait for [releasePayments]. */
    @Volatile var holdPayments = false
    val heldPayments = CopyOnWriteArrayList<() -> Unit>()
    fun releasePayments() { holdPayments = false; heldPayments.toList().also { heldPayments.clear() }.forEach { it() } }
    val requests = CopyOnWriteArrayList<String>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val subs = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()

    val connectionString: String
        get() = "nostr+walletconnect://${walletKeys.pubkey}?relay=${server.url("/").toString().replace("http", "ws")}&secret=${clientKeys.secretHex}&lud16=me%40lawallet.io"

    fun start(): FakeNwcWallet {
        repeat(8) { server.enqueue(MockResponse().withWebSocketUpgrade(this)) }
        server.start()
        return this
    }

    fun dropConnections() { sockets.forEach { it.close(1012, "restart") }; sockets.clear() }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { sockets.remove(webSocket); webSocket.close(1000, null) }

    override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket; opened++ }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val msg = NostrEvent.json.parseToJsonElement(text).jsonArray
        when (msg[0].jsonPrimitive.content) {
            "REQ" -> {
                val subId = msg[1].jsonPrimitive.content
                val filter = msg[2].jsonObject
                subs[subId] = filter
                // Like a relay: a reply published before this REQ arrived is served from storage.
                filter["#e"]?.jsonArray?.forEach { e -> replies[e.jsonPrimitive.content]?.let { send(webSocket, subId, it) } }
                if (filter["kinds"]!!.jsonArray.any { it.jsonPrimitive.int == 13194 }) infoLookups.incrementAndGet()
                if (answerInfo && filter["kinds"]!!.jsonArray.any { it.jsonPrimitive.int == 13194 }) {
                    val tags = if (nip44) listOf(listOf("encryption", "nip44_v2 nip04")) else emptyList()
                    send(webSocket, subId, NostrEvent.sign(walletKeys, 13194, "pay_invoice get_balance make_invoice lookup_invoice list_transactions notifications", tags))
                    webSocket.send("""["EOSE","$subId"]""")
                }
            }
            "CLOSE" -> subs.remove(msg[1].jsonPrimitive.content)
            "EVENT" -> {
                val ev = NostrEvent.json.decodeFromJsonElement(NostrEvent.serializer(), msg[1])
                relayOk?.let { webSocket.send("""["OK","${ev.id}",$it,"${if (it) "" else "blocked: no"}"]""") }
                if (relayOk != false && ev.kind == 23194) handleRequest(webSocket, ev)
            }
        }
    }

    private fun decrypt(content: String) = if (content.contains("?iv=")) Nip04.decrypt(content, walletKeys, clientKeys.pubkey) else Nip44.decrypt(content, walletKeys, clientKeys.pubkey)
    private fun encrypt(plain: String) = if (nip44) Nip44.encrypt(plain, walletKeys, clientKeys.pubkey) else Nip04.encrypt(plain, walletKeys, clientKeys.pubkey)

    /** Synchronized: each connection reads on its own thread, and a real wallet doesn't read a balance mid-payment. */
    @Synchronized private fun handleRequest(ws: WebSocket, ev: NostrEvent) {
        // A real wallet can't read the wrong encryption and just stays silent.
        if (nip44 != (ev.tag("encryption") == "nip44_v2")) { requests += "wrong-encryption"; return }
        val req = NostrEvent.json.parseToJsonElement(decrypt(ev.content)).jsonObject
        val method = req["method"]!!.jsonPrimitive.content
        val params = req["params"]!!.jsonObject
        requests += method
        var error = "INSUFFICIENT_BALANCE"
        val result: JsonObject? = when (method) {
            "get_balance" -> if (gone || hideBalanceAfterPaying && payRequests.isNotEmpty()) null else buildJsonObject { put("balance", balanceMsat) }.also { balancesAnswered += balanceMsat / 1000 }
            "make_invoice" -> params["amount"]!!.jsonPrimitive.long.let { msat ->
                val invoice = invoiceExtraMsat?.let { io.lawallet.wallet.testing.FakeInstance.invoice((msat + it) / 1000) }
                tx("incoming", msat, "hash-make").let { tx -> if (invoice == null) tx else JsonObject(tx + ("invoice" to JsonPrimitive(invoice))) }
            }
            "lookup_invoice" -> lookupState.let { state ->
                if (state == null) { error = lookupError; null }
                else JsonObject(tx("incoming", 5000, params["payment_hash"]!!.jsonPrimitive.content, settled = state == "settled") + ("state" to JsonPrimitive(state)) +
                    // Paid from here: a settled payment comes with its preimage, as NIP-47 says.
                    if (state == "settled" && payRequests.isNotEmpty()) mapOf("preimage" to JsonPrimitive("ff".repeat(32))) else emptyMap())
            }
            "list_transactions" -> buildJsonObject {
                val span = (params["from"]?.jsonPrimitive?.long ?: 0)..(params["until"]?.jsonPrimitive?.long ?: Long.MAX_VALUE)
                val limit = params["limit"]?.jsonPrimitive?.long?.toInt() ?: Int.MAX_VALUE
                put("transactions", JsonArray(history?.filter { it["created_at"]!!.jsonPrimitive.long in span }?.take(limit) ?: ledger.toList()))
            }
            "pay_invoice" -> params["invoice"]!!.jsonPrimitive.content.let { invoice -> invoice to paidMsat(invoice) }.let { (invoice, msat) -> if (balanceMsat < msat) null else {
                balanceMsat -= msat
                payRequests += invoice
                notify(tx("outgoing", msat, paidHash(invoice)), "payment_sent")
                if (payError != null) { error = payError!!; null } else buildJsonObject { put("preimage", "ff".repeat(32)); put("fees_paid", 1000) }
            } }
            else -> null
        }
        val body = if (result != null) buildJsonObject { put("result_type", method); put("result", result) }
        else buildJsonObject { put("result_type", method); put("error", buildJsonObject { put("code", error); put("message", if (error == "INSUFFICIENT_BALANCE") "Not enough sats" else error) }) }
        val reply = NostrEvent.sign(walletKeys, 23195, encrypt(body.toString()), listOf(listOf("p", clientKeys.pubkey), listOf("e", ev.id)))
        val publish = { publishReply(ev.id, reply) }
        if (method == "get_balance" && holdBalance || method == "list_transactions" && holdActivity) heldBalances += publish
        else if (method == "pay_invoice" && holdPayments) heldPayments += publish
        else publish()
    }

    /** Replies by request id: the client's REQ for one can arrive after it (a relay holds REQs back while it connects or is at its cap). */
    private val replies = java.util.concurrent.ConcurrentHashMap<String, NostrEvent>()

    private fun publishReply(requestId: String, reply: NostrEvent) {
        replies[requestId] = reply
        subs.filter { (_, f) -> f["#e"]?.jsonArray?.any { it.jsonPrimitive.content == requestId } == true }.keys
            .forEach { id -> sockets.forEach { send(it, id, reply) } }
    }

    /** For a failing test's message: the relay's subscriptions and the replies it has published. */
    fun state() = "subs=${subs.keys} replies=${replies.size} held=${heldBalances.size} sockets=${sockets.size} opened=$opened balancesAnswered=$balancesAnswered"
    private val balancesAnswered = CopyOnWriteArrayList<Long>()
    @Volatile private var opened = 0

    /** True: get_balance answers (with the balance at the time it was asked) wait for [releaseBalances], like a slow wallet. */
    @Volatile var holdBalance = false
    /** The same for list_transactions; [releaseBalances] sends those too. */
    @Volatile var holdActivity = false
    val heldBalances = CopyOnWriteArrayList<() -> Unit>()
    fun releaseBalances() { heldBalances.toList().also { heldBalances.clear() }.forEach { it() } }

    /** The relay has a live subscription for [kind] (a REQ the client sent may not have been read yet). */
    fun subscribedTo(kind: Int) = subs.values.any { f -> f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == kind } == true }

    /** The relay ends every subscription for [kind], as one that restarts its service or errors does. */
    fun closeSubs(kind: Int) = subs.filter { (_, f) -> f["kinds"]?.jsonArray?.any { it.jsonPrimitive.int == kind } == true }.keys.forEach { id ->
        subs.remove(id)
        sockets.forEach { it.send("""["CLOSED","$id","error: shutting down idle subscription"]""") }
    }

    fun notify(tx: JsonObject, type: String = "payment_received") {
        val kind = if (nip44) 23197 else 23196
        val body = buildJsonObject { put("notification_type", type); put("notification", tx) }.toString()
        val ev = NostrEvent.sign(walletKeys, kind, encrypt(body), listOf(listOf("p", clientKeys.pubkey)))
        subs.filter { (_, f) -> f["kinds"]!!.jsonArray.any { it.jsonPrimitive.int == kind } }.keys.forEach { id -> sockets.forEach { send(it, id, ev) } }
    }

    private fun send(ws: WebSocket, subId: String, ev: NostrEvent) {
        ws.send(JsonArray(listOf(JsonPrimitive("EVENT"), JsonPrimitive(subId), NostrEvent.json.parseToJsonElement(ev.toJson()))).toString())
    }

    companion object {
        fun tx(type: String, msat: Long, hash: String, settled: Boolean = false) = buildJsonObject {
            put("type", type); put("amount", msat); put("payment_hash", hash); put("invoice", "lnbc1fake"); put("description", "test")
            put("created_at", 1_700_000_000); if (settled) put("settled_at", 1_700_000_100)
        }
    }
}
