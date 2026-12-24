package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.Ntag424Info
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletCard
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.findOwnCard
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** My Cards: which wallet a card spends from, turning it off, and telling the account's own cards from a stranger's. */
class CardsFlowTest : FlowTest() {
    private val red = WalletCard("card-red", title = "Red", remoteWalletId = "w1", ntag424 = Ntag424Info(cid = "04AABBCCDDEE80"))
    private val blue = WalletCard("card-blue", title = "Blue", remoteWalletId = "w2")
    private val old = WalletCard("card-old", title = "Aged", remoteWalletId = "w1", blocked = true)

    private fun card(id: String) = instance.cards.single { it.id == id }
    private fun cached() = c.prefs.cached("cards", kotlinx.serialization.builtins.ListSerializer(WalletCard.serializer()))

    private fun open(vararg cards: WalletCard, first: String = cards.first().id) {
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings"), RemoteWallet("w3", "Paused", status = "DISABLED"))
        instance.walletSats = mapOf("w2" to 5_000L)
        instance.cards = cards.toList()
        launch()
        waitForTag("home-root")
        go(R0.CARDS)
        waitForTag("card-$first")
    }
    private fun toggle() = tag("card-toggle").performClick()
    private fun pick(wallet: String) {
        press("card-wallet")
        waitForTag("pick-wallet-$wallet")
        press("pick-wallet-$wallet")
    }

    // ---------- turning it off ----------

    @Test fun aCardTurnedOffStopsPayingUntilItIsTurnedOnAgain() {
        open(red)
        waitForText("21,000")
        tag("card-toggle").assertIsOn()
        toggle()
        toast(str(R.string.settings_cardsScreen_disabledToast, "Red"))
        assertTrue(card("card-red").disabled)
        waitForRes(R.string.settings_cardsScreen_status_Disabled)
        toggle()
        toast(str(R.string.settings_cardsScreen_enabledToast, "Red"))
        assertFalse(card("card-red").disabled)
        tag("card-toggle").assertIsOn()
    }

    // Shown as off while it still pays, a lost card would be spent from.
    @Test fun aCardThatCouldNotBeTurnedOffIsShownAsOn() {
        open(red)
        instance.answer = { if (it.method == "PATCH") instance.error(500, "") else null }
        toggle()
        waitUntil { sent("PATCH /api/wallet/cards/card-red").size == 1 }
        waitForRes(R.string.settings_cardsScreen_status_Active)
        waitUntil { org.robolectric.shadows.ShadowToast.getLatestToast() != null }
        tag("card-toggle").assertIsOn()
        assertFalse(cached()!!.single().disabled)
        // Asked again, it's off.
        instance.answer = { null }
        toggle()
        toast(str(R.string.settings_cardsScreen_disabledToast, "Red"))
        tag("card-toggle").assertIsOff()
        assertTrue(cached()!!.single().disabled)
    }

