package io.lawallet.wallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.Electrum
import io.lawallet.wallet.core.btc.P2mr
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ShrincsBackup
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.shrincs.shrincsKeygen
import org.shrincs.shrincsVerify
import java.io.PrintWriter
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * A SHRINCSnet quantum-resistant wallet against a fake Electrum server: a coin at its `tb1z…` address is spent through
 * the PQC leaf, with the counter recorded before signing (stateful), or statelessly when this phone doesn't know the
 * key's state.
 */
@RunWith(AndroidJUnit4::class)
class ShrincsRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = FakeElectrum()
    private val electrum = Electrum("tcp://127.0.0.1:${server.port}", scope, allowTcp = true).also { it.start() }
    private val counters = ShrincsRepository.Counters(context.getSharedPreferences("shrincs-test-${System.nanoTime()}", Context.MODE_PRIVATE))
    private val words = List(11) { "abandon" } + "about"
    private val seeds = P2mr.seeds(words, null)
    private val keys = shrincsKeygen(seeds.shrincs, P2mr.DEPTH.toUByte())
    private val tree = seeds.tree(keys.publicKey, P2mr.Kind.HASHCOVER)
    private val store = OnchainStore(context)
    private val repo = ShrincsRepository(counters, store, { electrum }) { ShrincsRepository.Signer(tree, keys.secretKey) }
    private val pay = "0014751e76e8199196d454941c45d1b3a323f1433bd6".hexToBytes()

    @After fun stop() { scope.cancel(); server.close() }

    private fun funded(vararg values: Long) { values.forEachIndexed { i, v -> server.coins += Triple("%064x".format(i + 1), v, 100) } }

    @Test fun aFreshWalletSpendsThroughItsShrincsLeafWithTheFirstCounter() = runBlocking {
        val w = repo.fromPhrase("Quantum", words, null, fresh = true, P2mr.Kind.HASHCOVER)
        assertEquals(tree.address(Chain.SHRINCSNET), w.address)
        assertTrue(w.address!!.startsWith("tb1z"))
        assertEquals(65, repo.signaturesLeft(w))
        funded(100_000)
        val draft = repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 2.0)
        assertEquals(30_000, draft.amount)
        val txid = repo.send(w, draft)
        val tx = server.broadcast.single()
        assertEquals(tx.txid, txid)
        // Witness (HashCover): SHRINCS signature (stateful, counter 0: 548 bytes, SIGHASH_DEFAULT: no hash type byte), the
        // `<shrincs> OP_CHECKSHRINCS` 0xc0 leaf, the control block.
        val (sig, script, control) = tx.inputs[0].witness
        assertEquals(548, sig.size)
        assertArrayEquals(tree.spend.script, script)
        assertArrayEquals(tree.control, control)
        val prevouts = listOf(RawTx.Out(100_000, tree.script))
        assertTrue(shrincsVerify(P2mr.sighash(tx, 0, prevouts, tree), sig, "bitcoin/tapscript".toByteArray(), tree.shrincs))
        // The counter moved on before anything else could sign with it; change came back to the same address.
        assertEquals(1L, counters.next(tree.shrincs))
        assertEquals(64, repo.signaturesLeft(w))
        assertEquals(listOf(30_000L), tx.outputs.filter { it.script.contentEquals(pay) }.map { it.value })
        val change = tx.outputs.single { it.script.contentEquals(tree.script) }.value
        assertEquals(draft.fee, 100_000 - 30_000 - change)
        // The fee paid for the size the transaction really is.
        assertEquals(kotlin.math.ceil(tx.vsize * 2.0).toLong(), draft.fee)
        // Not replaceable: a replacement would need new counters.
        assertTrue(tx.inputs.all { it.sequence == 0xfffffffeL })
    }

    @Test fun aRestoredKeySignsStatelesslyOnly() = runBlocking {
        val w = repo.fromPhrase("Restored", words, null, fresh = false, P2mr.Kind.HASHCOVER)
        assertNull(repo.signaturesLeft(w))
        funded(50_000)
        val draft = repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", null, 1.0)
        repo.send(w, draft)
        val tx = server.broadcast.single()
        assertEquals(5777, tx.inputs[0].witness[0].size)
        assertEquals(1, tx.outputs.size) // everything, no change
        assertEquals(kotlin.math.ceil(tx.vsize * 1.0).toLong(), draft.fee)
        assertNull(counters.next(tree.shrincs))
    }

    @Test fun anExhaustedKeyFallsBackToStatelessSignatures() {
        counters.register(tree.shrincs)
        repeat(65) { assertEquals(it.toLong(), counters.reserve(tree.shrincs)) }
        assertNull(counters.reserve(tree.shrincs))
        assertEquals(65L, counters.next(tree.shrincs))
        // Registering again never resets it.
        counters.register(tree.shrincs)
        assertEquals(65L, counters.next(tree.shrincs))
    }

    @Test fun twoInputsTakeTwoCounters() = runBlocking {
        val w = repo.fromPhrase("Quantum", words, null, fresh = true, P2mr.Kind.HASHCOVER)
        funded(20_000, 15_000)
        repo.send(w, repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 1.0))
        val tx = server.broadcast.single()
        assertEquals(listOf(548, 564), tx.inputs.map { it.witness[0].size }.sorted())
        assertEquals(2L, counters.next(tree.shrincs))
    }

    @Test fun aDraftPricedAtAnEarlierCounterIsNeverSigned() = runBlocking {
        val w = repo.fromPhrase("Quantum", words, null, fresh = true, P2mr.Kind.HASHCOVER)
        funded(100_000)
        val draft = repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 1.0)
        counters.reserve(tree.shrincs) // another send took counter 0 meanwhile: this draft's fee is now short
        val e = runCatching { repo.send(w, draft) }.exceptionOrNull()
        assertEquals(OnchainException.Reason.NOT_READY, (e as OnchainException).reason)
        assertEquals(1L, counters.next(tree.shrincs)) // nothing signed, nothing burnt
        assertTrue(server.broadcast.isEmpty())
        // Drafted again, it's priced (and signed) at counter 1: 548 + 16 bytes.
        repo.send(w, repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 1.0))
        assertEquals(564, server.broadcast.single().inputs[0].witness[0].size)
    }

    @Test fun aWaystoneWalletSpendsThroughItsPqcLeafWithSighashAll() = runBlocking {
        val waystone = seeds.tree(keys.publicKey, P2mr.Kind.WAYSTONE)
        val repo = ShrincsRepository(counters, store, { electrum }) { ShrincsRepository.Signer(waystone, keys.secretKey) }
        val w = repo.fromPhrase("Waystone", words, null, fresh = true, P2mr.Kind.WAYSTONE)
        assertEquals(waystone.address(Chain.SHRINCSNET), w.address)
        assertNotEquals(tree.address(Chain.SHRINCSNET), w.address)
        server.script = waystone.script
        funded(100_000)
        val draft = repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 2.0)
        repo.send(w, draft)
        val tx = server.broadcast.single()
        // SHRINCS signature ‖ SIGHASH_ALL (mandatory in 0xc2), the typed-key 0xc2 leaf, control block 0xc3 ‖ the ECC leaf's hash.
        val (sig, script, control) = tx.inputs[0].witness
        assertEquals(549, sig.size)
        assertEquals(P2mr.SIGHASH_ALL, sig.last().toInt())
        assertArrayEquals(waystone.spend.script, script)
        assertEquals(0xc3, control[0].toInt() and 0xff)
        assertTrue(shrincsVerify(P2mr.sighash(tx, 0, listOf(RawTx.Out(100_000, waystone.script)), waystone), sig.copyOf(548), ByteArray(0), waystone.shrincs))
        assertEquals(kotlin.math.ceil(tx.vsize * 2.0).toLong(), draft.fee)
    }

    // regression: 595acec fix(onchain): look a transaction up before reporting its broadcast failed
    // The server took the transaction and the connection dropped before its answer: the send was reported as failed.
    @Test fun regression_595acec_aBroadcastWhoseAnswerIsLostIsSent() = runBlocking {
        val w = repo.fromPhrase("Quantum", words, null, fresh = true, P2mr.Kind.HASHCOVER)
        funded(100_000)
        val draft = repo.draft(w, "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx", 30_000, 1.0)
        server.dropBroadcastAnswer = true
        val txid = repo.send(w, draft)
        assertEquals(server.broadcast.single().txid, txid)
    }

    @Test fun aBackupWithOddFieldsIsNotOne() {
        assertNull(ShrincsBackup.parse("""{"format":"shrincsnet-wallet-backup","address":{"x":1},"descriptor":"d","shrincs_pubkey":"p"}"""))
    }

    @Test fun importsAWebWalletBackupAndRejectsAWrongPassphrase() {
        val seed = ByteArray(48).also(SecureRandom()::nextBytes)
        val pk = shrincsKeygen(seed, 8u).publicKey
        val p521 = "02".repeat(66)
        val descriptor = "mr({pk_mr(shrincs(${pk.toHex()})),pk_mr(p521($p521))})"
        val address = P2mr.fromDescriptor(descriptor)!!.address(Chain.SHRINCSNET)
        val backup = ShrincsBackup.parse(webBackup(address, descriptor, pk.toHex(), """{"kind":"pqc","shrincs_seed":"${seed.toHex()}","structure":"0008","p521_secret":"${"11".repeat(66)}"}""", "hunter2"))!!
        assertTrue(backup.supported)
        assertNull(backup.open("wrong"))
        val secrets = backup.open("hunter2")!!
        val (w, secret) = repo.fromWeb("Web", backup, secrets)!!
        assertEquals(address, w.address)
        assertEquals(descriptor, w.source)
        assertTrue(secret.startsWith(OnchainStore.KEY + "shrincs:"))
        // Its signing state is unknown here: stateless.
        assertNull(repo.signaturesLeft(w))
        // A backup whose keys aren't its own is refused.
        val other = ShrincsBackup.parse(webBackup(address, descriptor, pk.toHex(), """{"kind":"pqc","shrincs_seed":"${"00".repeat(48)}","structure":"0008","p521_secret":""}""", "x"))!!
        assertNull(repo.fromWeb("Web", other, other.open("x")!!))
    }

    /** What wallet.shrincsnet.com's store.js writes (PBKDF2-SHA256 → AES-256-GCM), fewer rounds to keep the test quick. */
    private fun webBackup(address: String, descriptor: String, pk: String, secrets: String, pass: String): String {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val key = P2mr.pbkdf2("HmacSHA256", pass.toByteArray(), salt, 1000)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); doFinal(secrets.toByteArray()) }
        val b64 = Base64.getEncoder()
        return """{"format":"shrincsnet-wallet-backup","version":1,"network":"shrincsnet-signet","kind":"pqc","structure":"0008","address":"$address",
            "descriptor":"$descriptor","shrincs_pubkey":"$pk","kdf":{"name":"PBKDF2","hash":"SHA-256","iterations":1000,"salt":"${b64.encodeToString(salt)}"},
            "cipher":{"name":"AES-GCM","iv":"${b64.encodeToString(iv)}"},"ciphertext":"${b64.encodeToString(ct)}"}"""
    }

    /** Electrum, as far as a P2MR send goes: our coins (txid, value, height) by scripthash, and broadcasts. */
    private inner class FakeElectrum {
        private val socket = ServerSocket(0)
        val port get() = socket.localPort
        val coins = CopyOnWriteArrayList<Triple<String, Long, Int>>()
        val broadcast = CopyOnWriteArrayList<RawTx>()
        /** Take a broadcast, but close the connection instead of answering. */
        @Volatile var dropBroadcastAnswer = false
        /** The output script whose coins these are. */
        @Volatile var script: ByteArray? = null

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    val w = PrintWriter(s.getOutputStream(), true)
                    thread(isDaemon = true) {
                        runCatching {
                            s.getInputStream().bufferedReader().forEachLine { line ->
                                val msg = Json.parseToJsonElement(line)
                                (if (msg is kotlinx.serialization.json.JsonArray) msg.map { it.jsonObject } else listOf(msg.jsonObject)).forEach { answer(it, w) }
                            }
                        }
                    }
                }
            }
        }

        private fun answer(req: JsonObject, w: PrintWriter) = synchronized(this) {
            val id = req["id"]!!
            val params = req["params"]!!.jsonArray.map { it.jsonPrimitive.content }
            val result = when (req["method"]!!.jsonPrimitive.content) {
                "server.version" -> """["electrs 0.10","1.4"]"""
                "blockchain.headers.subscribe" -> """{"height":2500,"hex":"00"}"""
                "server.ping" -> "null"
                "blockchain.scripthash.listunspent" -> if (params[0] != Descriptors.scripthash(script ?: tree.script)) "[]"
                    else coins.joinToString(",", "[", "]") { (txid, v, h) -> """{"tx_hash":"$txid","tx_pos":0,"value":$v,"height":$h}""" }
                "blockchain.transaction.broadcast" -> RawTx.parse(params[0].hexToBytes()).let { t -> broadcast += t; if (dropBroadcastAnswer) { w.close(); return@synchronized }; "\"${t.txid}\"" }
                "blockchain.transaction.get" -> broadcast.firstOrNull { it.txid == params[0] }?.let { "\"${it.serialize().toHex()}\"" } ?: "null"
                else -> { w.println("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}"""); return@synchronized }
            }
            w.println("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
        }

        fun close() = socket.close()
    }
}
