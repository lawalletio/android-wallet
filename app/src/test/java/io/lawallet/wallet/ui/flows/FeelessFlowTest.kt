package io.lawallet.wallet.ui.flows

import io.lawallet.wallet.R
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeFeeless
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.math.BigInteger

/** Sending USDT on Polygon from a wallet with no POL: free, or buying a little on the way. */
class FeelessFlowTest : FlowTest() {
    private val fake = FakeFeeless()
    private val cow = FakeConvertProvider("cow", Trust.ATOMIC, signed = true)
    private val polygon get() = FakeTokenChain.of(TokenNetwork.POLYGON)
    private val to = "0x52908400098527886E0F7030069857D2E4169EE7"
    private lateinit var w: TokenWallet

    @After fun closeFake() = fake.close()

    /** 120 USDT, no POL, and [amount] micro-USDT to send, at its review. */
    private fun review(amount: Long) {
        c.prefs.ratesJson = """{"USD":100000.0}"""
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = listOf(cow)
        c.usdtSends.services = listOf(fake.service(), fake.service("dexter"))
        c.usdtSends.transfer = fake.transfer { a, h -> c.tokenWallets.sign(TokenNetwork.POLYGON, a, h) }
        c.prefs.setCurrencies(c.prefs.currencies.value.copy(selected = "USD"))
        polygon.usdt = 120_000_000
        w = c.tokens.add(TokenWallet(name = "Dollars", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitUntil { c.convert.enabled().isNotEmpty() }
        c.flow.usdtSend = FlowStore.UsdtSend(w.id, to, amount)
        Intents.routes.trySend(R0.USDT_SEND_REVIEW)
    }
    private fun swipe(tag: String) = tag(tag).performTouchInput { swipeRight(startX = left + 30f, endX = right - 5f) }
    private val txs get() = c.tokenWallets.state(w.id).txs

    private fun sendsForFree() {
        review(5_000_000)
        waitForTag("usdt-send-free")
        waitForEnabled("usdt-send-swipe")
        shot("usdt_send_free")
        swipe("usdt-send-swipe")
        waitForTag("usdt-sent-address")
        shot("usdt_sent_free")
        assertEquals(1, fake.settled.size)
        assertTrue("not through the wallet's own fee coin", polygon.sent.isEmpty())
        assertEquals(listOf(Triple(FakeFeeless.TXID, -5_000_000L, "0")), txs.map { Triple(it.txid, it.amount, it.fee) })
        // Its receipt tells what someone else paid: still free here.
        runBlocking { c.tokenWallets.refresh(w.id) }
        assertEquals(listOf(Triple(FakeFeeless.TXID, TxState.CONFIRMED, "0")), txs.map { Triple(it.txid, it.state, it.fee) })
        assertEquals(115_000_000L, c.tokenWallets.state(w.id).usdt)
    }
    @Test fun sendsForFreeEnglish() = sendsForFree()
    @Config(qualifiers = "+es") @Test fun sendsForFreeSpanish() = sendsForFree()

    /** Nobody sends it for free: POL for five transfers is bought with the USDT first, and four stay. */
    private fun buysItsGasOnTheWay() {
        fake.credits = "exhausted"
        review(5_000_000)
        waitForTag("usdt-send-auto")
        assertTrue("a cent or two of five dollars", !tagged("usdt-send-heavy"))
        shot("usdt_send_auto")
        swipe("usdt-send-swipe")
        waitUntil { c.usdtSends.toppingUp.value == w.id && c.convert.orders.value.singleOrNull()?.payin != null }
        waitForText(context.getString(io.lawallet.wallet.R.string.usdt_auto_step_buy_live))
        assertTrue("not before the POL is there", polygon.sent.isEmpty())
        val o = c.convert.orders.value.single()
        polygon.usdt -= o.depositAmount
        polygon.native = BigInteger.valueOf(o.quote.receive) * BigInteger.TEN.pow(12)
        cow.statuses[o.id] = Status.DONE
        waitForTag("usdt-sent-address")
        assertEquals(listOf(5_000_000L to to), polygon.sent.map { it.amount to it.to })
        assertTrue("four more transfers stay paid", polygon.native >= polygon.perTransfer * BigInteger.valueOf(4))
        assertTrue(fake.settled.isEmpty())
    }
    @Test fun buysItsGasOnTheWayEnglish() = buysItsGasOnTheWay()
    @Config(qualifiers = "+es") @Test fun buysItsGasOnTheWaySpanish() = buysItsGasOnTheWay()

    @Test fun aTopUpThatIsMuchOfTheAmountSuggestsBuyingPol() {
        fake.healthy = false
        review(50_000)
        waitForTag("usdt-send-heavy")
        waitForTag("usdt-buy-gas")
        waitForEnabled("usdt-send-swipe")
        shot("usdt_send_heavy")
        tag("usdt-buy-gas").performScrollTo().performClick()
        waitForTag("gas-pack-0")
    }

    @Test fun everythingInTheWalletLeavesNothingToBuyGasWith() {
        review(120_000_000)
        waitForTag("usdt-send-free") // free takes nothing from it
        c.prefs.setSwapProvider("payai", false); c.prefs.setSwapProvider("dexter", false)
        back()
        c.flow.usdtSend = FlowStore.UsdtSend(w.id, to, 120_000_000)
        Intents.routes.trySend(R0.USDT_SEND_REVIEW)
        waitForTag("usdt-send-nofee")
    }

    /** Both say no, and once the transfer can't be made any more the user hears it didn't go, with another way ready. */
    @Test fun aRefusedTransferIsForgottenOnlyWhenItCanNoLongerBeMade() {
        fake.answers += listOf(FakeFeeless.refused("unexpected_settle_error"), FakeFeeless.refused("unexpected_settle_error"))
        review(5_000_000)
        waitForTag("usdt-send-free")
        waitForEnabled("usdt-send-swipe")
        swipe("usdt-send-swipe")
        waitUntil { fake.settled.size == 2 }
        assertEquals("the same one to both", 1, fake.settled.toSet().size)
        assertEquals(listOf(TxState.PENDING), txs.map { it.state })
        waitForText(context.getString(io.lawallet.wallet.R.string.usdt_free_wait, "PayAI"))
        assertTrue(txs.single().txid.startsWith(TokenTx.FREE))
        fake.time += 200
        waitForText(context.getString(io.lawallet.wallet.R.string.usdt_err_notSent))
        assertTrue(txs.isEmpty())
        waitForTag("usdt-send-auto")
    }

    /** It went, but nobody could say: it shows once, as what the network shows. */
    @Test fun anUnansweredTransferSettlesByTheNetwork() {
        fake.answers += listOf(FakeFeeless.refused("unexpected_settle_error"), FakeFeeless.refused("unexpected_settle_error"))
        var polygonTx = ""
        fake.onAnswer = { if (fake.settled.size == 2) { polygonTx = fake.move(fake.settled.last()) } }
        review(5_000_000)
        waitForTag("usdt-send-free")
        waitForEnabled("usdt-send-swipe")
        swipe("usdt-send-swipe")
        waitForTag("usdt-sent-address")
        runBlocking { c.tokenWallets.refresh(w.id) }
        assertEquals(listOf(polygonTx to "0"), txs.map { it.txid to it.fee })
    }

    private fun feelessServicesInSettings() {
        review(5_000_000)
        waitForTag("usdt-send-free")
        Intents.routes.trySend(R0.SWAP_PROVIDERS)
        waitForTag("provider-payai")
        tag("provider-payai").performScrollTo().performClick()
        waitForTag("service-payai")
        waitForTag("service-works-payai")
        waitForRes(R.string.service_working)
        shot("service_free")
        tag("header-back").performClick()
        waitForTag("provider-payai-switch")
        tag("provider-payai-switch").performScrollTo().performClick()
        waitUntil { "payai" in c.prefs.swapProvidersOff.value }
        tag("feeless-hint").performScrollTo()
        shot("settings_feeless")
    }
    @Test fun feelessServicesInSettingsEnglish() = feelessServicesInSettings()
    @Config(qualifiers = "+es") @Test fun feelessServicesInSettingsSpanish() = feelessServicesInSettings()
}
