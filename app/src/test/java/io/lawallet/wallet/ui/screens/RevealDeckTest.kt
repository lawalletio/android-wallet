package io.lawallet.wallet.ui.screens

import android.app.Application
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.ui.LocalNav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w393dp-h852dp-mdpi")
class RevealDeckTest {
    @get:Rule val rule = createComposeRule()

    // regression: dce4819 fix(home): lay out Home's closed wallet deck after its first frame
    @Test fun regression_dce4819_theClosedDeckLaysOutItsCardsAfterHomesFirstFrame() {
        rule.mainClock.autoAdvance = false
        // Home's geometry is known (the deck has room) and the reveal is closed.
        val reveal = HomeReveal().apply { rootH = 2000f; headerBottom = 100f; balanceH = 200f }
        val composed = mutableSetOf<Int>()
        rule.setContent {
            CompositionLocalProvider(LocalNav provides rememberNavController()) {
                RevealDeck(reveal, listOf(1, 2, 3), { it }, header = {}, empty = {}) { card ->
                    SideEffect { composed += card }
                    Box(Modifier.height(80.dp))
                }
            }
        }
        rule.waitForIdle()
        assertEquals("cards laid out in the first frame", emptySet<Int>(), composed)
        // A few frames on, before any drag can open it: there, and measured while closed (the drag knows where it lands).
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertEquals(setOf(1, 2, 3), composed)
        assertTrue("listH=${reveal.listH}", reveal.listH > 0f)
    }

    // regression: 4ecb8c7 fix(home): open the wallet list over its cards when coming back to Home
    @Test fun regression_4ecb8c7_backToHomeWithTheListOpenItsCardsAreThereBeforeTheTransitionEnds() {
        lateinit var nav: NavHostController
        var reveal: HomeReveal? = null
        var reopen = false
        val composed = mutableSetOf<Int>()
        val slow = tween<Float>(2000)
        rule.setContent {
            nav = rememberNavController()
            CompositionLocalProvider(LocalNav provides nav) {
                NavHost(nav, "home", enterTransition = { fadeIn(slow) }, exitTransition = { fadeOut(slow) }) {
                    composable("home") {
                        // Composed afresh on the way back; like Home's pages, it opens again what was left open.
                        val r = remember { HomeReveal().apply { rootH = 2000f; headerBottom = 100f; balanceH = 200f; minTravel = 48f } }
                        reveal = r
                        LaunchedEffect(Unit) { if (reopen) r.reopen(animate = false) }
                        RevealDeck(r, listOf(1, 2, 3), { it }, header = {}, empty = {}) { card ->
                            SideEffect { composed += card }
                            Box(Modifier.height(80.dp))
                        }
                    }
                    composable("wallet") { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        rule.runOnIdle { reopen = true; nav.navigate("wallet") }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        composed.clear()
        rule.runOnIdle { nav.popBackStack() }
        // Well inside the pop transition (Home isn't settled yet): open, over its cards, at its real landing.
        rule.mainClock.advanceTimeBy(300)
        rule.waitForIdle()
        assertEquals(1f, reveal!!.progress)
        assertEquals(setOf(1, 2, 3), composed)
        assertTrue("listH=${reveal!!.listH}", reveal!!.listH > 0f)
    }
}
