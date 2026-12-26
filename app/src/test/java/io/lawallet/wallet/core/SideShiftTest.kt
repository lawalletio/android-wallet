package io.lawallet.wallet.core

import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.SideShiftProvider
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The SideShift provider on a local server. Quotes, their refusals and "order not found" are SideShift's own answers,
 * recorded on 2026-12-24 (only `expiresAt` is moved to the future); orders are built from the shapes its documentation
 * gives, since recording one means opening one.
 */
class SideShiftTest {
    private val server = MockWebServer().apply { start() }
    @After fun stop() = server.shutdown()

    private var account: String? = "lawTest01"
    private val provider = SideShiftProvider(OkHttpClient(), server.url("/api/v2").toString().trimEnd('/')) { account }
    private val tron = Rail.usdt(TokenNetwork.TRON)
    private val soon = Instant.now().plusSeconds(900).toString()

    private val answers = HashMap<String, MockResponse>()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                return answers[request.requestUrl!!.encodedPath] ?: MockResponse().setResponseCode(404).setBody("""{"error":{"message":"Order not found","code":"NOT_FOUND"}}""")
            }
        }
        serve("/permissions", 200, """{"createShift":true}""")
    }

    private fun serve(path: String, code: Int, body: String) { answers["/api/v2$path"] = MockResponse().setResponseCode(code).setBody(body) }
    private fun paths() = asked.map { it.requestUrl!!.encodedPath.removePrefix("/api/v2") }
    private fun reason(block: suspend () -> Any?): Reason = try { runBlocking { block() }; throw AssertionError("not refused") } catch (e: ConvertException) { e.reason }

    private val quoteBtcTron = """{"id":"f10885a6-201c-4b32-b8a2-b31fc52a70b9","createdAt":"2026-12-24T19:47:11.487Z","depositCoin":"BTC","settleCoin":"USDT","depositNetwork":"bitcoin","settleNetwork":"tron","expiresAt":"$soon","depositAmount":"0.01","settleAmount":"472.468468","rate":"47246.8468"}"""
    private val quoteTronBtc = """{"id":"4c6d6d18-0a03-48f1-a586-c130098c9d01","createdAt":"2026-12-24T19:47:11.881Z","depositCoin":"USDT","settleCoin":"BTC","depositNetwork":"tron","settleNetwork":"bitcoin","expiresAt":"$soon","depositAmount":"500","settleAmount":"0.01009083","rate":"0.00002018166"}"""

    @Test fun aFixedPriceForBitcoinToDollars() {
        serve("/quotes", 201, quoteBtcTron)
        val q = runBlocking { provider.quote(Rail.Onchain, tron, 1_000_000) }
        assertEquals(ConvertQuote("sideshift", Rail.Onchain, tron, 1_000_000, 472_468_468, 0, 0, true, Instant.parse(soon).toEpochMilli(), 20, Trust.EXCHANGE, "f10885a6-201c-4b32-b8a2-b31fc52a70b9"), q)
        assertEquals(listOf("/permissions", "/quotes"), paths())
        assertEquals("POST", asked[1].method)
        assertEquals(
            buildJsonObject {
                put("depositCoin", "BTC"); put("depositNetwork", "bitcoin"); put("settleCoin", "USDT"); put("settleNetwork", "tron")
                put("depositAmount", "0.01"); put("settleAmount", JsonNull); put("affiliateId", "lawTest01")
            },
            lenientJson.parseToJsonElement(asked[1].body.readUtf8()),
        )
    }

    @Test fun aFixedPriceForDollarsToBitcoinAndTheCountryIsAskedOnce() {
        serve("/quotes", 201, quoteTronBtc)
        val q = runBlocking { provider.quote(tron, Rail.Onchain, 500_000_000) }
        assertEquals(1_009_083L, q.receive)
        assertTrue(q.fixed)
        runBlocking { provider.quote(tron, Rail.Onchain, 500_000_000) }
        assertEquals(listOf("/permissions", "/quotes", "/quotes"), paths())
        assertTrue(""""depositAmount":"500"""" in asked[1].body.readUtf8())
    }

    @Test fun anAmountToReceiveIsPricedByWhatItTakes() {
        serve("/quotes", 201, """{"id":"3d8db7ff-3538-40d1-aa5d-b679406eeb32","createdAt":"2026-12-24T21:52:40.094Z","depositCoin":"USDT","settleCoin":"BTC","depositNetwork":"tron","settleNetwork":"bitcoin","expiresAt":"$soon","depositAmount":"63.503157","settleAmount":"0.00123456","rate":"0.000019440923"}""")
        val q = runBlocking { provider.quote(tron, Rail.Onchain, 123_456, receiving = true) }
        assertEquals(63_503_157L to 123_456L, q.send to q.receive)
        val body = asked[1].body.readUtf8()
        assertTrue(body, """"depositAmount":null,"settleAmount":"0.00123456"""" in body)
        // Another amount than the one asked for is no answer.
        assertEquals(Reason.UNAVAILABLE, reason { provider.quote(tron, Rail.Onchain, 123_457, receiving = true) })
        // The limits are still those of what is sent; only SideShift's words say which one it was.
        serve("/quotes", 500, """{"error":{"message":"Amount too low. Minimum deposit amount: 0.00049944.","depositRangeMin":"0.00049944","depositRangeMax":"1.23747125502","code":"QUOTE_UNAVAILABLE"}}""")
        val low = runCatching { runBlocking { provider.quote(Rail.Onchain, tron, 1_000_000, receiving = true) } }.exceptionOrNull() as ConvertException
        assertEquals(Triple(Reason.TOO_SMALL, 49_944L, 123_747_125L), Triple(low.reason, low.min, low.max))
        serve("/quotes", 500, """{"error":{"message":"Amount too high. Maximum deposit amount: 1.23671419872","depositRangeMin":"0.00049913","depositRangeMax":"1.23671419872","code":"QUOTE_UNAVAILABLE"}}""")
        assertEquals(Reason.TOO_LARGE, reason { provider.quote(Rail.Onchain, tron, 90_000_000_000_000, receiving = true) })
    }

    @Test fun anAmountOutsideThePairsLimitsComesWithThem() {
        serve("/quotes", 500, """{"error":{"message":"Amount too low. Minimum deposit amount: 0.00050351.","depositRangeMin":"0.00050351","depositRangeMax":"1.24140848832","code":"QUOTE_UNAVAILABLE"}}""")
        val low = runCatching { runBlocking { provider.quote(Rail.Onchain, tron, 10_000) } }.exceptionOrNull() as ConvertException
        // The top of the range has more decimals than a sat: it is cut, never rounded up past what SideShift takes.
        assertEquals(Triple(Reason.TOO_SMALL, 50_351L, 124_140_848L), Triple(low.reason, low.min, low.max))
        serve("/quotes", 500, """{"error":{"message":"Amount too high. Maximum deposit amount: 1.2409254858","depositRangeMin":"0.00050331","depositRangeMax":"1.2409254858","code":"QUOTE_UNAVAILABLE"}}""")
        val high = runCatching { runBlocking { provider.quote(Rail.Onchain, tron, 500_000_000) } }.exceptionOrNull() as ConvertException
        assertEquals(Triple(Reason.TOO_LARGE, 50_331L, 124_092_548L), Triple(high.reason, high.min, high.max))
        serve("/quotes", 500, """{"error":{"message":"Amount too low. Minimum deposit amount: 38.28.","depositRangeMin":"38.28","depositRangeMax":"60060","code":"QUOTE_UNAVAILABLE"}}""")
        val dollars = runCatching { runBlocking { provider.quote(tron, Rail.Onchain, 2_000_000) } }.exceptionOrNull() as ConvertException
        assertEquals(Triple(Reason.TOO_SMALL, 38_280_000L, 60_060_000_000L), Triple(dollars.reason, dollars.min, dollars.max))
    }

    @Test fun whatItDoesNotSwapIsNeverAsked() {
        // No Lightning at SideShift, and Polygon only on variable shifts.
        listOf(Rail.Lightning to tron, Rail.Onchain to Rail.Lightning, Rail.Onchain to Rail.usdt(TokenNetwork.POLYGON), Rail.usdt(TokenNetwork.POLYGON) to Rail.Onchain)
            .forEach { (from, to) -> assertEquals(Reason.UNAVAILABLE, reason { provider.quote(from, to, 1_000_000) }) }
        // Nor anything while there is no account to credit, or one that is not an id.
        account = null
        assertEquals(Reason.UNAVAILABLE, reason { provider.quote(Rail.Onchain, tron, 1_000_000) })
        account = "not an id"
        assertEquals(Reason.UNAVAILABLE, reason { provider.quote(Rail.Onchain, tron, 1_000_000) })
        assertEquals(emptyList<String>(), paths())
    }

    @Test fun aCountrySideShiftDoesNotServeGetsNoOffer() {
        serve("/permissions", 200, """{"createShift":false}""")
        serve("/quotes", 201, quoteBtcTron)
        assertEquals(Reason.UNAVAILABLE, reason { provider.quote(Rail.Onchain, tron, 1_000_000) })
        assertEquals(listOf("/permissions"), paths())
    }

    @Test fun onlyAnAnswerToWhatWasAskedIsAPrice() {
        fun refused(body: String, code: Int = 201) { serve("/quotes", code, body); assertEquals(body, Reason.UNAVAILABLE, reason { provider.quote(Rail.Onchain, tron, 1_000_000) }) }
        refused(quoteBtcTron.replace(""""depositAmount":"0.01"""", """"depositAmount":"0.011""""))
        refused(quoteBtcTron.replace(""""settleNetwork":"tron"""", """"settleNetwork":"ethereum""""))
        refused(quoteBtcTron.replace(soon, "2026-01-01T00:00:00.000Z")) // already over
        refused(quoteBtcTron.replace(""""settleAmount":"472.468468"""", """"settleAmount":"1e999999999""""))
        refused(quoteBtcTron.replace("f10885a6-201c-4b32-b8a2-b31fc52a70b9", "../shifts"))
        refused("<html>blocked</html>")
        refused("""{"error":{"message":"Only variable orders can be created for this settle method","code":"BAD_USER_INPUT"}}""", 400)
        refused("""{"error":{"message":"Rate limit exceeded"}}""", 429)
    }

    private val payout = "TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7"
    private val refund = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    private val deposit = "bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3"
    private fun quote() = runBlocking { serve("/quotes", 201, quoteBtcTron); provider.quote(Rail.Onchain, tron, 1_000_000) }
    private fun shift(status: String = "waiting", extra: String = "") =
        """{"id":"8c9ba87d02a801a2f254","createdAt":"2026-12-24T19:48:00.855Z","depositCoin":"BTC","settleCoin":"USDT","depositNetwork":"bitcoin","settleNetwork":"tron","depositAddress":"$deposit","settleAddress":"$payout","depositMin":"0.01","depositMax":"0.01","refundAddress":"$refund","type":"fixed","quoteId":"f10885a6-201c-4b32-b8a2-b31fc52a70b9","depositAmount":"0.01","settleAmount":"472.468468","expiresAt":"$soon","status":"$status","averageShiftSeconds":"44.526343","rate":"47246.8468"$extra}"""

    @Test fun anOrderIsOpenedFromItsPriceToThePhonesOwnAddresses() {
        val q = quote()
        serve("/shifts/fixed", 201, shift())
        val o = runBlocking { provider.create(q, payout, refund) }
        assertEquals(ConvertOrder("8c9ba87d02a801a2f254", q, deposit, 1_000_000, Instant.parse(soon).toEpochMilli(), createdAt = o.createdAt), o)
        assertEquals(
            buildJsonObject { put("quoteId", "f10885a6-201c-4b32-b8a2-b31fc52a70b9"); put("settleAddress", payout); put("refundAddress", refund); put("affiliateId", "lawTest01") },
            lenientJson.parseToJsonElement(asked.last().body.readUtf8()),
        )
        // Nothing but the account's public id identifies the app: no secret, no signature.
        assertEquals(emptyList<String>(), asked.flatMap { it.headers.names() }.filter { it.startsWith("x-sideshift", ignoreCase = true) })
    }

    @Test fun anOrderThatIsNotTheOneAgreedIsRefused() {
        val q = quote()
        fun refused(body: String) { serve("/shifts/fixed", 201, body); assertEquals(body, Reason.MISMATCH, reason { provider.create(q, payout, refund) }) }
        refused(shift().replace(payout, "TQn9Y2khEsLJW1ChVWFMSMeRDow5KcbLSE")) // pays someone else
        refused(shift().replace(""""refundAddress":"$refund",""", ""))             // no way back
        refused(shift(extra = ""","depositMemo":"123343245""""))                  // a memo the wallet can't attach
        refused(shift().replace(""""settleAmount":"472.468468"""", """"settleAmount":"470""""))
        refused(shift().replace(""""type":"fixed"""", """"type":"variable""""))
        refused(shift().replace("f10885a6-201c-4b32-b8a2-b31fc52a70b9", "459abd73-71cd-40ac-b4b0-58b90386ce53"))
        refused(shift().replace(deposit, "bc1q; drop"))
        refused("{}")
    }

    @Test fun anOrderNeedsALivePriceAnAccountAndAWayBack() {
        val q = quote()
        serve("/shifts/fixed", 400, """{"error":{"message":"Quote has already expired. Request a new quote.","code":"BAD_USER_INPUT"}}""")
        assertEquals(Reason.EXPIRED, reason { provider.create(q, payout, refund) })
        serve("/shifts/fixed", 401, """{"error":{"message":"Invalid authorisation key","code":"INVALID_SIGNATURE"}}""")
        assertEquals(Reason.UNAVAILABLE, reason { provider.create(q, payout, refund) })
        val before = asked.size
        assertEquals(Reason.EXPIRED, reason { provider.create(q.copy(expiresAt = System.currentTimeMillis() - 1), payout, refund) })
        assertEquals(Reason.UNAVAILABLE, reason { provider.create(q.copy(ref = null), payout, refund) })
        assertEquals(Reason.UNAVAILABLE, reason { provider.create(q, payout, null) })
        account = null
        assertEquals(Reason.UNAVAILABLE, reason { provider.create(q, payout, refund) })
        assertEquals(before, asked.size)
        assertEquals(Reason.UNAVAILABLE, reason { provider.resolve(ConvertOrder("8c9ba87d02a801a2f254", q, deposit, 1_000_000, 0), refund) })
    }

    @Test fun anOrdersStateIsSideShiftsInTheAppsWords() {
        val order = ConvertOrder("8c9ba87d02a801a2f254", quote(), deposit, 1_000_000, 1)
        fun at(status: String, extra: String = "") = runBlocking { serve("/shifts/${order.id}", 200, shift(status, extra)); provider.status(order) }
        mapOf(
            "waiting" to Status.AWAITING, "pending" to Status.CONFIRMING, "processing" to Status.EXCHANGING, "review" to Status.REVIEW, "settling" to Status.SENDING,
            "refund" to Status.REFUNDING, "refunding" to Status.REFUNDING, "refunded" to Status.REFUNDED, "expired" to Status.EXPIRED,
        ).forEach { (theirs, ours) ->
            val o = at(theirs)
            assertEquals(theirs, ours, o.status)
            assertNull(o.received)
            assertEquals(Instant.parse(soon).toEpochMilli(), o.expiresAt)
        }
        val hash = "d1cc670a82903aaf0de38dabde519b0c1e07b123456b3e5cd0f43e9d014cd4a7"
        val done = at("settled", ""","settleHash":"$hash"""")
        assertEquals(Triple(Status.DONE, 472_468_468L, hash), Triple(done.status, done.received, done.payoutTx))
        // Two deposits to one order: the first is the swap.
        val twice = at("multiple", ""","deposits":[{"status":"settled","depositAmount":"0.01","settleAmount":"472.468468","settleHash":"$hash"},{"status":"refunded","depositAmount":"0.01"}]""")
        assertEquals(Triple(Status.DONE, 472_468_468L, hash), Triple(twice.status, twice.received, twice.payoutTx))
        // A state from the future, someone else's order, no order: nothing changes.
        assertSame(order, at("frozen"))
        serve("/shifts/${order.id}", 200, shift("settled").replace("8c9ba87d02a801a2f254", "dda3867168da23927b62"))
        assertEquals(Reason.UNAVAILABLE, reason { provider.status(order) })
        answers.remove("/api/v2/shifts/${order.id}")
        assertEquals(Reason.UNAVAILABLE, reason { provider.status(order) })
    }

    /**
     * Against the real SideShift: prices only, so no order is opened and nothing moves.
     * `SIDESHIFT_LIVE=1 ./gradlew :app:cleanTestDebugUnitTest testDebugUnitTest --tests '*SideShiftTest.live*'`
     */
    @Test fun livePricesAreRead() {
        assumeTrue(System.getenv("SIDESHIFT_LIVE") == "1")
        val live = SideShiftProvider(OkHttpClient()) { null }
        val now = System.currentTimeMillis()
        runBlocking {
            listOf(live.price(Rail.Onchain, tron, 1_000_000, null), live.price(tron, Rail.Onchain, 500_000_000, null)).forEach { q ->
                assertTrue("$q", q.fixed && q.receive > 0 && q.ref != null && q.expiresAt - now in 600_000..1_200_000)
                println("SideShift live: ${q.from.key} ${q.send} -> ${q.to.key} ${q.receive}")
            }
        }
        val low = runCatching { runBlocking { live.price(Rail.Onchain, tron, 1_000, null) } }.exceptionOrNull() as ConvertException
        assertTrue("$low ${low.min} ${low.max}", low.reason == Reason.TOO_SMALL && low.min!! > 1_000 && low.max!! > low.min!!)
        assertEquals(Reason.UNAVAILABLE, reason { live.quote(Rail.Onchain, tron, 1_000_000) })
    }
}
