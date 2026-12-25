package io.lawallet.wallet.ui.flows

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import io.lawallet.wallet.R
import io.lawallet.wallet.core.store.PaymentDestination
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.ActivitySearch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The list of payments (older pages, runs, the timeline) and what a payment's receipt says. */
class ActivityFlowTest : FlowTest() {
    @Before fun clearSearch() = ActivitySearch.reset()
    @After fun clearSearchAfter() = ActivitySearch.reset()

    private val day = 86_400L
    /** A payment as the wallet reports it; settled unless it has a [state]. */
    private fun payment(hash: String, at: Long, sats: Long = 10, incoming: Boolean = true, description: String? = "p-$hash", state: String? = null, fee: Long = 0) = buildJsonObject {
        put("type", if (incoming) "incoming" else "outgoing"); put("amount", sats * 1000); put("payment_hash", hash); put("invoice", "lnbc1fake")
        if (description != null) put("description", description)
        put("fees_paid", fee * 1000); put("created_at", at)
        if (state == null) put("settled_at", at + 5) else put("state", state)
    }
    private fun rows() = rule.onAllNodes(hasTestTag("tx-row"), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun lookups() = instance.wallet.requests.count { it == "lookup_invoice" }

    private fun home(vararg history: JsonObject) { instance.wallet.history = history.toList(); launch(); waitUntil { rows() > 0 } }
    private fun raise() { tag("home-activity").performTouchInput { swipeUp(startY = top + 20f, endY = top - 600f) }; waitForTag("activity-search") }
    private fun open(text: String) {
        rule.onAllNodes(hasTestTag("tx-row") and androidx.compose.ui.test.hasAnyDescendant(hasText(text)), useUnmergedTree = true).onFirst().performClick()
        waitForTag("receipt-amount")
    }

    @Test fun olderPaymentsComeInAsTheListIsScrolledUntilTheLast() {
        val all = List(60) { payment("h%02d".format(it), 1_700_000_000 - it * 3 * day) }
        home(*all.toTypedArray())
        waitUntil { c.wallet.recent.value.size == 25 }
        settle()
        assertEquals(25, c.wallet.recent.value.size) // docked, only what's needed is asked for
        raise()
        repeat(8) {
            val last = tag("home-activity").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.CollectionInfo].rowCount
            if (last > 0) tag("home-activity").performScrollToIndex(last - 1)
            settle(300)
        }
        waitUntil { c.wallet.recent.value.size == 60 }
        assertEquals(all.map { it["payment_hash"].toString().trim('"') }, c.wallet.recent.value.map { it.paymentHash })
        // The end is the end: no page is asked for again.
        val asked = instance.wallet.requests.count { it == "list_transactions" }
        settle()
        assertEquals(asked, instance.wallet.requests.count { it == "list_transactions" })
        waitForText(str(R.string.activity_end))
    }

    @Test fun theTimelineJumpsToAnotherMonth() {
        home(*Array(24) { payment("h%02d".format(it), 1_700_000_000 - it * 20 * day) })
        raise()
        tag("home-activity").performTouchInput { swipeUp(startY = bottom - 300f, endY = bottom - 500f) }
        waitForTag("activity-scrubber")
        assertFalse(textShown("p-h23"))
        tag("activity-scrubber").performTouchInput { down(Offset(centerX, top + 20f)); moveTo(Offset(centerX, centerY)); moveTo(Offset(centerX, bottom - 1f)); up() }
        waitForText("p-h23")
    }

    // An hourly fee would bury everything else: a run of it is one row, and each payment is still there.
    @Test fun aRunOfTheSamePaymentIsOneRowThatOpens() {
        home(*Array(3) { payment("fee$it", 1_700_000_000L - it * 60, sats = 7, incoming = false, description = "Hosting fee") }, payment("tea", 1_699_990_000, description = "Tea"))
        waitForTag("tx-group")
        assertEquals(1, rows())
        assertTrue(textShown("−21"))
        raise()
        tag("tx-group").performClick()
        waitUntil { rows() == 4 }
        open("Hosting fee")
        waitForRes(R.string.activity_detail_sent)
    }

    @Test fun aSentPaymentSaysToWhomAndPaysThemAgain() {
        home(payment("h1", 1_700_000_000, sats = 1_234, incoming = false, description = "x", fee = 3))
        c.prefs.rememberDestination("h1", PaymentDestination("friend@example.com", comment = "For the pizza", savedAt = 1))
        instance.wallet.lookupState = null
        open("−1,234")
        waitForTagText("receipt-amount", "1,234")
        listOf(R.string.activity_detail_sent, R.string.activity_detail_to, R.string.activity_detail_networkFee).forEach { waitForRes(it) }
        assertTrue(textShown("For the pizza"))
        assertTrue(textShown(str(R.string.common_sats, "3")))
        press("recipient-chip")
        waitUntil { !tagged("receipt-amount") }
        // It starts a new payment to them: nothing is paid yet, and no amount is carried over.
        assertEquals(io.lawallet.wallet.core.ln.DestinationParser.parse("friend@example.com"), c.flow.send.destination)
        assertEquals(null, c.flow.send.amountSats)
        assertEquals(null, c.flow.send.bolt11)
        assertTrue("pay_invoice" !in instance.wallet.requests)
    }

