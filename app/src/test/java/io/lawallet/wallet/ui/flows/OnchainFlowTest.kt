package io.lawallet.wallet.ui.flows

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.testing.FakeElectrumServer
import org.bitcoindevkit.Address
import org.junit.After

/** A phrase wallet (a well-known test phrase) holding 100,000 sats on a fake Electrum server, and its screens. */
abstract class OnchainFlowTest : FlowTest() {
    protected val server = FakeElectrumServer()
    protected val to = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    protected lateinit var w: OnchainWallet
    @After fun stopServer() { server.close() }

    protected fun fundedWallet() {
        val script = Address("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", Chain.MAINNET.bdk).scriptPubkey().toBytes()
        val parent = RawTx(2, listOf(RawTx.In("aa".repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(100_200, byteArrayOf(0x51))), 0)
        server.genesis(parent, RawTx(2, listOf(RawTx.In(parent.txid, 0, 0xffffffffL)), listOf(RawTx.Out(100_000, script)), 0))
        c.onchain.setElectrum(Chain.MAINNET, server.url)
        w = c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), "abandon ".repeat(11) + "about")
        c.onchainWallets.start()
        launch()
        waitUntil(20_000) { c.onchainWallets.state(w.id)?.balance?.total == 100_000L }
        waitForTag("home-settings")
    }

    protected fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** Every amount on the review is known. */
    protected fun quoted() = waitForText("sats", substring = true).also { waitUntil { rule.onAllNodes(hasText("…"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() } }
    protected fun swipe() = tag("swipe").performTouchInput { swipeRight(startX = left + 30f, endX = right - 5f) }
    /** Time for what must not happen to happen. */
    protected fun settle() { val end = System.currentTimeMillis() + 1_500; waitUntil { System.currentTimeMillis() > end } }
    protected val clipboard: ClipboardManager get() = context.getSystemService(ClipboardManager::class.java)
    protected fun clip(text: String) = clipboard.setPrimaryClip(ClipData.newPlainText("", text))
}
