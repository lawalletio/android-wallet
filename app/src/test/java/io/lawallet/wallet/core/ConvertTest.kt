package io.lawallet.wallet.core

import io.lawallet.wallet.ui.screens.likelyTo
import io.lawallet.wallet.core.convert.txUrl
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.convert.gasUnits
import io.lawallet.wallet.ui.screens.ConvertSide
import io.lawallet.wallet.ui.screens.betterBy
import io.lawallet.wallet.ui.screens.usdtTwin
import io.lawallet.wallet.core.token.TokenNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvertTest {
    private val tron = Rail.usdt(TokenNetwork.TRON)
    private val polygon = Rail.usdt(TokenNetwork.POLYGON)
    /** $100,000 a bitcoin: a dollar is 1,000 sats. */
    private val rates = mapOf("USD" to 100_000.0)

    private fun quote(from: Rail, to: Rail, send: Long, receive: Long) = ConvertQuote("fixedfloat", from, to, send, receive, 0, 0, true, 0, 5, Trust.EXCHANGE)
    private fun order(from: Rail, deposit: String, amount: Long, send: Long = amount, expiresAt: Long = 1_000) =
        ConvertOrder("A1", quote(from, Rail.Lightning.takeIf { it != from } ?: Rail.Onchain, send, 1), deposit, amount, expiresAt, fromWallet = "w1")

    @Test fun railKeysRoundTrip() {
        assertEquals(listOf("lightning", "onchain", "usdt-tron", "usdt-polygon"), Rail.all.map { it.key })
        Rail.all.forEach { assertEquals(it, Rail.of(it.key)) }
        assertNull(Rail.of("usdt-nowhere"))
        assertNull(Rail.of(null))
    }

    @Test fun costIsTheShareThatDoesNotArrive() {
        assertEquals(0.01, quote(Rail.Onchain, Rail.Lightning, 100_000, 99_000).cost(null)!!, 1e-9)
        // 20,000 sats are $20: 19.70 USDT back is 1.5% gone.
        assertEquals(0.015, quote(Rail.Lightning, tron, 20_000, 19_700_000).cost(rates)!!, 1e-9)
        assertEquals(0.015, quote(tron, Rail.Onchain, 20_000_000, 19_700).cost(rates)!!, 1e-9)
        assertEquals(0.02, quote(tron, polygon, 50_000_000, 49_000_000).cost(null)!!, 1e-9)
        // Bitcoin against dollars with no rate to compare them by.
        assertNull(quote(Rail.Lightning, tron, 20_000, 19_700_000).cost(null))
        assertNull(quote(Rail.Onchain, Rail.Lightning, 0, 0).cost(null))
    }

    @Test fun onlyTheExactDepositIsPaid() {
        val btc = order(Rail.Onchain, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 50_000)
        assertTrue(btc.exactDeposit("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 50_000))
        assertFalse(btc.exactDeposit("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 50_001))
        assertFalse(btc.exactDeposit("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", 50_000))
        assertFalse("a bitcoin address is not compared case-blind", btc.exactDeposit("BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4", 50_000))
        // EVM addresses differ only by their checksum's case.
        val usdt = order(polygon, "0x000000000000000000000000000000000000dEaD", 10_000_000)
        assertTrue(usdt.exactDeposit("0x000000000000000000000000000000000000dead", 10_000_000))
        // An order asking for more than was quoted is never "exact", whatever is about to be sent.
        assertFalse(order(Rail.Onchain, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 50_001, send = 50_000).exactDeposit("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", 50_001))
    }

    @Test fun anOrderNobodyPaidExpiresOnItsOwn() {
        val o = order(Rail.Onchain, "bc1q", 50_000, expiresAt = 1_000)
        assertEquals(Status.AWAITING, o.statusAt(999))
        assertEquals(Status.EXPIRED, o.statusAt(1_000))
        // Paid, or maybe paid: only the provider can say it expired.
        assertEquals(Status.AWAITING, o.copy(payin = "txid").statusAt(5_000))
        assertEquals(Status.AWAITING, o.copy(maybePaid = true).statusAt(5_000))
        assertEquals(Status.EXCHANGING, o.copy(status = Status.EXCHANGING).statusAt(5_000))
        assertTrue(o.unpaid)
        assertFalse(o.copy(maybePaid = true).unpaid)
        // Still followed: everything that has not ended, a review and a refund on its way included.
        assertEquals(setOf(Status.AWAITING, Status.CONFIRMING, Status.EXCHANGING, Status.SENDING, Status.EMERGENCY, Status.REVIEW, Status.REFUNDING), Status.entries.filter { it.open }.toSet())
    }

    @Test fun anOrderInvolvesBothItsWallets() {
        val o = ConvertOrder("A1", quote(polygon, Rail.Lightning, 10_000_000, 9_900), "0xdead", 10_000_000, 0, fromWallet = "usdt1", toWallet = null)
        assertTrue(o.involves(Rail.Kind.USDT, "usdt1"))
        assertTrue(o.involves(Rail.Kind.LIGHTNING, null))
        assertFalse(o.involves(Rail.Kind.USDT, "usdt2"))
        assertFalse(o.involves(Rail.Kind.ONCHAIN, null))
    }

    @Test fun gasBelongsToTheUsdtWalletItLandsIn() {
        val gas = Rail.gas(TokenNetwork.POLYGON)
        assertEquals("gas-polygon", gas.key)
        assertFalse("bought on its own screen, never a side of the swap form", gas in Rail.all)
        // 20 POL doesn't fit a Long in wei: amounts are millionths.
        assertEquals(java.math.BigInteger("20000000000000000000"), TokenNetwork.POLYGON.gasUnits(20_000_000))
        assertEquals(java.math.BigInteger("20000000"), TokenNetwork.TRON.gasUnits(20_000_000))
        val o = ConvertOrder("A1", quote(Rail.Lightning, gas, 10_500, 94_000_000), "lnbc1", 10_500, 0, toWallet = "usdt1")
        assertTrue(o.involves(Rail.Kind.USDT, "usdt1"))
        assertFalse(o.involves(Rail.Kind.USDT, "usdt2"))
        assertNull("no rate here for the coin", o.quote.cost(rates))
    }

    @Test fun theOtherNetworkIsSuggestedOnlyWhereItPays() {
        fun side(r: Rail) = ConvertSide(r, r.key, r.key, 50_000_000)
        val (ln, t, p) = listOf(Rail.Lightning, Rail.usdt(TokenNetwork.TRON), Rail.usdt(TokenNetwork.POLYGON)).map(::side)
        val all = listOf(ln, t, p)
        assertEquals(ln to p, usdtTwin(ln, t, all, all))
        assertEquals(p to ln, usdtTwin(t, ln, all, all))
        assertNull("its fee eats the difference", usdtTwin(p, ln, all, all))
        assertNull("already between the two", usdtTwin(t, p, all, all))
        assertNull(usdtTwin(ln, t, listOf(ln, t), listOf(ln, t)))
        val a = quote(Rail.Lightning, t.rail, 20_000, 18_800_000)
        assertEquals(900_000L, betterBy(a, a.copy(receive = 19_700_000), false))
        assertEquals("under half a percent isn't worth the move", 0L, betterBy(a, a.copy(receive = 18_890_000), false))
        assertEquals(500L, betterBy(a, a.copy(send = 19_500), true))
    }

    @Test fun anOrderIsFoundByEitherOfItsTransactionsAndFollowedAtItsProvider() {
        val q = ConvertQuote("cow", Rail.usdt(TokenNetwork.POLYGON), Rail.gas(TokenNetwork.POLYGON), 1, 1, 0, 0, true, 0, 1, Trust.ATOMIC)
        val o = ConvertOrder("0x1", q, "", 1, 0, payin = "AB12", payoutTx = "0xcd34")
        listOf("ab12", "0xAB12", "cd34", "0xCD34").forEach { assertTrue(it, o.moved(it)) }
        listOf("", "0x", "ab1").forEach { assertFalse(it, o.moved(it)) }
        assertFalse("a payment whose hash isn't known matches nothing", o.copy(payin = "", payoutTx = null).moved(""))
        assertEquals("https://explorer.cow.fi/pol/orders/0x1", o.page)
        assertNull(o.copy(quote = q.copy(provider = "changelly")).page)
        assertEquals("https://mempool.space/tx/ab", Rail.Onchain.txUrl("ab"))
        assertEquals("https://polygonscan.com/tx/ab", q.to.txUrl("ab"))
        assertNull(Rail.Lightning.txUrl("ab"))
    }

    @Test fun aSwapGoesWhereTheLastOneWent() {
        val ln = ConvertSide(Rail.Lightning, null, "Lightning", null)
        val btc = ConvertSide(Rail.Onchain, "b", "Savings", null)
        val pol = ConvertSide(Rail.usdt(TokenNetwork.POLYGON), "p", "Polygon", null)
        val tron = ConvertSide(Rail.usdt(TokenNetwork.TRON), "t", "Tron", null)
        val all = listOf(ln, btc, pol, tron)
        fun swap(a: ConvertSide, b: ConvertSide, paid: Boolean = true) = ConvertOrder("x", ConvertQuote("cow", a.rail, b.rail, 1, 1, 0, 0, true, 0, 1, Trust.ATOMIC), "d", 1, 0, fromWallet = a.walletId, toWallet = b.walletId, payin = "tx".takeIf { paid })
        // Nothing to go by: the other asset.
        assertEquals(pol, likelyTo(ln, all, emptyList(), emptyList()))
        assertEquals(ln, likelyTo(pol, all, emptyList(), emptyList()))
        // The wallet used before this one, never itself nor one that is gone.
        assertEquals(btc, likelyTo(ln, all, emptyList(), listOf(ln.key, "usdt-tron|gone", btc.key, pol.key)))
        // The last swap from here says more, then the last one into here. One nobody paid says nothing.
        assertEquals(tron, likelyTo(ln, all, listOf(swap(ln, btc, paid = false), swap(pol, ln), swap(ln, tron), swap(ln, pol)), listOf(btc.key)))
        assertEquals(tron, likelyTo(btc, all, listOf(swap(tron, btc)), listOf(ln.key)))
        // Gas bought isn't a swap to repeat, and a wallet since deleted can't be landed in.
        assertEquals(btc, likelyTo(ln, all, listOf(swap(ln, ConvertSide(Rail.gas(TokenNetwork.POLYGON), "p", "", null)), swap(ln, tron.copy(walletId = "gone"))), listOf(btc.key)))
        assertNull(likelyTo(ln, listOf(ln), emptyList(), emptyList()))
    }
}
