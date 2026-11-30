package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import org.junit.Test

class OnchainRemoveFlowTest : FlowTest() {
    // regression: da3cfbf fix(onchain): removing a wallet goes back to Home once, not past it
    // Removing a wallet from its page went back, then the page (still composed, its wallet gone) went back again:
    // Home was popped too, and the app showed nothing until restarted.
    @Test fun regression_da3cfbf_removingAWalletGoesBackToHomeOnce() {
        val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        c.onchain.add(OnchainWallet(name = "Keep", script = ScriptType.P2WPKH, watch = WatchKind.ADDRESS, source = address))
        val gone = c.onchain.add(OnchainWallet(name = "Gone", script = ScriptType.P2WPKH, watch = WatchKind.ADDRESS, source = address))
        c.onchain.setPrimary(gone.id)
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        waitForTag("onchain-wallet-Gone")
        tag("onchain-wallet-Gone").performClick()
        waitForText("Remove wallet")
        rule.onNode(androidx.compose.ui.test.hasText("Remove wallet"), useUnmergedTree = true).performClick()
        waitForTag("onchain-remove-confirm")
        tag("onchain-remove-confirm").performClick()

        // Back on Home, which still shows its header and the wallet that's left.
        waitUntil { c.onchain.wallets.value.size == 1 }
        waitForTag("home-settings")
        waitForTag("onchain-wallet-Keep")
    }
}