    @Test fun aBlockedCardCannotBeChanged() {
        open(old)
        waitForRes(R.string.settings_cardsScreen_status_Blocked)
        assertTrue(rule.onAllNodes(hasTestTag("card-toggle") and androidx.compose.ui.test.isNotEnabled()).fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodes(hasTestTag("card-wallet") and hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    // ---------- the wallet it pays from ----------

    @Test fun aCardPaysFromTheWalletPicked() {
        open(red)
        waitForText("21,000")
        press("card-wallet")
        waitForTag("card-wallet-picker")
        waitForTag("pick-wallet-Savings")
        assertFalse(tagged("pick-wallet-Paused")) // it couldn't pay
        press("pick-wallet-Savings")
        toast(str(R.string.cards_linkedTo, "Red", "Savings"))
        assertEquals("w2", card("card-red").remoteWalletId)
        waitForText("5,000")
    }

    @Test fun aRefusedWalletLeavesTheCardOnTheOneBefore() {
        open(red)
        instance.answer = { if (it.method == "PATCH") MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) else null }
        pick("Savings")
        waitUntil { sent("PATCH /api/wallet/cards/card-red").isNotEmpty() }
        waitUntil { org.robolectric.shadows.ShadowToast.getLatestToast() != null }
        assertEquals("w1", cached()!!.single().remoteWalletId)
        waitForText("Main")
        instance.answer = { null }
        pick("Savings")
        toast(str(R.string.cards_linkedTo, "Red", "Savings"))
    }

    @Test fun aCardWithoutAWalletSaysSo() {
        open(red.copy(remoteWalletId = null))
        waitForRes(R.string.cards_notLinked)
        pick("Main")
        waitUntil { card("card-red").remoteWalletId == "w1" }
    }

    @Test fun pickingTheSameWalletAsksNothing() {
        open(red)
        waitForText("Main")
        pick("Main")
        waitUntil { !tagged("card-wallet-picker") }
        assertTrue(sent("PATCH /api/wallet/cards/card-red").isEmpty())
    }

    // ---------- the deck ----------

    @Test fun eachCardHasItsOwnControls() {
        open(old, red, blue, first = "card-blue") // what works first, by name; blocked last
        waitForText("5,000")
        tag("cards-deck").performTouchInput { swipeLeft(startX = centerX + 60f, endX = centerX - 120f, durationMillis = 120) }
        waitForText("21,000")
        toggle()
        toast(str(R.string.settings_cardsScreen_disabledToast, "Red"))
        assertEquals(listOf("card-red"), instance.cards.filter { it.disabled }.map { it.id })
    }

    @Test fun aTappedCardComesToTheFront() {
        open(blue, red)
        waitForText("5,000")
        rule.runOnIdle { c.flow.focusCard.value = "card-red" }
        waitForText("21,000")
        waitUntil { c.flow.focusCard.value == null }
        toggle()
        waitUntil { card("card-red").disabled }
        assertFalse(card("card-blue").disabled)
    }

    // Hiding balances hides a card's too.
    @Test fun aHiddenBalanceIsHiddenHereToo() {
        open(red)
        waitForText("21,000")
        rule.runOnIdle { c.prefs.setHideBalance(true) }
        waitForText("•••••")
        assertFalse(textShown("21,000"))
    }

    @Test fun theCardsAreStillThereOffline() {
        open(red)
        waitForText("Red")
        back()
        waitForTag("home-root")
        instance.answer = { if (it.path == "/api/wallet/cards") instance.error(503, "") else null }
        go(R0.CARDS)
        waitForTag("card-card-red")
        waitUntil { sent("GET /api/wallet/cards").size == 2 }
        assertTrue(tagged("card-toggle"))
        assertFalse(textShown(str(R.string.settings_cardsScreen_errorTitle)))
    }

    @Test fun noCardsAndNoAnswerAreNotTheSame() {
        instance.answer = { if (it.path == "/api/wallet/cards") instance.error(503, "") else null }
        launch()
        waitForTag("home-root")
        go(R0.CARDS)
        waitForRes(R.string.settings_cardsScreen_errorTitle)
        back()
        instance.answer = { null }
        go(R0.CARDS)
        waitForRes(R.string.settings_cardsScreen_emptyTitle)
    }

    // ---------- whose card it is ----------

    @Test fun onlyTheAccountsOwnCardIsRecognised() {
        instance.cards = listOf(red)
        launch()
        fun own(uid: String) = runBlocking(kotlinx.coroutines.Dispatchers.Default) { findOwnCard(c, uid) }?.id
        assertEquals("card-red", own("04aabbccddee80")) // the tag gives it in lower case
        // Known already: no request, so it works offline.
        val asked = sent("GET /api/wallet/cards").size
        assertEquals("card-red", own("04AABBCCDDEE80"))
        assertEquals(asked, sent("GET /api/wallet/cards").size)
        assertNull(own("04111111111180"))
        // Activated elsewhere meanwhile: the fresh list has it.
        instance.cards = listOf(red, blue.copy(ntag424 = Ntag424Info(cid = "04111111111180")))
        assertEquals("card-blue", own("04111111111180"))
        instance.answer = { if (it.path == "/api/wallet/cards") instance.error(503, "") else null }
        assertNull(own("04222222222280"))
        // Another account's session doesn't see these.
        instance.answer = { null }
        instance.cards = emptyList()
        c.session.logout()
        rule.waitForIdle()
        assertNull(own("04aabbccddee80"))
    }
}
