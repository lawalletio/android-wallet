package io.lawallet.wallet.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertProvider
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.token.NoAnswerException
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.wallet.PaymentUnconfirmedException
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** Swaps against a fake provider, with the app's real wallets under them: a fake NWC wallet, BDK offline, USDT in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConvertRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instance = FakeInstance().start().apply {
        settings = settings + ("integration_fixedfloat" to "true")
        wallet.invoiceExtraMsat = 0 // real invoices, for exactly what was asked
    }
    private val scopes = mutableListOf<CoroutineScope>()
    private val ff = FakeConvertProvider()
    private val tron = Rail.usdt(TokenNetwork.TRON)
    private val polygon = Rail.usdt(TokenNetwork.POLYGON)
    private lateinit var c: AppContainer
    private lateinit var usdt: TokenWallet
    private val chain get() = FakeTokenChain.of(TokenNetwork.TRON)

    /** A container as the app builds it, with the fake provider in; the Tron chain is funded for a few transfers. */
    private fun container(providers: List<ConvertProvider> = listOf(ff)) {
        c = TestContainer.create(context, instance, CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it })
        c.convert.providers = providers
        chain.usdt = 100_000_000
        chain.native = BigInteger.valueOf(100_000_000)
    }

    @Before fun setUp() {
        container()
        runBlocking { c.loginThrowaway() }
        usdt = c.tokens.add(TokenWallet(name = "Dollars", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        eventually(10_000, "the instance's settings") { c.convert.enabled().isNotEmpty() }
    }

    @After fun tearDown() { scopes.forEach { it.cancel() }; instance.close() }

    private fun quote(from: Rail, to: Rail, send: Long): ConvertQuote = runBlocking { c.convert.quotes(from, to, send).single().getOrThrow() }
    /** A paid order from the Tron wallet to Lightning. */
    private fun paid(): ConvertOrder = runBlocking {
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        c.convert.pay(o.id)
        c.convert.order(o.id)!!
    }
    private fun reason(block: suspend () -> Unit) = assertThrows(ConvertException::class.java) { runBlocking { block() } }.reason
    private fun move(id: String, status: Status) = runBlocking { ff.statuses[id] = status; c.convert.refresh(id) }

    @Test fun anOrderIsSavedThenPaidExactlyOnce() = runBlocking<Unit> {
        val q = quote(tron, Rail.Lightning, 25_000_000)
        assertEquals(24_750L, q.receive) // 1% off 25 USDT, at 1,000 sats a dollar
        val o = c.convert.create(q, usdt.id, null)
        val saved = c.convert.orders.value.single()
        assertEquals(o.id, saved.id)
        assertTrue(saved.unpaid)
        assertNull("the provider's token is never in the list", saved.token)
        assertTrue(chain.sent.isEmpty())
        // Where it lands and where a refund goes are this phone's: an invoice for exactly what was quoted, the wallet's own address.
        Bolt11.requireAmount(ff.payouts[o.id]!!, q.receive * 1000)
        assertEquals(usdt.address, ff.refunds[o.id])

        c.convert.pay(o.id)
        c.convert.pay(o.id)
        val sent = chain.sent.single()
        assertEquals(FakeConvertProvider.TRON_DEPOSIT, sent.to)
        assertEquals(25_000_000L, sent.amount)
        val now = c.convert.order(o.id)!!
        assertEquals("fake-tx-1", now.payin)
        assertFalse(now.maybePaid)
        assertEquals(o.id, c.convert.byTx("fake-tx-1")?.id)
        // Paid: backing out no longer drops it.
        c.convert.abandon(o.id)
        assertEquals(o.id, c.convert.orders.value.single().id)
    }

    @Test fun aLightningDepositIsPaidFromTheWalletInUse() = runBlocking<Unit> {
        val o = c.convert.create(quote(Rail.Lightning, tron, 20_000), null, usdt.id)
        assertEquals(usdt.address, ff.payouts[o.id])
        assertNull("no refund address on Lightning", ff.refunds[o.id])
        c.convert.pay(o.id)
        assertEquals(listOf(o.deposit), instance.wallet.payRequests.toList())
        assertEquals(Bolt11.decode(o.deposit).paymentHash, c.convert.order(o.id)?.payin)
    }

    /** An atomic swap's payment only goes through once this phone has claimed the other side: the claim is made while it waits. */
    @Test fun aHeldPaymentIsClaimedWhileItWaits() = runBlocking<Unit> {
        val atomic = FakeConvertProvider(trust = Trust.ATOMIC)
        val dollars = c.tokens.add(TokenWallet(name = "Polygon", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        // The provider's payment is let go by the status that claims it.
        c.convert.providers = listOf(object : ConvertProvider by atomic {
            override suspend fun status(order: ConvertOrder): ConvertOrder {
                if (instance.wallet.heldPayments.isNotEmpty()) { atomic.statuses[order.id] = Status.DONE; instance.wallet.releasePayments() }
                return atomic.status(order)
            }
        })
        instance.wallet.holdPayments = true
        val o = c.convert.create(atomic.quote(Rail.Lightning, polygon, 20_000), null, dollars.id)
        withTimeout(15_000) { c.convert.pay(o.id) }
        val paid = c.convert.order(o.id)!!
        assertEquals(listOf(Status.DONE, Bolt11.decode(o.deposit).paymentHash, false), listOf(paid.status, paid.payin, paid.maybePaid))
        assertTrue("with its secret", atomic.tokens.contains("token-1"))
    }

    @Test fun everyPairLandsInItsOwnWallets() = runBlocking<Unit> {
        val abandon = ("abandon ".repeat(11) + "about").split(" ")
        val btc = c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, descriptors = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.MAINNET)))
        // BDK gives addresses offline (nothing is started, so no server is asked), once the wallet is loaded.
        eventually(20_000, "the onchain wallet") { runBlocking { c.onchainWallets.newAddress(btc.id) } != null }
        val dollars = c.tokens.add(TokenWallet(name = "Polygon", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        fun walletOf(r: Rail) = when (r) { Rail.Onchain -> btc.id; tron -> usdt.id; polygon -> dollars.id; else -> null }
        fun check(r: Rail, target: String?, sats: Long?) = when (r) {
            Rail.Lightning -> if (sats == null) assertNull(target) else { Bolt11.requireAmount(target!!, sats * 1000); Unit }
            Rail.Onchain -> assertTrue("$target", target!!.startsWith("bc1q"))
            tron -> assertEquals(usdt.address, target)
            else -> assertEquals(dollars.address, target)
        }
        for (from in Rail.all) for (to in Rail.all.filter { it != from }) {
            val q = quote(from, to, if (from.kind == Rail.Kind.USDT) 50_000_000 else 50_000)
            val o = c.convert.create(q, walletOf(from), walletOf(to))
            assertEquals(q.send, o.depositAmount)
            check(to, ff.payouts[o.id], q.receive)
            check(from, ff.refunds[o.id], null)
            c.convert.abandon(o.id)
        }
        assertEquals(12, ff.created.size)
        assertTrue("every one was dropped unpaid", c.convert.orders.value.isEmpty())
        // A wallet on another network is never where a swap lands.
        assertEquals(ConvertException.Reason.UNAVAILABLE, reason { c.convert.create(quote(Rail.Lightning, polygon, 20_000), null, usdt.id) })
    }

    @Test fun anOrderThatIsNotWhatWasQuotedIsRefused() {
        ff.depositExtra = 1
        assertEquals(ConvertException.Reason.MISMATCH, reason { c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null) })
        ff.depositExtra = 0
        // An id that can't sit in a route, then one that is already here.
        ff.nextId = "a/b?c"
        assertEquals(ConvertException.Reason.MISMATCH, reason { c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null) })
        assertTrue(c.convert.orders.value.isEmpty())
        ff.nextId = null
        val first = paid()
        ff.nextId = first.id
        assertEquals(ConvertException.Reason.MISMATCH, reason { c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null) })
        assertEquals("fake-tx-1", c.convert.order(first.id)?.payin)
    }

    @Test fun aQuoteForSomethingElseIsDropped() = runBlocking<Unit> {
        val liar = object : ConvertProvider by ff { override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean) = ff.quote(from, to, amount + 1, receiving) }
        c.convert.providers = listOf(liar)
        assertTrue(c.convert.quotes(tron, Rail.Lightning, 25_000_000).single().isFailure)
        assertTrue(c.convert.quotes(tron, Rail.Lightning, 24_750, receiving = true).single().isFailure)
        // To Lightning the amount must be exact: the payout invoice carries it.
        ff.fixed = false
        c.convert.providers = listOf(object : ConvertProvider by ff { override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean) = ff.quote(from, to, amount).copy(fixed = false) })
        assertTrue(c.convert.quotes(tron, Rail.Lightning, 25_000_000).single().isFailure)
        assertTrue(c.convert.quotes(Rail.Lightning, tron, 20_000).single().isSuccess)
    }

    @Test fun anAmountToReceiveIsPricedPaidAndDeliveredExactly() = runBlocking<Unit> {
        val near = FakeConvertProvider("changelly", fee = 0.02)
        instance.settings = instance.settings + ("integration_changelly" to "true")
        c.session.refreshSettings()
        eventually(10_000, "both providers") { c.convert.also { it.providers = listOf(near, ff) }.enabled().size == 2 }
        val offers = c.convert.quotes(tron, Rail.Lightning, 24_750, receiving = true).map { it.getOrThrow() }
        assertEquals("the least sent first", listOf("fixedfloat" to 25_000_000L, "changelly" to 25_255_103L), offers.map { it.provider to it.send })
        assertEquals(listOf(24_750L, 24_750L), offers.map { it.receive })
        val o = c.convert.create(offers.first(), usdt.id, null)
        Bolt11.requireAmount(ff.payouts[o.id]!!, 24_750_000)
        c.convert.pay(o.id)
        assertEquals(25_000_000L, chain.sent.single().amount)
    }

    @Test fun gasIsBoughtForTheWalletThatSpendsIt() = runBlocking<Unit> {
        val gas = Rail.gas(TokenNetwork.TRON)
        val o = c.convert.create(quote(tron, gas, 25_000_000), usdt.id, usdt.id)
        assertEquals("the same address holds the USDT and pays its fees", usdt.address, ff.payouts[o.id])
        assertEquals(usdt.address, ff.refunds[o.id])
        c.convert.pay(o.id)
        assertEquals(25_000_000L, chain.sent.single().amount)
        assertEquals("to a wallet of its own network", ConvertException.Reason.UNAVAILABLE, reason { c.convert.create(quote(tron, Rail.gas(TokenNetwork.POLYGON), 25_000_000), usdt.id, usdt.id) })
        // It is only ever bought.
        assertEquals(ConvertException.Reason.UNAVAILABLE, reason { c.convert.create(quote(gas, tron, 1_000_000), usdt.id, usdt.id) })
    }

    @Test fun openProvidersQuoteUnlessTheInstanceSwitchesThemOff() = runBlocking<Unit> {
        c.convert.providers = listOf("nearintents", "exolix", "bitcoinvn", "sideshift", "changelly").map { FakeConvertProvider(it) }
        assertEquals(listOf("nearintents", "exolix", "bitcoinvn"), c.convert.enabled().map { it.id })
        instance.settings = instance.settings + ("integration_bitcoinvn" to "false") + ("integration_sideshift" to "true")
        c.session.refreshSettings()
        eventually(10_000, "the new settings") { c.convert.enabled().map { it.id } == listOf("nearintents", "exolix", "sideshift") }
    }

    @Test fun onlyProvidersTheInstanceSwitchedOnQuote() = runBlocking<Unit> {
        val near = FakeConvertProvider("changelly")
        c.convert.providers = listOf(ff, near)
        assertEquals(listOf("fixedfloat"), c.convert.enabled().map { it.id })
        assertEquals("fixedfloat", c.convert.quotes(tron, polygon, 25_000_000).single().getOrThrow().provider)
        assertTrue(c.convert.enabled(null).isEmpty())
        // An order of one that isn't on can't be opened.
        assertEquals(ConvertException.Reason.UNAVAILABLE, reason { c.convert.create(near.quote(tron, polygon, 25_000_000), usdt.id, usdt.id) })
        assertTrue(near.created.isEmpty())
    }

    @Test fun limitsComeWithTheRefusal() = runBlocking<Unit> {
        val e = c.convert.quotes(Rail.Lightning, tron, 0).single().exceptionOrNull() as ConvertException
        assertEquals(ConvertException.Reason.TOO_SMALL, e.reason)
        assertEquals(10_000L to 5_000_000L, e.min to e.max)
    }

    @Test fun aSendNobodyAnsweredIsNeverRepeated() = runBlocking<Unit> {
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        chain.duringSend = { throw NoAnswerException("the node went quiet") }
        assertThrows(NoAnswerException::class.java) { runBlocking { c.convert.pay(o.id) } }
        assertTrue(c.convert.order(o.id)!!.maybePaid)
        chain.duringSend = {}
        c.convert.pay(o.id)
        assertTrue("not sent again", chain.sent.isEmpty())
        c.convert.abandon(o.id)
        assertEquals(o.id, c.convert.orders.value.single().id)
        // The provider tells the rest.
        move(o.id, Status.CONFIRMING)
        assertEquals(Status.CONFIRMING, c.convert.order(o.id)?.status)
    }

    @Test fun aSendTheWalletRefusedCanBeTriedAgain() = runBlocking<Unit> {
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        chain.duringSend = { throw TokenException(TokenException.Reason.REJECTED) }
        assertThrows(TokenException::class.java) { runBlocking { c.convert.pay(o.id) } }
        assertTrue(c.convert.order(o.id)!!.unpaid)
        // Without the fee coin nothing is even tried.
        chain.duringSend = {}
        chain.native = BigInteger.ZERO
        assertEquals(TokenException.Reason.NO_FEE, assertThrows(TokenException::class.java) { runBlocking { c.convert.pay(o.id) } }.reason)
        assertTrue(c.convert.order(o.id)!!.unpaid)
        chain.native = BigInteger.valueOf(100_000_000)
        c.convert.pay(o.id)
        assertEquals(1, chain.sent.size)
    }

    @Test fun aLightningDepositNobodyConfirmedIsNeverPaidAgain() = runBlocking<Unit> {
        val o = c.convert.create(quote(Rail.Lightning, tron, 20_000), null, usdt.id)
        // The wallet pays, answers with an error, and still shows the payment on its way.
        instance.wallet.payError = "INTERNAL"
        instance.wallet.lookupState = "pending"
        assertThrows(PaymentUnconfirmedException::class.java) { runBlocking { c.convert.pay(o.id) } }
        assertTrue(c.convert.order(o.id)!!.maybePaid)
        instance.wallet.payError = null
        c.convert.pay(o.id)
        assertEquals(1, instance.wallet.payRequests.size)
    }

    @Test fun anOrderPastItsTimeIsNotPaid() = runBlocking<Unit> {
        ff.orderMs = -1
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        assertEquals(ConvertException.Reason.EXPIRED, reason { c.convert.pay(o.id) })
        assertTrue(chain.sent.isEmpty())
        // Closed here, without asking the provider.
        ff.down = true
        c.convert.refreshPending()
        assertEquals(Status.EXPIRED, c.convert.order(o.id)?.status)
    }

    @Test fun ordersComeBackInANewContainerWithTheirToken() = runBlocking<Unit> {
        val o = paid()
        assertFalse("the token is Keystore-wrapped, not in the saved list", context.getSharedPreferences("convert", Context.MODE_PRIVATE).all.values.any { "token-1" in it.toString() })
        container()
        val back = c.convert.order(o.id)!!
        assertEquals(o.payin, back.payin)
        assertEquals(usdt.id, back.fromWallet)
        move(o.id, Status.EXCHANGING)
        assertEquals("token-1", ff.tokens.last())
        assertEquals(Status.EXCHANGING, c.convert.order(o.id)?.status)
        // Its provider gone from the app: the order stays as it was.
        c.convert.providers = emptyList()
        c.convert.refresh(o.id)
        assertEquals(Status.EXCHANGING, c.convert.order(o.id)?.status)
    }

    @Test fun aPaidSwapIsAnnouncedWhenItLands() = runBlocking<Unit> {
        val notices = CopyOnWriteArrayList<ConvertOrder>()
        scopes.last().launch(Dispatchers.Unconfined) { c.convert.notices.collect { notices += it } }
        // One nobody paid is nobody's news.
        val unpaid = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        move(unpaid.id, Status.FAILED)
        val o = paid()
        move(o.id, Status.EXCHANGING)
        assertTrue(notices.isEmpty())
        move(o.id, Status.DONE)
        move(o.id, Status.DONE)
        assertEquals(listOf(o.id to Status.DONE), notices.map { it.id to it.status })
        val done = c.convert.order(o.id)!!
        assertEquals(o.quote.receive, done.received)
        // On Lightning it is our own invoice's hash, known from the start: what the wallet lists the payment by.
        assertEquals(Bolt11.decode(o.payout).paymentHash, o.payoutTx)
        assertEquals(o.payoutTx, done.payoutTx)
        assertEquals(o.id, c.convert.byTx(done.payoutTx!!)?.id)
        // The provider only ever changes its own side of an order.
        assertEquals(o.payin, done.payin)
        assertEquals(o.payout, done.payout)
    }

    @Test fun aSwapHeldSentBackOrClosedUnseenIsAnnouncedAndStillFollowed() = runBlocking<Unit> {
        val notices = CopyOnWriteArrayList<ConvertOrder>()
        scopes.last().launch(Dispatchers.Unconfined) { c.convert.notices.collect { notices += it } }
        val o = paid()
        move(o.id, Status.REVIEW)
        // A refund on its way is not news yet: the refund is.
        move(o.id, Status.REFUNDING)
        assertTrue("it is still asked about", c.convert.order(o.id)!!.status.open)
        move(o.id, Status.REFUNDED)
        // Paid, and the provider closed the order without seeing the payment.
        val late = paid()
        move(late.id, Status.EXPIRED)
        assertEquals(listOf(o.id to Status.REVIEW, o.id to Status.REFUNDED, late.id to Status.EXPIRED), notices.map { it.id to it.status })
    }

    @Test fun aStoppedSwapIsRefundedToTheWalletItCameFrom() = runBlocking<Unit> {
        val o = paid()
        move(o.id, Status.EMERGENCY)
        c.convert.resolve(o.id, refund = true)
        assertEquals(listOf(o.id to usdt.address), ff.resolved.toList())
        assertEquals(Status.REFUNDED, c.convert.order(o.id)?.status)
        // Or it goes on at the going rate.
        val other = paid()
        move(other.id, Status.EMERGENCY)
        c.convert.resolve(other.id, refund = false)
        assertEquals(other.id to null, ff.resolved.last())
        assertEquals(Status.EXCHANGING, c.convert.order(other.id)?.status)
    }

    /** The wallet a swap lands in shows it then, not at its next poll (nothing polls here). */
    @Test fun aSwapThatLandsRefreshesItsWallet() = runBlocking {
        val o = c.convert.create(quote(Rail.Lightning, tron, 50_000), null, usdt.id)
        c.convert.pay(o.id)
        c.tokenWallets.refresh(usdt.id)
        val before = c.tokenWallets.state(usdt.id).usdt
        chain.usdt += 5_000_000
        move(o.id, Status.EXCHANGING)
        assertEquals(before, c.tokenWallets.state(usdt.id).usdt)
        move(o.id, Status.DONE)
        eventually(5_000, "the wallet's new balance") { c.tokenWallets.state(usdt.id).usdt == before + 5_000_000 }
    }

    // regression: 93a1823 fix(swap): never pay a deposit whose order is gone, and never forget one still open
    /** Backing out and paying at once: whichever comes first, no money goes out without its order saved. */
    @Test fun regression_93a1823_anOrderDroppedAsItIsPaidSendsNothing() = runBlocking {
        val store = ConvertStore(context)
        val convert = ConvertRepository(context, store, c.session, c.wallet, c.onchainWallets, c.tokens, c.tokenWallets, CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it })
        convert.providers = listOf(ff)
        val o = convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        // Dropped first: the payment being prepared stops.
        chain.duringQuote = { store.removeUnpaid(o.id) }
        assertEquals(ConvertException.Reason.UNAVAILABLE, reason { convert.pay(o.id) })
        assertTrue(chain.sent.isEmpty())
        // Paying first: the order stays.
        store.put(o)
        store.update(o.id) { it.copy(maybePaid = true) }
        store.removeUnpaid(o.id)
        assertEquals(o.id, store.orders.value.single().id)
    }

    @Test fun regression_93a1823_anOrderClosedAsItIsPaidSendsNothing() = runBlocking {
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        chain.duringQuote = { ff.statuses[o.id] = Status.EXPIRED; c.convert.refresh(o.id) }
        assertEquals(ConvertException.Reason.EXPIRED, reason { c.convert.pay(o.id) })
        assertTrue(chain.sent.isEmpty())
        assertTrue(c.convert.order(o.id)!!.unpaid)
    }

    @Test fun regression_93a1823_anOldOrderStillOpenOutlivesTheNewestHundred() {
        val store = ConvertStore(context)
        val o = paid()
        store.put(o.copy(id = "old-open", createdAt = 1, status = Status.EMERGENCY))
        store.put(o.copy(id = "old-done", createdAt = 2, status = Status.DONE))
        repeat(100) { store.put(o.copy(id = "new-$it", createdAt = 1_000L + it, status = Status.DONE)) }
        val ids = store.orders.value.map { it.id }
        assertTrue("old-open" in ids)
        assertFalse("old-done" in ids)
    }

    // regression: 0d74831 fix(swap): stop using up a wallet's new addresses, and land on a watched one
    @Test fun regression_0d74831_manyOrdersLeaveTheWalletItsNewAddresses() = runBlocking<Unit> {
        val abandon = ("abandon ".repeat(11) + "about").split(" ")
        val btc = c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, descriptors = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.MAINNET)))
        eventually(20_000, "the onchain wallet") { runBlocking { c.onchainWallets.newAddress(btc.id) } != null }
        repeat(OnchainRepository.GAP + 5) { c.convert.abandon(c.convert.create(quote(Rail.Onchain, tron, 50_000), btc.id, usdt.id).id) }
        assertEquals("one address for every refund", 1, ff.refunds.values.toSet().size)
        assertTrue(c.onchainWallets.newAddress(btc.id)!!.startsWith("bc1q"))
        // Landing takes a new one each time, while there are; then the one in use.
        repeat(OnchainRepository.GAP + 5) { c.convert.abandon(c.convert.create(quote(tron, Rail.Onchain, 50_000_000), usdt.id, btc.id).id) }
        assertTrue(ff.payouts.values.filter { it.startsWith("bc1q") }.toSet().size > 10)
    }

    @Test fun regression_0d74831_aWatchedAddressReceivesASwap() = runBlocking<Unit> {
        val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
        val watched = c.onchain.add(OnchainWallet(name = "Cold", watch = WatchKind.ADDRESS, source = address))
        val o = c.convert.create(quote(tron, Rail.Onchain, 50_000_000), usdt.id, watched.id)
        assertEquals(address, ff.payouts[o.id])
    }

    // regression: 46005c8 fix(swap): never send a deposit its order has no time left for
    @Test fun regression_46005c8_aDepositThatWouldArriveLateIsNotSent() = runBlocking {
        ff.orderMs = 13_000
        val o = c.convert.create(quote(tron, Rail.Lightning, 25_000_000), usdt.id, null)
        chain.duringQuote = { delay(3_500) }
        assertEquals(ConvertException.Reason.EXPIRED, reason { c.convert.pay(o.id) })
        assertTrue(chain.sent.isEmpty())
        assertTrue(c.convert.order(o.id)!!.unpaid)
    }

    @Test fun aProviderTellsWhatItTakes() = runBlocking<Unit> {
        val said = CopyOnWriteArrayList<Long>()
        c.convert.providers = listOf(object : ConvertProvider by ff {
            override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean): ConvertQuote {
                said += amount
                if (to == Rail.Onchain && amount == 1L || to.kind == Rail.Kind.GAS) throw ConvertException(ConvertException.Reason.UNAVAILABLE)
                return ff.quote(from, to, amount, receiving)
            }
        })
        val told = c.convert.limits(ff.id, Rail.Lightning, tron)!!
        assertTrue("$told", told.first > 1 && told.last < Long.MAX_VALUE)
        c.convert.limits(ff.id, Rail.Lightning, tron)
        assertEquals("kept for a while", listOf(1L), said)
        // It fails on a single sat without saying why, and still swaps.
        assertEquals(0..Long.MAX_VALUE, c.convert.limits(ff.id, Rail.Lightning, Rail.Onchain))
        assertNull(c.convert.limits(ff.id, Rail.Lightning, Rail.gas(TokenNetwork.POLYGON)))
        assertNull("not one of the app's", c.convert.limits("gone", Rail.Lightning, tron))
    }

    // regression: a3a417c fix(swap): show offers without waiting for a provider that doesn't answer
    @Test fun regression_a3a417c_aProviderThatDoesNotAnswerHoldsNobodyBack() = runBlocking<Unit> {
        val stuck = CountDownLatch(1)
        // Blocked in its call, as a socket is: cancelling it does nothing.
        val dead = object : ConvertProvider by FakeConvertProvider("nearintents") {
            override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean) = withContext(Dispatchers.IO) { stuck.await(); throw IOException("too late") }
        }
        // Late, and the better price.
        val late = object : ConvertProvider by FakeConvertProvider("exolix", fee = 0.001) {
            val fake = FakeConvertProvider("exolix", fee = 0.001)
            override suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean) = delay(3_000).let { fake.quote(from, to, amount, receiving) }
        }
        try {
            c.convert.providers = listOf(dead, late, ff)
            val shown = mutableListOf<List<String>>()
            val all = withTimeout(20_000) { c.convert.quotes(tron, Rail.Lightning, 25_000_000) { l -> shown += l.map { it.getOrThrow().provider } } }
            assertEquals("each as it answers, the best first", listOf(listOf("fixedfloat"), listOf("exolix", "fixedfloat")), shown)
            assertEquals(listOf("exolix", "fixedfloat"), all.take(2).map { it.getOrThrow().provider })
            assertTrue("the silent one is told as offline", all.size == 3 && all.last().exceptionOrNull() is IOException)
            // Nothing to show yet isn't "nobody swaps this": the refusal waits for the rest.
            shown.clear()
            c.convert.providers = listOf(late, ff)
            c.convert.quotes(tron, Rail.Lightning, 1) { shown += emptyList<String>() }
            assertTrue(shown.isEmpty())
        } finally { stuck.countDown() }
    }
}
