package io.lawallet.wallet.core

import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.LOST_MS
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.nativeToSats
import io.lawallet.wallet.core.token.formatGasPrice
import io.lawallet.wallet.core.token.TronAddress
import io.lawallet.wallet.core.token.TronChain
import io.lawallet.wallet.core.token.TxState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList

class TokenChainsTest {
    private val server = MockWebServer().apply { start() }
    private val http = OkHttpClient()
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    @After fun stop() = server.shutdown()

    /** Answers a broadcast (the node got it: it's in [requests]) instead of the route. */
    private var broadcastAnswer: MockResponse? = null

    private fun serve(route: (path: String, body: String) -> String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                val body = request.body.readUtf8()
                requests += path to body
                if ("broadcasthex" in path || "eth_sendRawTransaction" in body) broadcastAnswer?.let { return it.clone() }
                return MockResponse().setBody(route(path, body))
            }
        }
    }

    private val tronKey = "da146374a75310b9666e834ee4ad0866d6f4035967bfc76217c5a495fff9f0d0".hexToBytes()
    private val tronMe = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY"
    private val tronOther = TronAddress.fromPub(TokenKeys.publicKey(ByteArray(31) + byteArrayOf(7)))

    private fun tron() = TronChain(TokenNetwork.TRON, server.url("/").toString(), "k", http)

    private fun tronNode(energy: Long = 65_000, energyLimit: Long = 0, broadcast: String = """{"result":true}""") = serve { path, _ ->
        when {
            path.startsWith("/wallet/getaccountresource") -> """{"freeNetLimit":600,"freeNetUsed":600,"EnergyLimit":$energyLimit}"""
            path.startsWith("/wallet/getaccount") -> """{"balance":23500000}"""
            path.startsWith("/wallet/triggerconstantcontract") -> """{"constant_result":["${"0".repeat(56)}00bebc20"],"energy_used":$energy}"""
            path.startsWith("/wallet/getchainparameters") -> """{"chainParameter":[{"key":"getEnergyFee","value":100},{"key":"getTransactionFee","value":1000}]}"""
            path.startsWith("/wallet/getnowblock") -> """{"blockID":"0000000003b5bb3e1f5fd1e9a8d3e7c1f6bfb6c49e0e1a40f5d1b7c0d5d0a9b1","block_header":{"raw_data":{"number":62241598,"timestamp":1700000000000}}}"""
            path.startsWith("/wallet/broadcasthex") -> broadcast
            path.startsWith("/wallet/gettransactioninfobyid") -> """{"id":"x","blockNumber":1,"fee":6850000,"receipt":{"result":"OUT_OF_ENERGY"}}"""
            path.startsWith("/v1/accounts/") && !path.contains("trc20") -> {
                fun tx(id: String, type: String, to: String, ret: String = "SUCCESS") =
                    """{"txID":"$id","block_timestamp":1700000300000,"ret":[{"contractRet":"$ret"}],"raw_data":{"contract":[{"type":"$type","parameter":{"value":{"amount":25000000,"owner_address":"${TronAddress.decode(tronOther)!!.toHex()}","to_address":"${TronAddress.decode(to)!!.toHex()}"}}}]}}"""
                """{"data":[${tx("t1", "TransferContract", tronMe)},${tx("t2", "TransferContract", tronOther)},${tx("t3", "TransferContract", tronMe, "REVERT")},${tx("t4", "TriggerSmartContract", tronMe)}]}"""
            }
            path.startsWith("/v1/accounts/") -> """{"data":[
                {"transaction_id":"a1","block_timestamp":1700000000000,"from":"$tronOther","to":"$tronMe","type":"Transfer","value":"12500000"},
                {"transaction_id":"a2","block_timestamp":1700000100000,"from":"$tronMe","to":"$tronOther","type":"Transfer","value":"2000000"},
                {"transaction_id":"a3","block_timestamp":1700000200000,"from":"$tronMe","to":"$tronOther","type":"Approval","value":"1"}]}"""
            else -> "{}"
        }
    }

    /** Every network can be paid by `user@domain`: its UMA layer is lowercase, its own, and maps back to it. */
    @Test fun everyNetworkMapsToItsOwnUmaLayer() {
        val layers = TokenNetwork.entries.mapNotNull { it.umaLayer }
        assertEquals(layers.distinct(), layers)
        TokenNetwork.entries.forEach { n ->
            val layer = n.umaLayer ?: return@forEach
            assertEquals(layer.lowercase(), layer)
            assertEquals(n, TokenNetwork.ofUmaLayer(layer.uppercase()))
        }
        assertEquals(TokenNetwork.TRON, TokenNetwork.ofUmaLayer("tron"))
        assertEquals(TokenNetwork.POLYGON, TokenNetwork.ofUmaLayer("polygon"))
        assertEquals(null, TokenNetwork.ofUmaLayer("spark"))
    }

    @Test fun tronBalancesAndFees() = runBlocking {
        tronNode()
        val b = tron().balances(tronMe)
        assertEquals(12_500_000L, b.usdt)
        assertEquals(BigInteger.valueOf(23_500_000), b.native)
        // 65k energy × 100 sun + 350 bytes × 1000 sun = 6.85 TRX.
        val model = tron().feeModel(tronMe)
        assertEquals(BigInteger.valueOf(6_850_000), model.perTransfer)
        assertEquals(3, model.transfersLeft(b.native))
        assertEquals("100 sun/energy", TokenNetwork.TRON.formatGasPrice(model.price))
        assertTrue(requests.all { (p, _) -> p.isNotEmpty() })
    }

    @Test fun tronQuoteToANewHolderCostsMore() = runBlocking {
        tronNode(energy = 130_000)
        val q = tron().quote(tronMe, tronOther, 1_000_000)
        assertEquals(BigInteger.valueOf(13_000_000 + 350_000), q.fee)
        assertTrue(q.enough)
        assertEquals(13_000_000L * 3 / 2 + 1_000_000, q.limit)
    }

    @Test fun tronQuoteCountsStakedEnergy() = runBlocking {
        tronNode(energy = 65_000, energyLimit = 70_000)
        assertEquals(BigInteger.valueOf(350_000), tron().quote(tronMe, tronOther, 1).fee)
        assertEquals(1, tron().feeModel(tronMe).free)
    }

    @Test fun tronRefusesBadSends() = runBlocking {
        tronNode()
        for ((to, amount, reason) in listOf(Triple("Tnope", 1L, TokenException.Reason.BAD_ADDRESS), Triple(tronMe, 1L, TokenException.Reason.SELF),
            Triple(tronOther, 99_000_000L, TokenException.Reason.NO_USDT))) {
            try { tron().quote(tronMe, to, amount); fail() } catch (e: TokenException) { assertEquals(reason, e.reason) }
        }
    }

    @Test fun tronSendsALocallyBuiltTransaction() = runBlocking {
        tronNode()
        val q = tron().quote(tronMe, tronOther, 1_000_000)
        val txid = tron().send(tronKey, q)
        val sent = requests.last { it.first.startsWith("/wallet/broadcasthex") }.second
        val hex = Json.parseToJsonElement(sent).jsonObject["transaction"]!!.jsonPrimitive.content
        // The recipient and amount are in the bytes we signed.
        assertTrue(hex.contains(TronAddress.decode(tronOther)!!.copyOfRange(1, 21).toHex()))
        assertTrue(hex.contains("00000000000000000000000000000000000000000000000000000000000f4240"))
        assertEquals(64, txid.length)
    }

    @Test fun tronBroadcastRejection() = runBlocking {
        tronNode(broadcast = """{"result":false,"code":"CONTRACT_VALIDATE_ERROR","message":"${"balance is not sufficient".toByteArray().toHex()}"}""")
        try { tron().send(tronKey, tron().quote(tronMe, tronOther, 1)); fail() } catch (e: TokenException) {
            assertEquals(TokenException.Reason.NO_FEE, e.reason)
            assertEquals("balance is not sufficient", e.message)
        }
    }

    @Test fun tronStatusAndHistory() = runBlocking {
        tronNode()
        val s = tron().status("x")
        assertEquals(TxState.FAILED, s.state)
        assertEquals(BigInteger.valueOf(6_850_000), s.fee)
        val h = tron().history(tronMe, null).txs
        assertEquals(listOf(12_500_000L, -2_000_000L, 0L), h.map { it.amount })
        assertEquals(tronOther, h[0].counterpart)
        // Only the TRX that reached us and went through: a fee top-up.
        val topUp = h.single { it.topUp }
        assertEquals("t1" to "25000000", topUp.txid to topUp.native)
        assertEquals(tronOther, topUp.counterpart)
        assertTrue(topUp.incoming)
        assertTrue(requests.any { it.first.contains("contract_address=${TokenNetwork.POLYGON.contract}") || it.first.contains("contract_address=${TokenNetwork.TRON.contract}") })
    }

    // ---- Polygon -------------------------------------------------------------------------------------------------

    private val evmKey = TokenKeys.derive(("abandon ".repeat(11) + "about").split(" "), null, TokenNetwork.POLYGON)
    private val evmMe = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
    private val evmOther = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed"
    private fun pad(a: String) = "0x" + "0".repeat(24) + a.removePrefix("0x").lowercase()

    private fun evm() = EvmChain(TokenNetwork.POLYGON, server.url("/").toString(), http)

    private fun evmNode(receipt: String = """{"status":"0x1","gasUsed":"0xb000","effectiveGasPrice":"0x174876e800"}""", tip: Long = 1_000) = serve { _, body ->
        val req = Json.parseToJsonElement(body).jsonObject
        val method = req["method"]!!.jsonPrimitive.content
        val params = req["params"]!!.jsonArray
        val result = when (method) {
            "eth_call" -> "\"0x${"0".repeat(56)}00bebc20\""
            "eth_getBalance" -> "\"0x16345785d8a0000\"" // 0.1 POL
            "eth_getBlockByNumber" -> """{"baseFeePerGas":"0x${(35_000_000_000L).toString(16)}","timestamp":"0x6553f100"}"""
            "eth_maxPriorityFeePerGas" -> "\"0x${tip.toString(16)}\""
            "eth_estimateGas" -> "\"0xc350\"" // 50k
            "eth_getTransactionCount" -> "\"0x7\""
            "eth_sendRawTransaction" -> "\"0xabc\""
            "eth_getTransactionReceipt" -> receipt
            "eth_blockNumber" -> "\"0x${(10_000L).toString(16)}\""
            "eth_getLogs" -> {
                val topics = params[0].jsonObject["topics"]!!.jsonArray
                val incoming = topics.size == 3
                val from = params[0].jsonObject["fromBlock"]!!.jsonPrimitive.content
                if (from != "0x${(10_000L - 0).toString(16)}" && from != "0x2328") "[]"
                else if (incoming) """[{"transactionHash":"0xin","logIndex":"0x0","blockNumber":"0x2710","topics":["t","${pad(evmOther)}","${pad(evmMe)}"],"data":"0x${"0".repeat(56)}00bebc20"}]"""
                else """[{"transactionHash":"0xout","logIndex":"0x1","blockNumber":"0x2710","topics":["t","${pad(evmMe)}","${pad(evmOther)}"],"data":"0x${"0".repeat(58)}0f4240"}]"""
            }
            else -> "null"
        }
        """{"jsonrpc":"2.0","id":${req["id"]},"result":$result}"""
    }

    @Test fun polygonBalancesAndFees() = runBlocking {
        evmNode()
        val b = evm().balances(evmMe)
        assertEquals(12_500_000L, b.usdt)
        assertEquals(BigInteger("100000000000000000"), b.native)
        // The tip never goes under Polygon's 30 gwei floor: 65k × (2 × 35 + 30) gwei = 0.0065 POL.
        val model = evm().feeModel(evmMe)
        assertEquals(BigInteger.valueOf(65_000L * 100_000_000_000L), model.perTransfer)
        assertEquals(15, model.transfersLeft(b.native))
        assertEquals("100 gwei", TokenNetwork.POLYGON.formatGasPrice(model.price))
    }

    @Test fun polygonQuoteAndSend() = runBlocking {
        evmNode()
        val q = evm().quote(evmMe, evmOther, 1_000_000)
        assertEquals(60_000L, q.gas)
        assertEquals(BigInteger.valueOf(60_000L * 100_000_000_000L), q.fee)
        assertTrue(q.enough)
        val txid = evm().send(evmKey, q)
        assertTrue(txid.startsWith("0x") && txid.length == 66)
        val raw = requests.map { Json.parseToJsonElement(it.second).jsonObject }.last { it["method"]!!.jsonPrimitive.content == "eth_sendRawTransaction" }
        assertTrue(raw["params"]!!.jsonArray[0].jsonPrimitive.content.startsWith("0x02"))
    }

    @Test fun polygonNotEnoughFee() = runBlocking {
        evmNode(tip = 1_000_000_000_000_000) // absurd tip → fee above the 0.1 POL balance
        val q = evm().quote(evmMe, evmOther, 1)
        assertFalse(q.enough)
        assertTrue(q.missing.signum() > 0)
    }

    @Test fun polygonStatusAndHistory() = runBlocking {
        evmNode()
        assertEquals(TxState.CONFIRMED, evm().status("0x1").state)
        evmNode(receipt = "null")
        assertEquals(TxState.PENDING, evm().status("0x1").state)
        evmNode()
        val h = evm().history(evmMe, null)
        assertEquals(10_001L, h.next)
        assertEquals(setOf(12_500_000L, -1_000_000L), h.txs.map { it.amount }.toSet())
        assertEquals(evmOther, h.txs.first { it.incoming }.counterpart)
        assertEquals(EvmAddress.checksum(evmOther.substring(2)), h.txs.first { !it.incoming }.counterpart)
        assertEquals(0x6553f100L * 1000, h.txs[0].time)
    }

    @Test fun feeCoinPricesAndTheirValue() = runBlocking {
        serve { path, _ -> if (path.startsWith("/api/v3/simple/price")) """{"tron":{"usd":0.290548},"polygon-ecosystem-token":{"usd":0.074251}}""" else "{}" }
        val usd = io.lawallet.wallet.core.token.nativeUsd(http, server.url("/").toString().trimEnd('/'))
        assertEquals(0.290548, usd.getValue(TokenNetwork.TRON), 0.0)
        assertEquals(0.074251, usd.getValue(TokenNetwork.POLYGON), 0.0)
        // 6.85 TRX at $0.29 is $1.99; at $100k/BTC that's 1,990 sats.
        val sats = TokenNetwork.TRON.nativeToSats(BigInteger.valueOf(6_850_000), 0.29, mapOf("USD" to 100_000.0))!!
        assertEquals(1_986.5, sats, 0.01)
        assertEquals(null, TokenNetwork.TRON.nativeToSats(BigInteger.ONE, null, mapOf("USD" to 1.0)))
    }

    /** A server error, a proxy's page, a bare string, and a connection that drops: none of them is a no. */
    private val noAnswers = listOf(
        MockResponse().setResponseCode(503), MockResponse().setBody("<html>busy</html>"), MockResponse().setBody("\"ok\""),
        MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST),
    )

    // regression: adee36d fix(usdt): keep a transfer whose broadcast got no answer as pending instead of failed
    // The node may have taken it: reported as failed, a second try paid twice.
    @Test fun regression_adee36d_aBroadcastWithoutAnAnswerIsNotAFailure() = runBlocking {
        tronNode()
        val tron = listOf(tron().quote(tronMe, tronOther, 1_000_000), tron().quoteNative(tronMe, tronOther, BigInteger.valueOf(1_000_000)))
        for (answer in noAnswers + MockResponse().setBody("{}") + MockResponse().setBody("""{"code":"DUP_TRANSACTION_ERROR"}""")) {
            broadcastAnswer = answer
            for (q in tron) assertEquals(64, tron().send(tronKey, q).length)
        }
        broadcastAnswer = null
        evmNode()
        val evm = listOf(evm().quote(evmMe, evmOther, 1_000_000), evm().quoteNative(evmMe, evmOther, BigInteger.TEN))
        for (answer in noAnswers) {
            broadcastAnswer = answer
            for (q in evm) assertEquals(66, evm().send(evmKey, q).length)
        }
    }

    // The other side of adee36d: a clear no is still an error, and nothing was sent.
    @Test fun aRefusedBroadcastIsAnError() = runBlocking {
        tronNode()
        val t = tron().quote(tronMe, tronOther, 1_000_000)
        for (answer in listOf(MockResponse().setBody("""{"code":"SIGERROR"}"""), MockResponse().setResponseCode(403))) {
            broadcastAnswer = answer
            assertTrue(runCatching { tron().send(tronKey, t) }.exceptionOrNull() is TokenException)
        }
        broadcastAnswer = null
        evmNode()
        val e = evm().quote(evmMe, evmOther, 1_000_000)
        broadcastAnswer = MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"error":{"code":-32000,"message":"nonce too low"}}""")
        assertEquals("nonce too low", runCatching { evm().send(evmKey, e) }.exceptionOrNull()?.message)
    }

    @Test fun aTransferIsLostOnceItCannotLandAnymore() = runBlocking {
        val head = 1_700_000_000_000 // tronNode's latest block
        tronNode()
        assertFalse("in a block", tron().lost("x", head - 2 * LOST_MS))
        serve { path, _ -> if (path.startsWith("/wallet/getnowblock")) """{"block_header":{"raw_data":{"timestamp":$head}}}""" else "{}" }
        assertTrue(tron().lost("x", head - 2 * LOST_MS))
        assertFalse("the node is behind", tron().lost("x", head))
        evmNode()
        assertTrue(evm().lost("0x1", 0)) // the node knows no transaction
    }
}
