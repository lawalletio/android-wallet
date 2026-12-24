package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.RegistrationInvoice
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.ln.WithdrawParams
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.SweepRun
import io.lawallet.wallet.ui.screens.Sweeps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/** Payments whose screen goes away, whose answer never comes, or whose invoice isn't the one that was confirmed. */
class PaymentRunFlowTest : FlowTest() {
    private val wallet get() = instance.wallet
    private val account = BankAccount("0000000000000000000042", alias = "test.alias.ok", bank = "Test Bank")
    private val soon get() = java.time.Instant.now().plusSeconds(600).toString()

    /** Logged in with the balance loaded, slide to pay off, on [route]. */
    private fun open(route: String) {
        c.prefs.setSlideToPay(false)
        launch()
        waitForTagText("balance", "21,000")
        Intents.routes.trySend(route)
    }

    private fun payAnInvoice(): String {
        val invoice = FakeInstance.invoice(1_000)
        c.flow.send = FlowStore.Send(Destination.Invoice(invoice, 1_000, null, null, null), amountSats = 1_000, bolt11 = invoice)
        open(R0.SEND_PREVIEW)
        waitForTag("pay-confirm")
        tag("pay-confirm").performClick()
        return invoice
    }

    private fun order(bolt11: String = "", network: String? = null) = Swap(
        id = "s1", provider = if (network == null) "bullbitcoin" else "wapu", destination = account.cvu, amountArs = 1_000.0, amountSats = 1_000, bolt11 = bolt11, network = network ?: "lightning",
        payinAddress = network?.let { "0x000000000000000000000000000000000000dEaD" }, amountUsdt = network?.let { 10.0 }, createdAt = java.time.Instant.now().toString(), expiresAt = soon,
    ).also { instance.swaps = listOf(it) }

    // regression: d625af8 fix(payments): finish a payment when its screen goes away
    @Test fun regression_d625af8_backWaitsForThePayment() {
        wallet.holdPayments = true
        payAnInvoice()
        waitUntil { wallet.heldPayments.isNotEmpty() }
        back()
        tag("pay-confirm").assertExists()
        wallet.releasePayments()
        waitForText("Payment sent")
    }

    @Test fun regression_d625af8_aSendKeepsItsResultWithoutItsScreen() {
        wallet.holdPayments = true
        payAnInvoice()
        waitUntil { wallet.heldPayments.isNotEmpty() }
        leaveApp()
        wallet.releasePayments()
        eventually { c.flow.send.result != null }
        assertEquals("ff".repeat(32), c.flow.send.result?.preimage)
        assertTrue(c.flow.send.run.done)
    }

    @Test fun regression_d625af8_aCashOutIsReportedWithoutItsScreen() {
        wallet.holdPayments = true
        c.flow.cashOut = FlowStore.CashOut(account, 1_000.0, order = order(FakeInstance.invoice(1_000)))
        open(R0.CASHOUT_REVIEW)
        waitForTag("cashout-pay")
        tag("cashout-pay").performClick()
        waitUntil { wallet.heldPayments.isNotEmpty() }
        back()
        tag("cashout-pay").assertExists()
        leaveApp()
        wallet.releasePayments()
        eventually { "POST /api/wallet/swaps/s1/paid" in instance.paths() }
        assertTrue("POST /api/wallet/swaps/s1/cancel" !in instance.paths())
    }

