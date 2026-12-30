package io.lawallet.wallet.core

import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.convert.ConvertException
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.FixedFloatProvider
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FixedFloat's answers as its docs give them (https://ff.io/api, 2026-12-29): no account to ask with, so never against the real one. */
class FixedFloatProviderTest {
    private val tron = Rail.usdt(TokenNetwork.TRON)
    private val pol = Rail.gas(TokenNetwork.POLYGON)
    private val myTron = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY"
    private val invoice = "lnbc102140n1" + "p".repeat(200)
    private var answer = ""
    private val asked = mutableListOf<Pair<String, String>>()
    private val ff = FixedFloatProvider { method, body -> asked += method to body.toString(); lenientJson.parseToJsonElement(answer).jsonObject }

    private fun price(from: String, a: String, to: String, b: String, errors: String = "") =
        """{"code":0,"msg":"","data":{"from":{"code":"$from","amount":$a,"min":0.0001521321,"max":2.8164659700},"to":{"code":"$to","amount":$b,"min":1,"max":9},"errors":[$errors]}}"""
    private fun order(status: String = "NEW", a: String = "0.00050000", b: String = "23.35", address: String = myTron, tag: String = "null", extra: String = """"emergency":{"status":[],"choice":"NONE"}""", to: String = "null") =
        """{"code":0,"msg":"","data":{"id":"TESTID","type":"fixed","status":"$status","time":{"expiration":1900000000,"left":1800},
           "from":{"code":"BTCLN","amount":"$a","address":"$invoice","tag":$tag,"tx":{"id":null}},"to":{"code":"USDTTRC","amount":"$b","address":"$address","tx":{"id":$to,"amount":null}},$extra,"token":"SECRET"}}"""
    private fun reason(block: suspend () -> Any?) = try { runBlocking { block() }; throw AssertionError("not refused") } catch (e: ConvertException) { e }

    @Test fun lightningIntoUsdt() = runBlocking {
        answer = price("BTCLN", "0.0005", "USDTTRC", "23.3513999")
        val q = ff.quote(Rail.Lightning, tron, 50_000)
        assertEquals(listOf(50_000L, 23_351_399L, true), listOf(q.send, q.receive, q.fixed))
        assertEquals("price" to """{"type":"fixed","fromCcy":"BTCLN","toCcy":"USDTTRC","direction":"from","amount":0.0005}""", asked.single())

        answer = order()
        val o = ff.create(q, myTron, null)
        assertEquals(listOf("TESTID", invoice, 50_000L, 1_900_000_000_000L, "SECRET"), listOf(o.id, o.deposit, o.depositAmount, o.expiresAt, o.token))
        assertEquals("""{"type":"fixed","fromCcy":"BTCLN","toCcy":"USDTTRC","direction":"from","amount":0.0005,"toAddress":"$myTron"}""", asked.last().second)
        // Not what was agreed: never paid.
        answer = order(b = "23.10"); assertEquals(Reason.EXPIRED, reason { ff.create(q, myTron, null) }.reason)
        answer = order(a = "0.0006"); assertEquals(Reason.EXPIRED, reason { ff.create(q, myTron, null) }.reason)
        answer = order(address = "TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7"); assertEquals(Reason.MISMATCH, reason { ff.create(q, myTron, null) }.reason)
        answer = order(tag = "\"77\""); assertEquals(Reason.MISMATCH, reason { ff.create(q, myTron, null) }.reason)

        for ((theirs, ours) in listOf("PENDING" to Status.CONFIRMING, "EXCHANGE" to Status.EXCHANGING, "WITHDRAW" to Status.SENDING, "EMERGENCY" to Status.EMERGENCY, "SOMETHING" to Status.AWAITING)) {
            answer = order(theirs); assertEquals(ours, ff.status(o).status)
        }
        answer = order("DONE", to = "\"abc123\"")
        assertEquals(listOf(Status.DONE, 23_350_000L, "abc123"), ff.status(o).let { listOf(it.status, it.received, it.payoutTx) })
        assertEquals("order" to """{"id":"TESTID","token":"SECRET"}""", asked.last())
    }

