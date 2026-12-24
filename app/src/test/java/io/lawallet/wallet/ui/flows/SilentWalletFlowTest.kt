package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentWalletFlowTest : FlowTest() {
    // BIP-352's test recipient, as a BIP-392 watch key (scan key + spend public key).
    private val keys = "9d6ad855ce3417ef84e836892e5a56392bfba05fa5d97ccea30e266f540e08b3".hexToBytes().let { d ->
        SilentPayment.Keys("0f694e068028a717f8af6b9411f9a133dd3565258714cc226594b34db90c1f2c".hexToBytes(), Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(d)), null, Chain.MAINNET)
    }

    @Test fun scanningAWatchKeyAddsASilentPaymentWallet() {
        // No network in tests: a server that refuses, so the wallet shows offline.
        c.onchain.setFrigate(Chain.MAINNET, "tcp://127.0.0.1:9")
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("", keys.export()))
        tag("nav-scan").performClick()
        waitForText("Paste from clipboard")
        rule.onNode(androidx.compose.ui.test.hasText("Paste from clipboard"), useUnmergedTree = true).performClick()

        // The import screen, already filled in: what it is, the scan start, a name.
        waitForText("Silent payments watch key · Silent Payments")
        waitForTag("onchain-sp-birthday")
        tag("onchain-name").performTextInput("Donations")
        shot("onchain_import_silent")
        tag("onchain-import").performClick()
        waitUntil { c.onchain.wallets.value.any { it.silent } }
        val w = c.onchain.wallets.value.single()
        assertEquals(ScriptType.SILENT, w.script)
        assertTrue(w.watchOnly)
        assertEquals(keys.address(), w.address)
        // Nothing typed: from taproot's activation, the earliest a silent payment can be.
        assertEquals(709_632, w.birthday)
        // It can't pay: no spend key on this phone.
        assertTrue(!w.canSend)

        // Its page: the one address to share, the key to watch it elsewhere, the server it scans with.
        waitForTag("onchain-wallet-Donations")
        tag("onchain-wallet-Donations").performClick()
        waitForTag("onchain-sp-watch-key")
        waitForTag("onchain-sp-address-row")
        waitForTag("onchain-detail-server")
        shot("onchain_wallet_silent")
        tag("onchain-sp-watch-key").performClick()
        waitForText(keys.export())
    }

    @Test fun receivingShowsTheOneAddressAndTheServerIsInSettings() {
        c.onchain.setFrigate(Chain.MAINNET, "tcp://127.0.0.1:9")
        c.onchain.add(io.lawallet.wallet.app.OnchainWallet(name = "Donations", script = ScriptType.SILENT, watch = io.lawallet.wallet.core.btc.WatchKind.SILENT,
            source = keys.export(), birthday = 900_000, address = keys.address()))
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        waitForTag("onchain-wallet-Donations")
        tag("onchain-wallet-Donations").performClick()
        waitForTag("onchain-detail-receive")
        tag("onchain-detail-receive").performClick()
        // The address as is, and BIP-321's `sp=` in the QR; no "new address": it's meant to be reused.
        waitForTag("onchain-address")
        waitForText("Share this address as often as you like: every payment to it arrives at a new address only you can find.")
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasTestTag("onchain-new-address"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        waitForTag("qr-image") // drawn off the main thread: wait for it, or the golden catches a blank QR
        shot("onchain_receive_silent")
        assertEquals("bitcoin:?sp=${keys.address()}&amount=0.0001", io.lawallet.wallet.core.btc.Bip21(keys.address(), 10_000).uri())
    }

    @Test fun theDeckShowsASilentPaymentWalletWithItsOwnMark() {
        c.onchain.setFrigate(Chain.MAINNET, "tcp://127.0.0.1:9")
        c.onchain.add(io.lawallet.wallet.app.OnchainWallet(name = "Donations", script = ScriptType.SILENT, watch = io.lawallet.wallet.core.btc.WatchKind.SILENT,
            source = keys.export(), birthday = 900_000, address = keys.address()))
        c.onchain.add(io.lawallet.wallet.app.OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, watch = io.lawallet.wallet.core.btc.WatchKind.ADDRESS,
            source = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"))
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        waitForTag("home-onchain")
        tag("home-onchain").performTouchInput { swipeDown(startY = centerY - 200f, endY = bottom - 10f) }
        waitForTag("onchain-wallet-Donations")
        waitForTag("onchain-wallet-Savings")
        // A mask for the silent payment wallet, the eye for the plain watch-only one.
        shot("onchain_deck_silent")
    }

    @Test fun theServerIsInOnchainSettingsAndCanBeReset() {
        c.onchain.setElectrum(Chain.MAINNET, null)
        c.onchain.setFrigate(Chain.MAINNET, "ssl://frigate.example:50002")
        launch()
        waitForTag("home-settings")
        tag("home-settings").performClick()
        waitForTag("settings-onchain")
        tag("settings-onchain").performClick()
        // Its own group, next to the Electrum server: the custom one, and a way back to the public default.
        waitForText("Silent payments server")
        waitForText("frigate.example:50002")
        waitForTag("frigate-reset-MAINNET")
        shot("onchain_settings_silent")
        tag("frigate-reset-MAINNET").performClick()
        waitUntil { c.onchain.frigate(Chain.MAINNET).value == "ssl://frigate.2140.dev:50002" }
        waitForText("frigate.2140.dev:50002")
        // Signet has no public server: none until one is set.
        assertEquals(null, c.onchain.frigate(Chain.SIGNET).value)
    }
}
