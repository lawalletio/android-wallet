package io.lawallet.wallet.core

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.CowProvider
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.SatoraProvider
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.addressOf
import io.lawallet.wallet.core.token.keccak256
import io.lawallet.wallet.core.token.word
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.math.BigInteger

/** A few cents of gas: dollars on Polygon for POL with a signature, and Lightning into it through Satora. */
class CowProviderTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val usdt = Rail.usdt(TokenNetwork.POLYGON)
    private val pol = Rail.gas(TokenNetwork.POLYGON)
    private val key = ByteArray(32) { 5 }
    private val me = TokenNetwork.POLYGON.addressOf(key)
    private var now = System.currentTimeMillis()

    /** The orders handed over, by id, with how each is going. */
    private val book = linkedMapOf<String, String>()
    private val posted = mutableListOf<JsonObject>()
    private var refusal: String? = null
    /** POL a dollar buys. */
    private var rate = 18L
    private var nonce = 9L
    /** The transaction that filled the order, once it is known. */
    private var trade: String? = null

    private val base get() = server.url("/").toString().trimEnd('/')
    private val cow get() = CowProvider(http, base, { now }, { _, _ -> word(BigInteger.valueOf(nonce)) }) { address, hash -> assertEquals(me, address); TokenKeys.sign(hash, key) }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun json(s: String) = lenientJson.parseToJsonElement(s).jsonObject

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                fun ok(s: String) = MockResponse().setBody(s)
                fun no(type: String, code: Int = 400) = MockResponse().setResponseCode(code).setBody("""{"errorType":"$type","description":"no"}""")
                return when {
                    path == "/api/v1/quote" -> json(request.body.readUtf8()).let { q ->
                        val wei = BigInteger.TEN.pow(12)
                        val (sell, buy) = if (q.s("kind") == "buy") BigInteger(q.s("buyAmountAfterFee")).let { it / wei / BigInteger.valueOf(rate) to it }
                        else (q.s("sellAmountBeforeFee").toLong() - 5_500).let { if (it <= 0) return no("SellAmountDoesNotCoverFee"); it.toBigInteger() to BigInteger.valueOf(it * rate) * wei }
                        ok("""{"quote":{"sellAmount":"$sell","buyAmount":"$buy","feeAmount":"5500","kind":"${q.s("kind")}"},"id":1,"verified":true}""")
                    }
                    path == "/api/v1/orders" -> json(request.body.readUtf8()).let { o ->
                        refusal?.let { return no(it) }
                        val uid = uid(o)
                        if (uid in book) return no("DuplicatedOrder")
                        posted += o; book[uid] = "open"
                        MockResponse().setResponseCode(201).setBody("\"$uid\"")
                    }
                    path.startsWith("/api/v1/orders/") -> path.substringAfterLast('/').let { uid -> book[uid]?.let { ok("""{"uid":"$uid","status":"$it","executedBuyAmount":"2951234567890123456"}""") } ?: no("NotFound", 404) }
                    path == "/api/v1/trades" -> ok(if (trade == null) "[]" else """[{"orderUid":"${request.requestUrl!!.queryParameter("orderUid")}","txHash":"$trade"}]""")
                    path == "/quote" -> request.requestUrl!!.let { u ->
                        // Satora: 500 micro-USDT a sat, from 356 sats up.
                        if ((u.queryParameter("target_amount")?.toLong() ?: 1_000_000) < 50_000) return MockResponse().setResponseCode(400).setBody("""{"error":"Requested amount exceeds available DEX liquidity at a fair price; try a smaller amount"}""")
                        val sats = u.queryParameter("source_amount")?.toLong() ?: (u.queryParameter("target_amount")!!.toLong() + 499) / 500
                        ok("""{"protocol_fee":1,"network_fee":4,"min_amount":356,"max_amount":10000000,"net_source_amount":"$sats","net_target_amount":"${u.queryParameter("target_amount") ?: (sats * 500)}"}""")
                    }
                    else -> ok("""{"id":"swap-1","status":"client_redeemed"}""") // Satora's side, claimed
                }
            }
        }
        server.start()
    }
    @After fun tearDown() = server.shutdown()

    /** Whose signature is on it, and so its id, worked out from the order alone as the protocol does. */
    private fun uid(o: JsonObject): String {
        fun k(s: String) = keccak256(s.toByteArray())
        fun a(k: String) = word(o.s(k).drop(2).hexToBytes())
        fun n(k: String) = word(BigInteger(o.s(k)))
        val digest = keccak256("1901".hexToBytes() + CowProvider.cowDomain + keccak256(
            "d5a25ba2e97094ad7d83dc28a6572da797d6b3e7fc6663bd93efb789fc17e489".hexToBytes() + a("sellToken") + a("buyToken") + a("receiver") + n("sellAmount") + n("buyAmount") + n("validTo") +
                keccak256(o.s("appData").toByteArray()) + n("feeAmount") + k(o.s("kind")) + ByteArray(32) + k("erc20") + k("erc20"),
        ))
        val sig = o.s("signature").drop(2).hexToBytes()
        assertArrayEquals("signed by its owner", TokenKeys.publicKey(key), Secp256k1.ecdsaRecover(sig.copyOfRange(0, 64), digest, sig[64] - 27))
        return "0x" + (digest + me.drop(2).hexToBytes() + n("validTo").copyOfRange(28, 32)).toHex()
    }
    private fun hook(o: JsonObject) = json(o.s("appData")).getValue("metadata").jsonObject.getValue("hooks").jsonObject.getValue("pre").jsonArray.single().jsonObject
    private fun reason(block: suspend () -> Any?) = try { runBlocking { block() }; throw AssertionError("not refused") } catch (e: ConvertException) { e.reason }

    @Test fun aFewCentsBuyExactlyTheGasAskedFor() = runBlocking {
        val q = cow.quote(usdt, pol, 90_000, true)
        // Half a cent of POL, the network's fee with room to double, and one percent.
        assertEquals(listOf(5_000L + 50 + 11_000 + 1, 90_000L), listOf(q.send, q.receive))
        assertEquals(Trust.ATOMIC to true, q.trust to q.fixed)
        assertEquals(44_500L * 18, cow.quote(usdt, pol, 50_000).receive)
        assertEquals(Reason.TOO_SMALL, reason { cow.quote(usdt, pol, 5_000) })
        listOf(Rail.Lightning to pol, usdt to Rail.gas(TokenNetwork.TRON), Rail.usdt(TokenNetwork.TRON) to pol, usdt to Rail.Lightning)
            .forEach { (f, t) -> assertEquals(Reason.UNAVAILABLE, reason { cow.quote(f, t, 50_000) }) }

        val o = cow.create(q, me, me)
        assertTrue("nothing is handed over before the user pays", posted.isEmpty())
        assertEquals("" to q.send, o.deposit to o.depositAmount)
        assertEquals(o.id, cow.pay(o))
        cow.pay(o) // no answer the first time: again is the same order
        val sent = posted.single()
        assertEquals(o.id, book.keys.single())
        assertEquals(listOf("16051", "90000000000000000", "buy", "0", me, me), listOf("sellAmount", "buyAmount", "kind", "feeAmount", "receiver", "from").map { sent.s(it) })
        // The approval it carries: the same dollars, to the protocol's own contract, for as long as the order.
        val call = hook(sent).s("callData").drop(2).hexToBytes()
        assertEquals(TokenNetwork.POLYGON.contract, hook(sent).s("target"))
        val digest = CowProvider.permitDigest(me, 16_051, BigInteger.valueOf(9), sent.s("validTo").toLong())
        assertArrayEquals(TokenKeys.publicKey(key), Secp256k1.ecdsaRecover(call.copyOfRange(4 + 160, 4 + 224), digest, call[4 + 159] - 27))
        assertArrayEquals(CowProvider.permit(me, 16_051, sent.s("validTo").toLong(), call.copyOfRange(4 + 160, 4 + 224) + call[4 + 159]), call)

        val paid = o.copy(payin = o.id)
        assertEquals(Status.EXCHANGING, cow.status(paid).status)
        book[o.id] = "fulfilled"
        assertEquals(Status.DONE to 2_951_234L, cow.status(paid).let { it.status to it.received })
        assertNull("done all the same without its transaction", cow.status(paid).payoutTx)
        trade = "0x" + "ab".repeat(32)
        assertEquals(trade, cow.status(paid).payoutTx)
        book[o.id] = "expired"
        assertEquals(Status.EXPIRED, cow.status(paid).status)
    }

    @Test fun anOrderThatNeverArrivedIsHandedOverAgainWhileItLasts() = runBlocking {
        val o = cow.create(cow.quote(usdt, pol, 90_000, true), me, me).copy(maybePaid = true)
        assertEquals(Status.EXCHANGING, cow.status(o).status)
        assertEquals(listOf(o.id), book.keys.toList())
        book.clear()
        now += 12 * 60_000
        assertEquals(Status.EXPIRED, cow.status(o).status)
        assertTrue(book.isEmpty())
        refusal = "InsufficientBalance"
        assertEquals(Reason.UNAVAILABLE, reason { cow.pay(o) })
    }

    /** Lightning into gas: the dollars land first, then are sold from the wallet, once. */
    @Test fun claimedDollarsBecomeGas() = runBlocking {
        val satora = SatoraProvider(http, cow, base, { now }) { _, _ -> error("claimed already") }
        // CoW switched off: no new gas through it, while the order below still ends.
        assertEquals(Reason.UNAVAILABLE, reason { SatoraProvider(http, cow, base, { now }, { false }) { _, _ -> error("not read") }.quote(Rail.Lightning, pol, 380) })
        val quote = cow.quote(usdt, pol, 100_000).copy(provider = "satora", from = Rail.Lightning, send = 380, receive = 3_000_000, ref = "180000")
        var o = ConvertOrder("swap-1", quote, "lnbc1", 380, now, token = "aa:bb", payout = me, payin = "hash", createdAt = now)
        o = satora.status(o)
        // Signed and kept before it goes out: a crash in between can't make it two.
        assertEquals(Status.SENDING to true, o.status to posted.isEmpty())
        assertTrue(o.token!!.startsWith("aa:bb|0x"))
        assertEquals(Status.SENDING, satora.status(o).status)
        satora.status(o)
        // 3% under what was quoted, which is what the claim brings at the least: never dollars that were there before.
        assertEquals("174600", posted.single().s("sellAmount"))
        assertTrue(BigInteger(posted.single().s("buyAmount")) >= BigInteger.TEN.pow(12) * BigInteger.valueOf(2_900_000))

        // Nobody filled it: a new one at today's price, until it isn't worth insisting.
        val first = book.keys.single()
        book[first] = "expired"
        now += 11 * 60_000
        o = satora.status(o)
        assertEquals("aa:bb", o.token)
        rate = 9
        assertEquals("far from what was agreed: it waits", "aa:bb", satora.status(o).token)
        rate = 18
        o = satora.status(o)
        satora.status(o)
        assertNotEquals(first, book.keys.last())
        book[book.keys.last()] = "fulfilled"
        assertEquals(Status.DONE to 2_951_234L, satora.status(o).let { it.status to it.received })
        now += 60 * 60_000
        assertEquals("the dollars stay in the wallet", Status.FAILED, satora.status(o.copy(token = "aa:bb")).status)
        assertFalse(o.token!!.length > 8_000)
    }

    /** Ten transfers cost less than the least Satora takes: that is paid, only the gas is bought, and the rest stays dollars. */
    @Test fun aLittleGasLeavesTheRestInDollars() = runBlocking {
        val satora = SatoraProvider(http, cow, base, { now }) { _, _ -> error("claimed already") }
        val q = satora.quote(Rail.Lightning, pol, 180_000, true)
        // 0.18 POL is 10,000 micro-dollars: 21,101 at the most with the network's fee, out of the 178,000 that 356 sats bring.
        assertEquals(listOf(356L, 180_000L, 156_899L), listOf(q.send, q.receive, q.extra))
        val o = ConvertOrder("swap-1", q, "lnbc1", 356, now, token = "aa:bb", payout = me, payin = "hash", createdAt = now)
        rate = 8
        assertEquals("much dearer than agreed: it waits", "aa:bb", satora.status(o).token)
        rate = 18
        satora.status(satora.status(o))
        assertEquals(listOf("buy", "21101", "180000000000000000"), posted.single().let { listOf(it.s("kind"), it.s("sellAmount"), it.s("buyAmount")) })
        // Enough to be over the least: all of it is for the gas, as before.
        assertEquals(0L, satora.quote(Rail.Lightning, pol, 5_000_000, true).extra)
    }

    /** `SWAP_LIVE=1`: real prices, and the real contracts reading what an empty throwaway wallet signs. Nothing can move. */
    @Test fun liveSignaturesAreGood() = runBlocking {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val p = TokenNetwork.POLYGON
        val chain = EvmChain(p, p.rpc, http)
        val live = CowProvider(http, read = { a, d -> chain.read(a, d) }) { _, h -> TokenKeys.sign(h, key) }
        for (coins in listOf(90_000L, 180_000L, 450_000L)) println("LIVE cow ${live.quote(usdt, pol, coins, true).send} micro-USDT -> $coins")
        println("LIVE satora 380 sats -> ${SatoraProvider(http, live) { a, d -> chain.read(a, d) }.quote(Rail.Lightning, pol, 380).receive}")
        SatoraProvider(http, live) { a, d -> chain.read(a, d) }.let { s -> for (coins in listOf(90_000L, 180_000L, 450_000L)) s.quote(Rail.Lightning, pol, coins, true).let { println("LIVE satora ${it.send} sats -> $coins and ${it.extra} micro-USDT") } }
        val o = live.create(live.quote(usdt, pol, 180_000, true), me, me)
        val permit = hook(json(o.token!!)).s("callData").drop(2)
        chain.read(p.contract, permit.hexToBytes()) // throws when refused
        assertTrue(runCatching { chain.read(p.contract, (permit.dropLast(2) + "00").hexToBytes()) }.exceptionOrNull() is TokenException)
        fun post(b: String) = http.newCall(Request.Builder().url("https://api.cow.fi/polygon/api/v1/orders").post(b.toRequestBody("application/json".toMediaType())).build()).execute().use { json(it.body.string()).s("errorType") }
        assertEquals("InsufficientBalance", post(o.token))
        val sig = json(o.token).s("signature")
        // Refused by whom it seems signed by, or for being no signature at all.
        assertTrue(post(o.token.replace(sig, sig.replaceRange(10, 12, if (sig.substring(10, 12) == "ab") "cd" else "ab"))) in listOf("WrongOwner", "InvalidSignature"))
    }
}
