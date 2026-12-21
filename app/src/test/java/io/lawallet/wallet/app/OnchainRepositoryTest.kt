package io.lawallet.wallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.testing.FakeAndroidKeyStore
import io.lawallet.wallet.testing.FakeElectrumServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.bitcoindevkit.Address
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The onchain wallets' engine (BDK, and single watched addresses) against a fake Electrum server. */
@RunWith(AndroidJUnit4::class)
class OnchainRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>().also { FakeAndroidKeyStore.install() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = FakeElectrumServer()
    private val store = OnchainStore(context).apply { setElectrum(Chain.MAINNET, server.url) }
    private val words = List(11) { "abandon" } + "about"
    /** The phrase's first address, and a coin paid to it. */
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val script = Address(address, Chain.MAINNET.bdk).scriptPubkey().toBytes()
    private val parent = RawTx(2, listOf(RawTx.In("aa".repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(100_200, byteArrayOf(0x51))), 0)
    private val funding = RawTx(2, listOf(RawTx.In(parent.txid, 0, 0xffffffffL)), listOf(RawTx.Out(100_000, script)), 0)
    private val held = CountDownLatch(1)

    @After fun stop() { held.countDown(); scope.cancel(); server.close() }

    private lateinit var shown: OnchainRepository
    private fun repo() = OnchainRepository(context, store, scope, OkHttpClient()).also { shown = it; it.start() }
    private fun watched() = store.add(OnchainWallet(name = "Watched", watch = WatchKind.ADDRESS, source = address))

    /** The phrase's wallet, on a chain that is only its genesis block (BDK checks it), funded in the mempool. */
    private fun seed(): OnchainWallet {
        server.tip = 0
        server.header = "01000000" + "00".repeat(32) + "3ba3edfd7a7b12b27ac72c3e67768f617fc81bc3888a51323a9fb8aa4b1e5e4a29ab5f49ffff001d1dac2b7c"
        listOf(parent, funding).forEach { server.txs[it.txid] = it } // BDK also reads what a transaction spends
        return store.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), words.joinToString(" "))
    }

    private suspend fun until(what: String, check: () -> Boolean) = runCatching { withTimeout(10_000) { while (!check()) delay(20) } }
        .getOrElse { throw AssertionError("$what: states=${shown.states.value.values} calls=${server.calls.map { it.take(60) }.filter { "scripthash.subscribe" !in it }.takeLast(20)}") }

    private fun histories() = server.calls.count { it.startsWith("blockchain.scripthash.get_history") }

    // regression: 1947290 fix(onchain): sync again when a wallet changes while it's syncing
    // The change was noted, but a sync was already running: nothing read it until the next one, whenever that was.
    @Test fun regression_1947290_aChangeDuringASyncIsSyncedAfterIt() = runBlocking {
        server.txs[funding.txid] = funding
        val reading = CountDownLatch(1)
        server.before = { method, _ -> if (method == "blockchain.scripthash.get_history") { reading.countDown(); held.await(10, TimeUnit.SECONDS) } }
        val w = watched()
        val repo = repo()
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        server.push(Descriptors.scripthash(script), "s1")
        delay(800) // past the debounce
        server.before = { _, _ -> }
        held.countDown()
        until("synced again") { histories() >= 2 && repo.state(w.id)?.syncing == false }
    }

    // regression: 1947290 fix(onchain): sync again when a wallet changes while it's syncing
    // A payment to a look-ahead address asks for a full scan; the scan under way cleared that request as it ended.
    @Test fun regression_1947290_aFullScanAskedForDuringAScanStillRuns() = runBlocking {
        val scanning = CountDownLatch(1)
        server.before = { method, _ -> if (method == "blockchain.scripthash.get_history") { scanning.countDown(); held.await(10, TimeUnit.SECONDS) } }
        val w = seed()
        val repo = repo()
        assertTrue(scanning.await(10, TimeUnit.SECONDS))
        val ahead = Descriptors.scripthash(Address("bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g", Chain.MAINNET.bdk).scriptPubkey().toBytes()) // its second address
        server.push(ahead, "s1")
        delay(800)
        server.before = { _, _ -> }
        held.countDown()
        // A full scan asks for 20 addresses past the last used one on both chains; a plain sync only for the revealed ones.
        until("two full scans") { histories() >= 80 && repo.state(w.id)?.syncing == false }
    }

    // regression: 595acec fix(onchain): look a transaction up before reporting its broadcast failed
    // The server took the transaction and the connection dropped before its answer: the send was reported as failed.
    @Test fun regression_595acec_aBroadcastWhoseAnswerIsLostIsSent() = runBlocking {
        val w = seed()
        val repo = repo()
        until("funded") { repo.state(w.id)?.balance?.total == 100_000L }
        val draft = repo.draft(w.id, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 30_000, 2.0)
        server.dropBroadcastAnswer = true
        val sent = repo.send(draft) as SendOutcome.Sent
        assertEquals(server.broadcast.first().txid, sent.txid)
        assertTrue(repo.state(w.id)!!.txs.any { it.txid == sent.txid && it.pending })
    }

    // The other side of 595acec: refused, and the server doesn't have it either.
    @Test fun aRefusedBroadcastIsAnError() = runBlocking {
        val w = seed()
        val repo = repo()
        until("funded") { repo.state(w.id)?.balance?.total == 100_000L }
        val draft = repo.draft(w.id, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 30_000, 2.0)
        server.failing += "blockchain.transaction.broadcast"
        assertTrue(runCatching { repo.send(draft) }.isFailure)
        assertTrue(repo.state(w.id)!!.txs.none { !it.incoming })
    }

    // regression: e7cc309 fix(onchain): date a watched address's transactions by their block
    // Every transaction of a watched address was dated when it was last synced.
    @Test fun regression_e7cc309_aWatchedAddressDatesItsTransactionsByTheirBlock() = runBlocking {
        server.txs[funding.txid] = funding
        server.heights[funding.txid] = 800_000
        val w = watched()
        val repo = repo()
        until("synced") { repo.state(w.id)?.txs?.size == 1 }
        assertEquals(0x66aef180L * 1000, repo.state(w.id)!!.txs.single().time)
    }

    // regression: dc3ea42 fix(onchain): offer a retry when fee rates can't be loaded instead of the minimum
    // An unreachable server read as "no estimate", so a payment went out at 1 sat/vB.
    @Test fun regression_dc3ea42_feesFailWhenTheServerCannotBeReached() = runBlocking {
        val repo = repo()
        assertEquals(Fees(2.0, 2.0, 2.0), repo.fees(Chain.MAINNET))
        server.failing += "blockchain.estimatefee"
        assertEquals(Fees(1.0, 1.0, 1.0), repo.fees(Chain.MAINNET)) // it answers, without an estimate
        server.before = { method, _ -> if (method == "blockchain.estimatefee") throw IOException("dropped") }
        assertTrue(runCatching { repo.fees(Chain.MAINNET) }.exceptionOrNull() is IOException)
    }
}
