package io.lawallet.wallet.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.WatchKind
import fr.acinq.secp256k1.Secp256k1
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** The phrase's wallet, funded in the mempool. */
    private fun seed(): OnchainWallet {
        server.genesis(parent, funding) // BDK also reads what a transaction spends
        return store.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), words.joinToString(" "))
    }

    private suspend fun until(what: String, poke: suspend () -> Unit = {}, check: () -> Boolean) = runCatching { withTimeout(10_000) { while (!check()) { delay(20); poke() } } }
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

    // regression: c62c6b5 fix(onchain): try a failed sync again instead of waiting for the wallet to change
    // The server refused the first scan of a wallet nobody has paid yet: no status change would ever come for it.
    @Test fun regression_c62c6b5_aFailedSyncIsTriedAgain() = runBlocking {
        server.genesis()
        server.failing += "blockchain.scripthash.get_history"
        val w = store.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), words.joinToString(" "))
        val repo = repo()
        until("failed") { repo.state(w.id)?.error != null }
        server.failing.clear()
        until("synced") { repo.state(w.id)?.let { it.balance?.total == 0L && it.error == null && !it.syncing } == true }
    }

    // regression: 04c2363 fix(onchain): give each wallet its own connection, with a timeout
    // Every wallet on a chain shared one BDK connection: two syncs at once could leave one waiting forever.
    @Test fun regression_04c2363_aWalletSyncsWhileAnotherWaitsForItsAnswer() = runBlocking {
        val scanning = CountDownLatch(1)
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        // Only the first wallet's connection stops answering.
        server.before = { method, _ -> if (method == "blockchain.scripthash.get_history" && first.getAndSet(false)) { scanning.countDown(); held.await(30, TimeUnit.SECONDS) } }
        val w = seed()
        val repo = repo()
        assertTrue(scanning.await(10, TimeUnit.SECONDS))
        val keys = Descriptors.fromPhrase(words, null, ScriptType.P2WPKH, Chain.MAINNET)
        val cold = store.add(OnchainWallet(name = "Cold", script = ScriptType.P2WPKH, watch = WatchKind.DESCRIPTOR, source = keys.external, descriptors = keys))
        until("the other wallet synced") { repo.state(cold.id)?.balance?.total == 100_000L }
        assertTrue(repo.state(w.id)!!.syncing)
    }

    // regression: 04c2363 fix(onchain): give each wallet its own connection, with a timeout
    // A server that stopped answering held the wallet's sync, and any send after it, until the app was restarted.
    @Test fun regression_04c2363_aServerThatStopsAnsweringIsGivenUpOnAndTriedAgain() = runBlocking {
        server.before = { method, _ -> if (method == "blockchain.scripthash.get_history") held.await(30, TimeUnit.SECONDS) }
        val w = seed()
        val repo = OnchainRepository(context, store, scope, OkHttpClient(), answerSeconds = 1u).also { shown = it; it.start() }
        until("gave up") { repo.state(w.id)?.let { it.error != null && !it.syncing } == true }
        server.before = { _, _ -> }
        held.countDown()
        until("synced") { repo.state(w.id)?.let { it.balance?.total == 100_000L && it.error == null } == true }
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

    private val to = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    private fun scriptOf(address: String) = Address(address, Chain.MAINNET.bdk).scriptPubkey().toBytes()
    private fun RawTx.paid(address: String) = outputs.filter { it.script.contentEquals(scriptOf(address)) }.sumOf { it.value }
    private fun reasonOf(r: Result<*>) = (r.exceptionOrNull() as? OnchainException)?.reason

    /** The phrase's wallet, synced and with its 100,000 sats. */
    private suspend fun funded(): Pair<OnchainWallet, OnchainRepository> {
        val w = seed()
        val repo = repo()
        until("funded") { repo.state(w.id)?.balance?.total == 100_000L }
        return w to repo
    }

    @Test fun aSendPaysTheRecipientWhatWasAskedAndKeepsTheChange() = runBlocking {
        val (w, repo) = funded()
        val draft = repo.draft(w.id, to, 30_000, 2.0)
        assertEquals(30_000L, draft.amount)
        val outcome = repo.send(draft)
        val tx = server.broadcast.single()
        assertEquals(SendOutcome.Sent(tx.txid), outcome)
        assertEquals(30_000L, tx.paid(to))
        assertEquals(100_000L, tx.outputs.sumOf { it.value } + draft.fee)
        // The change came back: all that left is the payment and its fee.
        assertEquals(70_000L - draft.fee, repo.state(w.id)!!.balance!!.total)
        val sent = repo.state(w.id)!!.txs.single { !it.incoming }
        assertEquals(listOf(30_000L, draft.fee, to), listOf(sent.amount, sent.fee, sent.counterpart))
    }

    @Test fun maxSendsEverythingLessTheFee() = runBlocking {
        val (w, repo) = funded()
        val draft = repo.draft(w.id, to, null, 2.0)
        assertEquals(100_000L, draft.amount + draft.fee)
        repo.send(draft)
        val out = server.broadcast.single().outputs.single()
        assertEquals(draft.amount, out.value)
        assertArrayEquals(scriptOf(to), out.script)
        assertEquals(0L, repo.state(w.id)!!.balance!!.total)
    }

    @Test fun aDraftThatCannotBePaidSaysWhy() = runBlocking {
        val (w, repo) = funded()
        assertEquals(OnchainException.Reason.NO_FUNDS, reasonOf(runCatching { repo.draft(w.id, to, 100_000, 2.0) })) // nothing left for the fee
        assertEquals(OnchainException.Reason.DUST, reasonOf(runCatching { repo.draft(w.id, to, 100, 2.0) }))
        assertEquals(OnchainException.Reason.NOT_READY, reasonOf(runCatching { repo.draft("gone", to, 1_000, 2.0) }))
        val watched = watched()
        until("watched") { repo.state(watched.id)?.balance?.total == 100_000L }
        assertEquals(OnchainException.Reason.NO_KEY, reasonOf(runCatching { repo.draft(watched.id, to, 1_000, 2.0) }))
        assertTrue(server.broadcast.isEmpty())
    }

    @Test fun aSpeedUpPaysTheSameAgainFromTheSameCoin() = runBlocking {
        val (w, repo) = funded()
        val first = repo.send(repo.draft(w.id, to, 30_000, 2.0)) as SendOutcome.Sent
        assertEquals(OnchainException.Reason.FEE_TOO_LOW, reasonOf(runCatching { repo.bump(w.id, first.txid, 1.0) }))
        val bump = repo.bump(w.id, first.txid, 10.0)
        assertEquals(listOf(to, 30_000L, first.txid), listOf(bump.address, bump.amount, bump.replaces))
        val second = repo.send(bump) as SendOutcome.Sent
        val (a, b) = server.broadcast
        assertEquals(second.txid, b.txid)
        assertEquals(30_000L, b.paid(to))
        assertEquals(a.inputs.map { it.txid to it.vout }, b.inputs.map { it.txid to it.vout })
        // One payment left, not two.
        assertEquals(listOf(second.txid), repo.state(w.id)!!.txs.filter { !it.incoming }.map { it.txid })
        assertEquals(70_000L - bump.fee, repo.state(w.id)!!.balance!!.total)
    }

    // Two of three: this phone holds one key, another phone the second.
    @Test fun aVaultPaysOnlyOnceEnoughSignaturesAreIn() = runBlocking {
        val zoo = List(11) { "zoo" } + "wrong"
        val keys = listOf(words, zoo, "legal winner thank year wave sausage worth useful legal winner thank yellow".split(" "))
            .map { Descriptors.cosigner(it, null, Chain.MAINNET) }
        val vault = Descriptors.multisig(2, keys, Chain.MAINNET)
        server.genesis(parent, RawTx(2, listOf(RawTx.In(parent.txid, 0, 0xffffffffL)), listOf(RawTx.Out(100_000, scriptOf(Descriptors.address(vault.external, 0, Chain.MAINNET)))), 0))
        val mine = store.add(OnchainWallet(name = "Mine", script = ScriptType.P2WPKH, words = 12), words.joinToString(" "))
        val theirs = store.add(OnchainWallet(name = "Theirs", script = ScriptType.P2WPKH, words = 12), zoo.joinToString(" "))
        fun vaultOf(signer: String?) = store.add(OnchainWallet(name = "Vault", watch = WatchKind.MULTISIG, source = vault.external, descriptors = vault, signer = signer))
        val here = vaultOf(mine.id)
        val there = vaultOf(theirs.id)
        val repo = repo()
        until("funded") { repo.state(here.id)?.balance?.total == 100_000L && repo.state(there.id)?.balance?.total == 100_000L }

        val draft = repo.draft(here.id, to, 30_000, 2.0)
        val one = (repo.send(draft) as SendOutcome.NeedsSignatures).psbt
        assertEquals(PsbtStatus(1, 2, draft.fee, listOf(to to 30_000L)), repo.status(here.id, one))
        assertEquals(OnchainException.Reason.NO_KEY, reasonOf(runCatching { repo.broadcast(here.id, one) }))
        assertTrue(server.broadcast.isEmpty())

        val both = repo.combine(one, repo.sign(there.id, draft.psbt))
        assertTrue(repo.status(here.id, both).complete)
        val txid = repo.broadcast(here.id, both)
        assertEquals(txid, server.broadcast.single().txid)
        assertEquals(30_000L, server.broadcast.single().paid(to))
        // Another transaction's signatures don't mix in.
        assertEquals(OnchainException.Reason.WRONG_WALLET, reasonOf(runCatching { repo.combine(one, repo.draft(there.id, to, 20_000, 2.0).psbt) }))
    }

    @Test fun aWatchOnlyWalletNeverSigns() = runBlocking {
        val keys = Descriptors.fromPhrase(words, null, ScriptType.P2WPKH, Chain.MAINNET)
        server.genesis(parent, funding)
        val cold = store.add(OnchainWallet(name = "Cold", watch = WatchKind.DESCRIPTOR, source = keys.external))
        val repo = repo()
        until("funded") { repo.state(cold.id)?.balance?.total == 100_000L }
        val draft = repo.draft(cold.id, to, 30_000, 2.0)
        assertEquals(SendOutcome.NeedsSignatures(draft.psbt), repo.send(draft))
        assertEquals(draft.psbt, repo.sign(cold.id, draft.psbt))
        assertEquals(0, repo.status(cold.id, draft.psbt).signed)
        assertTrue(server.broadcast.isEmpty())
    }

    // The receiver is asked first; whatever goes wrong there, what was agreed on goes out, once.
    @Test fun aPayjoinNobodyAnswersSendsTheOriginalOnce() = runBlocking {
        val (w, repo) = funded()
        val draft = repo.draft(w.id, to, 30_000, 2.0)
        var sent: SendOutcome.Sent? = null
        repo.startPayjoin(draft, "https://receiver.invalid/pj") { sent = it }
        until("finished") { repo.payjoinRun.value?.finished == true && sent != null }
        val run = repo.payjoinRun.value!!
        assertEquals(null, run.error)
        assertEquals(SendOutcome.Sent(server.broadcast.single().txid, payjoin = false), sent)
        assertEquals(30_000L, server.broadcast.single().paid(to))
        assertEquals(listOf(false, server.broadcast.single().txid), listOf(run.joined, run.txid))
    }

    @Test fun aPayjoinThatCannotBroadcastEndsInAnError() = runBlocking {
        val (w, repo) = funded()
        server.failing += "blockchain.transaction.broadcast"
        repo.startPayjoin(repo.draft(w.id, to, 30_000, 2.0), "https://receiver.invalid/pj") { throw AssertionError("nothing was sent") }
        until("finished") { repo.payjoinRun.value?.finished == true }
        assertTrue(repo.payjoinRun.value!!.error != null)
        assertTrue(repo.state(w.id)!!.txs.none { !it.incoming })
    }

    @Test fun onlyAWalletThatSignsAloneCanPayjoin() {
        val repo = repo()
        val seed = OnchainWallet(name = "a", script = ScriptType.P2WPKH, words = 12)
        val sp = SilentPayment.Keys(ByteArray(32) { 1 }, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(ByteArray(32) { 2 })), null, Chain.MAINNET).address()
        assertTrue(repo.canPayjoin(seed, to))
        assertFalse(repo.canPayjoin(seed, sp)) // its output is derived from our inputs alone
        assertFalse(repo.canPayjoin(seed.copy(watch = WatchKind.XPUB), to))
        assertFalse(repo.canPayjoin(seed.copy(watch = WatchKind.MULTISIG, signer = "b"), to))
    }

    // A phrase wallet paying a silent payment address: the output is a one-time key, and a speed-up must keep its inputs.
    @Test fun aSilentPaymentIsRememberedAndSpedUpFromTheSameCoins() = runBlocking {
        val (w, repo) = funded()
        val sp = SilentPayment.Keys(ByteArray(32) { 1 }, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(ByteArray(32) { 2 })), null, Chain.MAINNET).address()
        val first = repo.send(repo.draft(w.id, sp, 30_000, 2.0)) as SendOutcome.Sent
        val a = server.broadcast.single()
        val key = a.outputs.single { it.value == 30_000L }.script
        assertEquals(listOf(0x51, 0x20, 34), listOf(key[0].toInt(), key[1].toInt(), key.size)) // taproot
        assertEquals(sp, repo.silentPayment(first.txid))
        val bump = repo.bump(w.id, first.txid, 10.0)
        assertEquals(sp, bump.address)
        val second = repo.send(bump) as SendOutcome.Sent
        val b = server.broadcast.last()
        assertArrayEquals(key, b.outputs.single { it.value == 30_000L }.script)
        assertEquals(a.inputs.map { it.txid }, b.inputs.map { it.txid })
        assertEquals(sp, repo.silentPayment(second.txid))
    }

    // regression: 0ba4906 fix(onchain): show a sped-up payment in place of the old one at once
    // BDK tells a replacement from what it replaces by the second each was seen in: in the same one, it was a coin toss.
    @Test fun regression_0ba4906_aSpeedUpIsTheOneLeftAtOnce() = runBlocking {
        val (w, repo) = funded()
        var txid = (repo.send(repo.draft(w.id, to, 30_000, 2.0)) as SendOutcome.Sent).txid
        for (rate in 1..6) {
            txid = (repo.send(repo.bump(w.id, txid, 5.0 * rate)) as SendOutcome.Sent).txid
            assertEquals("bump $rate", listOf(txid), repo.state(w.id)!!.txs.filter { !it.incoming }.map { it.txid })
        }
    }

    @Test fun newAddressesStopAtTheGapLimit() = runBlocking {
        val (w, repo) = funded()
        val given = mutableSetOf(repo.state(w.id)!!.receive!!)
        val end = runCatching { repeat(OnchainRepository.GAP + 1) { given += repo.newAddress(w.id)!! } }
        assertEquals(OnchainException.Reason.GAP, reasonOf(end))
        assertEquals(OnchainRepository.GAP, given.size) // all different, none past what a restore would look at
        assertFalse(address in given) // the paid one isn't given again
    }

    @Test fun removingAWalletWipesWhatThisPhoneKeptOfIt() = runBlocking {
        val (w, repo) = funded()
        fun files() = java.io.File(context.filesDir, "onchain").list()!!.filter { it.startsWith(w.id) }
        assertTrue(files().isNotEmpty())
        store.remove(w.id)
        until("dropped") { repo.state(w.id) == null && files().isEmpty() }
        assertEquals(null, store.secret(w.id))
        assertEquals(OnchainException.Reason.NOT_READY, reasonOf(runCatching { repo.draft(w.id, to, 1_000, 2.0) }))
    }
}
