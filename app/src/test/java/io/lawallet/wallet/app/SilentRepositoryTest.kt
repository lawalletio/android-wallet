package io.lawallet.wallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.Taproot
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.PrintWriter
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A silent payment wallet against a fake Frigate: the server reports a payment with its tweak, the wallet finds its
 * coin in it, follows it by scripthash, and spends it (signed key path, change to its own change label).
 */
@RunWith(AndroidJUnit4::class)
class SilentRepositoryTest {
    // BIP-352's "Simple send: two inputs": this recipient, the tweak of that payment and the output it pays us.
    private val scan = "0f694e068028a717f8af6b9411f9a133dd3565258714cc226594b34db90c1f2c".hexToBytes()
    private val spend = "9d6ad855ce3417ef84e836892e5a56392bfba05fa5d97ccea30e266f540e08b3".hexToBytes()
    private val keys = SilentPayment.Keys(scan, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(spend)), spend, Chain.MAINNET)
    private val tweak = "024ac253c216532e961988e2a8ce266a447c894c781e52ef6cee902361db960004"
    private val ours = SilentPayment.script("3e9fce73d4e77a4809908e3c3a2e54ee147b9312dc5044a193d1fc85de46e3c1".hexToBytes())
    private val funding = RawTx(2, listOf(RawTx.In("aa".repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(50_000, ours), RawTx.Out(9_000, "0014".hexToBytes() + ByteArray(20))), 0)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val frigate = FakeFrigate()
    private val states = ConcurrentHashMap<String, OnchainState>()
    private val received = CopyOnWriteArrayList<OnchainTx>()

    @After fun stop() { scope.cancel(); frigate.close() }

    private fun repo(store: OnchainStore) = SilentRepository(
        File(context.filesDir, "onchain").apply { mkdirs() }, store, scope,
        setState = { id, f -> states.compute(id) { _, s -> f(s ?: OnchainState()) } },
        setBalance = { id, b -> states.compute(id) { _, s -> (s ?: OnchainState()).copy(balance = b) } },
        received = { _, tx -> received += tx }, confirmed = { _, _ -> }, paidSp = { null },
        keysOf = { keys },
    )

    private suspend fun until(what: String, check: () -> Boolean) = runCatching { withTimeout(10_000) { while (!check()) delay(20) } }
        .getOrElse { throw AssertionError("$what: state=${states.values.firstOrNull()} calls=${frigate.calls}") }

    @Test fun findsAPaymentAndSpendsIt() = runBlocking {
        val store = OnchainStore(context).apply { setFrigate(Chain.MAINNET, "tcp://127.0.0.1:${frigate.port}") }
        frigate.txs[funding.txid] = funding
        frigate.reported += Triple(funding.txid, 0, tweak)
        val w = store.add(OnchainWallet(name = "Silent", script = ScriptType.SILENT, watch = WatchKind.SILENT, source = keys.export(), birthday = 800_000))
        val repo = repo(store)
        repo.load(w)
        repo.start()

        // The server scans with the scan key and spend public key only, from the wallet's birthday.
        until("subscribed") { frigate.calls.any { it.startsWith("blockchain.silentpayments.subscribe") } }
        assertEquals("blockchain.silentpayments.subscribe ${scan.toHex()} ${keys.spendPub.toHex()} 800000", frigate.calls.first { it.startsWith("blockchain.silentpayments") })
        until("payment found") { states[w.id]?.balance?.total == 50_000L }
        val tx = states.getValue(w.id).txs.single()
        assertTrue(tx.pending)
        assertEquals(keys.address(), states.getValue(w.id).receive)

        // Its coin is followed by scripthash: confirmed, from its history.
        until("coin watched") { Descriptors.scripthash(ours) in frigate.subscribed }
        frigate.heights[funding.txid] = 800_010
        frigate.push(Descriptors.scripthash(ours), "confirmed")
        until("confirmed") { states[w.id]?.balance?.confirmed == 50_000L }

        // Spend 20,000 sats at 2 sat/vB: one input, the payment and change (142 vB).
        val draft = repo.draft(w, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", 20_000, 2.0)
        assertEquals(20_000L, draft.amount)
        assertEquals(284L, draft.fee)
        val txid = repo.send(w, draft)
        val sent = frigate.broadcast.single()
        assertEquals(txid, sent.txid)
        // Signed with the coin's own key (spend key + its tweak), over BIP-341's key-path hash.
        val sig = sent.inputs.single().witness.single()
        assertTrue(Secp256k1.verifySchnorr(sig, Taproot.sighash(sent, 0, listOf(RawTx.Out(50_000, ours))), Taproot.key(ours)!!))
        // The change is ours, found from our own inputs: the balance is what's left at once.
        until("change") { states[w.id]?.balance?.total == 29_716L }
        val send = states.getValue(w.id).txs.first { !it.incoming }
        assertEquals(-20_284L, send.delta)
        assertEquals(284L, send.fee)
        assertEquals(20_000L, send.paid)
        assertTrue(send.rbf)

        // A faster fee replaces it: the same coin, less change.
        val bump = repo.bump(w, txid, 5.0)
        assertEquals(txid, bump.replaces)
        assertEquals(20_000L, bump.amount)
        assertEquals(710L, bump.fee)
        Unit
    }

    @Test fun aWalletWithoutAServerSaysSo() = runBlocking {
        val store = OnchainStore(context).apply { setFrigate(Chain.SIGNET, null) }
        val signet = SilentPayment.Keys(scan, keys.spendPub, null, Chain.SIGNET)
        val w = store.add(OnchainWallet(name = "Test", script = ScriptType.SILENT, watch = WatchKind.SILENT, source = signet.export(), chain = Chain.SIGNET))
        SilentRepository(File(context.filesDir, "onchain"), store, scope, { id, f -> states.compute(id) { _, s -> f(s ?: OnchainState()) } }, { _, _ -> }, { _, _ -> }, { _, _ -> }, { null }).load(w)
        assertEquals(SilentRepository.NO_SERVER, states.getValue(w.id).error)
        assertEquals(signet.address(), states.getValue(w.id).receive)
    }

    /** Frigate, as far as a wallet uses it: silent payments subscribe (answer, then one notification), and plain Electrum. */
    private class FakeFrigate {
        private val server = ServerSocket(0)
        val port get() = server.localPort
        val calls = CopyOnWriteArrayList<String>()
        val txs = ConcurrentHashMap<String, RawTx>()
        val heights = ConcurrentHashMap<String, Int>()
        val reported = CopyOnWriteArrayList<Triple<String, Int, String>>()
        val subscribed = CopyOnWriteArrayList<String>()
        val broadcast = CopyOnWriteArrayList<RawTx>()
        @Volatile private var out: PrintWriter? = null

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    val w = PrintWriter(s.getOutputStream(), true).also { out = it }
                    thread(isDaemon = true) {
                        runCatching {
                            s.getInputStream().bufferedReader().forEachLine { line ->
                                val msg = Json.parseToJsonElement(line)
                                val list = if (msg is kotlinx.serialization.json.JsonArray) msg.map { it.jsonObject } else listOf(msg.jsonObject)
                                list.forEach { answer(it, w) }
                            }
                        }
                    }
                }
            }
        }

        fun push(hash: String, status: String) = synchronized(this) {
            out?.println("""{"jsonrpc":"2.0","method":"blockchain.scripthash.subscribe","params":["$hash","$status"]}""")
        }

        private fun answer(req: JsonObject, w: PrintWriter) = synchronized(this) {
            val id = req["id"]!!
            require(req["jsonrpc"]?.jsonPrimitive?.content == "2.0") { "Frigate refuses requests without jsonrpc" }
            val method = req["method"]!!.jsonPrimitive.content
            val params = req["params"]!!.jsonArray.map { it.jsonPrimitive.content }
            calls += "$method ${params.joinToString(" ")}".trim()
            val result = when (method) {
                "server.version" -> """["Frigate 1.6.1","1.4"]"""
                "blockchain.headers.subscribe" -> """{"height":800100,"hex":"00"}"""
                "server.ping" -> "null"
                "blockchain.silentpayments.subscribe" -> {
                    val keys = SilentPayment.Keys(params[0].hexToBytes(), params[1].hexToBytes(), null, Chain.MAINNET)
                    val sub = """{"address":"${keys.address()}","labels":[0],"start_height":${params[2]}}"""
                    w.println("""{"jsonrpc":"2.0","id":$id,"result":$sub}""")
                    val history = reported.joinToString(",") { (txid, h, t) -> """{"height":$h,"tx_hash":"$txid","tweak_key":"$t"}""" }
                    // As the real one does: the notification carries an "id" too (that of an earlier request).
                    w.println("""{"jsonrpc":"2.0","method":"blockchain.silentpayments.subscribe","params":[$sub,1.0,[$history]],"id":1}""")
                    return@synchronized
                }
                "blockchain.transaction.get" -> "\"" + txs.getValue(params[0]).serialize().toHex() + "\""
                "blockchain.block.header" -> "\"" + "00".repeat(68) + "80f1ae66" + "00".repeat(8) + "\""
                "blockchain.scripthash.subscribe" -> { subscribed += params[0]; "\"s0\"" }
                "blockchain.scripthash.get_history" -> "[" + txs.keys.filter { txid -> txs.getValue(txid).let { t -> t.outputs.any { Descriptors.scripthash(it.script) == params[0] } || t.inputs.any { i -> txs[i.txid]?.outputs?.getOrNull(i.vout)?.let { Descriptors.scripthash(it.script) } == params[0] } } }
                    .joinToString(",") { """{"tx_hash":"$it","height":${heights[it] ?: 0}}""" } + "]"
                "blockchain.transaction.broadcast" -> RawTx.parse(params[0].hexToBytes()).let { t -> broadcast += t; txs[t.txid] = t; "\"${t.txid}\"" }
                else -> { w.println("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}"""); return@synchronized }
            }
            w.println("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        fun close() = server.close()
    }
}
