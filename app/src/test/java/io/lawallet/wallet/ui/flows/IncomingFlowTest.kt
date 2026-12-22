package io.lawallet.wallet.ui.flows

import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import io.lawallet.wallet.R
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.ln.CashuProof
import io.lawallet.wallet.core.ln.CashuToken
import io.lawallet.wallet.core.ln.WithdrawParams
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Sats someone else pays: an LNURL-withdraw voucher and a Cashu token, claimed once each, whatever the other side answers. */
class IncomingFlowTest : FlowTest() {
    private val wallet get() = instance.wallet

    private fun open(route: String) {
        launch()
        waitForTagText("balance", "21,000")
        Intents.routes.trySend(route)
    }

    /** The bolt11 invoices handed to the voucher's callback. */
    private fun handedOver() = instance.requests.filter { it.path == "/withdraw" }.map { Regex("pr=([^&]+)").find(it.query!!)!!.groupValues[1] }

    /** The wallet is asked every 3 s whether the sats are in: on the looper's clock, which only moves when it's told to. */
    private fun landed(tag: String) = waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun voucher(min: Long = 1_000, max: Long = 1_000) {
        wallet.invoiceExtraMsat = 0
        c.flow.withdraw = WithdrawParams("${instance.url}/withdraw?id=7", "k1", "", min, max, "test")
        open(R0.WITHDRAW)
        waitForTag("withdraw-cta")
    }

    // regression: 4b30567 fix(payments): don't fail a claim over its sound
    // Robolectric has no audio, like a phone out of audio tracks: the chime threw and a claimed voucher read as failed.
    @Test fun regression_4b30567_aVoucherIsClaimedForItsAmountAndSaysWhenItLanded() {
        voucher()
        tag("withdraw-cta").performClick()
        landed("withdraw-phase-won")
        assertEquals(listOf(1_000_000L), handedOver().map { Bolt11.decode(it).amountMsat })
        // The voucher's own query stays, with its k1.
        val query = instance.requests.first { it.path == "/withdraw" }.query!!
        assertTrue(query, "id=7" in query && "k1=k1" in query)
        rule.onNode(hasText("Collect")).performClick()
        waitForTag("home-root")
        assertNull(c.flow.withdraw)
    }

    @Test fun aRefusedVoucherSaysWhyAndCanBeTriedAgain() {
        instance.answer = { if (it.path == "/withdraw") instance.ok("""{"status":"ERROR","reason":"Voucher is not ready"}""") else null }
        voucher()
        tag("withdraw-cta").performClick()
        waitForText("Voucher is not ready")
        instance.answer = { null }
        tag("withdraw-cta").performClick()
        landed("withdraw-phase-won")
        assertEquals(2, handedOver().size)
    }

