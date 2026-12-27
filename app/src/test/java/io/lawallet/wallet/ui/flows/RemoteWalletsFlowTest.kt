package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings → Remote wallets: the list, adding one, and a wallet's page (pause, rename, primary, connection, forwarding, delete). */
class RemoteWalletsFlowTest : FlowTest() {
    // Made up: no such wallet or relay.
    private val uri = "nostr+walletconnect://${"ab".repeat(32)}?relay=wss://relay.wallet.example&secret=${"cd".repeat(32)}"

    private fun open(route: String = R0.REMOTE_WALLETS) {
        launch()
        waitForTag("home-root")
        go(route)
    }
    private fun two() { instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings")) }
    private fun wallet(id: String) = instance.remoteWallets.find { it.id == id }
    private fun openWallet(id: String) { open(R0.remoteWallet(id)); waitForTag("wallet-balance") }
    private fun scrollTap(text: Int) = rule.onNode(androidx.compose.ui.test.hasText(str(text)) and androidx.compose.ui.test.hasClickAction()).performScrollTo().performClick()

    // ---------- the list ----------

    @Test fun theTotalCountsOnlyTheWalletsThatWork() {
        instance.remoteWallets = listOf(
            RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings"),
            RemoteWallet("w3", "Stopped", status = "DISABLED"), RemoteWallet("w4", "Gone", status = "DEAD"),
        )
        instance.walletSats = mapOf("w1" to 1_500L, "w2" to 500L, "w3" to 9_999L, "w4" to 9_999L)
        open()
        waitForTagText("wallets-total", "2,000")
        waitForTagText("wallet-balance-Savings", "500")
        waitForRes(R.string.remoteWallets_paused)
        assertFalse(tagged("wallet-balance-Stopped") || tagged("wallet-balance-Gone"))
        assertTrue(sent("GET /api/remote-wallets/w3/balance").isEmpty())
    }

    @Test fun offlineTheListShowsWhatWasLastKnown() {
        two()
        instance.walletSats = mapOf("w1" to 1_500L, "w2" to 500L)
        open()
        waitForTagText("wallets-total", "2,000")
        tag("header-back").performClick()
        waitUntil { !tagged("wallets-total") }
        instance.offline = true
        go(R0.REMOTE_WALLETS)
        waitForTagText("wallets-total", "2,000")
        waitForTag("wallet-Savings")
    }

    // ---------- adding ----------

    /** From Settings: [over] the list. From Home the form closes at once and the card there shows how it goes. */
    private fun importForm(over: String? = null) {
        if (over == null) open(R0.REMOTE_WALLET_ADD) else { open(over); waitForTag("wallets-total"); go(R0.REMOTE_WALLET_ADD) }
        waitForTag("add-nwc")
        tag("add-nwc").performClick()
        waitForTag("wallet-nwc")
        tag("wallet-scan").performClick() // the camera closed
    }

    @Test fun aConnectionThatIsntOneIsNeverSent() {
        importForm()
        tag("wallet-nwc").performTextInput("https://wallet.example")
        tag("wallet-connect").performClick()
        waitForText("Invalid NWC connection string")
        assertTrue(sent("POST /api/remote-wallets").isEmpty())
    }

    @Test fun anImportedWalletIsNamedAfterItsRelayAndLeavesThePrimaryAlone() {
        importForm()
        tag("wallet-nwc").performTextInput(uri)
        tag("wallet-connect").performClick()
        waitUntil { instance.remoteWallets.size == 2 }
        waitUntil { !tagged("wallet-connect") }
        assertEquals("relay.wallet.example", instance.remoteWallets.last().name)
        assertEquals(uri, instance.connections[instance.remoteWallets.last().id])
        assertTrue(wallet("w1")!!.isDefault)
        waitUntil { c.remoteWallets.cached?.map { it.name } == listOf("Main", "relay.wallet.example") }
    }

    // regression: 3244c0f fix(wallets): don't make a new wallet the primary before the list is known
    @Test fun regression_3244c0f_aWalletAddedBeforeTheListLoadsIsNotThePrimary() {
        instance.answer = { if (it.method == "GET" && it.path == "/api/remote-wallets") instance.error(503, "Slow") else null }
        importForm()
        tag("wallet-nwc").performTextInput(uri)
        tag("wallet-connect").performClick()
        waitUntil { instance.remoteWallets.size == 2 }
        waitUntil { !tagged("wallet-connect") }
        assertEquals(listOf("w1"), instance.remoteWallets.filter { it.isDefault }.map { it.id })
        // Nor does it pass for the only one, which would make the next wallet the primary.
        assertEquals(null, c.remoteWallets.cached)
    }

    @Test fun aNameAlreadyInUseGetsANumber() {
        importForm()
        tag("wallet-nwc").performTextInput(uri)
        tag("wallet-name").performTextInput("Main")
        tag("wallet-connect").performClick()
        waitUntil { instance.remoteWallets.size == 2 }
        assertEquals("Main 2", instance.remoteWallets.last().name)
    }

    @Test fun aRefusedWalletKeepsTheFormForAnotherTry() {
        importForm(over = R0.REMOTE_WALLETS)
        instance.answer = { if (it.method == "POST" && it.path == "/api/remote-wallets") instance.error(502, "The wallet didn't answer") else null }
        tag("wallet-nwc").performTextInput(uri)
        tag("wallet-connect").performClick()
        waitForText("The wallet didn't answer")
        assertEquals(listOf("w1"), c.remoteWallets.cached.orEmpty().map { it.id })
        instance.answer = { null }
        tag("wallet-connect").performClick()
        waitUntil { instance.remoteWallets.size == 2 }
    }

    @Test fun theFirstWalletIsThePrimary() {
        instance.remoteWallets = emptyList()
        instance.nwcInMe = false
        importForm()
        waitUntil { sent("GET /api/remote-wallets").isNotEmpty() }
        rule.waitForIdle()
        tag("wallet-nwc").performTextInput(uri)
        tag("wallet-connect").performClick()
        waitUntil { instance.remoteWallets.singleOrNull()?.isDefault == true } // at once, or when the list is read next
    }

    @Test fun aDisposableWalletIsMadeByTheInstance() {
        instance.settings += "lncurl_enabled" to "true"
        open(R0.REMOTE_WALLET_ADD)
        runBlocking { c.session.refreshSettings() }
        waitForTag("add-lncurl")
        tag("add-lncurl").performClick()
        waitForTag("create-lncurl")
        tag("wallet-name").performTextInput("Coffee")
        tag("create-lncurl").performClick()
        waitUntil { instance.remoteWallets.size == 2 }
        assertEquals("""{"name":"Coffee","isDefault":false}""", sent("POST /api/remote-wallets/lncurl").single().body)
        waitUntil { c.remoteWallets.cached?.any { it.name == "Coffee" && it.isLncurl } == true }
    }

    @Test fun onlyAnHttpsProviderIsAccepted() {
        instance.settings += "lncurl_enabled" to "true"
        open(R0.REMOTE_WALLET_ADD)
        runBlocking { c.session.refreshSettings() }
        waitForTag("lncurl-provider")
        tag("lncurl-provider").performClick()
        waitForTag("lncurl-provider-custom")
        tag("lncurl-provider-custom").performClick()
        waitForTag("prompt-field")
        tag("prompt-field").performTextInput("http://lncurl.example")
        tag("prompt-save").performClick()
        toast(str(R.string.rw_lncurl_invalid))
        assertEquals(null, c.prefs.lncurlProvider)
        tag("prompt-field").performTextReplacement("lncurl.example")
        tag("prompt-save").performClick()
        waitUntil { c.prefs.lncurlProvider == "https://lncurl.example" }
    }

    // ---------- a wallet's page ----------

    @Test fun aWalletThatIsntThereSaysSo() {
        open(R0.remoteWallet("nope"))
        waitForRes(R.string.remoteWallets_detail_notFound)
    }

    @Test fun pausingThePrimaryHandsItOnAndResumingDoesNotTakeItBack() {
        two()
        openWallet("w1")
        tag("wallet-status-toggle").performClick()
        waitForRes(R.string.remoteWallets_paused)
        waitUntil { wallet("w2")!!.isDefault }
        assertEquals("DISABLED", wallet("w1")!!.status)
        assertEquals("w2", c.remoteWallets.cached!!.single { it.isDefault }.id)
        waitForEnabled("wallet-status-toggle")
        tag("wallet-status-toggle").performClick()
        waitUntil { wallet("w1")!!.isActive }
        waitForRes(R.string.remoteWallets_live)
        assertTrue(wallet("w2")!!.isDefault)
    }

    @Test fun aRefusedPauseLeavesTheWalletLive() {
        two()
        openWallet("w1")
        instance.answer = { if (it.method == "PATCH") instance.error(409, "A payment is on its way") else null }
        tag("wallet-status-toggle").performClick()
        toast("A payment is on its way")
        waitForRes(R.string.remoteWallets_live)
        waitUntil { c.remoteWallets.cached?.first { it.id == "w1" }?.isDefault == true } // read again after the refusal
    }

    private fun rename(to: String) {
        tag("wallet-rename").performClick()
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement(to)
        tag("prompt-save").performClick()
    }

    @Test fun aRenameToATakenNameGetsANumberAndARefusedOneChangesNothing() {
        two()
        openWallet("w2")
        rename("Main")
        waitForText("Main 2")
        instance.answer = { if (it.method == "PATCH") instance.error(500, "Not now") else null }
        rename("Trips")
        toast("Not now")
        waitForText("Main 2")
        assertEquals("Main 2", wallet("w2")!!.name)
    }

    @Test fun anotherWalletIsMadeThePrimary() {
        two()
        openWallet("w2")
        scrollTap(R.string.remoteWallets_list_setPrimary)
        waitForRes(R.string.remoteWallets_list_primary)
        assertEquals(listOf("w2"), instance.remoteWallets.filter { it.isDefault }.map { it.id })
        assertEquals("w2", c.prefs.primaryHistory.first())
    }

    // regression: 8574d81 fix(wallets): say why a wallet didn't become the primary or its notification didn't change
    @Test fun regression_8574d81_aRefusedChangeSaysWhy() {
        two()
        instance.answer = {
            when {
                it.method == "PATCH" -> instance.error(409, "Not " + it.path.substringAfterLast('/'))
                it.path.endsWith("/notifications") -> instance.ok("""[{"id":"n1","name":"Till","channel":"WEBHOOK","enabled":true}]""")
                else -> null
            }
        }
        openWallet("w2")
        scrollTap(R.string.remoteWallets_list_setPrimary)
        toast("Not w2")
        assertTrue(wallet("w1")!!.isDefault)
        assertFalse("w2" in c.prefs.primaryHistory)
        waitForText("Till")
        rule.onNode(androidx.compose.ui.test.hasText("Till") and androidx.compose.ui.test.hasClickAction()).performScrollTo().performClick()
        toast("Not n1")
    }

    @Test fun aWalletIsDeletedOnlyOnceConfirmed() {
        two()
        openWallet("w1")
        scrollTap(R.string.rw_delete)
        waitForRes(R.string.rw_delete_confirm)
        closeDialog()
        assertTrue(instance.requests.none { it.method == "DELETE" })
        scrollTap(R.string.rw_delete)
        waitForTag("modal-action")
        instance.answer = { if (it.method == "DELETE") instance.error(500, "Not now") else null }
        tag("modal-action").performClick()
        toast("Not now")
        waitUntil { !tagged("modal-action") }
        assertTrue(tagged("wallet-balance") && wallet("w1")!!.isActive)
        instance.answer = { null }
        scrollTap(R.string.rw_delete)
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitUntil { !tagged("wallet-balance") }
        // Its row stays on the server for its cards and addresses: only a stopped wallet goes for good.
        assertEquals("REVOKED", wallet("w1")!!.status)
        // The other one is untouched, and takes over.
        assertTrue(wallet("w2")!!.isDefault)
        assertEquals(listOf("w2"), c.remoteWallets.cached!!.map { it.id })
    }

    @Test fun aWalletWithSatsIsDeletedOnlyOnceTheUserAcceptsLosingThem() {
        two()
        var sats: Long? = 1234
        instance.answer = { if (it.method == "DELETE" && sats != null) heldRefusal(sats) else null }
        openWallet("w1")
        fun delete() { scrollTap(R.string.rw_delete); waitForTag("modal-action"); tag("modal-action").performClick() }
        val name = wallet("w1")!!.name
        delete()
        waitForText(str(R.string.security_held_balance, name, "1,234"))
        // Backing out deletes nothing.
        closeDialog()
        assertTrue(wallet("w1")!!.isActive)
        assertEquals(1, instance.requests.count { it.method == "DELETE" })
        delete()
        waitForText(str(R.string.security_held_balance, name, "1,234"))
        // More sats came in meanwhile: it asks again with the new amount.
        sats = 5000
        tag("confirm-delete-held").performClick()
        waitForText(str(R.string.security_held_balance, name, "5,000"))
        assertTrue(wallet("w1")!!.isActive)
        sats = null
        tag("confirm-delete-held").performClick()
        waitUntil { !tagged("wallet-balance") }
        assertEquals("REVOKED", wallet("w1")!!.status)
    }

    @Test fun aStoppedWalletIsDeletedForGood() {
        two()
        instance.remoteWallets = instance.remoteWallets.map { if (it.id == "w2") it.copy(status = "DISABLED") else it }
        openWallet("w2")
        scrollTap(R.string.rw_delete)
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitUntil { wallet("w2") == null }
        assertTrue(wallet("w1")!!.isDefault)
    }

    // The connection string spends the wallet: it's on screen only when asked for.
    @Test fun theConnectionStaysCoveredUntilItsRevealed() {
        instance.connections += "w1" to uri
        openWallet("w1")
        waitForText("••••••••••••", substring = true)
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("secret=", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        scrollTap(R.string.remote_wallet_reveal)
        waitForText(uri)
        scrollTap(R.string.remote_wallet_reveal)
        waitForText("••••••••••••", substring = true)
        scrollTap(R.string.common_copy)
        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals(uri, clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
    }

    @Test fun aWalletKeptByTheInstanceNeverSendsItsConnection() {
        two()
        instance.remoteWallets = instance.remoteWallets.map { if (it.id == "w2") it.copy(custodyName = "backend") else it }
        openWallet("w2")
        waitUntil { sent("GET /api/remote-wallets/w2/notifications").isNotEmpty() }
        rule.waitForIdle()
        assertTrue(sent("GET /api/remote-wallets/w2/connection-string").isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.remote_wallet_reveal))).fetchSemanticsNodes().isEmpty())
        tag("custody-badges-Savings").performClick()
        waitForTag("home-wallet-custody-sheet")
        waitForRes(R.string.custody_backend)
    }

