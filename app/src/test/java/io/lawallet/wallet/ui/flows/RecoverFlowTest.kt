package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.api.AccountTransfer
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An account recovered with its card, on both sides: the phone that gets it and the one that had it. */
class RecoverFlowTest : FlowTest() {
    private val side = """{"lightningAddresses":["ana@wallet.example"],"cards":1,"remoteWallets":2}"""
    private val recovered = """{"outcome":"recovered","recovery":{"lightningAddresses":["ana@wallet.example"],"cards":[{"id":"c1","title":"Blue card"}],
        "remoteWallets":[{"id":"r1","name":"Savings","isDefault":true},{"id":"r2","name":"Shop"}],"vouchers":1,"mergedIntoExisting":true}}"""

    private fun claims() = instance.requests.filter { it.path == "/api/activation-tokens/$TOKEN/claim" }.map { it.body }
    private fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Opens the card's recovery link. [merge]: the account here has data of its own. */
    private fun open(loggedIn: Boolean = true, merge: () -> Boolean = { true }, claim: (FakeInstance.Req) -> MockResponse = { instance.ok(recovered) }) {
        instance.answer = {
            when (it.path) {
                "/api/activation-tokens/$TOKEN" -> instance.ok("""{"tokenId":"$TOKEN","purpose":"RECOVER","card":{"id":"c1","title":"Blue card"}}""")
                "/api/activation-tokens/$TOKEN/recovery-check" -> instance.ok("""{"mergeRequired":${merge()},"existing":$side,"incoming":$side}""")
                "/api/activation-tokens/$TOKEN/claim" -> claim(it)
                "/api/remote-wallets/r1/balance" -> instance.ok("""{"balanceSats":1500}""")
                "/api/remote-wallets/r2/balance" -> instance.error(502, "unreachable")
                else -> null
            }
        }
        launch(loggedIn)
        waitForTag(if (loggedIn) "home-root" else "landing-login")
        Intents.routes.trySend(R0.activate(TOKEN))
        waitForText("Blue card")
    }

    @Test fun anAccountWithDataIsMergedOnlyIfTheUserAgrees() {
        open()
        waitForTag("activate-submit")
        tag("activate-submit").performClick()
        waitForTag("recover-merge-confirm")
        androidx.test.espresso.Espresso.pressBack()
        waitUntil { !shown("recover-merge-confirm") }
        assertTrue(claims().isEmpty())

        tag("activate-submit").performClick()
        waitForTag("recover-merge-confirm")
        tag("recover-merge-confirm").performClick()
        waitForTag("recover-success")
        assertTrue(claims().single(), "\"confirmMerge\":true" in claims().single())
        // The wallet that didn't answer is said to be unavailable, and isn't counted as empty.
        waitForTagText("recover-total", "1,500 sats")
        waitForText(context.getString(R.string.activate_recover_done_unavailable))
        waitForText("Shop")
        tag("recover-continue").performClick()
        waitForTag("home-root")
    }

    // The account got its first data between the check and the claim: the server refuses, and the user is asked after all.
    @Test fun aMergeThatBecameNecessaryIsStillAskedAbout() {
        var merge = false
        open(merge = { merge }, claim = {
            if ("\"confirmMerge\":true" in it.body) instance.ok(recovered)
            else { merge = true; MockResponse().setResponseCode(409).setBody("""{"error":{"message":"Merge?","details":{"reason":"RECOVERY_MERGE_REQUIRED"}}}""") }
        })
        waitForTag("activate-submit")
        tag("activate-submit").performClick()
        waitForTag("recover-merge-confirm")
        assertFalse(shown("recover-success"))
        tag("recover-merge-confirm").performClick()
        waitForTag("recover-success")
        assertEquals(2, claims().size)
    }

    @Test fun aRefusedRecoveryMovesNothingAndCanBeTriedAgain() {
        var refuse = true
        open(merge = { false }, claim = { if (refuse) instance.error(500, "Try later") else instance.ok("""{"outcome":"same-account"}""") })
        waitForTag("activate-submit")
        tag("activate-submit").performClick()
        waitForText("Try later")
        refuse = false
        tag("activate-submit").performClick()
        waitForTag("home-root") // the card was this account's all along
        assertFalse(shown("recover-success"))
    }

    // `/me` would give the new key a wallet of its own, which the recovered ones would then sit next to.
    @Test fun aNewKeyRecoversBeforeTheAccountIsEvenLookedAt() {
        open(loggedIn = false, merge = { false })
        rule.onNode(hasText(context.getString(R.string.activate_inlineAuth_nostr))).performClick()
        waitForTag("confirm-saved")
        val go = { rule.onNode(hasText(context.getString(R.string.activate_recover_createAndRecover))) }
        go().assertIsNotEnabled()
        tag("confirm-saved").performScrollTo().performClick()
        go().performClick()
        waitForTag("recover-success")
        waitUntil { "GET /api/users/me" in instance.paths() }
        val paths = instance.paths()
        assertTrue(paths.indexOf("POST /api/activation-tokens/$TOKEN/claim") < paths.indexOf("GET /api/users/me"))
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
    }

    @Test fun whoeverLostTheAccountIsToldUntilTheySayTheySawIt() {
        var seen = false
        var dismiss = { instance.error(500, "Try later") }
        instance.adjustMe = { if (seen) it else it.copy(accountTransfer = AccountTransfer("t1", "2026-01-02T03:04:05Z", "Blue card", listOf("ana@wallet.example"), 1, 1)) }
        instance.answer = { if (it.path == "/api/users/me/account-transfer/dismiss") dismiss() else null }
        launch()
        waitForTag("account-transfer-dismiss")
        waitForText("ana@wallet.example")
        androidx.test.espresso.Espresso.pressBack()
        rule.waitForIdle()
        assertTrue(shown("account-transfer-dismiss"))
        tag("account-transfer-dismiss").performClick()
        waitForText("Try later")
        dismiss = { seen = true; instance.ok("{}") }
        tag("account-transfer-dismiss").performClick()
        waitUntil { !shown("account-transfer-dismiss") }
    }

    private companion object { const val TOKEN = "tok_recover" }
}
