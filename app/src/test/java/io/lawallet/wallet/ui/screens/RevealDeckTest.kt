package io.lawallet.wallet.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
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
}
