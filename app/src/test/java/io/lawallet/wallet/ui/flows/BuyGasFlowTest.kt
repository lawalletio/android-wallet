package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.USDT
import io.lawallet.wallet.ui.screens.gasFloor
import io.lawallet.wallet.core.convert.gasFor
import io.lawallet.wallet.ui.screens.gasPacks
import io.lawallet.wallet.ui.screens.transfersFor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.math.BigInteger

/** Buying the coin that pays USDT's network fees, from where its fees show to the gas landing. */
class BuyGasFlowTest : FlowTest() {
    private val bvn = FakeConvertProvider("bitcoinvn", Trust.EXCHANGE, fee = 0.02)
    /** A bridge: cheaper, no Lightning. */
    private val near = FakeConvertProvider("nearintents", Trust.BRIDGE, fee = 0.005, lightning = false)

    /** At $100,000 a bitcoin, a dollar buying 3 TRX or 10 POL; none of it needs the instance to switch anything on. */
    private fun withGas() {
        c.prefs.ratesJson = """{"USD":100000.0}"""
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = listOf(bvn, near)
        c.tokenWallets.priceSource = { mapOf(TokenNetwork.TRON to 1 / 3.0, TokenNetwork.POLYGON to 0.1) }
        c.prefs.setSlideToPay(false)
        c.prefs.setCurrencies(c.prefs.currencies.value.copy(selected = "USD"))
        instance.wallet.paidHash = { Bolt11.decode(it).paymentHash!! }
    }

