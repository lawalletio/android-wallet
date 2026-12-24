package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.api.RegistrationInvoice
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claiming a Lightning address: free, bought from the wallet or paid elsewhere, and what it does to the ones there. */
class ClaimAddressFlowTest : FlowTest() {
    private val wallet get() = instance.wallet
    private val price = FakeInstance.invoice(1_000)

    /** POST and PUT requests about addresses, with their bodies. */
    private fun writes() = instance.requests.filter { it.method in setOf("POST", "PUT") && ("addresses" in it.path || "remote-wallets" in it.path) }.map { "${it.method} ${it.path} ${it.body}" }
    private fun claims() = instance.requests.filter { it.path == "/api/invoices/inv1/claim" }

    private fun open(name: String = "ana") {
        c.prefs.setSlideToPay(false)
        launch()
        runBlocking { c.session.refreshSettings() } // the container's own fetch may have come before the test's
        waitForTagText("balance", "21,000")
        Intents.routes.trySend("${R0.CLAIM}?from=addresses&bonus=0")
        waitForTag("username-input")
        tag("username-input").performTextInput(name)
    }

    /** At the payment step of an address that costs 1,000 sats. */
    private fun buying(verify: String? = null) {
        instance.registration = RegistrationInvoice("inv1", price, amountSats = 1_000, verify = verify)
        open()
        tag("claim-submit").performClick()
        waitForTag("claim-pay")
    }

    private fun free(req: FakeInstance.Req) = if (req.method == "POST" && req.path == "/api/wallet/addresses") instance.ok("""{"username":"ana","mode":"IDLE"}""") else null

    @Test fun aLaterAddressStartsFreeAndLeavesThePrimaryAlone() {
        instance.answer = { free(it) ?: if (it.method == "PUT") instance.ok("{}") else null }
        instance.settings += "lncurl_enabled" to "true"
        open()
        tag("claim-submit").performClick()
        waitForTag("claimed-address")
        waitForText("Address claimed!")
        assertEquals(
            listOf("""POST /api/wallet/addresses {"username":"ana","mode":"IDLE"}""", """PUT /api/wallet/addresses/ana {"mode":"IDLE"}"""),
            writes(),
        )
        tag("claim-done").performClick()
        waitForTag("home-root")
    }

    @Test fun theFirstAddressGetsAWalletOfItsOwn() {
        instance.addresses = emptyList()
        instance.settings += "lncurl_enabled" to "true"
        instance.answer = {
            free(it) ?: when {
                it.method == "POST" && it.path == "/api/remote-wallets/lncurl" -> instance.ok("""{"id":"w9","name":"ana"}""")
                it.method == "PUT" -> instance.ok("{}")
                else -> null
            }
        }
        open()
        tag("claim-submit").performClick()
        waitUntil { writes().any { it.startsWith("PUT") } }
        // Another wallet is the default already, so this one isn't.
        assertTrue(writes()[1], writes()[1].startsWith("POST /api/remote-wallets/lncurl") && "\"isDefault\":false" in writes()[1])
        assertEquals("""PUT /api/wallet/addresses/ana {"mode":"CUSTOM_NWC","remoteWalletId":"w9"}""", writes()[2])
        waitForTag("home-root")
    }

    // Not knowing how many addresses there are, it frees none: that could unlink the account's wallet.
    @Test fun withoutTheAddressListNothingIsRerouted() {
        instance.answer = { free(it) ?: if (it.method == "GET" && it.path == "/api/wallet/addresses") instance.error(500, "down") else null }
        open()
        tag("claim-submit").performClick()
        waitForText("Address claimed!")
        assertEquals(1, writes().size)
    }

    @Test fun aNameThatCannotBeClaimedIsNotSent() {
        instance.answer = { if (it.path.startsWith("/api/lightning-addresses/check")) instance.ok("""{"available":false}""") else null }
        open("ana!")
        waitForText("Lowercase letters and numbers only.")
        tag("claim-submit").assertIsNotEnabled()
        tag("username-input").performTextClearance()
        tag("username-input").performTextInput("a".repeat(17))
        waitForText("Max 16 characters.")
        assertTrue(instance.paths().none { "check" in it })
        tag("username-input").performTextClearance()
        tag("username-input").performTextInput("ana")
        waitForText("That username is taken.")
        tag("claim-submit").assertIsNotEnabled()
        assertEquals(emptyList<String>(), writes())
    }

