package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.token.Status
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.isAddress
import io.lawallet.wallet.core.store.LockPrefs
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.USDT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.math.BigInteger

class UsdtFlowTest : FlowTest() {
    private val tron get() = FakeTokenChain.of(TokenNetwork.TRON)

    /** USD picked on the shared currency toggle (the test container has no BTC rates for the others). */
    @org.junit.Before fun pickUsd() = c.prefs.setCurrencies(c.prefs.currencies.value.copy(selected = "USD"))

    /** A Tron wallet from a fixed key (1), so its address and screenshots never change. */
    private fun wallet(name: String = "Savings", network: TokenNetwork = TokenNetwork.TRON, address: String = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY") =
        c.tokens.add(TokenWallet(name = name, network = network, address = address, createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")

    @Test fun aUsdtWalletLocksUsdInTheCurrencies() {
        c.prefs.setCurrencies(c.prefs.currencies.value.copy(active = listOf("SAT", "ARS"), selected = "SAT"))
        val w = wallet()
        waitUntil { "USD" in c.prefs.currencies.value.active }
        c.tokens.remove(w.id)
        waitUntil { "USD" !in c.prefs.currencies.value.active }
    }

    @Test fun createsAWalletFromHomeAndAsksForItsBackup() {
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-cta-create")
        tag("usdt-cta-create").performClick()
        waitForTag("usdt-create")
        tag("usdt-create").performClick()
        waitUntil { c.tokens.wallets.value.size == 1 }
        val w = c.tokens.wallets.value.single()
        assertTrue(w.isPrimary)
        assertFalse(w.backedUp)
        assertEquals(12, w.words)
        assertTrue(TokenNetwork.TRON.isAddress(w.address))
        assertEquals(12, c.tokens.secret(w.id)?.first?.size)
        // Straight to its phrase; "Later" lands on Home with the deck open on the new wallet.
        waitForTag("onchain-later")
        tag("onchain-later").performClick()
        waitForTag("usdt-wallet-${w.name}")
    }

    @Test fun homeShowsTheWalletsAndTheirFeeBalance() {
        tron.usdt = 125_500_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-balance")
        waitForText("125.50")
        shot("usdt_home")
    }

    @Test fun deckTotalsEveryWallet() {
        tron.usdt = 125_500_000
        FakeTokenChain.of(TokenNetwork.POLYGON).usdt = 74_250_000
        val a = wallet()
        val b = wallet("Spending", TokenNetwork.POLYGON, "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf")
        runBlocking { c.tokenWallets.refresh(a.id); c.tokenWallets.refresh(b.id) }
        c.flow.revealUsdt = true
        HomePager.show(USDT)
        launch()
        waitForTag("home-wallets-total")
        waitForText("199.75")
        shot("usdt_deck")
    }

    @Test fun aFeeTopUpShowsInTheActivityWithItsOwnReceipt() {
        tron.usdt = 10_000_000
        tron.txs += io.lawallet.wallet.core.token.TokenTx("t1", 0, "TXYZtopupSender000000000000000000", 1_700_000_000_000, native = "25000000")
        tron.txs += io.lawallet.wallet.core.token.TokenTx("u1", 10_000_000, "TXYZusdtSender0000000000000000000", 1_600_000_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-topup-row")
        waitForText("+25 TRX")
        waitForText("TRX top-up")
        shot("usdt_activity_topup")
        tag("usdt-topup-row").performClick()
        waitForTag("receipt-amount")
        waitForText("TRX top-up")
    }

    @Test fun holdingAnotherWalletOnTheSameNetworkMovesUsdtBetweenThem() {
        tron.usdt = 50_000_000
        val main = wallet()
        val other = wallet("Spending", address = TokenNetwork.TRON.contract)
        val poly = wallet("Polygon", TokenNetwork.POLYGON, "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf")
        runBlocking { listOf(main, other, poly).forEach { c.tokenWallets.refresh(it.id) } }
        c.flow.revealUsdt = true
        HomePager.show(USDT)
        launch()
        // Another network: nothing to move.
        waitForTag("usdt-wallet-Polygon")
        tag("usdt-wallet-Polygon").performTouchInput { longClick() }
        waitForTag("usdt-wallet-menu")
        assertTrue(rule.onAllNodesWithTag("usdt-menu-withdraw-to").fetchSemanticsNodes().isEmpty())
        androidx.test.espresso.Espresso.pressBack()
        waitUntil { rule.onAllNodesWithTag("usdt-wallet-menu").fetchSemanticsNodes().isEmpty() }

        tag("usdt-wallet-Spending").performTouchInput { longClick() }
        waitForTag("usdt-menu-receive-from")
        waitForText("Receive from Savings")
        waitForText("Withdraw to Savings")
        shot("usdt_wallet_menu")
        tag("usdt-menu-withdraw-to").performClick()
        waitForTag("key-5")
        assertEquals(other.id to main.address, c.flow.usdtSend!!.let { it.walletId to it.address })
    }

    @Test fun holdingAnotherWalletOnTheSameNetworkSendsItsFeeCoin() {
        val main = wallet()
        val other = wallet("Spending", address = TokenNetwork.TRON.contract)
        runBlocking { listOf(main, other).forEach { c.tokenWallets.refresh(it.id) } }
        c.flow.revealUsdt = true
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-wallet-Spending")
        tag("usdt-wallet-Spending").performTouchInput { longClick() }
        waitForText("Receive TRX from Savings")
        waitForText("Send TRX to Savings")
        tag("usdt-menu-gas-from").performClick()
        // Savings' fee coin, headed to Spending.
        waitForTagText("usdt-withdraw-to", other.address)
    }

    @Test fun gasMeterOpensFeeDetailsAndTopUp() {
        c.tokenWallets.priceSource = { mapOf(TokenNetwork.TRON to 0.29) }
        tron.usdt = 125_500_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-gas-badge")
        tag("usdt-gas-badge").performClick()
        waitForTag("usdt-gas-sheet")
        // 20 TRX at the fake's 6.5 TRX a transfer: 3 left, the low step.
        waitForTagText("usdt-gas-balance", "20 TRX")
        waitForText("≈ 3 transfers left")
        waitForText("≈ 6.5 TRX", substring = true)
        // In the page's currency (USD here): 6.5 TRX at $0.29.
        waitForText("USD per transfer", substring = true)
        shot("usdt_gas")
        tag("usdt-gas-topup").performClick()
        waitForTag("usdt-topup-sheet")
    }

    @Test fun walletScreenShowsTransfersLeft() = walletScreenShowsTransfersLeft("≈ 3 transfers left")

    private fun walletScreenShowsTransfersLeft(left: String) {
        tron.usdt = 40_000_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-fee-tank")
        // 20 TRX at 6.5 TRX a transfer.
        waitForTagText("usdt-transfers-left", left)
        shot("usdt_wallet")
    }

    @org.robolectric.annotation.Config(qualifiers = "+es")
    @Test fun walletScreenInSpanish() = walletScreenShowsTransfersLeft("≈ 3 transferencias disponibles")

    @Test fun sendingWithoutFeesOffersATopUpThatUnlocksTheSwipe() {
        tron.usdt = 20_000_000
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtSend(w.id))
        waitForTag("usdt-send-field")
        tag("usdt-send-field").performTextInput(TokenNetwork.TRON.contract)
        tag("usdt-send-continue").performClick()
        waitForTag("key-5")
        tag("key-5").performClick()
        tag("amount-continue").performClick()
        waitForTag("usdt-send-nofee")
        shot("usdt_review_nofee")

        tag("usdt-send-topup").performClick()
        waitForTag("usdt-topup-sheet")
        waitForTag("qr-image") // drawn off the main thread: too early a shot catches the spinner
        shot("usdt_topup")

        // The top-up lands: the fee is quoted again and the warning goes.
        tron.native = BigInteger.valueOf(10_000_000)
        runBlocking { c.tokenWallets.refresh(w.id) }
        waitUntil { rule.onAllNodes(androidx.compose.ui.test.hasTestTag("usdt-send-nofee"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun withdrawsTheFeeCoinWithMax() {
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-rename")
        waitForTag("usdt-withdraw")
        tag("usdt-withdraw").performScrollTo().performClick()
        waitForTag("usdt-withdraw-to")
        tag("usdt-withdraw-to").performTextInput(TokenNetwork.TRON.contract)
        tag("usdt-withdraw-max").performClick()
        // Max is everything less the fee.
        waitForTagText("usdt-withdraw-amount", "19.999")
        shot("usdt_withdraw")
        runBlocking { c.tokenWallets.send(w.id, c.tokenWallets.quoteNative(w.id, TokenNetwork.TRON.contract, null)) }
        assertEquals(BigInteger.ZERO, tron.native)
    }

    /** From the wallet's page into another of the user's: the USDT, and only once that is confirmed, the fee coin. */
    private fun sweepsIntoAnotherWallet() {
        val pol = FakeTokenChain.of(TokenNetwork.POLYGON).also { it.usdt = 12_500_000; it.native = BigInteger.TEN.pow(18) }
        val w = wallet("Dollars", TokenNetwork.POLYGON, "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf")
        val savings = wallet("Savings", TokenNetwork.POLYGON, TokenNetwork.POLYGON.contract)
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-sweep")
        tag("usdt-sweep").performScrollTo().performClick()
        waitForTag("usdt-sweep-own-0")
        assertTrue("nowhere to send it yet", disabled("usdt-sweep-swipe"))
        tag("usdt-sweep-own-0").performClick()
        waitForTag("usdt-sweep-summary")
        waitForEnabled("usdt-sweep-swipe")
        shot("usdt_sweep")
        pol.status = Status(TxState.PENDING)
        swipe("usdt-sweep-swipe")
        waitForText(str(R.string.usdt_sweep_step_confirm_live, "POL"))
        assertEquals("the POL waits for the USDT to be confirmed", listOf(12_500_000L to savings.address), pol.sent.map { it.amount to it.to })
        shot("usdt_sweep_confirming")
        pol.status = Status(TxState.CONFIRMED, pol.perTransfer)
        waitForTag("usdt-sweep-done")
        assertEquals("then all that was left of it", listOf(0L to savings.address), pol.sent.drop(1).map { it.amount to it.to })
        assertEquals(0L to BigInteger.ZERO, pol.usdt to pol.native)
        waitUntil { !tagged("payment-notice") }
        shot("usdt_sweep_done")
        tag("usdt-sweep-done").performClick()
        waitForTag("usdt-rename")
        assertTrue(c.tokenWallets.sweeps.value.isEmpty())
    }
    @Test fun sweepsIntoAnotherWalletEnglish() = sweepsIntoAnotherWallet()
    @Test @Config(qualifiers = "es-rAR-w393dp-h852dp-mdpi") fun sweepsIntoAnotherWalletSpanish() = sweepsIntoAnotherWallet()

    @Test fun sweepingWithoutGasOffersToBuySome() {
        tron.usdt = 20_000_000
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtSweep(w.id))
        waitForTag("usdt-sweep-to")
        tag("usdt-sweep-to").performTextInput(w.address)
        waitForRes(R.string.usdt_send_self)
        tag("usdt-sweep-to").performTextReplacement(TokenNetwork.TRON.contract)
        waitForTag("usdt-sweep-dry")
        tag("usdt-sweep-to").assertIsNotFocused() // the keyboard would hide what is sent
        assertTrue(disabled("usdt-sweep-swipe"))
        // Topped up meanwhile: it can go.
        tron.native = BigInteger.valueOf(20_000_000)
        runBlocking { c.tokenWallets.refresh(w.id) }
        waitForEnabled("usdt-sweep-swipe")
    }

    private fun swipe(tag: String = "usdt-send-swipe") = tag(tag).performTouchInput { swipeRight(startX = left + 30f, endX = right - 5f) }
    /** A funded wallet on the send review of 4 USDT. */
    private fun review(): TokenWallet {
        tron.usdt = 10_000_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        c.flow.usdtSend = FlowStore.UsdtSend(w.id, TokenNetwork.TRON.contract, 4_000_000)
        Intents.routes.trySend(R0.USDT_SEND_REVIEW)
        waitForText("6.5 TRX")
        return w
    }
    private fun withdrawal() {
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtWithdraw(w.id, TokenNetwork.TRON.contract))
        waitForTag("usdt-withdraw-max")
        tag("usdt-withdraw-max").performClick()
        waitForTagText("usdt-withdraw-amount", "19.999")
    }
    /** Long enough for a send that doesn't ask to have gone out. */
    private fun settle() { val end = System.currentTimeMillis() + 1_000; waitUntil { System.currentTimeMillis() > end } }

    // regression: 335a62b fix(send): ask for the payment lock before onchain, PSBT, USDT and fee-coin sends
    // "Lock payments" didn't cover USDT: anyone holding the open phone could send it.
    @Test fun regression_335a62b_aLockedUsdtSendAsksFirst() {
        c.prefs.setLock(LockPrefs(payments = true))
        review()
        swipe()
        settle()
        assertTrue(tron.sent.isEmpty())
    }

    // regression: 335a62b fix(send): ask for the payment lock before onchain, PSBT, USDT and fee-coin sends
    @Test fun regression_335a62b_aLockedFeeCoinWithdrawalAsksFirst() {
        c.prefs.setLock(LockPrefs(payments = true))
        withdrawal()
        swipe("usdt-withdraw-swipe")
        settle()
        assertTrue(tron.sent.isEmpty())
    }

    // regression: cc11bad fix(usdt): show the whole recipient on the send review
    // Only its ends were shown: an address made to look alike couldn't be told apart.
    @Test fun regression_cc11bad_theReviewShowsTheWholeRecipient() {
        review()
        waitForTagText("usdt-recipient", TokenNetwork.TRON.contract.chunked(4).joinToString(" "))
    }

    // regression: 31c765c fix(send): finish onchain and USDT sends on the app's scope and keep their result
    // Back left the review with the transfer going out: no receipt, and no word if it failed.
    @Test fun regression_31c765c_backWaitsForTheUsdtSend() {
        val hold = CompletableDeferred<Unit>()
        tron.duringSend = { hold.await() }
        review()
        swipe()
        settle()
        androidx.test.espresso.Espresso.pressBack()
        rule.waitForIdle()
        tag("usdt-send-swipe").assertExists()
        hold.complete(Unit)
        waitForTag("usdt-sent-address")
        assertEquals(1, tron.sent.size)
    }

    // regression: 31c765c fix(send): finish onchain and USDT sends on the app's scope and keep their result
    @Test fun regression_31c765c_backWaitsForTheWithdrawal() {
        val hold = CompletableDeferred<Unit>()
        tron.duringSend = { hold.await() }
        withdrawal()
        swipe("usdt-withdraw-swipe")
        settle()
        androidx.test.espresso.Espresso.pressBack()
        rule.waitForIdle()
        tag("usdt-withdraw-to").assertExists()
        hold.complete(Unit)
        waitUntil { rule.onAllNodesWithTag("usdt-withdraw-to", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, tron.sent.size)
    }

    // regression: 2bd2340 fix(usdt): say when a transfer isn't in the wallet instead of loading forever
    // A transfer the wallet doesn't have (an old notification) loaded forever.
    @Test fun regression_2bd2340_aTransferThatIsNotThereSaysSo() {
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtTx(w.id, "nope"))
        waitForTag("usdt-tx-gone")
    }
}
