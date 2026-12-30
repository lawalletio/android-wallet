package io.lawallet.wallet.ui.flows

import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.TokenTx
import org.robolectric.Shadows.shadowOf
import android.content.Intent
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.token.NoAnswerException
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.USDT
import io.lawallet.wallet.ui.screens.paysSwaps
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.math.BigInteger

/**
 * Swaps between the user's own wallets, on fake providers named after the real ones: the form, its review, and the
 * order from the deposit to the funds landing, with what can go wrong on the way.
 */
class ConvertFlowTest : FlowTest() {
    private val ff = FakeConvertProvider("fixedfloat", Trust.EXCHANGE)
    /** A bridge: half the fee, no Lightning. */
    private val near = FakeConvertProvider("nearintents", Trust.BRIDGE, fee = 0.005, lightning = false)
    /** Two more exchanges without Lightning: one a little dearer, one that only gives a price that floats. */
    private val changelly = FakeConvertProvider("changelly", Trust.EXCHANGE, fee = 0.012, lightning = false)
    private val sideshift = FakeConvertProvider("sideshift", Trust.EXCHANGE, fee = 0.02, lightning = false).also { it.fixed = false }
    private val tron get() = FakeTokenChain.of(TokenNetwork.TRON)
    private val polygon get() = FakeTokenChain.of(TokenNetwork.POLYGON)
    private val tronRail = Rail.usdt(TokenNetwork.TRON)
    /** A review counts its price down: its screenshot may differ by those digits (a thousandth of the pixels). */
    private val TICKING = 0.001f

    private var rates = """{"USD":100000.0}"""

    /** Both providers on at $100,000 a bitcoin, then a fresh container: the first one already asked for the settings. */
    private fun withSwaps(vararg providers: FakeConvertProvider = arrayOf(ff, near)) {
        c.prefs.ratesJson = rates
        instance.settings = instance.settings + providers.map { "integration_${it.id}" to "true" }
        c.scope.cancel()
        c = TestContainer.create(context, instance)
        c.convert.providers = providers.toList()
        c.prefs.setSlideToPay(false)
    }