    @Test fun aRefusedAddressSaysWhyAndCanBeTriedAgain() {
        instance.answer = { if (it.method == "POST" && it.path == "/api/wallet/addresses") instance.error(409, "Address limit reached") else null }
        open()
        tag("claim-submit").performClick()
        waitForText("Address limit reached")
        instance.answer = ::free
        tag("claim-submit").performClick()
        waitForText("Address claimed!")
    }

    @Test fun anAddressWithoutAnInvoiceIsNotBought() {
        instance.registration = RegistrationInvoice("inv1", price, amountSats = 1_000)
        instance.answer = { if (it.path == "/api/invoices") instance.error(503, "No payment provider") else null }
        open()
        tag("claim-submit").performClick()
        waitForText("No payment provider")
        tag("username-input").assertExists()
        assertTrue(wallet.payRequests.isEmpty())
    }

    @Test fun aBoughtAddressIsPaidOnceAndClaimedWithItsPreimage() {
        buying()
        tag("claim-pay").performClick()
        waitForText("Address claimed!")
        assertEquals(listOf(price), wallet.payRequests)
        assertEquals("""{"preimage":"${"ff".repeat(32)}"}""", claims().single().body)
    }

    // Paid, then the instance failed: trying again claims, it doesn't pay.
    @Test fun aPaidAddressIsClaimedAgainNotPaidAgain() {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(500, "Try later") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText("Try later")
        instance.answer = { null }
        tag("claim-pay").performScrollTo().performClick()
        waitForText("Address claimed!")
        assertEquals(1, wallet.payRequests.size)
        assertEquals(1, claims().map { it.body }.distinct().size)
    }

    // The claim's answer was lost the first time: the instance says it's done.
    @Test fun anAddressClaimedAlreadyIsASuccess() {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(409, "Invoice has already been claimed") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText("Address claimed!")
        assertEquals(1, claims().size)
    }

    @Test fun aRefusedPaymentClaimsNothing() {
        wallet.balanceMsat = 21_000_000
        buying()
        wallet.balanceMsat = 500_000
        tag("claim-pay").performClick()
        waitForText("Not enough sats")
        assertTrue(claims().isEmpty())
        wallet.balanceMsat = 21_000_000
        tag("claim-pay").performScrollTo().performClick()
        waitForText("Address claimed!")
        assertEquals(1, wallet.payRequests.size)
    }

    @Test fun anAddressPaidFromAnotherWalletIsClaimedWhenItSettles() {
        var settled = false
        instance.answer = { if (it.path == "/verify") instance.ok("""{"settled":$settled,"preimage":${if (settled) "\"${"ab".repeat(32)}\"" else "null"}}""") else null }
        buying(verify = "${instance.url}/verify")
        rule.onNode(hasText("I’ve paid — check now")).performScrollTo().performClick()
        waitForText("No payment detected yet", substring = true)
        assertTrue(claims().isEmpty())
        settled = true
        waitForText("Address claimed!")
        assertTrue(wallet.payRequests.isEmpty())
        assertTrue(claims().all { it.body == """{"preimage":"${"ab".repeat(32)}"}""" })
        assertTrue(rule.onAllNodes(hasTestTag("claim-pay")).fetchSemanticsNodes().isEmpty())
    }

    /** Back to the name and in again, or out of the screen and in again: the instance would sell another invoice. */
    private fun again(leave: Boolean) {
        instance.registration = RegistrationInvoice("inv2", FakeInstance.invoice(1_001), amountSats = 1_001)
        back()
        waitForTag("username-input")
        if (leave) {
            back()
            waitForTag("home-root")
            Intents.routes.trySend("${R0.CLAIM}?from=addresses&bonus=0")
            waitForTag("username-input")
            tag("username-input").performTextInput("ana")
        }
        tag("claim-submit").performClick()
        waitForTag("claim-pay")
    }

