package io.lawallet.wallet.testing

import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * An Electrum server on localhost, as far as the wallets use one: the transactions in [txs] (at [heights], or in the
 * mempool), broadcasts, and silent payments like Frigate (an answer, then notifications with what's [reported]).
 */
class FakeElectrumServer {
    private val server = ServerSocket(0)
    val url get() = "tcp://127.0.0.1:${server.localPort}"
    val calls = CopyOnWriteArrayList<String>()
    val txs = ConcurrentHashMap<String, RawTx>()
    val heights = ConcurrentHashMap<String, Int>()
    val reported = CopyOnWriteArrayList<Triple<String, Int, String>>()
    val subscribed = CopyOnWriteArrayList<String>()
    val broadcast = CopyOnWriteArrayList<RawTx>()
    /** The tip's height and header (80 bytes, hex). */
    @Volatile var tip = 800_100
    @Volatile var header = "00".repeat(68) + "80f1ae66" + "00".repeat(8)
    /** Methods answered with an error. */
    val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Runs before a call is answered (its method and first parameter): a test can hold it, or drop the connection by throwing. */
    @Volatile var before: (method: String, param: String?) -> Unit = { _, _ -> }
    /** Take the next broadcast, but close the connection instead of answering. */
    @Volatile var dropBroadcastAnswer = false
    @Volatile private var out: PrintWriter? = null

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                val w = PrintWriter(s.getOutputStream(), true)
                thread(isDaemon = true) {
                    runCatching {
                        s.getInputStream().bufferedReader().forEachLine { line ->
                            val msg = Json.parseToJsonElement(line)
                            (if (msg is JsonArray) msg.map { it.jsonObject } else listOf(msg.jsonObject)).forEach { answer(it, w, s) }
                        }
                    }
                    runCatching { s.close() }
                }
            }
        }
    }

    /** A chain that is only its genesis block (BDK checks it), with [mempool]: what a BDK wallet needs to sync. */
    fun genesis(vararg mempool: RawTx) {
        tip = 0
        header = "01000000" + "00".repeat(32) + "3ba3edfd7a7b12b27ac72c3e67768f617fc81bc3888a51323a9fb8aa4b1e5e4a29ab5f49ffff001d1dac2b7c"
        mempool.forEach { txs[it.txid] = it }
    }

    /** Notifies a scripthash's new [status], to the app's own socket (not BDK's, which doesn't subscribe). */
    fun push(hash: String, status: String) { out?.println("""{"jsonrpc":"2.0","method":"blockchain.scripthash.subscribe","params":["$hash","$status"]}""") }

    private fun history(hash: String) = txs.values.filter { t ->
        t.outputs.any { Descriptors.scripthash(it.script) == hash } ||
            t.inputs.any { i -> txs[i.txid]?.outputs?.getOrNull(i.vout)?.let { Descriptors.scripthash(it.script) } == hash }
    }

    /** (confirmed, unconfirmed) sats. */
    private fun balance(hash: String): Pair<Long, Long> {
        val spent = txs.values.flatMap { t -> t.inputs.map { "${it.txid}:${it.vout}" } }.toSet()
        val coins = txs.values.flatMap { t -> t.outputs.mapIndexedNotNull { i, o -> (t.txid to o.value).takeIf { Descriptors.scripthash(o.script) == hash && "${t.txid}:$i" !in spent } } }
        return coins.partition { (heights[it.first] ?: 0) > 0 }.let { (c, u) -> c.sumOf { it.second } to u.sumOf { it.second } }
    }

    private fun answer(req: JsonObject, w: PrintWriter, s: Socket) {
        val id = req["id"]!!
        require(req["jsonrpc"]?.jsonPrimitive?.content == "2.0") { "Frigate refuses requests without jsonrpc" }
        val method = req["method"]!!.jsonPrimitive.content
        val params = (req["params"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.content ?: it.toString() } // BDK's version range is an array
        calls += "$method ${params.joinToString(" ")}".trim()
        before(method, params.firstOrNull())
        if (method in failing) { w.println("""{"jsonrpc":"2.0","id":$id,"error":{"code":1,"message":"refused"}}"""); return }
        val result = when (method) {
            "server.version" -> """["Frigate 1.6.1","1.4"]"""
            "blockchain.headers.subscribe" -> """{"height":$tip,"hex":"$header"}"""
            "server.ping" -> "null"
            "blockchain.estimatefee" -> "0.00002"
            "blockchain.silentpayments.subscribe" -> {
                out = w
                val keys = SilentPayment.Keys(params[0].hexToBytes(), params[1].hexToBytes(), null, Chain.MAINNET)
                val sub = """{"address":"${keys.address()}","labels":[0],"start_height":${params[2]}}"""
                w.println("""{"jsonrpc":"2.0","id":$id,"result":$sub}""")
                val history = reported.joinToString(",") { (txid, h, t) -> """{"height":$h,"tx_hash":"$txid","tweak_key":"$t"}""" }
                // As the real one does: the notifications carry an "id" too (that of an earlier request).
                w.println("""{"jsonrpc":"2.0","method":"blockchain.silentpayments.subscribe","params":[$sub,0.5,[$history]],"id":1}""")
                w.println("""{"jsonrpc":"2.0","method":"blockchain.silentpayments.subscribe","params":[$sub,1.0,[]],"id":1}""")
                return
            }
            "blockchain.transaction.get" -> txs[params[0]]?.let { "\"" + it.serialize().toHex() + "\"" }
            "blockchain.block.header" -> "\"$header\""
            "blockchain.block.headers" -> """{"count":1,"hex":"$header","max":2016}"""
            "blockchain.scripthash.subscribe" -> { out = w; subscribed += params[0]; "\"s0\"" }
            "blockchain.scripthash.get_history" -> history(params[0]).joinToString(",", "[", "]") { """{"tx_hash":"${it.txid}","height":${heights[it.txid] ?: 0},"fee":200}""" }
            "blockchain.scripthash.get_balance" -> balance(params[0]).let { (c, u) -> """{"confirmed":$c,"unconfirmed":$u}""" }
            "blockchain.transaction.broadcast" -> {
                val t = RawTx.parse(params[0].hexToBytes())
                // Already there: refused, as many nodes do (BDK broadcasts again by itself after a dropped connection).
                if (txs.putIfAbsent(t.txid, t) != null) { w.println("""{"jsonrpc":"2.0","id":$id,"error":{"code":1,"message":"already known"}}"""); return }
                // A replacement takes the place of what it conflicts with.
                txs.values.removeIf { o -> o.txid != t.txid && o.inputs.any { i -> t.inputs.any { it.txid == i.txid && it.vout == i.vout } } }
                broadcast += t
                if (dropBroadcastAnswer) { dropBroadcastAnswer = false; s.close(); return }
                "\"${t.txid}\""
            }
            else -> null
        }
        w.println(if (result == null) """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}""" else """{"jsonrpc":"2.0","id":$id,"result":$result}""")
    }

    fun close() = server.close()
}
