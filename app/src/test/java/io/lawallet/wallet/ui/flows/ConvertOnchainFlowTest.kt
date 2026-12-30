package io.lawallet.wallet.ui.flows

import io.lawallet.wallet.ui.screens.USDT
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performClick
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.ONCHAIN
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A swap paid from a bitcoin wallet: funded on the fake Electrum server, its deposit a real transaction broadcast there. */
class ConvertOnchainFlowTest : OnchainFlowTest() {
    private val ff = FakeConvertProvider("fixedfloat", Trust.EXCHANGE)
    private val near = FakeConvertProvider("nearintents", Trust.BRIDGE, fee = 0.005, lightning = false)

    @Test fun swapBitcoinForDollarsAtTheBestPrice() {
        c.prefs.ratesJson = """{"USD":100000.0}"""
        instance.settings = instance.settings + ("integration_fixedfloat" to "true") + ("integration_nearintents" to "true")
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = listOf(ff, near)
        c.prefs.setSlideToPay(false)
        val dollars = c.tokens.add(TokenWallet(name = "Tron dollars", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        HomePager.show(ONCHAIN)
        fundedWallet()
        waitUntil { c.session.settings.value?.convertOn("nearintents") == true }

        val (dots, swap) = listOf("home-pages", "home-swap").map { tag(it).fetchSemanticsNode().boundsInRoot }
        assertTrue("under the dots here too: $dots, $swap", swap.top > dots.center.y)
        // From the page in front: the bitcoin wallet, into dollars.
        tag("home-swap").performClick()
        waitForTag("convert-from")
        waitForText("Bitcoin")
        waitForText("USDT · Tron")
        "50000".forEach { tag("key-$it").performClick() }
        // The bridge keeps 0.5%, then a dollar for the Tron payout.
        waitForTagText("convert-receive-amount", "48.75")
        waitForText("Best of 2 offers · via NEAR Intents · about 30 min")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        waitForText("Bridge")
        waitUntil { runCatching { tag("convert-pay").assertIsEnabled() }.isSuccess } // the fee rates are in
        shot("swap_review_onchain", slack = 0.001f) // its price counts down

        tag("convert-pay").performClick()
        waitForTag("convert-status", 20_000)
        val order = near.created.single()
        assertTrue(ff.created.isEmpty())
        val tx = server.broadcast.single()
        assertTrue("exactly the order's amount, to its deposit", tx.outputs.any { it.value == 50_000L })
        assertEquals(dollars.address, near.payouts[order.id])
        assertTrue("a refund comes back to the wallet that paid", near.refunds[order.id]!!.startsWith("bc1q"))
        assertEquals(tx.txid, c.convert.order(order.id)?.payin)
        waitForText("Payment sent")
    }

    /** From the page in front, into the wallet used just before it. */
    @Test fun aSwapStartsAtThePageAndGoesToTheLastWalletUsed() {
        instance.settings = instance.settings + ("integration_fixedfloat" to "true")
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = listOf(ff)
        c.tokens.add(TokenWallet(name = "Tron dollars", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        HomePager.show(ONCHAIN)
        fundedWallet()
        waitUntil { c.session.settings.value?.convertOn("fixedfloat") == true }
        waitUntil { c.prefs.recentWallets.firstOrNull() == "onchain|${w.id}" }
        // Past Lightning, without stopping there.
        repeat(2) { tag("home-root").performTouchInput { swipeLeft() }; rule.waitForIdle() }
        waitUntil { HomePager.state?.let { it.settledPage == USDT && !it.isScrollInProgress } == true }
        tag("home-swap").performClick()
        waitForTag("convert-from")
        tag("convert-from").assert(hasAnyDescendant(hasText("USDT · Tron")))
        // Lightning is the usual other side of dollars, but the bitcoin wallet is the one that was in use.
        tag("convert-to").assert(hasAnyDescendant(hasText("Bitcoin")))
    }

    // regression: dba7054 fix(swap): keep a sped-up deposit with its order
    @Test fun regression_dba7054_aSpedUpDepositKeepsItsOrder() {
        instance.settings = instance.settings + ("integration_fixedfloat" to "true")
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = listOf(ff)
        val dollars = c.tokens.add(TokenWallet(name = "Tron dollars", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        fundedWallet()
        waitUntil { c.session.settings.value?.convertOn("fixedfloat") == true }
        val id = runBlocking {
            c.convert.create(c.convert.quotes(Rail.Onchain, Rail.usdt(TokenNetwork.TRON), 50_000).single().getOrThrow(), w.id, dollars.id).id.also { c.convert.pay(it, 2.0) }
        }
        Intents.routes.trySend(R0.onchainTx(w.id, c.convert.order(id)!!.payin!!))
        waitForTag("onchain-speedup")
        tag("onchain-speedup").performClick()
        waitForTag("onchain-speedup-confirm")
        waitForText("New fee", substring = true)
        tag("onchain-speedup-confirm").performClick()
        waitUntil { server.broadcast.size == 2 }
        val new = server.broadcast.last().txid
        waitUntil { c.convert.byTx(new)?.id == id }
    }
}