    // regression: dc10b86 fix(claim): claim an address with the payment already made after going back
    @Test fun regression_dc10b86_goingBackAfterPayingClaimsWithTheSamePayment() {
        for (leave in listOf(false, true)) {
            if (!leave) {
                instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(500, "Try later") else null }
                buying()
                tag("claim-pay").performClick()
                waitForText("Try later")
            }
            again(leave)
        }
        instance.answer = { null }
        tag("claim-pay").performScrollTo().performClick()
        waitForText("Address claimed!")
        assertEquals(listOf(price), wallet.payRequests)
    }

    /** Asks for "ana" as whoever is signed in now. */
    private fun askAgain() {
        waitUntil { c.wallet.hasWallet }
        rule.waitForIdle()
        Intents.routes.trySend("${R0.CLAIM}?from=addresses&bonus=0")
        waitForTag("username-input")
        tag("username-input").performTextClearance()
        tag("username-input").performTextInput("ana")
        tag("claim-submit").performClick()
        waitForTag("claim-pay")
    }

    /** "ana" is paid for and not claimed yet; [change] who is asking, and it's another's to buy; [undo] it, and it's claimed. */
    private fun onlyForWhoPaid(change: () -> Unit, undo: () -> Unit) {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(500, "Try later") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText("Try later")
        val tries = claims().size
        change()
        askAgain()
        waitForText("1,001", substring = true)
        assertEquals(tries, claims().size)
        undo()
        instance.answer = { null }
        askAgain()
        tag("claim-pay").performScrollTo().performClick()
        waitForText("Address claimed!")
        assertEquals(tries + 1, claims().size)
        assertEquals(listOf(price), wallet.payRequests)
    }

    private fun signIn(secret: String) { c.session.logout(); rule.waitForIdle(); runBlocking { c.loginThrowaway(secret) } }

    // regression: a583e21 fix(claim): keep an address purchase to the account and instance that made it
    @Test fun regression_a583e21_anotherAccountDoesNotGetThePurchase() = onlyForWhoPaid(
        { instance.registration = RegistrationInvoice("inv2", FakeInstance.invoice(1_001), amountSats = 1_001); signIn(FakeInstance.throwawaySecret()) },
        { signIn(TEST_SECRET) },
    )

    // regression: a583e21 fix(claim): keep an address purchase to the account and instance that made it
    @Test fun regression_a583e21_anotherInstanceDoesNotGetThePurchase() {
        FakeInstance().start().use { other ->
            other.registration = RegistrationInvoice("inv2", FakeInstance.invoice(1_001), amountSats = 1_001)
            onlyForWhoPaid({ runBlocking { c.session.switchInstance(other.url) } }, { runBlocking { c.session.switchInstance(instance.url) } })
            assertTrue(other.requests.none { it.path.startsWith("/api/invoices/inv1") })
        }
    }

    // regression: a583e21 fix(claim): keep an address purchase to the account and instance that made it
    @Test fun regression_a583e21_aPaymentEndingAfterALogoutIsNotClaimedByTheNextAccount() {
        wallet.holdPayments = true
        buying()
        tag("claim-pay").performClick()
        waitUntil { wallet.payRequests.size == 1 }
        val run = runBlocking { c.addressPurchases.find("ana")!! }.run
        signIn(FakeInstance.throwawaySecret())
        wallet.releasePayments()
        waitUntil { !run.paying }
        assertTrue(claims().isEmpty())
    }

    /** The app dies and starts again, with whoever was signed in; the instance would sell another invoice. */
    private fun restart() {
        leaveApp()
        instance.registration = RegistrationInvoice("inv2", FakeInstance.invoice(1_001), amountSats = 1_001, verify = instance.registration?.verify)
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        val signedIn = c.prefs.loginMethod != null
        waitUntilStarted()
        if (!signedIn) runBlocking { c.loginThrowaway(TEST_SECRET) }
        launch(loggedIn = false)
        waitForTag("home-root")
    }
    private fun waitUntilStarted() = eventually { c.session.auth.value != AuthState.Loading }

    // regression: 1472a04 fix(claim): finish an address purchase after the app restarts
    @Test fun regression_1472a04_anAddressPaidBeforeTheAppDiedIsClaimedNotSoldAgain() {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(500, "Try later") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText("Try later")
        restart()
        instance.answer = { null }
        askAgain()
        tag("claim-pay").performScrollTo().performClick()
        waitForText("Address claimed!")
        assertEquals(listOf(price), wallet.payRequests)
        assertEquals("""{"preimage":"${"ff".repeat(32)}"}""", claims().last().body)
        // Claimed: nothing of it stays.
        waitUntil { runBlocking { c.addressPurchases.find("ana") } == null }
    }

    // Shown as a QR and paid from another app, which is when Android is likeliest to kill this one.
    // regression: 1472a04 fix(claim): finish an address purchase after the app restarts
    @Test fun regression_1472a04_anAddressPaidFromAnotherAppIsClaimedAfterARestart() {
        var settled = false
        instance.answer = { if (it.path == "/verify") instance.ok("""{"settled":$settled,"preimage":${if (settled) "\"${"ab".repeat(32)}\"" else "null"}}""") else null }
        buying(verify = "${instance.url}/verify")
        restart()
        settled = true
        Intents.routes.trySend("${R0.CLAIM}?from=addresses&bonus=0")
        waitForTag("username-input")
        tag("username-input").performTextInput("ana")
        tag("claim-submit").performClick()
        waitForText("Address claimed!")
        assertTrue(claims().all { it.body == """{"preimage":"${"ab".repeat(32)}"}""" })
        assertTrue(wallet.payRequests.isEmpty())
        assertEquals(1, instance.requests.count { it.path == "/api/invoices" })
    }

    // Nobody paid the first one: a fresh invoice, not one about to expire.
    @Test fun anUnpaidInvoiceIsNotKeptForAfterARestart() {
        buying()
        restart()
        askAgain()
        waitForText("1,001", substring = true)
    }

    // regression: 1472a04 fix(claim): finish an address purchase after the app restarts
    @Test fun regression_1472a04_aLogoutLeavesNoPurchaseOnThePhone() {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(500, "Try later") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText("Try later")
        val file = java.io.File(context.dataDir, "shared_prefs/lawallet.xml")
        val stored = context.getSharedPreferences("lawallet", 0).all.values.joinToString()
        assertTrue(stored, price !in stored && "inv1" !in stored && "ff".repeat(32) !in stored) // wrapped, never in the clear
        assertTrue(!file.exists() || price !in file.readText())
        assertNotNull(c.prefs.addressPurchases)
        c.session.logout()
        assertNull(c.prefs.addressPurchases)
        val tries = claims().size
        restart()
        askAgain()
        waitForText("1,001", substring = true)
        assertEquals(tries, claims().size)
    }

    // The server stopped taking its payment: the user is told, no more sats go to it, and the name can be asked for again.
    @Test fun anInvoiceTheServerNoLongerTakesIsNotPaid() {
        buying()
        instance.registration = RegistrationInvoice("inv2", price, amountSats = 1_000, expiresAt = "2020-01-01T00:00:00Z")
        back()
        waitForTag("username-input")
        tag("claim-submit").performClick()
        waitForTag("claim-pay")
        tag("claim-pay").performClick()
        waitForText(context.getString(R.string.claim_invoiceExpired))
        assertTrue(wallet.payRequests.isEmpty())
    }

    @Test fun aPaymentThatCameTooLateSaysSoAndCanBeAskedForAgain() {
        instance.answer = { if (it.path == "/api/invoices/inv1/claim") instance.error(400, "Invoice has expired") else null }
        buying()
        tag("claim-pay").performClick()
        waitForText(context.getString(R.string.claim_invoiceExpired))
        again(leave = false)
        waitForText("1,001", substring = true)
        assertEquals(1, wallet.payRequests.size)
    }

    @Test fun goingBackAfterARefusedPaymentAsksForANewInvoice() {
        buying()
        wallet.balanceMsat = 500_000
        tag("claim-pay").performClick()
        waitForText("Not enough sats")
        again(leave = false)
        waitForText("1,001", substring = true)
        assertTrue(wallet.payRequests.isEmpty())
    }
}
