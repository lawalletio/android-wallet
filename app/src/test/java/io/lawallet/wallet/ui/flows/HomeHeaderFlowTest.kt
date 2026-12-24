package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.ui.screens.AddressKind
import io.lawallet.wallet.ui.screens.addressKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The address pill over Home's balance: swiping it, its drop-down, and each address's own menu there. */
class HomeHeaderFlowTest : FlowTest() {
    private fun open() {
        instance.addresses += WalletAddress("shop", mode = "ALIAS", redirect = "till@wallet.example")
        launch()
        waitUntil { c.wallet.addresses.value.size == 2 }
        rule.waitForIdle()
    }

    @Test fun aSwipeOnThePillChangesTheAddressAndBack() {
        open()
        tag("home-address").performTouchInput { swipeLeft() }
        waitUntil { c.wallet.selectedAddress.value == "shop" }
        waitForTag("balance-forward")
        tag("home-address").performTouchInput { swipeRight() }
        waitUntil { c.wallet.selectedAddress.value == null }
        waitUntil { !tagged("balance-forward") }
    }

    @Test fun aTapOutsideTheDropDownChangesNothing() {
        open()
        tag("home-address").performClick()
        waitForTag("address-picker-shop")
        tag("address-picker-scrim").performClick()
        waitUntil { !tagged("address-picker-scrim") }
        assertNull(c.wallet.selectedAddress.value)
    }

    @Test fun anAddressHeldInTheDropDownCanBeDeletedThere() {
        open()
        c.wallet.selectAddress("shop")
        tag("home-address").performClick()
        waitForTag("address-picker-shop")
        tag("address-picker-shop").performTouchInput { longClick() }
        waitForTag("address-menu-delete")
        tag("address-menu-delete").performClick()
        waitForText(str(R.string.addresses_deleteConfirm, "shop@${instance.server.hostName}"), substring = true)
        assertTrue(instance.requests.none { it.method == "DELETE" })
        tag("modal-action").performClick()
        waitUntil { c.wallet.addresses.value.map { it.username } == listOf("satoshi") }
        // The address in use is gone: Home is back on the primary and its wallet.
        waitForTagText("balance", "21,000")
    }

    @Test fun aNewAddressIsAskedForFromTheDropDown() {
        open()
        tag("home-address").performClick()
        waitForTag("address-picker-add")
        tag("address-picker-add").performClick()
        waitForTag("username-input")
    }

    @Test fun anAddressWhoseWalletIsGoneReceivesNothing() {
        val a = WalletAddress("shop", mode = "CUSTOM_NWC", remoteWalletId = "w2")
        assertEquals(AddressKind.NWC, addressKind(a, null)) // the list hasn't loaded: trust the address
        assertEquals(AddressKind.NWC, addressKind(a, listOf(RemoteWallet("w2", "Savings"))))
        assertEquals(AddressKind.LNCURL, addressKind(a, listOf(RemoteWallet("w2", "Savings", provider = "lncurl"))))
        assertEquals(AddressKind.IDLE, addressKind(a, listOf(RemoteWallet("w2", "Savings", status = "DISABLED"))))
        assertEquals(AddressKind.IDLE, addressKind(a, emptyList()))
        assertEquals(AddressKind.FORWARD, addressKind(a.copy(mode = "PROXY_ALIAS"), emptyList()))
    }
}