    /** A wallet from a fixed key (1) holding [usdt] dollars and [fee] of its network's coin. */
    private fun wallet(network: TokenNetwork, usdt: Long, fee: BigInteger): TokenWallet {
        FakeTokenChain.of(network).also { it.usdt = usdt * 1_000_000; it.native = fee }
        val (name, address) = if (network == TokenNetwork.TRON) "Tron dollars" to "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY" else "Dollars" to "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf"
        return c.tokens.add(TokenWallet(name = name, network = network, address = address, createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
            .also { runBlocking { c.tokenWallets.refresh(it.id) } }
    }
    private val trx = BigInteger.valueOf(20_000_000) // 20 TRX
    private val pol = BigInteger.TEN.pow(18)

    private fun started() {
        launch()
        waitUntil { c.session.settings.value?.convertOn("fixedfloat") == true }
    }
    private fun rows() = rule.onAllNodesWithTag("tx-row", useUnmergedTree = true).fetchSemanticsNodes().size
    /** The providers of the offers on screen, top to bottom. */
    private fun offers() = listOf(ff, near, changelly, sideshift).map { it.id }
        .mapNotNull { id -> rule.onAllNodesWithTag("convert-offer-$id", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { id to it.positionInRoot.y } }
        .sortedBy { it.second }.map { it.first }
    private fun type(digits: String) = digits.forEach { tag("key-$it").performClick() }
    private fun move(id: String, status: Status, by: FakeConvertProvider = ff) { by.statuses[id] = status; runBlocking { c.convert.refresh(id) } }
    /** An order from the Tron wallet to Lightning, its 25 USDT sent. */
    private fun paid(w: TokenWallet): ConvertOrder = runBlocking {
        val o = c.convert.create(c.convert.quotes(tronRail, Rail.Lightning, 25_000_000).first().getOrThrow(), w.id, null)
        c.convert.pay(o.id)
        c.convert.order(o.id)!!
    }

    private fun swapIsUnderTheDots() {
        val (dots, swap) = listOf("home-pages", "home-swap").map { tag(it).fetchSemanticsNode().boundsInRoot }
        assertTrue("$dots, $swap", swap.top > dots.center.y)
    }

    @Test fun swapSatsForDollars() {
        withSwaps()
        instance.wallet.paidHash = { Bolt11.decode(it).paymentHash!! }
        val w = wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        waitForTagText("balance", "21,000")
        waitForTag("home-swap")
        swapIsUnderTheDots()
        shot("swap_home")

        // From the page in front, to the other asset; the pair's limits before a single digit.
        tag("home-swap").performClick()
        waitForTag("convert-from")
        waitForText("USDT · Polygon")
        waitForText("Send between 10,000 sats and 5,000,000 sats")
        tag("convert-continue").assertIsNotEnabled()
        type("20000")
        waitForTagText("convert-send-amount", "20,000")
        // 1% off, then 0.10 USDT for the payout. The bridge has no Lightning: only one price.
        waitForTagText("convert-receive-amount", "19.70")
        waitForText("via FixedFloat · about 5 min")
        shot("swap_form")

        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        waitForTagText("convert-review-receive", "19.70")
        waitForText("about 1.5%")
        assertTrue("nothing is ordered before the user confirms", ff.created.isEmpty())
        shot("swap_review", TICKING)
        tag("convert-trust").performClick()
        waitForText("FixedFloat holds your funds", substring = true)
        shot("swap_trust", TICKING)
        rule.onNodeWithText("OK").performClick()

        tag("convert-pay").performClick()
        waitForTag("convert-status")
        val order = ff.created.single()
        assertEquals(w.address, ff.payouts[order.id])
        assertEquals(listOf(order.deposit), instance.wallet.payRequests.toList())
        assertNull(c.flow.convertRun.error)
        waitForText("Payment sent")
        shot("swap_order_paid")

        // Home pins it while it moves; the card opens the order again.
        move(order.id, Status.EXCHANGING)
        waitForText("Swapping")
        tag("convert-done").performClick()
        waitForTag("pending-convert")
        // In place of the payment that funded it: that one joins the activity once the swap lands.
        assertEquals(2, rows())
        shot("swap_home_pending")
        // It is on both pages it touches; the one in front is the first.
        rule.onAllNodesWithTag("pending-convert", useUnmergedTree = true).onFirst().performClick()
        waitForTag("convert-status")
        move(order.id, Status.DONE)
        waitForText("Swap complete")
        waitForTagText("convert-order-receive", "19.70")
        shot("swap_order_done")
        tag("convert-done").performClick()
        waitForTag("home-swap")
        waitUntil { rule.onAllNodesWithTag("pending-convert", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        waitUntil { rows() == 3 }
        // Then its payment stands for it in the activity, and opens it again.
        waitForText("Swap to USDT")
        waitForText("19.70 USDT · FixedFloat")
        shot("swap_home_done")
        rule.onAllNodesWithText("Swap to USDT", useUnmergedTree = true).onFirst().performClick()
        waitForTag("convert-status")
        // Followed elsewhere: at the provider, and what landed on its network. A Lightning payment has nowhere to look it up.
        val payout = FakeConvertProvider.payoutOf(order.id)
        listOf("https://ff.io/order/${order.id}", "https://polygonscan.com/tx/$payout").forEachIndexed { i, url ->
            tag("convert-link-$i").performScrollTo()
            tag("convert-link-$i").performClick()
            var opened: Intent? = null
            waitUntil { opened = shadowOf(c.activityBridge.activity).nextStartedActivity ?: opened; opened?.action == Intent.ACTION_VIEW }
            assertEquals(url, opened!!.dataString)
        }
        tag("convert-link-2").assertDoesNotExist()
        tag("convert-done").performClick()

        // The wallet it landed in tells it too, whatever way its network writes the hash.
        FakeTokenChain.of(TokenNetwork.POLYGON).txs += TokenTx("0x" + payout.uppercase(), 19_700_000, FakeConvertProvider.EVM_DEPOSIT, System.currentTimeMillis(), TxState.CONFIRMED)
        runBlocking { c.tokenWallets.refresh(w.id) }
        HomePager.show(USDT)
        waitForText("Swap from Lightning")
        waitForText("20,000 sats · FixedFloat", substring = true)
        shot("swap_home_received")
        tag("usdt-tx-row").performClick()
        waitForTag("convert-status")
    }

    @Test fun swapDollarsForSatsFromTheWallet() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-detail-swap")
        shot("swap_wallet_detail")
        tag("usdt-detail-swap").performClick()
        waitForTag("convert-from")
        waitForText("USDT · Tron")
        type("2500")
        waitForTagText("convert-receive-amount", "24,750")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        waitForTagText("convert-review-receive", "24,750")
        shot("swap_review_usdt", TICKING)

        tag("convert-pay").performClick()
        waitForTag("convert-status")
        val order = ff.created.single()
        val sent = tron.sent.single()
        assertEquals(FakeConvertProvider.TRON_DEPOSIT, sent.to)
        assertEquals(25_000_000L, sent.amount)
        assertEquals("a refund comes back to the wallet that paid", w.address, ff.refunds[order.id])
        assertTrue("it lands on an invoice of the wallet in use", "make_invoice" in instance.wallet.requests)
        assertEquals("fake-tx-1", c.convert.order(order.id)?.payin)
        // The transfer in the wallet's activity opens its order.
        assertEquals(order.id, c.convert.byTx("fake-tx-1")?.id)
    }

    @Test fun everyOfferIsListedAndTheBestIsPicked() {
        withSwaps(sideshift, ff, changelly, near)
        val from = wallet(TokenNetwork.TRON, 80, trx)
        wallet(TokenNetwork.POLYGON, 0, pol)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, from.id))
        waitForTag("convert-from")
        // Dollars default to bitcoin; the other dollars are one tap away.
        tag("convert-to").performClick()
        waitForTag("convert-tab-2")
        tag("convert-tab-2").performClick()
        rule.waitForIdle()
        tag("convert-side-usdt-polygon").performClick()
        waitForText("USDT · Polygon")
        type("5000")
        // The bridge takes 0.5%, the exchanges 1%, 1.2% and 2%; each keeps 0.10 for the payout. The form goes with the most received.
        waitForTagText("convert-receive-amount", "49.65")
        waitForText("Best of 4 offers · via NEAR Intents · about 5 min")
        // Every offer is a tap away from the amount, and the form follows the one picked.
        tag("convert-via").performClick()
        waitForTag("convert-offer-fixedfloat")
        // Most received first, whatever order the providers come in; a price that floats says so.
        assertEquals(listOf("nearintents", "fixedfloat", "changelly", "sideshift"), offers())
        waitForText("≈ 48.90 USDT")
        shot("swap_form_offers")
        tag("convert-offer-fixedfloat").performClick()
        waitForTagText("convert-receive-amount", "49.40")
        waitForText("via FixedFloat · about 5 min")
        tag("convert-via").performClick()
        waitForTag("convert-offer-nearintents")
        // Who one of them is, and back to the swap as it was.
        tag("convert-offer-info-nearintents").performClick()
        waitForTag("service-trusted-nearintents")
        tag("convert-offers").assertDoesNotExist()
        tag("header-back").performClick()
        waitForTagText("convert-receive-amount", "49.40")
        waitForText("via FixedFloat · about 5 min")
        tag("convert-via").performClick()
        waitForTag("convert-offer-nearintents")
        tag("convert-offer-nearintents").performClick()
        waitForTagText("convert-receive-amount", "49.65")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        // The review lists them again, best first, with the one in use checked.
        waitForText("Bridge")
        waitForTag("convert-offer-fixedfloat")
        assertEquals(1, rule.onAllNodesWithTag("convert-offer-best", useUnmergedTree = true).fetchSemanticsNodes().size)
        shot("swap_offers", TICKING)
        tag("convert-offer-fixedfloat").performClick()
        waitForTagText("convert-review-receive", "49.40")
        waitForText("Exchange service")
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        assertTrue(near.created.isEmpty())
        assertEquals(50_000_000L, ff.created.single().depositAmount)
    }

    @Test fun theFormSaysWhyItCannotGoOn() {
        withSwaps(ff)
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        // Under the minimum: the limits turn to a warning, no dead end behind Continue.
        type("500")
        waitForTagText("convert-send-amount", "500")
        waitForTag("convert-limits")
        tag("convert-continue").assertIsNotEnabled()
        shot("swap_form_limits")
        // More than the wallet holds.
        type("00")
        waitForText("Not enough balance")
        tag("convert-continue").assertIsNotEnabled()
        // The two sides trade places and what was typed stays with its wallet: now it is what has to land.
        tag("convert-flip").performClick()
        waitForTagText("convert-receive-amount", "50,000")
        waitForTagText("convert-send-amount", "50.51") // 1% on top, up to the cent
        waitForText("Not enough USDT")
        // The limits are always those of what leaves.
        repeat(3) { tag("key-backspace").performClick() }
        waitForText("Send between 5.00 USDT and 10,000.00 USDT")
        tag("convert-continue").assertIsNotEnabled()
    }

    @Test fun whatLandsCanBeTypedInstead() {
        withSwaps()
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        tag("convert-send").assertIsSelected()
        // Dollars are typed with their cents, and what it takes in sats follows.
        tag("convert-receive").performClick()
        tag("convert-receive").assertIsSelected()
        type("1970")
        waitForTagText("convert-receive-amount", "19.70")
        waitForTagText("convert-send-amount", "20,000")
        waitForTagText("convert-send-worth", "≈ 20.00 USD")
        waitForTagText("convert-receive-worth", "≈ 19,700 sats")
        shot("swap_form_receive")
        // The switcher: the same amount in sats, still landing as dollars.
        tag("currency-SAT").performClick()
        waitForTagText("convert-receive-amount", "19,700")
        waitForTagText("convert-receive-worth", "19.70 USDT")
        // Back on what leaves: the figure it showed is the one edited, here in dollars.
        tag("convert-send").performClick()
        waitForTagText("convert-send-amount", "20,000")
        tag("currency-USD").performClick()
        waitForTagText("convert-send-amount", "20.00")
        waitForTagText("convert-send-worth", "20,000 sats")
        waitForTagText("convert-receive-amount", "19.70")
        // Asked by what lands, that is exactly what the order says.
        tag("convert-receive").performClick()
        waitForTagText("convert-send-amount", "20,000")
        waitUntil { runCatching { tag("convert-continue").assertIsEnabled() }.isSuccess }
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        waitForTagText("convert-review-receive", "19.70")
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        assertEquals(20_000L to 19_700_000L, ff.created.single().quote.let { it.send to it.receive })
    }

    private fun pick(side: String, tab: Int, key: String) {
        tag(side).performClick()
        waitForTag("convert-tab-$tab")
        tag("convert-tab-$tab").performClick()
        rule.waitForIdle()
        tag("convert-side-$key").performClick()
        waitUntil { rule.onAllNodesWithTag("convert-wallets", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    /** Paying from another wallet doesn't move where it lands, nor how much, even if that side was only suggested. */
    @Test fun changingWhatPaysLeavesWhatLandsAlone() {
        withSwaps()
        wallet(TokenNetwork.TRON, 80, trx).also { c.tokens.setPrimary(it.id) }
        wallet(TokenNetwork.POLYGON, 60, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        tag("convert-to").assert(hasAnyDescendant(hasText("USDT · Tron")))
        tag("convert-receive").performClick()
        type("4940")
        pick("convert-from", 2, "usdt-polygon")
        tag("convert-from").assert(hasAnyDescendant(hasText("USDT · Polygon")))
        tag("convert-to").assert(hasAnyDescendant(hasText("USDT · Tron")))
        waitForTagText("convert-receive-amount", "49.40")
        waitUntil { runCatching { tag("convert-continue").assertIsEnabled() }.isSuccess }
    }

    @Test fun aTypedAmountFollowsToAnotherWallet() {
        rates = """{"USD":100000.0,"ARS":150000000.0}"""
        withSwaps()
        wallet(TokenNetwork.TRON, 80, trx)
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        pick("convert-to", 2, "usdt-polygon")
        type("20000")
        // 20,000 sats is 20 dollars, never 20,000 of them.
        pick("convert-from", 2, "usdt-tron")
        waitForTagText("convert-send-amount", "20.00")
        waitForTagText("convert-send-worth", "≈ 20,000 sats")
        // A currency both have stays, digits and all.
        tag("currency-ARS").performClick()
        waitForTagText("convert-send-amount", "30,000.00")
        pick("convert-from", 1, "lightning")
        waitForTagText("convert-send-worth", "20,000 sats")
        waitForTagText("convert-send-amount", "30,000.00")
    }

    /** At a price where a dollar isn't a thousand sats, so an amount can't pass for its worth in the other unit. */
    @Test fun theRateAndTheCostAreThoseOfTheOffer() {
        rates = """{"USD":49390.49}"""
        listOf(ff, near).forEach { it.satsPerUsd = 1e8 / 49_390.49 }
        withSwaps()
        wallet(TokenNetwork.TRON, 80, trx)
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        pick("convert-to", 2, "usdt-polygon")
        tag("convert-receive").performClick()
        type("1000")
        // 10 USDT is 20,246 sats; with 1% and 0.10 for the network it takes 20,656.
        waitForTagText("convert-receive-worth", "≈ 20,246 sats")
        waitForTagText("convert-send-amount", "20,656")
        waitForTagText("convert-send-worth", "≈ 10.20 USD")
        waitForTagText("convert-rate", "1 USDT = 2,066 sats · costs about 2%")
        shot("swap_form_rate")
        tag("convert-continue").performClick()
        waitForText("1 USDT = 2,066 sats")
        back()
        // The other way round a dollar buys less than that.
        waitForTag("convert-from")
        pick("convert-from", 2, "usdt-tron")
        pick("convert-to", 1, "lightning")
        tag("convert-send").performClick()
        repeat(6) { tag("key-backspace").performClick() }
        type("5000")
        waitForTagText("convert-send-amount", "50.00")
        waitForTagText("convert-receive-amount", "100,221")
        waitForTagText("convert-rate", "1 USDT = 2,004 sats · costs about 1%")
    }

    @Test fun askedByWhatLandsTheBestOfferTakesTheLeast() {
        withSwaps(ff, near)
        val from = wallet(TokenNetwork.TRON, 80, trx)
        val to = wallet(TokenNetwork.POLYGON, 0, pol)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, from.id))
        waitForTag("convert-to")
        tag("convert-to").performClick()
        waitForTag("convert-tab-2")
        tag("convert-tab-2").performClick()
        rule.waitForIdle()
        tag("convert-side-${Rail.usdt(to.network).key}").performClick()
        waitForText("USDT · Polygon")
        tag("convert-receive").performClick()
        type("4965")
        waitForTagText("convert-send-amount", "50.00")
        tag("convert-via").performClick()
        waitForText("−50.00 USDT")
        assertEquals(listOf("nearintents", "fixedfloat"), offers())
        shot("swap_form_offers_receive")
    }

    /** Two amounts and a keypad on a short phone: the keys stay big enough to hit, and clear of the button. */
    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun theFormFitsAShortPhone() {
        withSwaps()
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        type("20000")
        waitForTagText("convert-receive-amount", "19.70")
        shot("swap_form_short")
        val density = context.resources.displayMetrics.density
        val key = tag("key-0").fetchSemanticsNode().boundsInRoot
        assertTrue("key height: ${key.height / density} dp", key.height / density >= 40)
        assertTrue(key.bottom <= tag("convert-continue").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun theWalletsComeInHomesTabs() {
        withSwaps()
        val tronWallet = wallet(TokenNetwork.TRON, 80, trx)
        val primary = wallet(TokenNetwork.POLYGON, 12, pol).also { c.tokens.setPrimary(it.id) }
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, tronWallet.id))
        waitForTag("convert-from")
        // It opens on the network the side is on; the wallet in use there is on top, wherever Home keeps it.
        tag("convert-from").performClick()
        waitForTag("convert-side-usdt-tron")
        rule.waitForIdle()
        fun top(key: String) = tag("convert-side-$key").fetchSemanticsNode().boundsInRoot
        assertTrue("the primary first", top(Rail.usdt(primary.network).key).top < top("usdt-tron").top)
        shot("swap_wallets")
        // Swiped like Home: Lightning is the page before, onchain the first.
        tag("convert-wallets").performTouchInput { swipeRight() }
        rule.waitForIdle()
        tag("convert-side-lightning").assertIsDisplayed()
        tag("convert-side-usdt-tron").assertIsNotDisplayed()
        tag("convert-wallets").performTouchInput { swipeRight() }
        rule.waitForIdle()
        rule.onNodeWithText("No wallet here can be used for this swap.").assertIsDisplayed()
        tag("convert-tab-1").performClick()
        rule.waitForIdle()
        // Lightning was where it lands: the two trade places.
        tag("convert-side-lightning").performClick()
        waitUntil { rule.onAllNodesWithTag("convert-wallets", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        tag("convert-from").assert(hasAnyDescendant(hasText("Lightning")))
        tag("convert-to").assert(hasAnyDescendant(hasText("USDT · Tron")))
    }

    @Test fun providersOutOfReachSaySo() {
        withSwaps(ff)
        val w = wallet(TokenNetwork.POLYGON, 12, pol)
        ff.down = true
        started()
        Intents.routes.trySend(R0.convert(Rail.usdt(TokenNetwork.POLYGON).key, w.id))
        waitForTag("convert-from")
        type("1000")
        waitForText("Couldn't reach the swap providers. Check your connection.")
        tag("convert-continue").assertIsNotEnabled()
        shot("swap_form_offline")
    }

    @Test fun withoutTheFeeCoinNothingIsOrdered() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, BigInteger.ZERO)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-from")
        type("2500")
        waitForTagText("convert-receive-amount", "24,750")
        tag("convert-continue").performClick()
        waitForTag("convert-nofee")
        waitForTag("convert-topup")
        tag("convert-pay").assertIsNotEnabled()
        shot("swap_review_nogas", TICKING)
        assertTrue(ff.created.isEmpty())
        assertTrue(tron.sent.isEmpty())
    }

    @Test fun aPriceThatRanOutIsAskedAgain() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        ff.quoteMs = 2_500
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-from")
        tag("convert-receive").performClick()
        type("24750")
        waitForTagText("convert-send-amount", "25.00")
        tag("convert-continue").performClick()
        waitForTag("convert-requote", 15_000)
        tag("convert-pay").assertDoesNotExist() // the new price takes its place, in sight whatever is listed above
        shot("swap_review_expired")
        ff.quoteMs = 60_000
        ff.satsPerUsd = 990.0 // dearer by now
        tag("convert-requote").performClick()
        waitForTag("convert-countdown")
        tag("convert-requote").assertDoesNotExist()
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        // What was asked for is what lands: the new price moves what is sent.
        assertEquals(24_750L, ff.created.single().quote.receive)
        assertEquals(25_252_526L, tron.sent.single().amount)
    }

    // regression: bfdf617 fix(swap): follow the best offer unless another was picked
    /** The best offer is whoever has it now: when the amount changes, and when a price runs out. */
    @Test fun regression_bfdf617_theBestOfferIsFollowedUnlessAnotherWasPicked() {
        withSwaps(ff, near)
        wallet(TokenNetwork.TRON, 80, trx)
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        fun via(name: String) = waitUntil { runCatching { tag("convert-via").assert(hasAnyDescendant(hasText(name, substring = true))) }.isSuccess }
        Intents.routes.trySend(R0.convert(tronRail.key))
        waitForTag("convert-from")
        pick("convert-to", 2, "usdt-polygon")
        type("500")
        via("NEAR Intents")
        // Tapping the one already in use isn't choosing it for good.
        tag("convert-via").performClick()
        waitForTag("convert-offer-nearintents")
        tag("convert-offer-nearintents").performClick()
        near.fee = 0.03
        tag("key-0").performClick()
        waitForTagText("convert-send-amount", "50.00")
        via("FixedFloat")
        waitForTagText("convert-receive-amount", "49.40")
        // In the review, a price that ran out is asked of everyone again.
        listOf(ff, near).forEach { it.quoteMs = 1_500 }
        tag("key-backspace").performClick()
        tag("key-0").performClick()
        via("FixedFloat")
        waitUntil { runCatching { tag("convert-continue").assertIsEnabled() }.isSuccess }
        tag("convert-continue").performClick()
        waitForTag("convert-requote")
        near.fee = 0.002
        listOf(ff, near).forEach { it.quoteMs = 60_000 }
        tag("convert-requote").performClick()
        waitForTagText("convert-review-receive", "49.80")
        assertEquals(listOf("nearintents", "fixedfloat"), offers())
    }

    @Test fun aRefusedPaymentKeepsItsOrderForTheNextTry() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-from")
        type("2500")
        waitForTagText("convert-receive-amount", "24,750")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        tron.duringSend = { throw TokenException(TokenException.Reason.REJECTED) }
        tag("convert-pay").performClick()
        waitUntil { c.flow.convertRun.error != null }
        val order = c.convert.orders.value.single()
        assertTrue(order.unpaid)
        // Android recreates the screen: the same review, the same order.
        recreate()
        waitForTag("convert-pay")
        tron.duringSend = {}
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        assertEquals("the order made on the first try is the one paid", listOf(order.id), ff.created.map { it.id })
        assertEquals(1, tron.sent.size)
    }

    @Test fun backingOutOfAnUnpaidOrderDropsIt() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-from")
        type("2500")
        waitForTagText("convert-receive-amount", "24,750")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        tron.duringSend = { throw TokenException(TokenException.Reason.REJECTED) }
        tag("convert-pay").performClick()
        waitUntil { c.flow.convertRun.error != null }
        assertEquals(1, c.convert.orders.value.size)
        back()
        waitForTag("convert-from")
        assertTrue(c.convert.orders.value.isEmpty())
    }

    @Test fun aPaymentNobodyConfirmedIsNotOfferedAgain() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-from")
        type("2500")
        waitForTagText("convert-receive-amount", "24,750")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        tron.duringSend = { throw NoAnswerException("the node went quiet") }
        tag("convert-pay").performClick()
        // Straight to the order: it says so, and has no way to pay a second time.
        waitForTag("convert-maybe")
        waitForText("Payment not confirmed")
        tag("convert-pay-now").assertDoesNotExist()
        shot("swap_order_unconfirmed")
        val order = c.convert.orders.value.single()
        assertTrue(order.maybePaid)
        // It did go out: the provider's word moves the order on.
        move(order.id, Status.CONFIRMING)
        waitForText("Confirming your payment")
        tag("convert-maybe").assertDoesNotExist()
    }