    @Test fun aStoppedOrderIsRefundedOrGoesOn() = runBlocking {
        answer = price("BTCLN", "0.0005", "USDTTRC", "23.35"); val q = ff.quote(Rail.Lightning, tron, 50_000)
        answer = order(); val o = ff.create(q, myTron, null)
        answer = """{"code":0,"msg":"","data":true}"""
        assertEquals(Status.EXCHANGING, ff.resolve(o, null).status)
        assertEquals("emergency" to """{"id":"TESTID","token":"SECRET","choice":"EXCHANGE"}""", asked.last())
        assertEquals(Status.REFUNDING, ff.resolve(o, invoice).status)
        assertEquals("""{"id":"TESTID","token":"SECRET","choice":"REFUND","address":"$invoice"}""", asked.last().second)
        answer = order("EMERGENCY", extra = """"back":{"tx":{"id":null}},"emergency":{"choice":"REFUND"}"""); assertEquals(Status.REFUNDING, ff.status(o).status)
        answer = order("DONE", extra = """"back":{"tx":{"id":"r1"}},"emergency":{"choice":"REFUND"}""")
        assertEquals(Status.REFUNDED, ff.status(o).status); assertNull(ff.status(o).received)
        answer = order("EMERGENCY", extra = """"emergency":{"choice":"EXCHANGE"}"""); assertEquals(Status.EXCHANGING, ff.status(o).status)
    }

    @Test fun limitsAndRefusals() {
        answer = price("BTCLN", "0.00001", "POL", "8", "\"LIMIT_MIN\"")
        assertEquals(listOf(Reason.TOO_SMALL, 15_214L), reason { ff.quote(Rail.Lightning, pol, 180_000, true) }.let { listOf(it.reason, it.min) })
        answer = price("BTCLN", "0.0005", "USDTTRC", "23", "\"RESERVE_TO\""); assertEquals(Reason.UNAVAILABLE, reason { ff.quote(Rail.Lightning, tron, 50_000) }.reason)
        answer = """{"code":301,"msg":"Invalid currency","data":null}"""; assertEquals(Reason.UNAVAILABLE, reason { ff.quote(Rail.Lightning, tron, 50_000) }.reason)
        val off = FixedFloatProvider { _, _: JsonObject -> throw ApiException(404, "no such route") }
        assertEquals("an instance that doesn't sign for it", Reason.UNAVAILABLE, reason { off.quote(Rail.Lightning, tron, 50_000) }.reason)
        val page = FixedFloatProvider { _, _: JsonObject -> throw SerializationException("<html>") }
        assertEquals("a page instead of an answer", Reason.UNAVAILABLE, reason { page.quote(Rail.Lightning, tron, 50_000) }.reason)
    }

    /** The app asks for 0, or for 1, to learn a pair's limits; the instance takes no 0. */
    @Test fun theLimitsAreAskedForWithARealAmount() {
        answer = price("BTCLN", "0.000001", "USDTTRC", "0", "\"LIMIT_MIN\"")
        for (amount in listOf(0L, 1L)) assertEquals(listOf(Reason.TOO_SMALL, 15_214L), reason { ff.quote(Rail.Lightning, tron, amount) }.let { listOf(it.reason, it.min) })
        assertEquals(setOf("price" to """{"type":"fixed","fromCcy":"BTCLN","toCcy":"USDTTRC","direction":"from","amount":0.000001}"""), asked.toSet())
    }

    @Test fun aPriceThatRanOutOpensNothing() {
        answer = price("BTCLN", "0.0005", "USDTTRC", "23.35"); val q = runBlocking { ff.quote(Rail.Lightning, tron, 50_000) }
        asked.clear()
        assertEquals(Reason.EXPIRED, reason { ff.create(q.copy(expiresAt = 1), myTron, null) }.reason)
        assertEquals(emptyList<Any>(), asked)
    }

    /** FixedFloat asks what to do with a late deposit instead of sending it back: the order can't be closed before it lands. */
    @Test fun aPaidOrderThatRanOutIsFollowedUntilItsDepositLands() = runBlocking {
        answer = price("BTCLN", "0.0005", "USDTTRC", "23.35"); val q = ff.quote(Rail.Lightning, tron, 50_000)
        answer = order(); val o = ff.create(q, myTron, null).copy(expiresAt = System.currentTimeMillis() - 1000)
        answer = order("EXPIRED")
        assertEquals("nobody paid", Status.EXPIRED, ff.status(o).status)
        assertEquals("on its way", Status.AWAITING, ff.status(o.copy(payin = "abc")).status)
        assertEquals("days later", Status.EXPIRED, ff.status(o.copy(payin = "abc", expiresAt = 1)).status)
        answer = order("EMERGENCY", extra = """"emergency":{"status":["EXPIRED"],"choice":"NONE"}""")
        assertEquals("it landed", Status.EMERGENCY, ff.status(o.copy(payin = "abc")).status)
    }
}
