package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

class OnchainCreateFlowTest : FlowTest() {
    @Test fun aNewWalletIsSelectedAndTheDeckOpensOnIt() {
        c.onchain.add(OnchainWallet(name = "Old", script = ScriptType.P2WPKH, watch = WatchKind.ADDRESS, source = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"))
        c.flow.revealOnchain = true
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        waitForTag("onchain-wallets-add")
        tag("onchain-wallets-add").performClick()
        waitForText("Create a new wallet")
        rule.onNode(hasText("Create a new wallet"), useUnmergedTree = true).performClick()
        waitForTag("onchain-create")
        tag("onchain-create").performClick()
        waitForTag("onchain-later")

        // Selected as soon as it exists, and Back from its phrase opens the deck on it.
        val created = c.onchain.wallets.value.single { it.name != "Old" }
        assertEquals(created.id, c.onchain.wallets.value.single { it.isPrimary }.id)
        assertEquals(true, c.flow.revealOnchain)
        tag("onchain-later").performClick()
        waitForTag("onchain-wallet-${created.name}")
        waitUntil { !c.flow.revealOnchain } // Home took it: the deck opened
        tag("onchain-wallet-${created.name}").assertIsSelected()
        tag("onchain-wallet-Old").assertIsNotSelected()
    }
}