    @Test fun aStoppedSwapAsksWhatToDo() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        val order = paid(w)
        move(order.id, Status.EMERGENCY)
        Intents.routes.trySend(R0.convertOrder(order.id))
        waitForTag("convert-emergency")
        waitForText("Needs your answer")
        shot("swap_order_emergency")
        tag("convert-refund").performClick()
        waitForText("Refunded")
        assertEquals(listOf(order.id to w.address), ff.resolved.toList())
        tag("convert-emergency").assertDoesNotExist()
        tag("convert-again").assertExists()
    }

    @Test fun aSwapHeldOrSentBackSaysSoAndAsksNothing() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        val order = paid(w)
        move(order.id, Status.REVIEW)
        Intents.routes.trySend(R0.convertOrder(order.id))
        waitForText("Under review")
        waitForText("FixedFloat is checking this swap by hand. They will complete it or send your funds back: there's nothing you need to do. Contact them with the order ID below if it takes long.")
        shot("swap_order_review")
        tag("convert-emergency").assertDoesNotExist()
        move(order.id, Status.REFUNDING)
        waitForText("Refund on its way")
        tag("convert-again").assertDoesNotExist()
        move(order.id, Status.REFUNDED)
        waitForText("Refunded")
        tag("convert-again").assertExists()
    }

    @Test fun aPaidOrderClosedUnseenDoesNotSayNothingWasSent() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        val order = paid(w)
        move(order.id, Status.EXPIRED)
        Intents.routes.trySend(R0.convertOrder(order.id))
        waitForText("Order expired")
        waitForText("FixedFloat didn't see your payment in time. If it gets there, they send it back to the wallet it came from. Contact them with the order ID below if it doesn't show up.")
    }

    @Test fun aPriceWithItsFeesInsideShowsNoParts() {
        // One figure and nothing else, as SideShift gives it: here the better of two offers.
        withSwaps(ff, FakeConvertProvider("sideshift", fee = 0.0))
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        Intents.routes.trySend(R0.usdtWallet(w.id))
        waitForTag("usdt-detail-swap")
        tag("usdt-detail-swap").performClick()
        waitForTag("convert-from")
        type("2500")
        waitForTagText("convert-receive-amount", "25,000")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        tag("convert-cost").performScrollTo().performClick()
        waitForText("SideShift's fees are already in the price.")
        tag("convert-fees-included").assertExists()
    }

    @Test fun anOrderLeftUnpaidIsPaidFromItsScreen() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        started()
        // The app closed on the review: the order is saved, nothing was sent.
        val order = runBlocking { c.convert.create(c.convert.quotes(tronRail, Rail.Lightning, 25_000_000).first().getOrThrow(), w.id, null) }
        Intents.routes.trySend(R0.convertOrder(order.id))
        waitForText("Waiting for your payment")
        tag("convert-pay-now").performScrollTo().performClick()
        waitForTag("convert-pay")
        tag("convert-pay").performClick()
        waitForText("Payment sent")
        assertEquals(1, ff.created.size)
        assertEquals(order.id, c.convert.byTx("fake-tx-1")?.id)
    }

    /** Every Home page has the button on the same spot; it starts from that page's wallet. */
    @Test fun theUsdtPageSwapsFromItsWallet() {
        c.prefs.ratesJson = """{"USD":100000.0}"""
        withSwaps()
        wallet(TokenNetwork.TRON, 80, trx)
        HomePager.show(USDT)
        started()
        waitForText("80,000")
        waitForTag("home-swap")
        swapIsUnderTheDots()
        shot("swap_home_usdt")
        tag("home-swap").performClick()
        waitForTag("convert-from")
        tag("convert-from").assert(hasAnyDescendant(hasText("USDT · Tron")))
    }

    @Test fun noProviderNoSwap() {
        // The instance has them on, this build has none: the app as it ships today.
        withSwaps()
        c.convert.providers = emptyList()
        wallet(TokenNetwork.TRON, 80, trx)
        started()
        waitForTagText("balance", "21,000")
        tag("home-swap").assertDoesNotExist()
    }

    /** The longest labels the list has: an exchange with the best price, in Spanish. Its mark moves to a line of its own; nothing is cut. */
    @Test
    @Config(qualifiers = "+es")
    fun lasOfertasEnEspanol() {
        withSwaps(ff, changelly)
        val from = wallet(TokenNetwork.TRON, 80, trx)
        wallet(TokenNetwork.POLYGON, 0, pol)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, from.id))
        waitForTag("convert-from")
        tag("convert-to").performClick()
        waitForTag("convert-tab-2")
        tag("convert-tab-2").performClick()
        rule.waitForIdle()
        tag("convert-side-usdt-polygon").performClick()
        waitForText("USDT · Polygon")
        type("5000")
        waitForText("La mejor de 2 ofertas · vía FixedFloat · unos 5 min")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        waitForText("Mejor precio")
        assertEquals(listOf("fixedfloat", "changelly"), offers())
        shot("swap_offers", TICKING)
    }

    /** A held payment only ends with the swap: the steps are on screen from the moment it goes out, not a spinner. */
    private fun aHeldPaymentShowsItsSteps(vararg texts: String) {
        val satora = FakeConvertProvider("satora", Trust.ATOMIC, fee = 0.01)
        withSwaps(satora)
        val w = wallet(TokenNetwork.POLYGON, 12, pol)
        launch()
        waitUntil { c.convert.enabled().isNotEmpty() }
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        type("1000")
        waitForText("Satora", substring = true)
        waitUntil { !disabled("convert-continue") }
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        instance.wallet.holdPayments = true
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        waitForText(texts[0])
        tag("convert-maybe").assertDoesNotExist()
        tag("convert-pay-now").assertDoesNotExist()
        val o = satora.created.single()
        satora.statuses[o.id] = Status.EXCHANGING
        waitForText(texts[1])
        assertEquals(1, rule.onAllNodesWithTag("step-done", useUnmergedTree = true).fetchSemanticsNodes().size)
        // This wallet says "sent" as soon as it is asked, held or not: its pill comes, and goes.
        waitUntil { c.wallet.recent.value.any { !it.incoming && it.amountSats == 1000L } }
        rule.waitForIdle()
        waitUntil { !tagged("payment-notice") }
        shot("swap_steps_held")
        satora.statuses[o.id] = Status.SENDING
        waitForText(texts[2])
        shot("swap_steps_claiming")
        instance.wallet.releasePayments()
        satora.statuses[o.id] = Status.DONE
        waitForText(texts[3])
        assertEquals(3, rule.onAllNodesWithTag("step-done", useUnmergedTree = true).fetchSemanticsNodes().size)
        waitUntil { c.convert.order(o.id)!!.payin != null }
        assertEquals(w.address, satora.payouts[o.id])
        assertEquals(1, instance.wallet.payRequests.size)
    }

    @Test fun aHeldPaymentShowsItsStepsEnglish() = aHeldPaymentShowsItsSteps("Sending your payment", "Payment on hold", "Getting your USDT", "Swap complete")
    @Test @Config(qualifiers = "+es") fun aHeldPaymentShowsItsStepsSpanish() = aHeldPaymentShowsItsSteps("Enviando tu pago", "Pago en espera", "Obteniendo tus USDT", "Swap completo")

    /** Refused once its steps are up: why, and a way to try again. */
    @Test fun aHeldPaymentTheWalletRefusesSaysWhy() {
        val satora = FakeConvertProvider("satora", Trust.ATOMIC, fee = 0.01)
        withSwaps(satora)
        val w = wallet(TokenNetwork.POLYGON, 12, pol)
        launch()
        waitUntil { c.convert.enabled().isNotEmpty() }
        val o = runBlocking { c.convert.create(satora.quote(Rail.Lightning, Rail.usdt(TokenNetwork.POLYGON), 1_000), null, w.id) }
        instance.wallet.balanceMsat = 0
        assertTrue(runBlocking { runCatching { c.convert.pay(o.id) } }.isFailure)
        Intents.routes.trySend(R0.convertOrder(o.id))
        waitForTag("convert-refused")
        waitForText("Waiting for your payment")
        tag("convert-pay-now").assertExists()
    }

    @Test
    @Config(qualifiers = "+es")
    fun enEspanol() {
        withSwaps()
        val w = wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        Intents.routes.trySend(R0.convert(Rail.Lightning.key))
        waitForTag("convert-from")
        type("20000")
        waitForTagText("convert-receive-amount", "19,70")
        waitForText("Dollars · 12,00 USDT")
        shot("swap_form")
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        shot("swap_review", TICKING)
        tag("convert-pay").performClick()
        waitForTag("convert-status")
        move(ff.created.single().id, Status.EXCHANGING)
        waitForText("Haciendo el swap")
        shot("swap_order_exchanging")
        assertEquals(w.address, ff.payouts.values.single())
    }

    // regression: 3cc3911 fix(swap): leave silent payment wallets out
    @Test fun regression_3cc3911_aSilentPaymentWalletIsNotOffered() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 80, trx)
        c.onchain.setFrigate(Chain.MAINNET, "tcp://127.0.0.1:9")
        fun add(name: String, script: ScriptType, kind: WatchKind, source: String, address: String?) = c.onchain.add(OnchainWallet(name = name, script = script, watch = kind, source = source, address = address))
        val keys = SilentPayment.Keys(ByteArray(32) { 1 }, Secp256k1.pubKeyCompress(Secp256k1.pubkeyCreate(ByteArray(32) { 2 })), null, Chain.MAINNET)
        add("Donations", ScriptType.SILENT, WatchKind.SILENT, keys.export(), keys.address())
        add("Cold", ScriptType.P2WPKH, WatchKind.ADDRESS, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", null)
        started()
        Intents.routes.trySend(R0.convert(tronRail.key, w.id))
        waitForTag("convert-to")
        tag("convert-to").performClick()
        waitForTag("convert-side-onchain")
        waitForText("Cold")
        assertTrue(rule.onAllNodesWithText("Donations", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // Nor can one with its key here pay.
        assertFalse(OnchainWallet(name = "Private", script = ScriptType.SILENT).paysSwaps)
    }

    @Test fun theOtherNetworksDollarsWhenTheyComeCheaper() {
        withSwaps()
        val w = wallet(TokenNetwork.TRON, 12, trx)
        started()
        go(R0.convert(Rail.Lightning.key))
        waitForText("USDT · Tron")
        type("20000")
        waitForTagText("convert-receive-amount", "18.80")
        assertFalse("one USDT wallet, nothing to compare", tagged("convert-better"))
        // With a wallet on Polygon too: its payout costs 0.10 USDT, not 1.
        wallet(TokenNetwork.POLYGON, 12, pol)
        waitForText("Polygon gives you 0.90 USDT more")
        shot("swap_better_network")
        tag("convert-better").performClick()
        waitForTagText("convert-receive-amount", "19.70")
        waitForText("USDT · Polygon")
        waitUntil { !tagged("convert-better") }
        assertTrue(c.tokens.wallet(w.id) != null)
    }

    // regression: a3a417c fix(swap): show offers without waiting for a provider that doesn't answer
    @Test fun regression_a3a417c_anOfferShowsWhileAnotherProviderIsSilent() {
        withSwaps(ff, near, sideshift.also { it.silent = true })
        wallet(TokenNetwork.POLYGON, 12, pol)
        started()
        go(R0.convert(Rail.Lightning.key))
        waitForText("USDT · Polygon")
        type("20000")
        // Under what the silent one gets to answer.
        waitForTagText("convert-receive-amount", "19.70", 6_000)
        waitForText("via FixedFloat · about 5 min")
        waitForEnabled("convert-continue")
    }
}