    // The callback took the invoice and its answer was lost: it isn't called a success.
    @Test fun aVoucherWhoseAnswerIsLostIsNotCalledClaimed() {
        instance.answer = { if (it.path == "/withdraw") MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) else null }
        voucher()
        tag("withdraw-cta").performClick()
        waitForText("Could not reach the withdraw service")
        tag("withdraw-cta").assertIsEnabled()
        assertTrue(rule.onAllNodes(hasTestTag("withdraw-phase-won")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aVoucherIsLeftAloneWithoutAWalletToTakeIt() {
        instance.nwcInMe = false
        instance.remoteWallets = emptyList()
        c.flow.withdraw = WithdrawParams("${instance.url}/withdraw?id=7", "k1", "", 1_000, 1_000, "test")
        launch()
        waitForTag("home-root")
        Intents.routes.trySend(R0.WITHDRAW)
        waitForText(context.getString(R.string.withdraw_noWallet))
        tag("withdraw-cta").performClick()
        // Said twice now: the card, and why the claim stopped.
        waitUntil { rule.onAllNodes(hasText(context.getString(R.string.withdraw_noWallet))).fetchSemanticsNodes().size == 2 }
        assertTrue(handedOver().isEmpty())
        assertNotNull(c.flow.withdraw) // still there to claim once a wallet is added
    }

    @Test fun aVoucherOnlyTakesAnAmountInItsRange() {
        voucher(min = 100, max = 2_000)
        tag("key-5").performClick() // 20005
        waitForText("20,005")
        tag("withdraw-cta").assertIsNotEnabled()
        repeat(3) { tag("key-backspace").performClick() } // 20
        tag("withdraw-cta").assertIsNotEnabled()
        tag("key-5").performClick() // 205
        tag("withdraw-cta").assertIsEnabled().performClick()
        landed("withdraw-phase-won")
        assertEquals(listOf(205_000L), handedOver().map { Bolt11.decode(it).amountMsat })
    }

    // ---- Cashu --------------------------------------------------------------------------------------------------

    private val melts get() = instance.requests.filter { it.path == "/mint/v1/melt/bolt11" }
    private var melt: () -> MockResponse = { instance.ok("""{"state":"PAID"}""") }

    /** A mint that keeps a 10 sat reserve, and a token of 1,000 sats of it. */
    private fun token(unit: String = "sat") {
        wallet.invoiceExtraMsat = 0
        instance.answer = { req ->
            when (req.path) {
                "/mint/v1/keysets" -> instance.ok("""{"keysets":[{"id":"00ab","unit":"sat","active":true}]}""")
                "/mint/v1/melt/quote/bolt11" -> {
                    val sats = Bolt11.decode(Json.parseToJsonElement(req.body).jsonObject["request"]!!.jsonPrimitive.content).amountMsat!! / 1000
                    instance.ok("""{"quote":"q$sats","amount":$sats,"fee_reserve":10,"state":"UNPAID"}""")
                }
                "/mint/v1/melt/bolt11" -> melt()
                else -> null
            }
        }
        c.flow.cashu = CashuToken("${instance.url}/mint", unit, "Lunch", listOf(CashuProof("00ab", 1_000, "secret", "02aa")))
        open(R0.CASHU)
        // The coin never stops turning: from here the clock moves only while something is awaited.
        rule.mainClock.autoAdvance = false
        watch("cashu-cta")
        rule.mainClock.advanceTimeBy(1_000) // slid in: it takes taps
    }

    private fun elapse() { rule.mainClock.advanceTimeBy(64); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64)) }
    private fun watch(tag: String) = waitUntil(20_000) { elapse(); rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun watchText(text: String) = waitUntil(20_000) { elapse(); rule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aTokenIsMeltedIntoTheWalletLessTheMintsFee() {
        token()
        tag("cashu-cta").performClick()
        watch("cashu-phase-won")
        watchText("990 sats landed")
        val sent = Json.parseToJsonElement(melts.single().body).jsonObject
        assertEquals("q990", sent["quote"]!!.jsonPrimitive.content)
        assertEquals("secret", sent["inputs"]!!.jsonArray.single().jsonObject["secret"]!!.jsonPrimitive.content)
        watch("home-root")
        assertNull(c.flow.cashu)
    }

    @Test fun aSpentTokenSaysSoAndNothingIsCelebrated() {
        melt = { instance.ok("""{"detail":"Token already spent","code":11001}""").setResponseCode(400) }
        token()
        tag("cashu-cta").performClick()
        watchText("Token already spent")
        tag("cashu-cta").assertExists()
        assertEquals(1, melts.size)
        assertTrue(!c.flow.cashuRun.done)
    }

    // The mint may have paid when its answer is lost: the token stays on screen, and trying again is up to its owner.
    @Test fun aTokenWhoseAnswerIsLostIsKeptForAnotherTry() {
        melt = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        token()
        tag("cashu-cta").performClick()
        waitUntil { elapse(); c.flow.cashuRun.error != null }
        assertTrue(!c.flow.cashuRun.done)
        assertTrue(c.flow.cashu != null)
        melt = { instance.ok("""{"state":"PAID"}""") }
        watch("cashu-cta")
        tag("cashu-cta").performClick()
        watch("cashu-phase-won")
        assertEquals("the same proofs both times", 1, melts.map { Json.parseToJsonElement(it.body).jsonObject["inputs"] }.distinct().size)
    }

    // The mint is still routing: the wallet's own invoice says when the sats are in.
    @Test fun aPendingMeltWaitsForTheWalletsInvoice() {
        melt = { instance.ok("""{"state":"PENDING"}""") }
        token()
        tag("cashu-cta").performClick()
        watch("cashu-phase-claiming")
        assertTrue(!c.flow.cashuRun.landed)
        watch("cashu-phase-won")
        assertTrue("lookup_invoice" in wallet.requests)
    }

    @Test fun aTokenInAnotherUnitIsNotTouched() {
        token(unit = "usd")
        tag("cashu-cta").performClick()
        watchText("Unsupported unit")
        assertTrue(melts.isEmpty())
        assertTrue("make_invoice" !in wallet.requests)
    }
}
