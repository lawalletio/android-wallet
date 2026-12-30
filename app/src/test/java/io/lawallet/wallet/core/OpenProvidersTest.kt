package io.lawallet.wallet.core

import io.lawallet.wallet.core.convert.BitcoinVnProvider
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertProvider
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.ExolixProvider
import io.lawallet.wallet.core.convert.NearIntentsProvider
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The swap providers that need no account, against answers as their APIs give them (prices recorded 2026-12-29, orders from their docs). */
class OpenProvidersTest {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val base get() = server.url("/api").toString()
    private val http = OkHttpClient()

    private val tron = Rail.usdt(TokenNetwork.TRON)
    private val polygon = Rail.usdt(TokenNetwork.POLYGON)
    private val trx = Rail.gas(TokenNetwork.TRON)
    private val pol = Rail.gas(TokenNetwork.POLYGON)
    private val soon = Instant.now().plusSeconds(900).toString().replace("Z", "+00:00")
    private val myTron = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY"
    private val myEvm = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf"
    private val invoice = "lnbc102140n1" + "p".repeat(200)

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                return answers[request.requestUrl!!.encodedPath] ?: MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Not found","code":404}}""")
            }
        }
        server.start()
    }
    @After fun tearDown() = server.shutdown()

    private fun serve(path: String, code: Int, body: String) { answers["/api$path"] = MockResponse().setResponseCode(code).setBody(body) }
    private fun failure(block: suspend () -> Any?): ConvertException = try { runBlocking { block() }; throw AssertionError("not refused") } catch (e: ConvertException) { e }
    private fun reason(block: suspend () -> Any?) = failure(block).reason
    private fun sent(i: Int = asked.size - 1) = lenientJson.parseToJsonElement(asked[i].body.readUtf8()).jsonObject
    private fun quote(p: ConvertProvider, from: Rail, to: Rail, amount: Long, receiving: Boolean = false): ConvertQuote = runBlocking { p.quote(from, to, amount, receiving) }

    // ---- BitcoinVN ----

    private val bvn get() = BitcoinVnProvider(http, base)
    private val bvnQuote = """{"id":"8120a8a8-8dd1-4168-80fc-c4d932ce5b93","depositMethod":"btcln","settleMethod":"trx","depositAmount":0.00011,"depositFee":0,"settleAmount":16.3612345,"settleFee":1.1,"rate":158738.49,"rawRate":163648,"expiresAt":"$soon"}"""
    private fun bvnOrder(status: String = "new", settle: String = """{"address":"$myTron"}""", deposit: String = """{"address":"$invoice"}""", settleAmount: String = "16.3612345") =
        """{"id":"8120a8a8-8dd1-4168-80fc-c4d932ce5b93","shortId":"BV2MTZAF","status":"$status","depositMethod":"btcln","depositAmount":1.1e-4,"depositData":$deposit,"settleMethod":"trx","settleAmount":$settleAmount,"settleData":$settle,"settleTxns":["a1b2c3d4e5f6"],"expiresAt":"$soon"}"""

    @Test fun bitcoinVnSellsGasForLightning() {
        serve("/quotes", 201, bvnQuote)
        val q = quote(bvn, Rail.Lightning, trx, 11_000)
        assertEquals(11_000L to 16_361_234L, q.send to q.receive) // never rounded up past what lands
        assertTrue(q.fixed)
        assertFalse("its refunds go through support, and the screens say so", q.refunds)
        val body = sent()
        assertEquals("btcln" to "trx", body["depositMethod"]!!.jsonPrimitive.content to body["settleMethod"]!!.jsonPrimitive.content)
        assertEquals("0.00011", body["depositAmount"]!!.jsonPrimitive.content)
        assertFalse(body["depositAmount"]!!.jsonPrimitive.isString)

        serve("/orders", 201, bvnOrder())
        val o = runBlocking { bvn.create(q, myTron, null) }
        assertEquals(listOf("BV2MTZAF", invoice, 11_000L), listOf(o.id, o.deposit, o.depositAmount))
        assertEquals(q.ref, sent()["quote"]!!.jsonPrimitive.content)
    }

    @Test fun bitcoinVnsLimitsComeFromThePair() {
        serve("/quotes", 400, """{"error":{"message":"Validation Failed","code":400,"details":{"children":{"depositAmount":{"errors":["Minimum order size is 9.65052500 USDT."]}}}}}""")
        serve("/pairs/usdttrc20/trx", 200, """{"rate":3.0,"min":9.6505251,"max":15000}""")
        val e = failure { bvn.quote(tron, trx, 5_000_000) }
        assertEquals(Triple(Reason.TOO_SMALL, 9_650_526L, 15_000_000_000L), Triple(e.reason, e.min, e.max))
        serve("/quotes", 429, """{"error":{"message":"Too many requests","code":429}}""")
        assertEquals(Reason.UNAVAILABLE, reason { bvn.quote(tron, trx, 5_000_000) })
    }

    @Test fun bitcoinVnsOrderMustBeTheOneAgreed() {
        serve("/quotes", 201, bvnQuote)
        val q = quote(bvn, Rail.Lightning, trx, 11_000)
        fun refused(body: String) { serve("/orders", 201, body); assertEquals(body, Reason.MISMATCH, reason { bvn.create(q, myTron, null) }) }
        refused(bvnOrder(settle = """{"address":"TQn9Y2khEsLJW1ChVWFMSMeRDow5KcbLSE"}""")) // pays someone else
        refused(bvnOrder(settleAmount = "12"))
        refused(bvnOrder(deposit = """{"address":"$invoice","memo":"77"}"""))
        refused(bvnOrder(deposit = """{"address":"bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"}""")) // not an invoice
        refused("{}")
        assertEquals(Reason.EXPIRED, reason { bvn.create(q.copy(expiresAt = 1), myTron, null) })
    }

    @Test fun bitcoinVnsStatesInTheAppsWords() {
        serve("/quotes", 201, bvnQuote)
        val order = ConvertOrder("BV2MTZAF", quote(bvn, Rail.Lightning, trx, 11_000), invoice, 11_000, Long.MAX_VALUE)
        fun at(s: String, o: ConvertOrder = order) = runBlocking { serve("/orders/BV2MTZAF", 200, bvnOrder(s)); bvn.status(o) }
        mapOf("new" to Status.AWAITING, "pending" to Status.CONFIRMING, "processing" to Status.EXCHANGING, "on_hold" to Status.REVIEW, "settle_data_error" to Status.REVIEW)
            .forEach { (theirs, ours) -> assertEquals(theirs, ours, at(theirs).status) }
        assertEquals(Status.EXPIRED, at("canceled").status)
        assertEquals("paid and closed is not just late", Status.FAILED, at("canceled", order.copy(payin = "hash")).status)
        at("completed").let { assertEquals(Triple(Status.DONE, 16_361_234L, "a1b2c3d4e5f6"), Triple(it.status, it.received, it.payoutTx)) }
        assertSame(order, at("someday"))
    }

    // ---- NEAR Intents ----

    private val near get() = NearIntentsProvider(http, base)
    private val deposit = "0x4bF2a1c4E1c7B4E8A0F3b6b1D2A3C4e5F6071829"
    private fun nearQuote(amountIn: String, amountOut: String, minIn: String = amountIn, extra: String = "", recipient: String = myEvm, refundTo: String = myEvm) =
        """{"quoteRequest":{"dry":true,"originAsset":"nep141:pol-0xc2132d05d31c914a87c6611c10748aeb04b58e8f.omdep.near","destinationAsset":"nep141:pol.omdep.near","recipient":"$recipient","refundTo":"$refundTo"},"quote":{"amountIn":"$amountIn","minAmountIn":"$minIn","amountOut":"$amountOut","minAmountOut":"1","timeEstimate":41$extra}}"""

    @Test fun nearPricesGasPastWhatALongHolds() {
        serve("/quote", 201, nearQuote("5000000", "87912345678901234567")) // 87.9 POL in wei: over Long's 9.2
        val q = quote(near, polygon, pol, 5_000_000)
        assertEquals(87_912_345L, q.receive)
        assertFalse(q.fixed)
        assertEquals("true" to "EXACT_INPUT", sent().let { it["dry"]!!.jsonPrimitive.content to it["swapType"]!!.jsonPrimitive.content })
        // The order asks again, for real, to the phone's own addresses.
        serve("/quote", 201, nearQuote("5000000", "87800000000000000000", extra = ""","depositAddress":"$deposit""""))
        val o = runBlocking { near.create(q, myEvm, myEvm) }
        assertEquals(listOf(deposit, deposit, 5_000_000L), listOf(o.id, o.deposit, o.depositAmount))
        sent().let { assertEquals(listOf("false", myEvm, myEvm), listOf("dry", "recipient", "refundTo").map { k -> it[k]!!.jsonPrimitive.content }) }
    }

    @Test fun nearsOrderIsRefusedWhenItIsNotThePriceShown() {
        serve("/quote", 201, nearQuote("5000000", "87912345678901234567"))
        val q = quote(near, polygon, pol, 5_000_000)
        val at = ""","depositAddress":"$deposit""""
        serve("/quote", 201, nearQuote("5000000", "87000000000000000000", extra = at)) // over 1% less
        assertEquals(Reason.EXPIRED, reason { near.create(q, myEvm, myEvm) })
        fun refused(body: String) { serve("/quote", 201, body); assertEquals(body, Reason.MISMATCH, reason { near.create(q, myEvm, myEvm) }) }
        refused(nearQuote("5000000", "87912345678901234567")) // nowhere to pay
        refused(nearQuote("5000000", "87912345678901234567", extra = "$at,\"depositMemo\":\"1\""))
        refused(nearQuote("5000000", "87912345678901234567", extra = at, recipient = deposit))
        refused(nearQuote("5000000", "87912345678901234567", extra = at, refundTo = deposit))
        assertEquals("no way back", Reason.UNAVAILABLE, reason { near.create(q, myEvm, null) })
    }

    @Test fun nearsLimitsAndWhatItLacks() {
        serve("/quote", 400, """{"message":"Temporary swap limits: minimum swap amount is $100"}""")
        failure { near.quote(tron, trx, 10_000_000) }.let { assertEquals(Reason.TOO_SMALL to 100_000_000L, it.reason to it.min) }
        serve("/quote", 400, """{"message":"Failed to get quote"}""")
        assertEquals(Reason.UNAVAILABLE, reason { near.quote(tron, trx, 10_000_000) })
        val before = asked.size
        assertEquals(Reason.UNAVAILABLE, reason { near.quote(Rail.Lightning, trx, 20_000) })
        assertEquals("no Lightning there: never asked", before, asked.size)
    }

    @Test fun nearsStatesInTheAppsWords() {
        serve("/quote", 201, nearQuote("5000000", "87912345678901234567"))
        val order = ConvertOrder(deposit, quote(near, polygon, pol, 5_000_000), deposit, 5_000_000, Long.MAX_VALUE)
        fun at(s: String) = runBlocking { serve("/status", 200, """{"status":"$s","swapDetails":{"amountOut":"87900000000000000000","destinationChainTxHashes":[{"hash":"0xabc"}]}}"""); near.status(order) }
        mapOf(
            "PENDING_DEPOSIT" to Status.AWAITING, "KNOWN_DEPOSIT_TX" to Status.CONFIRMING, "PROCESSING" to Status.EXCHANGING,
            "INCOMPLETE_DEPOSIT" to Status.REFUNDING, "REFUNDED" to Status.REFUNDED, "FAILED" to Status.FAILED,
        ).forEach { (theirs, ours) -> at(theirs).let { assertEquals(theirs, ours, it.status); assertNull(it.received) } }
        at("SUCCESS").let { assertEquals(Triple(Status.DONE, 87_900_000L, "0xabc"), Triple(it.status, it.received, it.payoutTx)) }
        assertSame(order, at("SOMEDAY"))
    }

    // ---- Exolix ----

    private val exolix get() = ExolixProvider(http, base)

    @Test fun exolixPaysLightningToTheSat() {
        serve("/rate", 200, """{"fromAmount":100,"toAmount":0.00198,"rate":0.0000198,"message":null,"minAmount":49.1,"withdrawMin":0.001,"maxAmount":50000}""")
        val q = quote(exolix, tron, Rail.Lightning, 100_000_000)
        assertEquals(198_000L, q.receive)
        assertTrue("an invoice needs the exact amount", q.fixed)
        assertEquals("100", asked.last().requestUrl!!.queryParameter("amount"))
        fun tx(to: String) = """{"id":"ex1a2b3c","amount":100,"amountTo":$to,"depositAddress":"TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7","depositExtraId":null,"withdrawalAddress":"$invoice","refundAddress":"$myTron","hashOut":{"hash":null},"status":"wait"}"""
        serve("/transactions", 201, tx("0.00198"))
        val o = runBlocking { exolix.create(q, invoice, myTron) }
        assertEquals("ex1a2b3c" to 100_000_000L, o.id to o.depositAmount)
        serve("/transactions", 201, tx("0.00197999"))
        assertEquals("a sat less doesn't pay the invoice", Reason.EXPIRED, reason { exolix.create(q, invoice, myTron) })
        serve("/transactions/ex1a2b3c", 200, tx("0.00198").replace("wait", "refunded"))
        assertEquals(Status.REFUNDED, runBlocking { exolix.status(o) }.status)
    }

    @Test fun exolixsLimitsAndWhatItLacks() {
        serve("/rate", 422, """{"fromAmount":10,"toAmount":0,"message":"Amount to exchange is below the possible min amount to exchange","minAmount":49.1,"withdrawMin":148.2,"maxAmount":50000}""")
        failure { exolix.quote(tron, trx, 10_000_000) }.let { assertEquals(Triple(Reason.TOO_SMALL, 49_100_000L, 50_000_000_000L), Triple(it.reason, it.min, it.max)) }
        val before = asked.size
        assertEquals(Reason.UNAVAILABLE, reason { exolix.quote(Rail.Lightning, pol, 200_000) })
        assertEquals("nothing on Polygon: never asked", before, asked.size)
    }

    /**
     * Against the real ones: prices only, so no order is opened and nothing moves. Every pair of networks must be
     * answered by someone, and the rows show who. `SWAP_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*OpenProvidersTest.live*'`
     */
    @Test fun livePricesCoverEveryPair() {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val all = listOf(BitcoinVnProvider(http), NearIntentsProvider(http), ExolixProvider(http))
        val rails = Rail.all
        val pairs = rails.flatMap { f -> rails.filter { it != f }.map { f to it } } + listOf(Rail.Lightning, tron, polygon).flatMap { f -> listOf(f to trx, f to pol) }
        val none = pairs.filter { (from, to) ->
            val amount = if (from.kind == Rail.Kind.USDT) 110_000_000L else 220_000L
            val got = all.map { p -> p.id to runCatching { quote(p, from, to, amount) } }
            println("LIVE ${from.key} $amount -> ${to.key}: " + got.joinToString { (id, r) -> "$id=" + (r.getOrNull()?.receive ?: (r.exceptionOrNull() as? ConvertException)?.let { "${it.reason} ${it.min ?: ""}" } ?: r.exceptionOrNull()) })
            Thread.sleep(300)
            got.none { it.second.isSuccess }
        }
        assertEquals(emptyList<Any>(), none)
    }

    /** Gas is bought by the transfer: providers are asked for exactly so many coins. */
    @Test fun livePricesForSoMuchGas() {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val all = listOf(BitcoinVnProvider(http), NearIntentsProvider(http), ExolixProvider(http))
        val got = listOf(Rail.Lightning, tron, polygon).flatMap { f -> listOf(33_475_001L, 66_950_001L, 167_375_001L).map { f to it } }.associateWith { (from, coins) ->
            all.map { p -> p.id to runCatching { quote(p, from, trx, coins, receiving = true) } }
                .also { println("LIVE ${from.key} -> $coins TRX: " + it.joinToString { (id, r) -> "$id=" + (r.getOrNull()?.send ?: (r.exceptionOrNull() as? ConvertException)?.let { e -> "${e.reason} ${e.min ?: ""}" } ?: r.exceptionOrNull()) }) }
        }
        got.forEach { (ask, r) ->
            if (r.any { it.second.isSuccess }) return@forEach
            // Less than anyone sells: the least one of them does say has a price (what the screen offers instead).
            val (p, least) = all.zip(r.map { (it.second.exceptionOrNull() as? ConvertException)?.min ?: Long.MAX_VALUE }).minBy { it.second }
            println("LIVE ${ask.first.key} least $least -> ${quote(p, ask.first, trx, (least + 9_999) / 10_000 * 10_000 + 10_000).receive} TRX")
        }
    }
}
