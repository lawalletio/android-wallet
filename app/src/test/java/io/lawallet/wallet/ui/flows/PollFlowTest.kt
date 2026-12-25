package io.lawallet.wallet.ui.flows

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.Poll
import io.lawallet.wallet.core.api.PollOption
import io.lawallet.wallet.core.api.PollResponse
import io.lawallet.wallet.core.api.PollState
import io.lawallet.wallet.core.apiJson
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.pollCacheKey
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The community's polls: ranking, one choice and free text, answered once or changed later, and what a closed one shows. */
class PollFlowTest : FlowTest() {
    @Volatile private var poll = Poll(slug = SLUG, title = "Which network?", options = listOf(PollOption("tron", "Tron"), PollOption("polygon", "Polygon"), PollOption("liquid", "Liquid")))
    @Volatile private var response: PollResponse? = null
    /** Instead of taking an answer. */
    @Volatile private var refusal: (() -> MockResponse)? = null

    /** The server's side of a poll, over [FakeInstance]. */
    private fun serve(req: FakeInstance.Req): MockResponse? = when (req.path) {
        "/api/polls/$SLUG" -> instance.ok(apiJson.encodeToString(PollState.serializer(), PollState(poll, response)))
        "/api/polls/$SLUG/response" -> refusal?.invoke() ?: PollResponse(choices(req)).let {
            response = it
            instance.ok("""{"response":${apiJson.encodeToString(PollResponse.serializer(), it)}}""")
        }
        else -> null
    }
    private fun choices(req: FakeInstance.Req) = apiJson.parseToJsonElement(req.body).jsonObject["choices"]!!.jsonArray.map { it.jsonPrimitive.content }
    private fun answers() = sent("PUT /api/polls/$SLUG/response").map(::choices)

