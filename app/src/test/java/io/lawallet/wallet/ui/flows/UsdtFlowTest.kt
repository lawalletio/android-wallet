package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.isAddress
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.USDT
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class UsdtFlowTest : FlowTest() {
    private val tron get() = FakeTokenChain.of(TokenNetwork.TRON)

    /** A Tron wallet from a fixed key (1), so its address and screenshots never change. */
    private fun wallet(name: String = "Savings", network: TokenNetwork = TokenNetwork.TRON, address: String = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY") =
        c.tokens.add(TokenWallet(name = name, network = network, address = address, createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")

    @Test fun createsAWalletFromHomeAndAsksForItsBackup() {
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-cta-create")
        tag("usdt-cta-create").performClick()
        waitForTag("usdt-create")
        tag("usdt-create").performClick()
        waitUntil { c.tokens.wallets.value.size == 1 }
        val w = c.tokens.wallets.value.single()
        assertTrue(w.isPrimary)
        assertFalse(w.backedUp)
        assertEquals(12, w.words)
        assertTrue(TokenNetwork.TRON.isAddress(w.address))
        assertEquals(12, c.tokens.secret(w.id)?.first?.size)
        // Straight to its phrase; "Later" lands on Home with the deck open on the new wallet.
        waitForTag("onchain-later")
        tag("onchain-later").performClick()
        waitForTag("usdt-wallet-${w.name}")
    }

    @Test fun homeShowsTheWalletsAndTheirFeeBalance() {
        tron.usdt = 125_500_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        HomePager.show(USDT)
        launch()
        waitForTag("usdt-balance")
        waitForText("125.50")
        shot("usdt_home")
    }

    @Test fun walletScreenShowsTransfersLeft() = walletScreenShowsTransfersLeft("≈ 3 transfers left")

    private fun walletScreenShowsTransfersLeft(left: String) {
        tron.usdt = 40_000_000
        tron.native = BigInteger.valueOf(20_000_000)
        val w = wallet()
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-fee-tank")
        // 20 TRX at 6.5 TRX a transfer.
        waitForTagText("usdt-transfers-left", left)
        shot("usdt_wallet")
    }

    @org.robolectric.annotation.Config(qualifiers = "+es")
    @Test fun walletScreenInSpanish() = walletScreenShowsTransfersLeft("≈ 3 transferencias disponibles")

    @Test fun sendingWithoutFeesOffersATopUpThatUnlocksTheSwipe() {
        tron.usdt = 20_000_000
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitForTag("home-settings")
        Intents.routes.trySend(R0.usdtSend(w.id))
        waitForTag("usdt-send-field")
        tag("usdt-send-field").performTextInput(TokenNetwork.TRON.contract)
        tag("usdt-send-continue").performClick()
        waitForTag("key-5")
        tag("key-5").performClick()
        tag("amount-continue").performClick()
        waitForTag("usdt-send-nofee")
        shot("usdt_review_nofee")

        tag("usdt-send-topup").performClick()
        waitForTag("usdt-topup-sheet")
        shot("usdt_topup")

        // The top-up lands: the fee is quoted again and the warning goes.
        tron.native = BigInteger.valueOf(10_000_000)
        runBlocking { c.tokenWallets.refresh(w.id) }
        waitUntil { rule.onAllNodes(androidx.compose.ui.test.hasTestTag("usdt-send-nofee"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }
}
