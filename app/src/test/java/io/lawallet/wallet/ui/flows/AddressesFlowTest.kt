package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.ui.R0
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Lightning addresses screen: what each one does, and changing, redirecting and deleting them. */
class AddressesFlowTest : FlowTest() {
    private val host get() = instance.server.hostName
    private fun address(name: String) = instance.addresses.find { it.username == name }

    private fun open() {
        instance.remoteWallets = listOf(RemoteWallet("w1", "Main", isDefault = true), RemoteWallet("w2", "Savings"), RemoteWallet("w3", "Stopped", status = "DISABLED"))
        instance.addresses += listOf(WalletAddress("shop", mode = "IDLE"), WalletAddress("tips", mode = "ALIAS", redirect = "till@wallet.example"))
        launch()
        waitForTag("home-root")
        go(R0.ADDRESSES)
        waitForTag("address-shop")
    }
    private fun menu(name: String, action: String) {
        waitForEnabled("address-$name") // not while a change is on its way
        tag("address-$name").performClick()
        waitForTag("address-menu-$action")
        tag("address-menu-$action").performClick()
    }

    @Test fun eachAddressSaysWhereItsPaymentsGo() {
        open()
        waitForText(str(R.string.addresses_receivesInto, "Main"))
        waitForText(str(R.string.addresses_forwardsTo, "till@wallet.example"))
        waitForRes(R.string.addresses_notReceiving)
        tag("addresses-copy").performClick()
        val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertEquals("satoshi@$host", clip.getItemAt(0).text.toString())
    }

    @Test fun theListIsThereOffline() {
        open()
        back()
        waitUntil { !tagged("address-shop") }
        instance.offline = true
        go(R0.ADDRESSES)
        waitForTag("address-shop")
        waitForTag("address-tips")
    }

    @Test fun aRefusedPrimaryChangesNothing() {
        open()
        instance.answer = { if (it.path.endsWith("/primary")) instance.error(409, "Not now") else null }
        menu("shop", "primary")
        toast("Not now")
        assertTrue(address("satoshi")!!.isPrimary)
        waitUntil { c.wallet.addresses.value.single { it.isPrimary }.username == "satoshi" }
        instance.answer = { null }
        menu("shop", "primary")
        waitUntil { c.wallet.addresses.value.single { it.isPrimary }.username == "shop" }
    }

    @Test fun anAddressReceivesIntoTheWalletPicked() {
        open()
        menu("shop", "wallet")
        waitForTag("pick-wallet-Savings")
        assertTrue(!tagged("pick-wallet-Stopped")) // it couldn't receive
        tag("pick-wallet-Savings").performClick()
        waitForText(str(R.string.addresses_receivesInto, "Savings"))
        assertEquals("w2", address("shop")!!.remoteWalletId)
        assertEquals("w1", address("satoshi")!!.remoteWalletId)
    }

    @Test fun anAddressIsDeletedOnlyOnceConfirmed() {
        open()
        menu("shop", "delete")
        waitForText(str(R.string.addresses_deleteConfirm, "shop@$host"))
        closeDialog()
        assertTrue(instance.requests.none { it.method == "DELETE" })
        menu("shop", "delete")
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitUntil { !tagged("address-shop") }
        assertEquals(listOf("satoshi", "tips"), instance.addresses.map { it.username })
        waitUntil { c.wallet.addresses.value.map { it.username } == listOf("satoshi", "tips") }
    }

    @Test fun aRedirectNeedsAnotherAddressAndKeepsTheOldOneWhenRefused() {
        open()
        menu("tips", "redirect")
        waitForTag("recipient-input")
        waitForText("till@wallet.example")
        tag("recipient-input").performTextReplacement("tips@$host") // itself: payments would go round in circles
        tag("recipient-continue").performClick()
        waitForRes(R.string.addresses_redirectInvalid)
        assertTrue(sent("PUT /api/wallet/addresses/tips").isEmpty())
        instance.answer = { if (it.method == "PUT") instance.error(422, "That address doesn't answer") else null }
        tag("recipient-input").performTextReplacement("Bar@wallet.example")
        tag("recipient-continue").performClick()
        waitForText("That address doesn't answer")
        assertEquals("till@wallet.example", address("tips")!!.redirect)
        instance.answer = { null }
        tag("recipient-continue").performClick()
        waitForText(str(R.string.addresses_forwardsTo, "bar@wallet.example"))
        assertEquals("bar@wallet.example", address("tips")!!.redirect)
    }
}
