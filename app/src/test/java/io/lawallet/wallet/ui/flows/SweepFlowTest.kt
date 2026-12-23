package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import io.lawallet.wallet.R
import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.SweepRun
import io.lawallet.wallet.ui.screens.Sweeps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The sweep screen: moving everything from "Main" to "Savings", stopping it, and what it says when it can't tell. */
class SweepFlowTest : FlowTest() {
    private val source get() = instance.wallet
    private val savings = FakeNwcWallet(nip44 = true)

    @Before fun twoWallets() {
        savings.start()
        savings.invoiceExtraMsat = 0
        source.invoiceExtraMsat = 0
    }
    @After fun forget() {
        Sweeps.current = null; Sweeps.deleteAfter = null; Sweeps.deletePrompt = null
        savings.dropConnections()
        runCatching { savings.server.shutdown() }
    }

    private fun open(balanceSats: Long) {
        source.balanceMsat = balanceSats * 1000
        instance.remoteWallets += RemoteWallet("w2", "Savings")
        instance.connections += "w2" to savings.connectionString
        launch()
        waitForTag("home-root")
        show()
    }
    private fun show() {
        Intents.routes.trySend(R0.sweep("w1", "w2"))
        waitForTag("sweep")
    }
    private fun start() {
        waitUntil { Sweeps.current?.available != null }
        tag("sweep-start").performClick()
    }
    private fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aFinishedSweepGoesHomeAndOffersToDeleteTheEmptiedWallet() {
        open(1_000)
        Sweeps.deleteAfter = "w1"
        start()
        waitUntil { !shown("sweep") }
        waitForTag("home-root")
        assertEquals(1, source.payRequests.size)
        assertNull(Sweeps.current)
        waitForText(context.getString(R.string.rw_delete_confirm))
    }

    @Test fun anEmptyWalletHasNothingToSweep() {
        open(0)
        waitUntil { Sweeps.current?.available == 0L }
        rule.waitForIdle()
        tag("sweep-start").assertIsNotEnabled()
    }

    // Leaving doesn't stop it, and coming back finds the same run, not a new one to start.
    @Test fun aRunningSweepIsPickedUpAgainAndStopped() {
        source.holdPayments = true
        open(2_500)
        start()
        waitUntil { source.heldPayments.isNotEmpty() }
        val run = Sweeps.current
        back()
        waitUntil { !shown("sweep") }
        show()
        waitForTag("sweep-stop")
        assertEquals(run, Sweeps.current)
        tag("sweep-stop").performClick()
        waitForText(context.getString(R.string.sweep_stopping))
        tag("sweep-stop").assertIsNotEnabled()
        source.releasePayments()
        waitForText(context.getString(R.string.sweep_stopped))
        assertEquals(1, source.payRequests.size)
        tag("sweep-done").performClick()
        waitUntil { !shown("sweep") }
        assertNull(Sweeps.current)
    }

    // regression: d2695d9 fix(sweep): don't offer to delete a wallet whose sweep failed or was stopped
    @Test fun regression_d2695d9_aWalletThatWasNotEmptiedIsNotOfferedForDeletion() {
        source.payError = "INTERNAL"; source.lookupState = "pending"; source.hideBalanceAfterPaying = true
        open(2_500)
        Sweeps.deleteAfter = "w1"
        start()
        waitForText(context.getString(R.string.pay_maybeSent))
        assertEquals(SweepRun.Phase.Failed, Sweeps.current?.phase)
        assertEquals(1, source.payRequests.size)
        tag("sweep-done").performClick()
        waitUntil { !shown("sweep") }
        rule.waitForIdle()
        assertNull(Sweeps.deletePrompt)
        assertTrue(rule.onAllNodes(hasText(context.getString(R.string.rw_delete_confirm))).fetchSemanticsNodes().isEmpty())
    }
}
