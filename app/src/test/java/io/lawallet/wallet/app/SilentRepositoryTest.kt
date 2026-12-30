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
import io.lawallet.wallet.testing.FakeElectrumServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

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
    private val frigate = FakeElectrumServer()
    private val states = ConcurrentHashMap<String, OnchainState>()
    private val received = CopyOnWriteArrayList<OnchainTx>()
    /** The phone holds the spend key, not only the scan key. */
    @Volatile private var spendable = true

    @After fun stop() { scope.cancel(); frigate.close() }

    private fun repo(store: OnchainStore) = SilentRepository(
        File(context.filesDir, "onchain").apply { mkdirs() }, store, scope,
        setState = { id, f -> states.compute(id) { _, s -> f(s ?: OnchainState()) } },
        setBalance = { id, b -> states.compute(id) { _, s -> (s ?: OnchainState()).copy(balance = b) } },
        received = { _, tx -> received += tx }, confirmed = { _, _ -> }, paidSp = { null },
        keysOf = { if (spendable) keys else SilentPayment.Keys(scan, keys.spendPub, null, Chain.MAINNET) },
    )

    private suspend fun until(what: String, check: () -> Boolean) = runCatching { withTimeout(10_000) { while (!check()) delay(20) } }
        .getOrElse { throw AssertionError("$what: state=${states.values.firstOrNull()} calls=${frigate.calls}") }

    @Test fun findsAPaymentAndSpendsIt() = runBlocking {
        val store = OnchainStore(context).apply { setFrigate(Chain.MAINNET, frigate.url) }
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

    // regression: a26be85 fix(silent): keep a scan's start until every reported payment is fetched
    // A payment whose transaction couldn't be fetched was skipped for good: the end of the scan moved past it.
    @Test fun regression_a26be85_aPaymentThatFailedToLoadIsScannedForAgain() = runBlocking {
        val store = OnchainStore(context).apply { setFrigate(Chain.MAINNET, frigate.url) }
        frigate.txs[funding.txid] = funding
        frigate.heights[funding.txid] = 799_000
        frigate.reported += Triple(funding.txid, 799_000, tweak)
        frigate.failing += "blockchain.transaction.get"
        val w = store.add(OnchainWallet(name = "Silent", script = ScriptType.SILENT, watch = WatchKind.SILENT, source = keys.export(), birthday = 798_000))
        val repo = repo(store)
        repo.load(w)
        repo.start()
        until("scan over") { states[w.id]?.let { !it.syncing && it.error != null } == true }

        frigate.failing.clear()
        repo.refresh(w.id)
        until("payment found") { states[w.id]?.balance?.total == 50_000L }
        assertEquals(listOf("798000", "798000"), frigate.calls.filter { it.startsWith("blockchain.silentpayments.subscribe") }.map { it.substringAfterLast(' ') })
        until("no error left") { states[w.id]?.let { !it.syncing && it.error == null } == true }
    }

    // regression: 595acec fix(onchain): look a transaction up before reporting its broadcast failed
    // The server took the transaction and the connection dropped before its answer: the send was reported as failed.
    @Test fun regression_595acec_aBroadcastWhoseAnswerIsLostIsSent() = runBlocking {
        val store = OnchainStore(context).apply { setFrigate(Chain.MAINNET, frigate.url) }
        frigate.txs[funding.txid] = funding
        frigate.reported += Triple(funding.txid, 0, tweak)
        val w = store.add(OnchainWallet(name = "Silent", script = ScriptType.SILENT, watch = WatchKind.SILENT, source = keys.export(), birthday = 800_000))
        val repo = repo(store)
        repo.load(w)
        repo.start()
        until("payment found") { states[w.id]?.balance?.total == 50_000L }
        val draft = repo.draft(w, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", 20_000, 2.0)
        frigate.dropBroadcastAnswer = true
        val txid = repo.send(w, draft)
        assertEquals(frigate.broadcast.single().txid, txid)
    }

    private val to = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private fun reasonOf(r: Result<*>) = (r.exceptionOrNull() as? OnchainException)?.reason

    /** A wallet with [funding]'s 50,000 sats. */
    private suspend fun funded(): Pair<OnchainWallet, SilentRepository> {
        val store = OnchainStore(context).apply { setFrigate(Chain.MAINNET, frigate.url) }
        frigate.txs[funding.txid] = funding
        frigate.reported += Triple(funding.txid, 0, tweak)
        val w = store.add(OnchainWallet(name = "Silent", script = ScriptType.SILENT, watch = WatchKind.SILENT, source = keys.export(), birthday = 800_000))
        val repo = repo(store)
        repo.load(w)
        repo.start()
        until("payment found") { states[w.id]?.balance?.total == 50_000L }
        until("coin watched") { Descriptors.scripthash(ours) in frigate.subscribed }
        return w to repo
    }

    @Test fun aRefusedSendKeepsTheCoinAndARetryPaysOnce() = runBlocking {
        val (w, repo) = funded()
        frigate.failing += "blockchain.transaction.broadcast"
        assertTrue(runCatching { repo.send(w, repo.draft(w, to, 20_000, 2.0)) }.isFailure)
        assertEquals(50_000L, states.getValue(w.id).balance!!.total)
        assertTrue(states.getValue(w.id).txs.none { !it.incoming })
        frigate.failing.clear()
        repo.send(w, repo.draft(w, to, 20_000, 2.0))
        assertEquals(1, frigate.broadcast.size)
        assertEquals(29_716L, states.getValue(w.id).balance!!.total)
    }

    @Test fun aSpeedUpTakesThePaymentsPlace() = runBlocking {
        val (w, repo) = funded()
        val first = repo.send(w, repo.draft(w, to, 20_000, 2.0))
        assertEquals(OnchainException.Reason.FEE_TOO_LOW, reasonOf(runCatching { repo.bump(w, first, 2.0) }))
        assertEquals(OnchainException.Reason.NO_FUNDS, reasonOf(runCatching { repo.bump(w, first, 1_000.0) }))
        val second = repo.send(w, repo.bump(w, first, 5.0))
        val (a, b) = frigate.broadcast
        assertEquals(a.inputs.map { it.txid to it.vout }, b.inputs.map { it.txid to it.vout })
        assertEquals(20_000L, b.outputs.maxOf { o -> o.value.takeIf { it == 20_000L } ?: 0 })
        assertEquals(listOf(second), states.getValue(w.id).txs.filter { !it.incoming }.map { it.txid })
        assertEquals(50_000L - 20_000 - 710, states.getValue(w.id).balance!!.total)
    }

    @Test fun aSendTheServerDroppedGivesTheCoinBack() = runBlocking {
        val (w, repo) = funded()
        val txid = repo.send(w, repo.draft(w, to, 20_000, 2.0))
        frigate.push(Descriptors.scripthash(ours), "spent")
        until("spend known") { frigate.calls.any { it.startsWith("blockchain.scripthash.get_history") } }
        frigate.txs.remove(txid)
        frigate.push(Descriptors.scripthash(ours), "unspent again")
        until("coin back") { states[w.id]?.balance?.total == 50_000L }
        assertTrue(states.getValue(w.id).txs.none { !it.incoming })
    }

    @Test fun whatCannotBePaidSaysWhy() = runBlocking {
        val (w, repo) = funded()
        assertEquals(OnchainException.Reason.DUST, reasonOf(runCatching { repo.draft(w, to, 100, 2.0) }))
        assertEquals(OnchainException.Reason.NO_FUNDS, reasonOf(runCatching { repo.draft(w, to, 50_000, 2.0) }))
        // Change too small to spend goes to the fee instead of an output.
        val tight = repo.draft(w, to, 49_600, 2.0)
        assertEquals(400L, tight.fee)
        repo.send(w, tight)
        assertEquals(listOf(49_600L), frigate.broadcast.single().outputs.map { it.value })
    }

    // regression: 7d0dfbe fix(silent): send everything without a change output
    // It had one for less than nothing: every node refused the transaction.
    @Test fun regression_7d0dfbe_maxSendsEverythingLessTheFee() = runBlocking {
        val (w, repo) = funded()
        val max = repo.draft(w, to, null, 2.0)
        assertEquals(50_000L, max.amount + max.fee)
        repo.send(w, max)
        assertEquals(listOf(max.amount), frigate.broadcast.single().outputs.map { it.value })
        assertEquals(0L, states.getValue(w.id).balance!!.total)
    }

    // Watching with the scan key alone: it sees the money and can't move it.
    @Test fun withoutItsSpendKeyItOnlyWatches() = runBlocking {
        val (w, repo) = funded()
        spendable = false
        assertEquals(OnchainException.Reason.NO_KEY, reasonOf(runCatching { repo.draft(w, to, 20_000, 2.0) }))
        spendable = true
        val draft = repo.draft(w, to, 20_000, 2.0)
        spendable = false
        assertEquals(OnchainException.Reason.NO_KEY, reasonOf(runCatching { repo.send(w, draft) }))
        assertTrue(frigate.broadcast.isEmpty())
    }

    // regression: f1aef5c fix(silent): replace the saved file whole
    // It was emptied, then written: a read in between (or the app killed there) found a wallet that knew nothing.
    @Test fun regression_f1aef5c_aSaveNeverLeavesTheFileHalfWritten() = runBlocking {
        val (w, repo) = funded()
        val before = File(context.filesDir, "onchain/${w.id}.sp.json").inputStream()
        val txid = repo.send(w, repo.draft(w, to, 20_000, 2.0))
        // Opened before the save, read after it: the old file, whole.
        val old = before.reader().use { it.readText() }
        assertTrue(funding.txid in old && txid !in old && old.endsWith("}"))
    }

    @Test fun whatItKnowsSurvivesARestartAndIsWipedWithTheWallet() = runBlocking {
        val (w, repo) = funded()
        until("scanned") { states[w.id]?.syncing == false }
        // The coin's status is the last thing saved: nothing writes the file after this.
        until("coin saved") { Descriptors.scripthash(ours) in File(context.filesDir, "onchain/${w.id}.sp.json").readText() }
        repo.stop()
        states.clear()
        frigate.reported.clear()
        val file = File(context.filesDir, "onchain/${w.id}.sp.json")
        assertTrue(spend.toHex() !in file.readText())
        val again = repo(OnchainStore(context))
        again.load(w)
        assertEquals(50_000L, states.getValue(w.id).balance!!.total)
        assertEquals(keys.address(), states.getValue(w.id).receive)
        again.drop(w.id)
        assertTrue(!file.exists() && !again.has(w.id))
        assertEquals(OnchainException.Reason.NOT_READY, reasonOf(runCatching { again.draft(w, to, 20_000, 2.0) }))
    }
}
