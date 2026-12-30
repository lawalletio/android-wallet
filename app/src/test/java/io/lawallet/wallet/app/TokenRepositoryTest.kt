package io.lawallet.wallet.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.token.Status
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.testing.FakeAndroidKeyStore
import io.lawallet.wallet.testing.FakeTokenChain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class TokenRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val chain = FakeTokenChain(TokenNetwork.TRON)
    private lateinit var store: TokenStore
    private lateinit var repo: TokenRepository
    private lateinit var w: TokenWallet

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        store = TokenStore(context)
        repo = TokenRepository(context, store, scope, OkHttpClient()).apply { chainFactory = { _, _, _ -> chain } }
        // The private key 1: any valid key signs for the fake.
        w = store.add(TokenWallet(name = "T", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY"), TokenStore.KEY + "00".repeat(31) + "01")
    }

    @After fun tearDown() { scope.cancel() }

    private fun incoming(id: String, micro: Long) = TokenTx(id, micro, "TXYZ", System.currentTimeMillis())

    @Test fun notifiesOnlyWhatArrivesAfterTheFirstSync() = runBlocking {
        val received = CopyOnWriteArrayList<TokenTx>()
        val toppedUp = CopyOnWriteArrayList<BigInteger>()
        scope.launch(Dispatchers.Unconfined) { repo.received.collect { received += it.second } }
        scope.launch(Dispatchers.Unconfined) { repo.toppedUp.collect { toppedUp += it.second } }
        chain.txs += incoming("old", 5_000_000)
        chain.native = BigInteger.valueOf(10_000_000)
        repo.refresh(w.id)
        // What was already there isn't news.
        assertEquals(0, received.size)
        assertEquals(0, toppedUp.size)
        assertEquals(1, repo.state(w.id).transfersLeft)

        chain.txs += incoming("new", 1_000_000)
        chain.native = BigInteger.valueOf(30_000_000)
        repo.refresh(w.id)
        assertEquals(listOf("new"), received.map { it.txid })
        assertEquals(listOf(BigInteger.valueOf(20_000_000)), toppedUp)
        assertEquals(4, repo.state(w.id).transfersLeft)
        // The fake (like plain EVM RPC) doesn't list top-ups: the rise shows in the activity, and isn't "USDT received".
        val topUp = repo.state(w.id).txs.single { it.topUp }
        assertEquals("20000000", topUp.native)
        assertTrue(topUp.inferred)
    }

    @Test fun inBackgroundOnlyAChangedBalanceReadsTheActivity() = runBlocking {
        var lookups = 0
        chain.duringHistory = { lookups++ }
        repo.refresh(w.id)
        repo.background = true
        repo.refresh(w.id)
        assertEquals(1, lookups)
        assertTrue(!repo.state(w.id).syncing)
        chain.txs += incoming("new", 1_000_000)
        chain.usdt += 1_000_000
        repo.refresh(w.id)
        assertEquals(2, lookups)
        assertEquals("new", repo.state(w.id).txs.single().txid)
    }

    @Test fun comingBackToTheFrontSyncsAtOnce() {
        var lookups = 0
        chain.duringHistory = { lookups++ }
        // Synced already: a wallet that isn't gets a sync of its own when it's added, on top of the poll's.
        runBlocking { repo.refresh(w.id) }
        repo.start()
        eventually { lookups == 2 }
        repo.background = true
        repo.start()
        eventually { lookups == 3 }
        repo.stop()
    }

    /** The fee coin stays until the USDT is gone for good: a sweep that stops can be picked up where it was. */
    @Test fun aSweepStopsWithoutTheFeeCoinLeavingAndGoesOn() {
        chain.usdt = 9_000_000
        chain.native = BigInteger.valueOf(1_000)
        runBlocking { repo.refresh(w.id) }
        fun ended() = eventually { repo.sweeps.value[w.id]?.running == false }
        repo.sweep(w.id, "to"); ended()
        assertEquals(TokenException.Reason.NO_FEE, (repo.sweeps.value[w.id]!!.error as TokenException).reason)
        assertEquals(0, chain.sent.size)

        // The network refuses the transfer: the coin that would pay for another try stays.
        chain.native = BigInteger.valueOf(20_000_000)
        chain.status = Status(TxState.FAILED)
        repo.sweep(w.id, "to"); ended()
        assertEquals(TokenException.Reason.REJECTED, (repo.sweeps.value[w.id]!!.error as TokenException).reason)
        assertEquals(listOf(9_000_000L), chain.sent.map { it.amount })

        // Again, with some more arriving while it is confirmed: that goes too, and only then the coin.
        chain.usdt = 9_000_000
        chain.status = Status(TxState.CONFIRMED)
        var late = 500_000L
        chain.duringSend = { if (chain.sent.size == 1) { chain.usdt += late; late = 0 } }
        repo.sweep(w.id, "to"); repo.sweep(w.id, "elsewhere"); ended()
        assertEquals(listOf(9_000_000L, 500_000L, 0L), chain.sent.drop(1).map { it.amount })
        assertEquals(setOf("to"), chain.sent.map { it.to }.toSet())
        assertEquals(listOf(Sweep.Step.DONE, 9_500_000L, BigInteger.ZERO), repo.sweeps.value[w.id]!!.let { listOf(it.step, it.usdt, chain.native) })
        repo.endSweep(w.id)
        assertTrue(repo.sweeps.value.isEmpty())
    }

    @Test fun aNetworksClientIsKeptUntilItsNodeChanges() {
        var made = 0
        repo.chainFactory = { _, _, _ -> made++; chain }
        repeat(3) { repo.chain(TokenNetwork.TRON) }
        assertEquals(1, made)
        store.setRpc(TokenNetwork.TRON, "https://node.example")
        repo.chain(TokenNetwork.TRON)
        assertEquals(2, made)
    }

    @Test fun aSendShowsPendingThenSettles() = runBlocking {
        chain.usdt = 10_000_000
        chain.native = BigInteger.valueOf(10_000_000)
        repo.refresh(w.id)
        val q = repo.quote(w.id, "TXYZ", 4_000_000)
        assertTrue(q.enough)
        val txid = repo.send(w.id, q)
        assertEquals(TxState.PENDING, repo.state(w.id).txs.first { it.txid == txid }.state)

        repo.refresh(w.id)
        val tx = repo.state(w.id).txs.first { it.txid == txid }
        assertEquals(TxState.CONFIRMED, tx.state)
        assertEquals(-4_000_000L, tx.amount)
        assertEquals(6_000_000L, repo.state(w.id).usdt)
    }

    // regression: adee36d fix(usdt): keep a transfer whose broadcast got no answer as pending instead of failed
    // A refresh already asking the network when a transfer went out wrote back the activity from before it.
    @Test fun regression_adee36d_aTransferSentDuringARefreshStays() = runBlocking {
        chain.usdt = 10_000_000
        chain.native = BigInteger.valueOf(10_000_000)
        repo.refresh(w.id)
        var txid = ""
        chain.duringHistory = { chain.duringHistory = {}; txid = repo.send(w.id, repo.quote(w.id, "TXYZ", 4_000_000)) }
        repo.refresh(w.id)
        assertEquals(TxState.PENDING, repo.state(w.id).txs.single { it.txid == txid }.state)
    }

    // regression: adee36d fix(usdt): keep a transfer whose broadcast got no answer as pending instead of failed
    // A transfer the network never took stayed pending forever.
    @Test fun regression_adee36d_aTransferThatNeverLandsFails() = runBlocking {
        chain.usdt = 10_000_000
        chain.native = BigInteger.valueOf(10_000_000)
        chain.status = io.lawallet.wallet.core.token.Status(TxState.PENDING)
        chain.lost = true
        repo.refresh(w.id)
        val txid = repo.send(w.id, repo.quote(w.id, "TXYZ", 4_000_000))
        repo.refresh(w.id)
        assertEquals(TxState.PENDING, repo.state(w.id).txs.single().state) // just sent: too soon to tell

        // The app opened again, six minutes later.
        val cache = context.getSharedPreferences("tokens-cache", Context.MODE_PRIVATE)
        val saved = cache.getString("state:${w.id}", null)!!
        cache.edit().putString("state:${w.id}", saved.replace(Regex("\"time\":\\d+"), "\"time\":${System.currentTimeMillis() - 360_000}")).commit()
        val later = TokenRepository(context, store, scope, OkHttpClient()).apply { chainFactory = { _, _, _ -> chain } }
        later.refresh(w.id)
        val tx = later.state(w.id).txs.single { it.txid == txid }
        assertEquals(TxState.FAILED, tx.state)
        assertEquals(null, tx.fee) // nothing was charged
    }

    // regression: adee36d fix(usdt): keep a transfer whose broadcast got no answer as pending instead of failed
    // A fee-coin withdrawal left no trace: one that got no answer looked like nothing had happened.
    @Test fun regression_adee36d_aFeeCoinWithdrawalIsListed() = runBlocking {
        chain.native = BigInteger.valueOf(10_000_000)
        repo.refresh(w.id)
        val txid = repo.send(w.id, repo.quoteNative(w.id, "TXYZ", BigInteger.valueOf(4_000_000)))
        val tx = repo.state(w.id).txs.single { it.txid == txid }
        assertEquals("-4000000", tx.native)
        assertEquals(TxState.PENDING, tx.state)
        assertTrue(!tx.topUp && !tx.incoming)
        repo.refresh(w.id)
        assertEquals(TxState.CONFIRMED, repo.state(w.id).txs.single { it.txid == txid }.state)
    }
}
