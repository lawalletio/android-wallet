package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class ReceiveFlowTest : FlowTest() {
    private fun openReceive() {
        waitForTag("home-root")
        waitUntil { c.wallet.client.value != null }
        tag("nav-receive").performClick()
        waitForTag("receive-address")
        // The QR draws off the main thread: a screenshot before it lands catches the spinner.
        waitForTag("qr-image")
    }

    @Test fun showsTheLightningAddress() {
        launch()
        openReceive()
        shot("receive_address")
    }

    @Config(qualifiers = "+es")
    @Test fun lightningAddressInSpanish() {
        launch()
        openReceive()
        shot("receive_address")
    }

    @Test fun requestAnAmountShowsTheInvoiceUntilItIsPaid() {
        launch()
        openReceive()
        tag("request-amount").performClick()
        waitForTag("receive-continue")
        listOf("1", "0", "0", "0").forEach { tag("key-$it").performClick() }
        // Hold the invoice screen's lookup_invoice polling (it only runs in the foreground) until the screenshot.
        c.wallet.active.value = false
        tag("receive-continue").performClick()

        waitForTagText("invoice-amount", "1,000")
        assertTrue("make_invoice" in instance.wallet.requests)
        assertEquals(1_000L, c.flow.receive.amountSats)
        shot("receive_invoice")

        // The fake wallet reports every invoice as settled: the screen moves on to the summary.
        c.wallet.active.value = true
        waitForText("Payment received")
        assertTrue("lookup_invoice" in instance.wallet.requests)
    }

    @Test fun anExpiredInvoiceSaysSoAndHidesItsQr() {
        launch()
        openReceive()
        c.wallet.active.value = false // the fake wallet would report it as paid
        c.flow.receive = FlowStore.Receive(1_000, null, FakeInstance.invoice(1_000, expirySeconds = 4), "00")
        Intents.routes.trySend(R0.RECEIVE_INVOICE)
        waitForText("Waiting for payment…")
        waitForTag("invoice-expired")
        tag("qr-image").assertDoesNotExist()
        rule.onNodeWithText("Waiting for payment…").assertDoesNotExist()
        rule.onNodeWithText("Generate new invoice").performClick()
        waitForTag("receive-address")
    }

    @Test fun offlineWithoutTheAccountSaysSoAndRetries() {
        runBlocking { c.session.loginWithSecret(FakeInstance.throwawaySecret(), "nsec", loadMe = false) }
        instance.offline = true
        launch(loggedIn = false)
        waitForTag("home-root")
        waitUntil { c.session.offline.value }
        Intents.routes.trySend(R0.RECEIVE)
        waitForTag("receive-offline")
        instance.offline = false
        rule.onNodeWithText("Retry").performClick()
        waitForTag("receive-address")
    }
}
