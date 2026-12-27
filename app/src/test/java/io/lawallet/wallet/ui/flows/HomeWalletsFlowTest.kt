package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.ui.screens.Sweeps
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wallets under Home's balance: which one is in use, and renaming, locking, adding, sweeping and deleting them there. */
class HomeWalletsFlowTest : FlowTest() {
    @After fun forget() { Sweeps.current = null; Sweeps.deleteAfter = null; Sweeps.deletePrompt = null }

    private fun wallet(id: String) = instance.remoteWallets.find { it.id == id }
    private fun primary() = instance.remoteWallets.single { it.isDefault }.id

    private fun open(vararg wallets: RemoteWallet = arrayOf(RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings"))) {
        instance.remoteWallets = wallets.toList()
        launch()
        waitForTagText("balance", "21,000")
        pullDown()
        waitForTag("home-wallet-balance-Main")
    }
    private fun pullDown() {
        tag("home-lightning").performTouchInput { swipeDown(startY = centerY - 200f, endY = bottom - 10f) }
        waitForTag("home-wallet-Main")
    }
    private fun menu(name: String, action: String) {
        tag("home-wallet-$name").performTouchInput { longClick() }
        waitForTag("home-wallet-menu-$action")
        tag("home-wallet-menu-$action").performClick()
        waitUntil { !tagged("home-wallet-menu") }
    }

    // ---------- the one in use ----------

    @Test fun aTappedWalletBecomesTheOneInUse() {
        open()
        tag("home-wallet-Savings").performClick()
        waitUntil { primary() == "w2" }
        waitUntil { c.remoteWallets.cached!!.single { it.isDefault }.id == "w2" }
        assertEquals("w2", c.prefs.primaryHistory.first())
    }

    @Test fun aRefusedChangeGoesBackToTheWalletBefore() {
        open()
        instance.answer = { if (it.method == "PATCH") instance.error(500, "Not now") else null }
        tag("home-wallet-Savings").performClick()
        toast("Not now")
        // What's on screen again: Main is the one in use, so a tap on it opens it instead of picking it.
        rule.waitForIdle()
        tag("home-wallet-Main").performClick()
        waitForTag("wallet-balance")
        assertEquals("w1", c.remoteWallets.cached!!.single { it.isDefault }.id)
    }

    @Test fun aLockedAddressShowsOnlyItsWallet() {
        open()
        waitUntil { c.wallet.addresses.value.isNotEmpty() }
        tag("home-wallet-lock").performClick()
        waitForTag("home-wallets-locked")
        waitUntil { !tagged("home-wallet-Savings") }
        assertEquals(setOf("satoshi"), c.prefs.lockedAddresses.value)
        tag("home-wallet-lock").performClick()
        waitForTag("home-wallet-Savings")
        assertTrue(c.prefs.lockedAddresses.value.isEmpty())
    }

    // ---------- renaming ----------

    @Test fun aRefusedRenameShowsTheOldNameAgain() {
        open()
        instance.answer = { if (it.method == "PATCH") instance.error(500, "Not now") else null }
        menu("Savings", "rename")
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement("Trips")
        tag("prompt-save").performClick()
        toast("Not now")
        waitForTag("home-wallet-Savings")
        instance.answer = { null }
        menu("Savings", "rename")
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement("Trips")
        tag("prompt-save").performClick()
        waitForTag("home-wallet-Trips")
        waitUntil { c.remoteWallets.cached!!.any { it.name == "Trips" } }
        assertEquals("Trips", wallet("w2")!!.name)
    }

    // ---------- deleting ----------

    @Test fun aWalletWithSatsIsSweptBeforeItCanBeDeleted() {
        instance.walletSats = mapOf("w2" to 700L)
        open()
        waitForTagText("home-wallet-balance-Savings", "700")
        menu("Savings", "delete")
        waitForText(str(R.string.rw_delete_sweepFirst, "700"))
        tag("modal-action").performClick()
        waitForTag("sweep-pick")
        assertEquals("w2", Sweeps.deleteAfter)
        assertTrue(instance.requests.none { it.method == "DELETE" })
        // Changed their mind: nothing is left waiting to delete it.
        tag("sweep-cancel").performClick()
        waitUntil { !tagged("sweep-pick") }
        assertNull(Sweeps.deleteAfter)
        assertTrue(wallet("w2")!!.isActive)
    }

    @Test fun aSweepGoesToTheWalletPicked() {
        instance.walletSats = mapOf("w2" to 700L)
        open()
        waitForTagText("home-wallet-balance-Savings", "700")
        menu("Savings", "sweep")
        waitForTag("sweep-pick")
        tag("home-wallet-Main").performClick()
        waitForTag("sweep")
        assertEquals("w1", primary()) // picked as a destination, not as the one in use
    }

    @Test fun anEmptyWalletIsDeletedAndTheOthersStay() {
        instance.walletSats = mapOf("w2" to 0L)
        open()
        waitForTagText("home-wallet-balance-Savings", "0")
        menu("Savings", "delete")
        waitForRes(R.string.rw_delete_confirm)
        tag("modal-action").performClick()
        waitUntil { !tagged("home-wallet-Savings") && c.remoteWallets.cached!!.map { it.id } == listOf("w1") }
        assertEquals("REVOKED", wallet("w2")!!.status)
        assertTrue(wallet("w1")!!.isActive && wallet("w1")!!.isDefault)
    }

    @Test fun aWalletThatCouldNotBeDeletedComesBack() {
        instance.walletSats = mapOf("w2" to 0L)
        open()
        waitForTagText("home-wallet-balance-Savings", "0")
        instance.answer = { if (it.method == "DELETE") instance.error(500, "Not now") else null }
        menu("Savings", "delete")
        waitForTag("modal-action")
        tag("modal-action").performClick()
        toast("Not now")
        waitForTag("home-wallet-Savings")
        assertEquals(listOf("w1", "w2"), c.remoteWallets.cached!!.map { it.id })
    }

    @Test fun aWalletThatDoesNotAnswerIsDeletedOnlyOnceAccepted() {
        instance.walletSats = mapOf("w2" to 0L)
        open()
        waitForTagText("home-wallet-balance-Savings", "0")
        instance.answer = { if (it.method == "DELETE") heldRefusal(null) else null }
        menu("Savings", "delete")
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitForText(str(R.string.security_held_unknown, "Savings"))
        assertTrue(tagged("home-wallet-Savings") && wallet("w2")!!.isActive)
        instance.answer = { null }
        tag("confirm-delete-held").performClick()
        waitUntil { !tagged("home-wallet-Savings") && c.remoteWallets.cached!!.map { it.id } == listOf("w1") }
        assertEquals("REVOKED", wallet("w2")!!.status)
    }

    @Test fun deletingTheOneInUseHandsItOn() {
        instance.walletSats = mapOf("w1" to 0L)
        open()
        waitForTagText("home-wallet-balance-Main", "0")
        menu("Main", "delete")
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitUntil { wallet("w2")!!.isDefault }
        waitUntil { c.remoteWallets.cached!!.map { it.id to it.isDefault } == listOf("w2" to true) }
    }

    // ---------- adding ----------

    private fun addDisposable() {
        instance.settings += "lncurl_enabled" to "true"
        open()
        runBlocking { c.session.refreshSettings() }
        tag("home-wallets-add").performClick()
        waitForTag("add-lncurl")
        tag("add-lncurl").performClick()
    }

    @Test fun aDisposableWalletIsNamedWhileItsBeingMade() {
        addDisposable()
        waitUntil { instance.remoteWallets.size == 3 }
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement("Coffee")
        tag("prompt-save").performClick()
        waitForTag("home-wallet-Coffee")
        waitUntil { instance.remoteWallets.last().name == "Coffee" }
        assertTrue(instance.remoteWallets.last().isLncurl)
        assertEquals("w1", primary())
    }

    @Test fun aDisposableWalletThatCouldNotBeMadeLeavesNoCard() {
        instance.answer = { if (it.path == "/api/remote-wallets/lncurl") instance.error(502, "The provider is down") else null }
        addDisposable()
        toast("The provider is down")
        waitUntil { c.flow.pendingWallet.value == null }
        waitUntil { !tagged("home-wallet-lncurl.lol") }
        assertEquals(listOf("w1", "w2"), c.remoteWallets.cached!!.map { it.id })
    }

    // ---------- a disposable wallet ----------

    @Test fun aDisposableWalletSaysWhatItCostsAndHowLongItLasts() {
        instance.walletSats = mapOf("w1" to 48L)
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true, provider = "lncurl", lncurlServerUrl = "https://lncurl.lol"))
        launch()
        waitForTagText("balance", "21,000")
        pullDown()
        waitForTagText("home-wallet-balance-Main", "48")
        back()
        waitForEnabled("lncurl-badge") // the list closed
        tag("lncurl-badge").performClick()
        waitForTagText("lncurl-rate", "1 sat/h")
        waitForTagText("lncurl-runway", context.resources.getQuantityString(R.plurals.lncurl_runway_days, 2, 2))
    }

    @Test fun aDeadDisposableWalletIsReplacedOnlyWhenAsked() {
        val fresh = "nostr+walletconnect://${"ab".repeat(32)}?relay=ws://127.0.0.1:9&secret=${"cd".repeat(32)}"
        instance.answer = { if (it.method == "POST" && it.path == "/") instance.ok(fresh) else null } // the provider
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true, provider = "lncurl", lncurlServerUrl = instance.url))
        launch()
        waitForTagText("balance", "21,000")
        pullDown()
        instance.wallet.gone = true
        c.scope.launch { repeat(2) { c.wallet.refreshBalance() } }
        waitForRes(R.string.rw_regen_title)
        assertEquals(listOf("w1"), instance.remoteWallets.map { it.id })
        tag("modal-action").performClick()
        toast(str(R.string.rw_regen_done))
        val made = instance.remoteWallets.single()
        assertEquals("Main" to fresh, made.name to instance.connections[made.id])
        assertEquals(made.id, instance.addresses.single().remoteWalletId)
        // Not offered again for the new one, which hasn't connected yet.
        waitUntil { !tagged("modal-action") }
    }

    // ---------- moving sats between them ----------

    @Test fun aTransferShowsWhatLeftAndWhatCameIn() {
        instance.walletSats = mapOf("w1" to 5_000L, "w2" to 700L)
        open()
        waitForTagText("home-wallet-balance-Main", "5,000")
        waitForTagText("home-wallet-balance-Savings", "700")
        go(io.lawallet.wallet.ui.R0.REMOTE_WALLETS)
        waitForTag("wallets-total")
        c.flow.transfer = FlowStore.Transfer(to = "w2", sats = 1_000, fee = 2, from = "w1")
        instance.walletSats = mapOf("w1" to 3_998L, "w2" to 1_700L)
        back()
        waitForTagText("home-wallet-delta-Main", "−1,002")
        waitForTagText("home-wallet-delta-Savings", "+1,000")
        waitForTagText("home-wallet-balance-Main", "3,998")
        waitForTagText("home-wallet-balance-Savings", "1,700")
    }

    // ---------- another address in use ----------

    private fun openWithAddress(a: WalletAddress) {
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings"))
        instance.addresses += a
        instance.connections += "w2" to instance.wallet.connectionString
        launch()
        waitUntil { c.wallet.addresses.value.size == 2 && c.wallet.balance.value == 21_000L }
        tag("home-address").performClick()
        waitForTag("address-picker-${a.username}")
        tag("address-picker-${a.username}").performClick()
        waitUntil { c.wallet.selectedAddress.value == a.username }
    }

    // regression: 2dfc219 fix(home): show an address without a wallet as such before the wallet list was ever opened
    @Test fun regression_2dfc219_anAddressWithoutAWalletGetsTheOnePicked() {
        openWithAddress(WalletAddress("shop", mode = "IDLE"))
        waitForTag("balance-unlinked")
        tag("home-select-wallet").performClick()
        waitForTag("home-wallet-Savings")
        waitUntil { tagged("home-wallet-balance-Savings") }
        tag("home-wallet-Savings").performClick()
        waitUntil { instance.addresses.last().remoteWalletId == "w2" }
        assertEquals("""{"mode":"CUSTOM_NWC","remoteWalletId":"w2"}""", sent("PUT /api/wallet/addresses/shop").single().body)
        // The primary address and its wallet don't change.
        assertEquals("w1", primary())
        assertEquals("w1", instance.addresses.first().remoteWalletId)
        waitUntil { !tagged("balance-unlinked") }
    }

    @Test fun aForwardingAddressAsksBeforeItStopsForwarding() {
        openWithAddress(WalletAddress("shop", mode = "ALIAS", redirect = "till@wallet.example"))
        waitForTag("balance-forward")
        waitForText("till@wallet.example")
        tag("home-select-wallet").performClick()
        waitForTag("home-wallet-balance-Savings")
        tag("home-wallet-Savings").performClick()
        waitForText(str(R.string.home_aliasToWallet, "till@wallet.example"))
        closeDialog()
        assertTrue(sent("PUT /api/wallet/addresses/shop").isEmpty())
        tag("home-wallet-Savings").performClick()
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitUntil { instance.addresses.last().remoteWalletId == "w2" }
    }

    @Test fun anAddressIsUnlinkedFromItsWalletOnlyOnceConfirmed() {
        openWithAddress(WalletAddress("shop", mode = "CUSTOM_NWC", remoteWalletId = "w2", remoteWalletName = "Savings"))
        pullDown()
        waitForTag("home-free-address")
        tag("home-free-address").performClick()
        waitForText(str(R.string.home_freeAddress_title, "shop"))
        assertTrue(sent("PUT /api/wallet/addresses/shop").isEmpty())
        tag("modal-action").performClick()
        waitForTag("balance-unlinked")
        assertEquals("IDLE", instance.addresses.last().mode)
        assertFalse(instance.requests.any { it.method == "DELETE" }) // the wallet stays
    }
}
