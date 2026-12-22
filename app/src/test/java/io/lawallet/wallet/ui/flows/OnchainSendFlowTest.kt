package io.lawallet.wallet.ui.flows

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.OnchainPayin
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.SendOutcome
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.store.LockPrefs
import io.lawallet.wallet.testing.FakeElectrumServer
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.runBlocking
import org.bitcoindevkit.Address
import org.bitcoindevkit.Psbt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Sending bitcoin from a phrase wallet (a well-known test phrase, funded only on the fake server), and PSBTs. */
class OnchainSendFlowTest : FlowTest() {
    private val server = FakeElectrumServer()
    private val held = CountDownLatch(1)
    private val to = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    private lateinit var w: OnchainWallet
    @After fun stopServer() { held.countDown(); server.close() }

    private fun fundedWallet() {
        val script = Address("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", Chain.MAINNET.bdk).scriptPubkey().toBytes()
        val parent = RawTx(2, listOf(RawTx.In("aa".repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(100_200, byteArrayOf(0x51))), 0)
        server.genesis(parent, RawTx(2, listOf(RawTx.In(parent.txid, 0, 0xffffffffL)), listOf(RawTx.Out(100_000, script)), 0))
        c.onchain.setElectrum(Chain.MAINNET, server.url)
        w = c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), "abandon ".repeat(11) + "about")
        c.onchainWallets.start()
        launch()
        waitUntil(20_000) { c.onchainWallets.state(w.id)?.balance?.total == 100_000L }
        waitForTag("home-settings")
    }
    private fun review() {
        fundedWallet()
        c.flow.onchainSend = FlowStore.OnchainSend(w.id, to, 30_000)
        Intents.routes.trySend(R0.ONCHAIN_SEND_REVIEW)
        waitForTag("onchain-recipient")
    }
    private fun quoted() = waitForText("sats", substring = true).also { waitUntil { rule.onAllNodes(androidx.compose.ui.test.hasText("…"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() } }
    private fun swipe() = tag("swipe").performTouchInput { swipeRight(startX = left + 30f, endX = right - 5f) }
    private fun settle() { val end = System.currentTimeMillis() + 1_500; waitUntil { System.currentTimeMillis() > end } }
    private fun paste(psbt: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", psbt))
        c.flow.psbt = null
        Intents.routes.trySend(R0.onchainPsbt(w.id))
        waitForTag("psbt-paste")
        tag("psbt-paste").performClick()
    }

    // regression: 335a62b fix(send): ask for the payment lock before onchain, PSBT, USDT and fee-coin sends
    // "Lock payments" didn't cover the bitcoin wallets.
    @Test fun regression_335a62b_aLockedOnchainSendAsksFirst() {
        c.prefs.setLock(LockPrefs(payments = true))
        review()
        quoted()
        swipe()
        settle()
        assertTrue(server.broadcast.isEmpty())
    }

    // regression: 335a62b fix(send): ask for the payment lock before onchain, PSBT, USDT and fee-coin sends
    @Test fun regression_335a62b_aLockedPsbtBroadcastAsksFirst() {
        c.prefs.setLock(LockPrefs(payments = true))
        fundedWallet()
        c.flow.psbt = runBlocking { c.onchainWallets.sign(w.id, c.onchainWallets.draft(w.id, to, 30_000, 2.0).psbt) }
        Intents.routes.trySend(R0.onchainPsbt(w.id))
        waitForTag("swipe")
        swipe()
        settle()
        assertTrue(server.broadcast.isEmpty())
    }

    // regression: 31c765c fix(send): finish onchain and USDT sends on the app's scope and keep their result
    // Back left the review with the transaction going out.
    @Test fun regression_31c765c_backWaitsForTheOnchainSend() {
        review()
        quoted()
        val asked = CountDownLatch(1)
        server.before = { method, _ -> if (method == "blockchain.transaction.broadcast") { asked.countDown(); held.await(10, TimeUnit.SECONDS) } }
        swipe()
        waitUntil { asked.count == 0L }
        rule.waitForIdle()
        androidx.test.espresso.Espresso.pressBack()
        rule.waitForIdle()
        tag("onchain-recipient").assertExists()
        held.countDown()
        waitForTag("onchain-sent-address")
        assertEquals(1, server.broadcast.size)
    }

    // regression: dc3ea42 fix(onchain): offer a retry when fee rates can't be loaded instead of the minimum
    // The review went on at 1 sat/vB when the server couldn't be asked.
    @Test fun regression_dc3ea42_theReviewOffersARetryWithoutFeeRates() {
        fundedWallet()
        server.before = { method, _ -> if (method == "blockchain.estimatefee") throw java.io.IOException("dropped") }
        c.flow.onchainSend = FlowStore.OnchainSend(w.id, to, 30_000)
        Intents.routes.trySend(R0.ONCHAIN_SEND_REVIEW)
        waitForTag("fees-retry", 30_000)
        server.before = { _, _ -> }
        tag("fees-retry").performScrollTo().performClick()
        waitUntil(30_000) { rule.onAllNodesWithTag("fees-error", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        quoted()
    }

    // regression: 8ae7d17 fix(onchain): show the whole recipient, sign a loaded PSBT only on a tap and don't show an unknown fee as 0
    // Only its ends were shown: an address made to look alike couldn't be told apart.
    @Test fun regression_8ae7d17_theReviewShowsTheWholeRecipient() {
        review()
        waitForTagText("onchain-recipient", to.chunked(4).joinToString(" "))
    }

    // regression: 8ae7d17 fix(onchain): show the whole recipient, sign a loaded PSBT only on a tap and don't show an unknown fee as 0
    // It was signed as it was loaded, before anyone had seen what it pays.
    @Test fun regression_8ae7d17_aLoadedPsbtIsSignedOnATap() {
        fundedWallet()
        paste(runBlocking { c.onchainWallets.draft(w.id, to, 30_000, 2.0) }.psbt)
        waitUntil { c.flow.psbt != null }
        assertEquals(0, c.onchainWallets.status(w.id, c.flow.psbt!!).signed)
        waitForTag("psbt-sign")
        waitForTagText("psbt-to", to.chunked(4).joinToString(" "))
        tag("psbt-sign").performClick()
        waitForTag("swipe")
        swipe()
        waitUntil { server.broadcast.size == 1 }
    }

    // regression: 8ae7d17 fix(onchain): show the whole recipient, sign a loaded PSBT only on a tap and don't show an unknown fee as 0
    // A PSBT that doesn't say what its inputs are worth has no fee to show: it read "0 sats".
    @Test fun regression_8ae7d17_anUnknownFeeIsNotZero() {
        fundedWallet()
        val tx = Psbt(runBlocking { c.onchainWallets.draft(w.id, to, 30_000, 2.0) }.psbt).extractTxUncheckedFeeRate()
        val raw = tx.serialize()
        // Magic, the unsigned transaction, and an empty map for every input and output.
        val bare = byteArrayOf(0x70, 0x73, 0x62, 0x74, 0xff.toByte(), 1, 0, raw.size.toByte()) + raw + ByteArray(1 + tx.input().size + tx.output().size)
        paste(android.util.Base64.encodeToString(bare, android.util.Base64.NO_WRAP))
        waitForTag("psbt-to")
        waitForText("Unknown")
    }

    /** The review of a cash-out order paid from the wallet. */
    private fun cashOutReview(): String {
        fundedWallet()
        val account = BankAccount("0000000000000000000042", alias = "test.alias.ok", bank = "Test Bank", owners = listOf(BankOwner("F", "00-00000000-0", "Ana Test")))
        val order = runBlocking { c.swaps.createOnchain(30_000.0, account, "Ana Test", payjoin = false) }
        c.flow.cashOut = FlowStore.CashOut(account, order.amountArs, order.provider, "Ana Test", order, w.id)
        Intents.routes.trySend(R0.CASHOUT_REVIEW)
        waitForTag("cashout-onchain-wallet")
        return order.id
    }

    // regression: 08a22da fix(cashout): keep an onchain order whose transaction may be out when going back
    // The transaction was out but its answer lost: going back told Bull Bitcoin nobody would pay the order.
    @Test fun regression_08a22da_backKeepsAnOrderThatMayBePaid() {
        val id = cashOutReview()
        quoted()
        // It takes the broadcast, then never says so nor knows about it.
        server.before = { method, _ -> if (method == "blockchain.transaction.get") throw java.io.IOException("dropped") }
        server.dropBroadcastAnswer = true
        swipe()
        waitForText(context.getString(io.lawallet.wallet.R.string.pay_maybeSent), 60_000)
        back()
        settle()
        assertTrue(instance.paths().none { it == "POST /api/wallet/swaps/$id/cancel" })
    }

    /** Pays, but the server takes the transaction without saying so; then the wallet finds it and has other coins to spend. */
    private fun unclearThenSynced() {
        server.before = { method, _ -> if (method == "blockchain.transaction.get") throw java.io.IOException("dropped") }
        server.dropBroadcastAnswer = true
        swipe()
        val ended = listOf(io.lawallet.wallet.R.string.pay_maybeSent, io.lawallet.wallet.R.string.onchain_err_offline).map(context::getString)
        waitUntil(60_000) { ended.any { rule.onAllNodes(androidx.compose.ui.test.hasText(it), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        assertEquals(1, server.broadcast.size)
        server.before = { _, _ -> }
        runBlocking { c.onchainWallets.refresh(w.id) }
        waitUntil(20_000) { c.onchainWallets.state(w.id)!!.balance!!.total < 100_000L }
    }

    private fun assertPaidOnce() {
        quoted()
        swipe()
        settle()
        assertEquals(1, server.broadcast.map { it.txid }.distinct().size)
        waitForText(context.getString(io.lawallet.wallet.R.string.pay_maybeSent))
    }

    // regression: 01991f2 fix(cashout): don't pay an onchain order again after an unclear send
    // The screen came back with a new draft, on the coins the first payment left: a retry paid the order twice.
    @Test fun regression_01991f2_aRecreatedCashOutCantPayTwice() {
        cashOutReview()
        quoted()
        unclearThenSynced()
        recreate()
        waitForTag("cashout-onchain-wallet")
        assertPaidOnce()
    }

    // regression: 37ab6e6 fix(onchain): don't send again from the review after an unclear send
    // It drafted again after any error, on the coins the first payment left: a second swipe paid twice.
    @Test fun regression_37ab6e6_anUnclearSendCantPayTwice() {
        review()
        quoted()
        unclearThenSynced()
        assertPaidOnce()
        recreate()
        waitForTag("onchain-recipient")
        assertPaidOnce()
    }

    /** A wallet with the same coins and no key here, on the send review: it pays by PSBT, signed elsewhere. */
    private fun coldReview(): OnchainWallet {
        fundedWallet()
        val keys = Descriptors.fromPhrase(("abandon ".repeat(11) + "about").split(" "), null, ScriptType.P2WPKH, Chain.MAINNET)
        val cold = c.onchain.add(OnchainWallet(name = "Cold", script = ScriptType.P2WPKH, watch = WatchKind.DESCRIPTOR, source = keys.external, descriptors = keys))
        waitUntil(20_000) { c.onchainWallets.state(cold.id)?.balance?.total == 100_000L }
        c.flow.onchainSend = FlowStore.OnchainSend(cold.id, to, 30_000)
        Intents.routes.trySend(R0.ONCHAIN_SEND_REVIEW)
        waitForTag("onchain-create-psbt")
        quoted()
        return cold
    }

    /** From the review: creates the PSBT, has the phrase wallet sign it, and pastes the signed copy back. */
    private fun signElsewhere() {
        tag("onchain-create-psbt").performClick()
        waitForTag("psbt-add")
        val signed = runBlocking { c.onchainWallets.sign(w.id, c.flow.psbt!!) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", signed))
        tag("psbt-add").performClick()
        waitForTag("psbt-paste")
        tag("psbt-paste").performScrollTo().performClick()
        waitForTag("swipe")
    }

    // regression: 621475f fix(onchain): don't build another transaction after a PSBT's unclear broadcast
    // Going back to the review prepared a different one with no warning: signing it paid twice.
    @Test fun regression_621475f_anUnclearPsbtBroadcastCantPayTwice() {
        val cold = coldReview()
        signElsewhere()
        server.before = { method, _ -> if (method == "blockchain.transaction.get") throw java.io.IOException("dropped") }
        server.dropBroadcastAnswer = true
        swipe()
        waitUntil(60_000) { server.broadcast.size == 1 && c.flow.sends.value.isEmpty() }
        server.before = { _, _ -> }
        runBlocking { c.onchainWallets.refresh(cold.id) }
        waitUntil(20_000) { c.onchainWallets.state(cold.id)!!.balance!!.total < 100_000L }
        waitForText(context.getString(io.lawallet.wallet.R.string.pay_maybeSent))
        back()
        waitForTag("onchain-create-psbt")
        quoted()
        recreate()
        waitForTag("onchain-create-psbt")
        waitForText(context.getString(io.lawallet.wallet.R.string.pay_maybeSent))
        tag("onchain-create-psbt").assertIsNotEnabled().performClick()
        settle()
        assertTrue(rule.onAllNodesWithTag("psbt-add", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertEquals(1, server.broadcast.size)
    }

    // Trying again there is safe: it's the transaction that was signed, not a new one.
    @Test fun anUnclearPsbtBroadcastIsRetriedWithTheSameTransaction() {
        coldReview()
        signElsewhere()
        server.failing += "blockchain.transaction.broadcast"
        swipe()
        waitForText(context.getString(io.lawallet.wallet.R.string.pay_maybeSent), 60_000)
        assertTrue(server.broadcast.isEmpty())
        val signed = Psbt(c.flow.psbt!!).extractTx().computeTxid().toString()
        server.failing.clear()
        swipe()
        waitForTag("onchain-tx-address")
        assertEquals(listOf(signed), server.broadcast.map { it.txid })
        assertEquals(null, c.flow.psbt)
    }

    @Test fun backReleasesAnUnpaidOnchainOrder() {
        val id = cashOutReview()
        back()
        waitUntil { instance.paths().contains("POST /api/wallet/swaps/$id/cancel") }
    }

    // regression: fb035e5 fix(cashout): offer a retry when the onchain fee rates can't be loaded
    @Test fun regression_fb035e5_theCashOutOffersARetryWithoutFeeRates() {
        server.before = { method, _ -> if (method == "blockchain.estimatefee") throw java.io.IOException("dropped") }
        cashOutReview()
        waitForTag("fees-retry", 30_000)
        server.before = { _, _ -> }
        tag("fees-retry").performScrollTo().performClick()
        quoted()
    }

    /** A pending send of the wallet's, open on its page with the speed-up sheet. */
    private fun speedUp(): String {
        fundedWallet()
        val sent = runBlocking { c.onchainWallets.send(c.onchainWallets.draft(w.id, to, 30_000, 2.0)) } as SendOutcome.Sent
        Intents.routes.trySend(R0.onchainTx(w.id, sent.txid))
        waitForTag("onchain-speedup")
        tag("onchain-speedup").performClick()
        waitForTag("onchain-speedup-confirm")
        waitForText("New fee", substring = true)
        settle() // BDK tells a replacement from what it replaces by when each was seen, in whole seconds
        return sent.txid
    }

    // The replaced transaction leaves the wallet as the new one goes out: the sheet must still say where it went.
    @Test fun aSpeedUpEndsOnItsReplacement() {
        val old = speedUp()
        c.swaps.paidOnchain("o1", OnchainPayin(old, w.id))
        tag("onchain-speedup-confirm").performClick()
        waitUntil { server.broadcast.size == 2 }
        val new = server.broadcast.last().txid
        waitUntil { rule.onAllNodesWithTag("onchain-speedup-sheet").fetchSemanticsNodes().isEmpty() }
        waitForTag("onchain-tx-address")
        assertEquals(new, c.swaps.payins.value["o1"]?.txid)
    }

    // regression: 335a62b fix(send): ask for the payment lock before onchain, PSBT, USDT and fee-coin sends
    @Test fun regression_335a62b_aLockedSpeedUpAsksFirst() {
        speedUp()
        c.prefs.setLock(LockPrefs(payments = true))
        tag("onchain-speedup-confirm").performClick()
        settle()
        assertEquals(1, server.broadcast.size)
    }
}