    // ---------- forwarding and webhooks ----------

    @Test fun aForwardingPlanIsSavedOnlyWhenItSharesOutEverything() {
        instance.answer = { if (it.path == "/api/remote-wallets/w1/receive-action" && it.method == "GET") instance.ok("""{"eligible":true}""") else if (it.path.endsWith("receive-action")) instance.ok("{}") else null }
        openWallet("w1")
        waitForRes(R.string.remoteWallets_forwarding_configure)
        scrollTap(R.string.remoteWallets_forwarding_configure)
        waitForTag("modal-action")
        tag("modal-action").assertIsNotEnabled() // nobody to forward to
        val fields = rule.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("150")
        fields[1].performTextReplacement("2")
        fields[2].performTextReplacement("shop@wallet.example")
        fields[3].performTextReplacement("60")
        waitForText("Σ 60.00% ≠ 100%")
        tag("modal-action").assertIsNotEnabled()
        tap(R.string.remoteWallets_forwarding_addDestination)
        fields[4].performTextReplacement("rent@wallet.example")
        fields[5].performTextReplacement("40")
        tag("modal-action").performClick()
        toast(str(R.string.remoteWallets_forwarding_planSaved))
        assertEquals(
            """{"feeBps":150,"baseFeeSats":2,"enabled":true,"destinations":[{"address":"shop@wallet.example","allocationBps":6000},{"address":"rent@wallet.example","allocationBps":4000}]}""",
            sent("PUT /api/remote-wallets/w1/receive-action").single().body,
        )
    }