    private fun open(p: Poll = poll, answered: List<String>? = null) {
        poll = p
        response = answered?.let { PollResponse(it) }
        instance.answer = ::serve
        launch()
        waitForTag("balance")
        go(R0.poll(SLUG))
        waitForTag("poll-$SLUG")
    }
    private fun ranks(vararg order: String) = order.forEachIndexed { i, id -> tag("poll-row-$id").assert(hasAnyDescendant(hasText("${i + 1}"))) }
    /** What a screen reader does instead of dragging. */
    private fun move(id: String, label: Int) = rule.runOnUiThread { tag("poll-row-$id").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == str(label) }.action() }
    private fun submitted() { toast(str(R.string.poll_saved)); waitUntil { !tagged("poll-$SLUG") } }

    // ---------- ranking ----------

    @Test fun rankingSkippingAndAddingYourOwn() {
        open(poll.copy(allowCustom = true, description = "For the USDT wallet"))
        waitForTag("poll-row-tron")
        assertTrue(textShown("For the USDT wallet"))
        ranks("tron", "polygon", "liquid")
        waitForEnabled("poll-submit") // the order as it comes is an answer
        move("tron", R.string.poll_move_down)
        ranks("polygon", "tron", "liquid")
        move("polygon", R.string.poll_move_up) // already first
        ranks("polygon", "tron", "liquid")
        press("poll-remove-liquid")
        waitForTag("poll-skipped-liquid")
        assertFalse(tagged("poll-row-liquid"))
        press("poll-add-custom")
        waitForTag("poll-custom-field")
        assertTrue(disabled("modal-action"))
        tag("poll-custom-field").performTextInput("  Ethereum ")
        press("modal-action")
        waitForTag("poll-row-custom:Ethereum")
        assertFalse("one of your own at most", tagged("poll-add-custom"))
        press("poll-skipped-liquid")
        waitUntil { tagged("poll-row-liquid") }
        ranks("polygon", "tron", "custom:Ethereum", "liquid")
        press("poll-remove-liquid")
        press("poll-submit")
        submitted()
        assertEquals(listOf(listOf("polygon", "tron", "custom:Ethereum")), answers())
    }

    @Test fun aRankingWithEverythingSkippedIsNoAnswer() {
        open()
        waitForTag("poll-row-tron")
        for (id in listOf("tron", "polygon", "liquid")) press("poll-remove-$id")
        waitUntil { disabled("poll-submit") }
    }

    @Test fun anAnswerCanBeChangedLater() {
        open(answered = listOf("liquid", "tron"))
        waitForTag("poll-row-liquid")
        waitForRes(R.string.poll_update)
        ranks("liquid", "tron")
        assertTrue(tagged("poll-skipped-polygon")) // left out last time
        assertTrue("nothing to save yet", disabled("poll-submit"))
        move("tron", R.string.poll_move_up)
        waitForEnabled("poll-submit")
        press("poll-submit")
        submitted()
        go(R0.poll(SLUG)) // again: from the cache at once, then the server's
        waitForTag("poll-row-tron")
        ranks("tron", "liquid")
        assertTrue(disabled("poll-submit"))
        assertEquals(listOf(listOf("tron", "liquid")), answers())
    }

    // ---------- one choice, and text ----------

    @Test fun pickingOne() {
        open(poll.copy(type = "SINGLE_CHOICE", allowCustom = true, updatable = false))
        waitForTag("poll-row-tron")
        assertTrue("nothing picked", disabled("poll-submit"))
        assertTrue(textShown(str(R.string.poll_one_time)))
        press("poll-add-custom")
        waitForTag("poll-custom-field")
        tag("poll-custom-field").performTextInput("Ark")
        press("modal-action")
        waitForEnabled("poll-submit") // picked as it's added
        press("poll-remove-custom:Ark")
        waitUntil { disabled("poll-submit") }
        press("poll-row-tron")
        press("poll-row-polygon")
        waitForEnabled("poll-submit")
        press("poll-submit")
        submitted()
        assertEquals(listOf(listOf("polygon")), answers())
        // One-time: read-only from now on.
        go(R0.poll(SLUG))
        waitForTag("poll-saved")
        assertTrue(textShown(str(R.string.poll_saved_locked)))
        assertFalse(tagged("poll-submit"))
        assertFalse(tag("poll-row-tron").fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
    }

    @Test fun writingAnAnswer() {
        open(poll.copy(type = "TEXT", options = emptyList()))
        waitForTag("poll-text")
        assertTrue(disabled("poll-submit"))
        tag("poll-text").performTextInput("   ")
        assertTrue(disabled("poll-submit"))
        tag("poll-text").performTextReplacement(" More " + "x".repeat(400))
        waitForText("280/280")
        press("poll-submit")
        submitted()
        assertEquals(listOf(listOf("custom:More " + "x".repeat(274))), answers())
        go(R0.poll(SLUG))
        waitForText("More", substring = true)
        waitForRes(R.string.poll_update)
    }

    // ---------- the server says no ----------

    @Test fun answeredElsewhereMeanwhile() {
        open(poll.copy(updatable = false))
        waitForTag("poll-row-tron")
        refusal = { response = PollResponse(listOf("polygon")); instance.error(409, "Already answered") }
        press("poll-submit")
        waitForText("Already answered")
        waitForTag("poll-saved")
        ranks("polygon")
        assertFalse(tagged("poll-submit"))
    }

    @Test fun aFailureKeepsTheAnswerToTryAgain() {
        open()
        waitForTag("poll-row-tron")
        move("tron", R.string.poll_move_down)
        refusal = { instance.error(500, "Try later") }
        press("poll-submit")
        waitForText("Try later")
        ranks("polygon", "tron", "liquid")
        refusal = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        waitForEnabled("poll-submit")
        press("poll-submit")
        waitForRes(R.string.poll_error)
        refusal = null
        waitForEnabled("poll-submit")
        press("poll-submit")
        submitted()
        assertEquals(listOf("polygon", "tron", "liquid"), response!!.choices)
    }

    @Test fun offlineShowsTheLastOneSeenOrSaysThereIsNone() {
        c.prefs.setCached(pollCacheKey("seen"), PollState.serializer(), PollState(poll.copy(slug = "seen"), PollResponse(listOf("tron"))))
        launch()
        waitForTag("balance")
        instance.offline = true
        go(R0.poll("seen"))
        waitForTag("poll-row-tron")
        back()
        go(R0.poll("other"))
        waitForRes(R.string.poll_unavailable)
        back()
        instance.offline = false
        go(R0.poll("missing")) // a 404
        waitForRes(R.string.poll_unavailable)
        assertNull(c.prefs.cached(pollCacheKey("missing"), PollState.serializer()))
    }

    // ---------- closed ----------

    // regression: f21a4c8 fix(polls): show a closed poll's saved answer, and only when there is one
    @Test fun regression_f21a4c8_aClosedPollNobodyAnsweredDoesNotSayItWasSaved() {
        open(poll.copy(status = "CLOSED"))
        waitForRes(R.string.poll_closed)
        assertFalse(tagged("poll-submit"))
        assertFalse(tagged("poll-remove-tron"))
        rule.waitForIdle()
        assertFalse(tagged("poll-saved"))
    }

    @Test fun regression_f21a4c8_choicesNeverSentAreNotShownAsTheSavedOnes() {
        // The server's answer comes while the user is already sorting the cached poll: it closed meanwhile.
        c.prefs.setCached(pollCacheKey(SLUG), PollState.serializer(), PollState(poll, PollResponse(listOf("liquid", "tron"))))
        val go = java.util.concurrent.CountDownLatch(1)
        poll = poll.copy(status = "CLOSED")
        response = PollResponse(listOf("liquid", "tron"))
        instance.answer = { if (it.path == "/api/polls/$SLUG") go.await(20, java.util.concurrent.TimeUnit.SECONDS); serve(it) }
        launch()
        waitForTag("balance")
        go(R0.poll(SLUG))
        waitForTag("poll-row-tron")
        move("tron", R.string.poll_move_up)
        ranks("tron", "liquid")
        go.countDown()
        waitForTag("poll-saved")
        ranks("liquid", "tron")
    }

    private companion object { const val SLUG = "usdt-network" }
}