    private fun wallet(network: TokenNetwork, usdt: Long, fee: BigInteger): TokenWallet {
        FakeTokenChain.of(network).also { it.usdt = usdt * 1_000_000; it.native = fee }
        val (name, address) = if (network == TokenNetwork.TRON) "Tron dollars" to "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY" else "Dollars" to "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf"
        return c.tokens.add(TokenWallet(name = name, network = network, address = address, createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
            .also { runBlocking { c.tokenWallets.refresh(it.id) } }
    }
    private val pol = BigInteger.TEN.pow(18)
    private fun paid() = instance.wallet.requests.count { it == "pay_invoice" }

    private fun started() { launch(); waitUntil { c.convert.enabled().isNotEmpty() && c.wallet.balance.value != null } }

    /** A Tron wallet with dollars and not a TRX to move them: Home's warning leads here, and Lightning gets it out. */
    private fun lightningRescuesAnEmptyTank() {
        withGas()
        val w = wallet(TokenNetwork.TRON, 25, BigInteger.ZERO)
        HomePager.show(USDT)
        started()
        waitForTag("usdt-fuel-nudge")
        tag("usdt-fuel-nudge").performClick()
        // Five transfers of 6.5 TRX and a little more, 33.475, is 11.39 dollars with the 2%.
        waitForTag("gas-via")
        tag("gas-pack-0").assertIsSelected()
        waitForText("$11.39")
        waitForText("25")
        // Its own USDT can't pay for it: moving them takes the TRX it hasn't got.
        waitForText(str(io.lawallet.wallet.R.string.gas_needs, "TRX"))
        shot("gas_buy_tron")
        tag("gas-pay").performClick()
        waitForTag("convert-status")
        val o = c.convert.orders.value.single()
        assertEquals(listOf(Rail.Lightning, Rail.gas(TokenNetwork.TRON), 11_387L, 33_475_001L), listOf(o.quote.from, o.quote.to, o.quote.send, o.quote.receive))
        assertEquals("to the wallet's own address", w.address, bvn.payouts[o.id])
        assertEquals(1, paid())
        assertNull("nothing left behind for the next purchase", c.flow.gasBuy.value)
        // It lands: the wallet is looked at again at once, and the screen says how far it goes.
        FakeTokenChain.of(TokenNetwork.TRON).native = BigInteger.valueOf(33_475_001)
        bvn.statuses[o.id] = Status.DONE
        runBlocking { c.convert.refresh(o.id) }
        waitForRes(io.lawallet.wallet.R.string.gas_done)
        waitUntil { c.tokenWallets.state(w.id).transfersLeft == 5 }
        waitUntil { !tagged("payment-notice") }
        shot("gas_done")
    }

    @Test fun lightningRescuesAnEmptyTankEnglish() = lightningRescuesAnEmptyTank()
    @Test @Config(qualifiers = "es-rAR-w393dp-h852dp-mdpi") fun lightningRescuesAnEmptyTankSpanish() = lightningRescuesAnEmptyTank()

    @Test fun anyUsdtWalletPaysAtTheBestOffer() {
        withGas()
        val empty = wallet(TokenNetwork.TRON, 0, BigInteger.ZERO)
        val payer = wallet(TokenNetwork.POLYGON, 40, pol)
        started()
        // From the wallet's own page, where its fees show.
        go(R0.usdtWallet(empty.id))
        waitForTag("usdt-buy-gas")
        shot("gas_tank")
        tag("usdt-buy-gas").performScrollTo().performClick()
        waitForTag("gas-via")
        tag("gas-pay-usdt-polygon").performScrollTo().performClick()
        // The bridge takes half a percent, the exchange two.
        waitForText("NEAR Intents", substring = true)
        // Ten transfers are some 22 dollars; twenty-five, 56, are out of reach.
        waitUntil { disabled("gas-pack-2") }
        tag("gas-pack-1").performScrollTo().performClick()
        waitForText("$22.43")
        waitForEnabled("gas-pay")
        tag("gas-pay").performClick()
        waitForTag("convert-status")
        val o = c.convert.orders.value.single()
        assertEquals(listOf("nearintents", 66_950_001L, payer.id, empty.id), listOf(o.quote.provider, o.quote.receive, o.fromWallet, o.toWallet))
        assertEquals("a refund goes where it came from", payer.address, near.refunds[o.id])
        assertEquals(o.quote.send, FakeTokenChain.of(TokenNetwork.POLYGON).sent.single().amount)
    }

    /** Not a POL to its name: its own cents buy some, with a signature. */
    @Test fun aPolygonWalletWithNoGasBuysItWithItsOwnDollars() {
        withGas()
        val cow = FakeConvertProvider("cow", Trust.ATOMIC, fee = 0.01, signed = true)
        c.convert.providers = listOf(bvn, near, cow)
        val w = wallet(TokenNetwork.POLYGON, 3, BigInteger.ZERO)
        started()
        go(R0.usdtGas(w.id))
        waitForTag("gas-via")
        tag("gas-pay-usdt-polygon").performScrollTo().performClick()
        // Five transfers of a hundredth of a POL: half a cent, and all three packs are there.
        waitForText("CoW Swap", substring = true)
        waitForEnabled("gas-pay")
        assertTrue(tagged("gas-pack-2") && !tagged("gas-least"))
        shot("gas_buy_cents")
        tag("gas-pay").performClick()
        waitForTag("convert-status")
        val o = c.convert.orders.value.single()
        assertEquals(listOf("cow", 51_501L, w.id, w.id), listOf(o.quote.provider, o.quote.receive, o.fromWallet, o.toWallet))
        assertTrue("signed, never sent", FakeTokenChain.of(TokenNetwork.POLYGON).sent.isEmpty() && cow.tokens.contains("token-1"))
        cow.statuses[o.id] = Status.EXCHANGING
        runBlocking { c.convert.refresh(o.id) }
        waitForText("Getting your POL")
        waitForText("Step 2 of 2")
        shot("gas_order_cents", 0.004f) // the time it was created
        cow.statuses[o.id] = Status.EXPIRED
        runBlocking { c.convert.refresh(o.id) }
        waitForText("nothing was swapped", substring = true)
    }

    /** The least Satora takes, some 17 cents, over Lightning; and when the last step can't be done, where the dollars are. */
    private fun aFewSatsBuyPolygonGas() {
        withGas()
        val satora = FakeConvertProvider("satora", Trust.ATOMIC, fee = 0.01)
        c.convert.providers = listOf(bvn, near, satora)
        val w = wallet(TokenNetwork.POLYGON, 0, BigInteger.ZERO)
        started()
        go(R0.usdtGas(w.id))
        waitForText("Satora", substring = true)
        // Five, ten or twenty-five transfers, each for its own cents.
        assertFalse(tagged("gas-least"))
        tag("gas-pack-1").performScrollTo().performClick()
        // Ten transfers are some 11 sats' worth: the other 345 stay dollars.
        waitForTag("gas-extra")
        waitForText(if (java.util.Locale.getDefault().language == "es") "≈ 0,34" else "≈ 0.34", substring = true)
        waitForEnabled("gas-pay")
        shot("gas_buy_sats")
        instance.wallet.holdPayments = true
        tag("gas-pay").performClick()
        // Its steps show while the payment is still held.
        waitForTag("convert-status")
        val o = c.convert.orders.value.single()
        assertEquals(listOf(356L, 103_001L), listOf(o.quote.send, o.quote.receive))
        waitForRes(io.lawallet.wallet.R.string.convert_status_PAYING)
        satora.statuses[o.id] = Status.SENDING
        waitForText(if (java.util.Locale.getDefault().language == "es") "Paso 3 de 3" else "Step 3 of 3")
        shot("gas_order_claiming")
        instance.wallet.releasePayments()
        satora.statuses[o.id] = Status.FAILED
        waitForRes(io.lawallet.wallet.R.string.convert_status_KEPT_body)
        shot("gas_order_kept")
    }

    @Test fun aFewSatsBuyPolygonGasEnglish() = aFewSatsBuyPolygonGas()
    @Test @Config(qualifiers = "es-rAR-w393dp-h852dp-mdpi") fun aFewSatsBuyPolygonGasSpanish() = aFewSatsBuyPolygonGas()

    @Test fun polygonGasLastsForThousands() {
        withGas()
        val w = wallet(TokenNetwork.POLYGON, 30, pol)
        started()
        go(R0.usdtGas(w.id))
        // Twenty-five transfers are a quarter of a POL, and nobody sells that little for Lightning (10,000 sats is the least here): one pack, the least they take.
        waitForTag("gas-via")
        waitForText("$10.20")
        waitForText("9,900") // 99.96 POL at 0.01 a transfer
        assertTrue(tagged("gas-least") && !tagged("gas-pack-1"))
        shot("gas_buy_polygon")
        tag("gas-via").performScrollTo().performClick()
        waitForTag("gas-offers")
        shot("gas_offers")
    }

    @Test fun aFailedPaymentIsTriedAgainOnANewOrder() {
        withGas()
        val w = wallet(TokenNetwork.TRON, 0, BigInteger.ZERO)
        started()
        go(R0.usdtGas(w.id))
        waitForEnabled("gas-pay")
        bvn.depositExtra = 1 // asks for more than it said: refused before anything is paid
        tag("gas-pay").performClick()
        waitForRes(io.lawallet.wallet.R.string.convert_err_mismatch)
        assertTrue(c.convert.orders.value.isEmpty())
        assertEquals(0, paid())
        bvn.depositExtra = 0
        waitForEnabled("gas-pay")
        tag("gas-pay").performClick()
        waitForTag("convert-status")
        assertEquals(1, paid())
    }

    @Test fun withoutAProviderThereIsOnlyTheAddress() {
        val w = wallet(TokenNetwork.TRON, 25, BigInteger.ZERO)
        launch()
        go(R0.usdtWallet(w.id))
        waitForTag("usdt-topup")
        assertFalse(tagged("usdt-buy-gas"))
    }

    @Test fun packsAndHowFarTheyGo() {
        fun packs(each: Double?, floor: Long) = gasPacks(each, floor).map { it.transfers to it.micro }
        assertEquals(listOf(5 to 11_000_000L, 10 to 22_000_000L, 25 to 55_000_000L), packs(2_200_000.0, 0))
        assertEquals("nothing to hide", packs(2_200_000.0, 0), packs(2_200_000.0, 10_000_000))
        // Under what a provider takes, that is the first pack.
        assertEquals(listOf(null to 15_000_000L, 10 to 22_000_000L, 25 to 55_000_000L), packs(2_200_000.0, 15_000_000))
        assertEquals(listOf(null to 5_570_000L), packs(900.0, 5_570_000))
        assertEquals(listOf(5 to null, 10 to null, 25 to null), packs(null, 0))
        assertEquals(33_475_001L, gasFor(TokenNetwork.TRON, 5, FeeModel(BigInteger.valueOf(6_500_000))))
        assertEquals(51_501L, gasFor(TokenNetwork.POLYGON, 5, FeeModel(BigInteger.TEN.pow(16))))
        assertEquals(9_660_000L, gasFloor(Rail.usdt(TokenNetwork.TRON), 9_650_526, null))
        assertNull(gasFloor(Rail.Lightning, 10_214, null))
        val fees = FeeModel(BigInteger.valueOf(6_500_000))
        assertEquals(4L, transfersFor(BigInteger.valueOf(29_400_000), fees))
        assertEquals(12_000L, transfersFor(BigInteger.valueOf(6_500_000L * 12_999), fees))
        assertNull(transfersFor(BigInteger.TEN, null))
    }

    // regression: a3a417c fix(swap): show offers without waiting for a provider that doesn't answer
    @Test fun regression_a3a417c_gasIsOfferedWhileAnotherProviderIsSilent() {
        withGas()
        near.silent = true
        val w = wallet(TokenNetwork.TRON, 25, BigInteger.ZERO)
        started()
        go(R0.usdtGas(w.id))
        waitForTag("gas-via", 6_000)
        waitForText("$11.39", 6_000)
        waitForEnabled("gas-pay")
    }
}
