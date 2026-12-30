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
import io.lawallet.wallet.core.token.EvmAddress
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.addressOf
import io.lawallet.wallet.testing.FakeInstance
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest

/** Small Lightning to USDT on Polygon swaps, against answers as Satora's API gave them on 2026-12-29: above all, when the secret may leave the phone. */
class SatoraProviderTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val polygon = Rail.usdt(TokenNetwork.POLYGON)
    private val mine = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf"
    private val swapId = "50ceaeff-28b5-4041-97cb-8059084e6ce8"
    private val now = System.currentTimeMillis()

    // What Satora answers; tests bend one thing at a time.
    private var state = "pending"
    private var invoiceHash: ByteArray? = null
    private var htlc = "0x6C38bF44A327bf36BfbeFcedc514c0FB3Fec6748"
    private var target = "477949"
    private var least = "474100"
    private var until = now / 1000 + 3600
    private var locked = true
    private var opened: JsonObject? = null
    private var claimed: JsonObject? = null
    private val reads = mutableListOf<Pair<String, String>>()
    private var headers: RecordedRequest? = null

    private val cow = CowProvider(http, "http://localhost:1", read = { _, _ -> ByteArray(32) }) { _, _ -> error("signs nothing") }
    private val satora get() = SatoraProvider(http, cow, server.url("/").toString().trimEnd('/'), { now }) { to, data ->
        reads += to to data.toHex()
        ByteArray(31) + (if (locked) 1 else 0).toByte()
    }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                fun body() = lenientJson.parseToJsonElement(request.body.readUtf8()).jsonObject
                return MockResponse().setBody(
                    when {
                        path == "/quote" -> {
                            val (sats, micro) = request.requestUrl!!.let { u -> u.queryParameter("source_amount")?.let { it to "477949" } ?: ("2089" to u.queryParameter("target_amount")!!) }
                            """{"exchange_rate":"48237.80","network_fee":4,"gasless_network_fee":0,"protocol_fee":5,"protocol_fee_rate":0.005,"min_amount":356,"max_amount":10000000,"source_amount":"$sats","target_amount":"482378","net_source_amount":"$sats","net_target_amount":"$micro"}"""
                        }
                        path == "/swap/lightning/evm" -> { headers = request; opened = body(); order() }
                        path.endsWith("/redeem-and-swap-calldata") -> """{"gasless_fee_sats":0,"min_amount_out":"$least","calls_hash":"0x${"ab".repeat(32)}","dex_calldata":{"to":"0x1111111254EEB25477B68fb85Ed929f73A960582","data":"0x12aa3caf","value":"0"}}"""
                        path.endsWith("/claim-gasless") -> { claimed = body(); """{"id":"$swapId","status":"client_redeeming","tx_hash":"0x${"cd".repeat(32)}","message":"ok"}""" }
                        else -> order()
                    },
                )
            }
        }
        server.start()
    }
    @After fun tearDown() = server.shutdown()

    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun order(): String {
        val hash = opened!!.s("hash_lock").removePrefix("0x").hexToBytes()
        return """{"id":"$swapId","status":"$state","fee_sats":9,"hash_lock":"0x${hash.toHex()}","bolt11_invoice":"${FakeInstance.invoice(1000, hash = invoiceHash ?: hash)}","invoice_expires_at":${now / 1000 + 5400},
            "evm_claim_txid":${if (state == "client_redeemed") "\"0x${"cd".repeat(32)}\"" else "null"},"evm_chain_id":137,"client_evm_address":"${opened!!.s("claiming_address")}","evm_htlc_address":"$htlc","evm_htlc_version":7,"evm_htlc_kind":"erc20",
            "evm_coordinator_address":"0xb79118233552d4b7eD5c8D2d1E2BbA7e8eecb71f","server_evm_address":"0x5ce278AAec6d9fa67bFcaF98512fE5175dFEebac","evm_refund_locktime":$until,
            "wbtc_address":"0x1BFD67037B42Cf73acF2047067bd4F2C47D9BfD6","evm_expected_sats":"991","target_amount":"$target","source_amount":"1000"}"""
    }
    private fun reason(block: suspend () -> Any?) = try { runBlocking { block() }; throw AssertionError("not refused") } catch (e: ConvertException) { e.reason }
    /** An order as the repository keeps it: with where it lands. */
    private fun open(): ConvertOrder = runBlocking { satora.create(satora.quote(Rail.Lightning, polygon, 1000), mine, null) }.copy(payout = mine)

    @Test fun pricesAThousandSats() = runBlocking {
        val q = satora.quote(Rail.Lightning, polygon, 1000)
        assertEquals(listOf(1000L, 477_949L, 9L), listOf(q.send, q.receive, q.providerFee))
        assertEquals(Trust.ATOMIC to false, q.trust to q.fixed)
        assertEquals("a payout asked for exactly", 2089L to 1_000_000L, satora.quote(Rail.Lightning, polygon, 1_000_000, receiving = true).let { it.send to it.receive })
        assertEquals(Reason.TOO_SMALL, reason { satora.quote(Rail.Lightning, polygon, 355) }) // it has a price for it, and refuses the order
        listOf(Rail.Lightning to Rail.usdt(TokenNetwork.TRON), Rail.Onchain to polygon, polygon to Rail.Lightning, Rail.Lightning to Rail.gas(TokenNetwork.TRON))
            .forEach { (f, t) -> assertEquals(Reason.UNAVAILABLE, reason { satora.quote(f, t, 1000) }) }
    }

    @Test fun theInvoiceIsLockedToThePhonesOwnSecret() {
        val o = open()
        val (secret, key) = o.token!!.split(":").map { it.hexToBytes() }
        assertEquals("0x" + MessageDigest.getInstance("SHA-256").digest(secret).toHex(), opened!!.s("hash_lock"))
        assertEquals(TokenNetwork.POLYGON.addressOf(key), opened!!.s("claiming_address"))
        assertEquals(listOf(mine, "1000"), listOf(opened!!.s("target_address"), opened!!.s("amount_in")))
        assertFalse("the secret stays here", opened.toString().contains(secret.toHex()) || opened.toString().contains(key.toHex()))
        assertTrue("paid soon, with the rest of the hour to claim it", o.expiresAt <= now + 10 * 60_000)
        assertEquals("1", headers!!.getHeader("x-satora-lightning-version"))
        // Anything that could take the payment without paying out is refused before it's paid.
        invoiceHash = ByteArray(32) { 7 }
        assertEquals(Reason.MISMATCH, reason { open() })
        invoiceHash = null
        htlc = "0x000000000000000000000000000000000000dEaD"
        assertEquals(Reason.MISMATCH, reason { open() })
        htlc = "0x6C38bF44A327bf36BfbeFcedc514c0FB3Fec6748"
        target = "470000"
        assertEquals(Reason.EXPIRED, reason { open() })
    }

    @Test fun claimsOnlyWhatTheChainShows() {
        val o = open()
        val (secret, key) = o.token!!.split(":").map { it.hexToBytes() }
        assertEquals(Status.AWAITING, runBlocking { satora.status(o) }.status)
        state = "client_funded"
        assertEquals(Status.EXCHANGING, runBlocking { satora.status(o) }.status)
        state = "server_funded"
        // Said to be locked, and it isn't.
        locked = false
        assertEquals(Reason.UNAVAILABLE, reason { satora.status(o) })
        locked = true
        // Far less than agreed; then no time left to be sure of it.
        least = "450000"
        assertEquals(Reason.MISMATCH, reason { satora.status(o) })
        least = "474100"
        until = now / 1000 + 240
        assertEquals(Reason.EXPIRED, reason { satora.status(o) })
        until = now / 1000 + 3600
        assertEquals("the secret never left", null, claimed)

        val done = runBlocking { satora.status(o) }
        assertEquals(Status.SENDING to "0x" + "cd".repeat(32), done.status to done.payoutTx)
        // Asked of the known contract about this very lock: its hash, amount, coin, maker, taker and end.
        val claimer = EvmAddress.decode(TokenNetwork.POLYGON.addressOf(key))!!.toHex()
        val (to, data) = reads.last()
        assertEquals(htlc, to)
        assertEquals("160c723c" + MessageDigest.getInstance("SHA-256").digest(secret).toHex() + "3df".padStart(64, '0') + "1bfd67037b42cf73acf2047067bd4f2c47d9bfd6".padStart(64, '0') +
            "5ce278aaec6d9fa67bfcaf98512fe5175dfeebac".padStart(64, '0') + claimer.padStart(64, '0') + until.toString(16).padStart(64, '0'), data)
        // Signed by the key the lock pays, for the wallet's own address.
        val c = claimed!!
        assertEquals(listOf("0x" + secret.toHex(), mine), listOf(c.s("secret"), c.s("destination")))
        val digest = SatoraProvider.claimDigest(secret, BigInteger.valueOf(991), EvmAddress.decode("0x5ce278AAec6d9fa67bFcaF98512fE5175dFEebac")!!, until, mine, BigInteger("474100"), ByteArray(32) { 0xab.toByte() })
        assertArrayEquals(TokenKeys.publicKey(key), Secp256k1.ecdsaRecover((c.s("r").drop(2) + c.s("s").drop(2)).hexToBytes(), digest, c.s("v").toInt() - 27))
        assertTrue(c.containsKey("dex_calldata"))

        state = "client_redeemed"
        assertEquals(Status.DONE, runBlocking { satora.status(o) }.status)
        state = "client_funded_server_refunded"
        assertEquals("unclaimed, the held payment goes back", Status.REFUNDED, runBlocking { satora.status(o) }.status)
    }

    /** What the contract on Polygon answered to DOMAIN_SEPARATOR() on 2026-12-29. */
    @Test fun signsForTheContractOnPolygon() = assertEquals("4dd8d7e49a82f9d27081669d46c3bc9bc3efc3e9994349ab0bd614a15565fcfb", SatoraProvider.domain.toHex())

    /** `SWAP_LIVE=1`: today's price, and an order that is never paid. */
    @Test fun livePriceForAThousandSats() = runBlocking {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val live = SatoraProvider(http, cow) { to, data -> EvmChain(TokenNetwork.POLYGON, TokenNetwork.POLYGON.rpc, http).read(to, data) }
        for (sats in listOf(1_000L, 10_000L)) println("LIVE satora $sats sats -> ${live.quote(Rail.Lightning, polygon, sats).receive}")
        val o = live.create(live.quote(Rail.Lightning, polygon, 1_000), TokenNetwork.POLYGON.addressOf(ByteArray(32) { 9 }), null)
        assertEquals(1_000L to Status.AWAITING, o.depositAmount to live.status(o).status)
        // Nobody paid, so the chain shows no such lock.
        assertEquals(32, EvmChain(TokenNetwork.POLYGON, TokenNetwork.POLYGON.rpc, http).read("0x6C38bF44A327bf36BfbeFcedc514c0FB3Fec6748", "160c723c".hexToBytes() + ByteArray(192)).size)
    }
}