    // A payment between two addresses of the same wallet has both sides under one hash.
    @Test fun aSentPaymentIsNotTurnedIntoAReceivedOne() {
        home(payment("both", 1_700_000_000, sats = 500, incoming = false, description = "Out"), payment("both", 1_699_999_000, sats = 500, description = "In"))
        open("Out") // the wallet looks it up as received, for 5 sats
        waitUntil { lookups() > 0 }
        settle()
        assertTrue(textShown(str(R.string.activity_detail_sent)))
        waitForTagText("receipt-amount", "500")
    }

    @Test fun aPendingPaymentTurnsPaidWhenTheWalletSaysSo() {
        instance.wallet.lookupState = "pending"
        home(payment("wait", 1_700_000_000, sats = 5, state = "pending"), payment("bad", 1_699_999_000, incoming = false, state = "failed"))
        open("p-wait")
        waitForRes(R.string.activity_detail_pending)
        waitUntil { lookups() > 0 }
        settle()
        assertTrue(textShown(str(R.string.activity_detail_pending)))
        back()
        waitForTag("home-activity")
        instance.wallet.lookupState = "settled"
        open("p-wait")
        waitForRes(R.string.activity_detail_received)
        back()
        waitForTag("home-activity")
        instance.wallet.lookupState = null // it knows nothing more about this one
        open("p-bad")
        waitForRes(R.string.activity_detail_failed)
        assertFalse(textShown(str(R.string.activity_detail_sent)))
    }

    @Test fun theProofIsShownOnlyWhenAsked() {
        home(payment("proof-hash", 1_700_000_000, incoming = false))
        instance.wallet.lookupState = null
        open("p-proof-hash")
        assertFalse(textShown("proof-hash"))
        press("proof-toggle")
        waitForText("proof-hash")
        assertTrue(textShown(str(R.string.shared_receipt_notProvided))) // no preimage: it doesn't make one up
        press("proof-toggle")
        waitUntil { !textShown("proof-hash") }
    }

    @Test fun aPaymentThisPhoneDoesNotKnowIsLookedUp() {
        home(payment("h1", 1_700_000_000))
        go(R0.activity("older"))
        waitForTagText("receipt-amount", "5")
        waitForRes(R.string.activity_detail_received)
    }

    // regression: 2303329 fix(activity): say that a payment wasn't found instead of loading forever
    @Test fun regression_2303329_aPaymentNobodyKnowsSaysSo() {
        instance.wallet.lookupState = null
        home(payment("h1", 1_700_000_000))
        go(R0.activity("gone"))
        waitForRes(R.string.activity_detail_notFound)
    }

    // regression: c7b5c9a fix(activity): only say a payment wasn't found when the wallet says so
    @Test fun regression_c7b5c9a_aLostAnswerDoesNotSayThePaymentIsntThere() {
        home(payment("h1", 1_700_000_000))
        // The code the client itself gives a wallet that never answers (after 20 s).
        instance.wallet.lookupState = null
        instance.wallet.lookupError = "TIMEOUT"
        go(R0.activity("gone"))
        waitForRes(R.string.activity_loadFailed)
        assertFalse(textShown(str(R.string.activity_detail_notFound)))
        back()
        waitForTag("home-root")
        // The relay refuses the question: the wallet never hears it.
        instance.wallet.lookupError = "NOT_FOUND"
        instance.wallet.relayOk = false
        go(R0.activity("gone"))
        waitForRes(R.string.activity_loadFailed)
        assertFalse(textShown(str(R.string.activity_detail_notFound)))
    }

    // regression: c7b5c9a fix(activity): only say a payment wasn't found when the wallet says so
    @Test fun regression_c7b5c9a_aReceiptOpenedBeforeTheWalletConnectsWaitsForIt() {
        instance.nwcInMe = false
        instance.remoteWallets = emptyList()
        launch()
        waitForTag("home-root")
        assertEquals(null, c.wallet.client.value)
        go(R0.activity("h9"))
        settle()
        assertFalse(textShown(str(R.string.activity_detail_notFound)) || textShown(str(R.string.activity_loadFailed)))
        instance.nwcInMe = true
        kotlinx.coroutines.runBlocking { c.session.refreshMe() }
        waitForTag("receipt-amount")
    }

    /** Time for what must not happen to happen. */
    private fun settle(ms: Long = 1_000) { val end = System.currentTimeMillis() + ms; waitUntil { System.currentTimeMillis() > end } }
}
