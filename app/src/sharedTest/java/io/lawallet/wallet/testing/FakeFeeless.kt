package io.lawallet.wallet.testing

import io.lawallet.wallet.core.convert.FeelessService
import io.lawallet.wallet.core.convert.FeelessTransfer
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList

/** Someone who sends USDT on Polygon for free, on localhost, with the contracts it goes through. What it sends moves [FakeTokenChain]. */
class FakeFeeless : AutoCloseable {
    private val server = MockWebServer()
    /** The network's clock, in seconds. */
    @Volatile var time = System.currentTimeMillis() / 1000
    /** False: it says it takes Polygon, but its node is gone. */
    @Volatile var healthy = true
    @Volatile var credits = "available"
    /** Whether a transfer was made: its number is used up. */
    @Volatile var made = false
    private var moves = 0
    /** What /settle was asked, and its next answers; with none left it sends. */
    val settled = CopyOnWriteArrayList<JsonObject>()
    val answers = CopyOnWriteArrayList<MockResponse>()
    /** Runs as an answer goes out. */
    @Volatile var onAnswer: () -> Unit = {}

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/supported" -> ok("""{"kinds":[{"x402Version":2,"scheme":"exact","network":"eip155:137"}],"extensions":["bazaar","eip2612GasSponsoring"]}""")
                "/free-credits" -> ok("""{"status":"$credits"}""")
                "/verify" -> if (healthy) ok("""{"isValid":false,"invalidReason":"invalid_permit2_signature"}""") else MockResponse().setResponseCode(500).setBody("""{"error":"no node"}""")
                "/settle" -> {
                    settled += Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val next = answers.firstOrNull()?.also { answers.removeAt(0) }
                    onAnswer()
                    next ?: ok("""{"success":true,"transaction":"${move(settled.last())}","network":"eip155:137"}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    /** The transfer of [body] made, as the contract would: its transaction. */
    fun move(body: JsonObject): String {
        val terms = body.getValue("paymentRequirements").jsonObject
        val amount = terms.getValue("amount").jsonPrimitive.content.toLong()
        val txid = TXID.dropLast(2) + "%02x".format(0xab + moves++)
        FakeTokenChain.of(TokenNetwork.POLYGON).run {
            usdt -= amount
            txs += TokenTx(txid, -amount, terms.getValue("payTo").jsonPrimitive.content, System.currentTimeMillis())
        }
        made = true
        return txid
    }

    fun service(id: String = "payai") = FeelessService(id, OkHttpClient(), server.url("/").toString().trimEnd('/'), credits = true)
    fun transfer(sign: suspend (String, ByteArray) -> Pair<ByteArray, Int>) = FeelessTransfer(::read, sign)

    @Suppress("RedundantSuspendModifier")
    suspend fun read(contract: String, data: ByteArray): ByteArray {
        val n = when (val f = BigInteger(1, data.copyOf(4)).toString(16)) {
            "f28c97d" -> BigInteger.valueOf(time)
            "7ecebe00" -> BigInteger.valueOf(7)
            // Every number of the word asked about: a test makes one transfer.
            "4fe02b44" -> if (made) BigInteger.ONE.shiftLeft(256) - BigInteger.ONE else BigInteger.ZERO
            else -> error("$contract $f")
        }
        return n.toByteArray().let { b -> ByteArray(32).also { b.takeLast(32).toByteArray().copyInto(it, 32 - minOf(b.size, 32)) } }
    }

    override fun close() = server.shutdown()

    companion object {
        /** The first transfer's. */
        val TXID = "0x" + "ab".repeat(32)
        fun ok(s: String) = MockResponse().setBody(s)
        fun refused(reason: String, code: Int = 200) = MockResponse().setResponseCode(code).setBody("""{"success":false,"errorReason":"$reason","transaction":""}""")
    }
}