    @Test fun regression_d625af8_aUsdtCashOutKeepsItsTxWithoutItsScreen() {
        val chain = FakeTokenChain.of(TokenNetwork.POLYGON).apply { usdt = 50_000_000; native = BigInteger.TEN.pow(18); hold = CompletableDeferred() }
        val w = c.tokens.add(TokenWallet(name = "Dollars", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        runBlocking { c.tokenWallets.refresh(w.id) }
        c.flow.cashOut = FlowStore.CashOut(account, 1_000.0, order = order(network = "polygon"), usdtWallet = w.id)
        open(R0.CASHOUT_REVIEW)
        waitForTag("cashout-pay")
        waitUntil { runCatching { tag("cashout-pay").performClick() }; chain.sent.isNotEmpty() }
        back()
        tag("cashout-pay").assertExists()
        leaveApp()
        chain.hold!!.complete(Unit)
        eventually { c.swaps.payins.value["s1"]?.txid == "fake-tx-1" }
        assertEquals(1, chain.sent.size)
    }

    /** Pay, then back before the screen was drawn again: the order stays, and so does its payment. */
    private fun backRightAfterPaying() {
        waitUntil { runCatching { tag("cashout-pay").assertIsEnabled() }.isSuccess }
        rule.mainClock.autoAdvance = false
        tag("cashout-pay").performClick()
        back()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        tag("cashout-pay").assertExists()
        assertTrue("POST /api/wallet/swaps/s1/cancel" !in instance.paths())
    }

    // regression: a4bf17b fix(cashout): don't cancel an order that was just paid
    @Test fun regression_a4bf17b_backRightAfterPayingKeepsTheOrder() {
        wallet.holdPayments = true
        c.flow.cashOut = FlowStore.CashOut(account, 1_000.0, order = order(FakeInstance.invoice(1_000)))
        open(R0.CASHOUT_REVIEW)
        waitForTag("cashout-pay")
        backRightAfterPaying()
    }

    // regression: a4bf17b fix(cashout): don't cancel an order that was just paid
    @Test fun regression_a4bf17b_backRightAfterPayingInUsdtKeepsTheOrder() {
        val chain = FakeTokenChain.of(TokenNetwork.POLYGON).apply { usdt = 50_000_000; native = BigInteger.TEN.pow(18); hold = CompletableDeferred() }
        val w = c.tokens.add(TokenWallet(name = "Dollars", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        runBlocking { c.tokenWallets.refresh(w.id) }
        c.flow.cashOut = FlowStore.CashOut(account, 1_000.0, order = order(network = "polygon"), usdtWallet = w.id)
        open(R0.CASHOUT_REVIEW)
        waitForTag("cashout-pay")
        backRightAfterPaying()
        waitUntil { chain.sent.isNotEmpty() }
    }

    @Test fun regression_d625af8_aWithdrawIsAskedOnce() {
        c.flow.withdraw = WithdrawParams("${instance.url}/withdraw", "k1", "", 1_000, 1_000, "test")
        open(R0.WITHDRAW)
        waitForTag("withdraw-cta")
        // Two taps before the first one's state is drawn.
        rule.mainClock.autoAdvance = false
        tag("withdraw-cta").performClick()
        tag("withdraw-cta").performClick()
        rule.mainClock.autoAdvance = true
        // It stays at this step, polling the wallet for the sats, so a second request could only be the second tap's.
        waitUntil { "GET /withdraw" in instance.paths() }
        Thread.sleep(300); rule.waitForIdle()
        assertEquals(1, wallet.requests.count { it == "make_invoice" })
        assertEquals(1, instance.paths().count { it == "GET /withdraw" })
    }

    @Test fun regression_d625af8_aPaidAddressIsClaimedWithoutItsScreen() {
        wallet.holdPayments = true
        buyAnAddress(FakeInstance.invoice(1_000))
        waitUntil { wallet.heldPayments.isNotEmpty() }
        back()
        tag("claim-pay").assertExists()
        leaveApp()
        wallet.releasePayments()
        eventually { "POST /api/invoices/inv1/claim" in instance.paths() }
    }

    // regression: 82ce7ae fix(payments): check the invoice is for the confirmed amount
    @Test fun regression_82ce7ae_anAddressIsNotBoughtForAnotherPrice() {
        buyAnAddress(FakeInstance.invoice(2_000))
        waitForText(WRONG, substring = true)
        assertEquals(emptyList<String>(), wallet.payRequests)
    }

    private fun buyAnAddress(invoice: String) {
        instance.registration = RegistrationInvoice("inv1", invoice, amountSats = 1_000)
        open("${R0.CLAIM}?from=addresses&bonus=0")
        waitForTag("username-input")
        tag("username-input").performTextInput("ana")
        tag("claim-submit").performClick()
        waitForTag("claim-pay")
        tag("claim-pay").performClick()
    }

    @Test fun regression_82ce7ae_aTransferIsNotPaidForAnotherAmount() {
        wallet.invoiceExtraMsat = 1_000
        c.flow.send = FlowStore.Send(Destination.Wallet("w1", "Main"), "Main", amountSats = 1_000)
        open(R0.SEND_PREVIEW)
        waitForTag("pay-confirm")
        tag("pay-confirm").performClick()
        waitForText(WRONG, substring = true)
        assertEquals(emptyList<String>(), wallet.payRequests)
    }

    // regression: d625af8 fix(payments): finish a payment when its screen goes away
    @Test fun regression_d625af8_anUnclearTransferIsLookedUpNotPaidAgain() {
        wallet.invoiceExtraMsat = 0
        wallet.payError = "INTERNAL"
        wallet.lookupState = "pending"
        c.flow.send = FlowStore.Send(Destination.Wallet("w1", "Main"), "Main", amountSats = 1_000)
        open(R0.SEND_PREVIEW)
        waitForTag("pay-confirm")
        tag("pay-confirm").performClick()
        waitForText("This payment may have gone through", substring = true)

        wallet.lookupState = "settled"
        tag("pay-confirm").performClick()
        waitUntil { c.flow.send.result != null }
        assertEquals("one invoice, paid once", 1, wallet.payRequests.size)
        assertEquals(1, wallet.requests.count { it == "make_invoice" })
    }

    // regression: b9ea97a fix(sweep): check the invoice is for the amount being moved
    @Test fun regression_b9ea97a_aSweepIsNotPaidForAnotherAmount() {
        wallet.invoiceExtraMsat = 1_000
        instance.remoteWallets += RemoteWallet("w2", "Savings")
        instance.connections += "w2" to wallet.connectionString
        open(R0.sweep("w1", "w2"))
        waitForTag("sweep-start")
        waitUntil { Sweeps.current?.available != null }
        tag("sweep-start").performClick()
        waitForText(WRONG, substring = true)
        assertEquals(emptyList<String>(), wallet.payRequests)

        // Asked for the right amount, it goes out.
        wallet.invoiceExtraMsat = 0
        SweepRun(RemoteWallet("w1", "Main"), RemoteWallet("w2", "Savings")).start(c)
        waitUntil { wallet.payRequests.isNotEmpty() }
    }

    @After fun forgetTheSweep() { Sweeps.current = null }

    private companion object { const val WRONG = "The invoice doesn't match the amount you confirmed" }
}