    @Test fun aPlanInPlaceCanBePaused() {
        var on = true
        instance.answer = { r ->
            if (!r.path.endsWith("receive-action")) null
            else {
                if (r.method == "PATCH") on = "true" in r.body
                instance.ok("""{"eligible":true,"configured":true,"enabled":$on,"pendingAmountMsats":7000,"revision":{"feeBps":50,"baseFeeSats":1,"destinations":[{"address":"shop@wallet.example","allocationBps":10000}]}}""")
            }
        }
        openWallet("w1")
        waitForText("shop@wallet.example")
        waitForText("0.5% + 1 sats")
        rule.onNode(androidx.compose.ui.test.isToggleable()).performScrollTo().performClick()
        waitUntil { !on }
        waitForRes(R.string.remoteWallets_paused)
    }

    @Test fun aWebhookOnlyGoesToAnHttpsAddress() {
        openWallet("w1")
        waitUntil { sent("GET /api/remote-wallets/w1/notifications").isNotEmpty() }
        scrollTap(R.string.notifications_add_webhook)
        waitForTag("webhook-url")
        tag("webhook-save").assertIsNotEnabled()
        tag("webhook-name").performTextInput("Till")
        tag("webhook-url").performTextInput("http://shop.example/hook")
        instance.answer = { if (it.path.endsWith("/notifications") && it.method == "POST") instance.ok("{}") else null }
        tag("webhook-save").performClick()
        waitUntil { sent("POST /api/remote-wallets/w1/notifications").isNotEmpty() }
        assertEquals("""{"name":"Till","channel":"WEBHOOK","action":"RECEIVED","webhookUrl":"https://shop.example/hook"}""", sent("POST /api/remote-wallets/w1/notifications").single().body)
    }
}
