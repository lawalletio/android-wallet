package io.lawallet.wallet.core

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.convert.CowProvider
import io.lawallet.wallet.core.convert.FeelessService
import io.lawallet.wallet.core.convert.FeelessTransfer
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenKeys
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TxState
import io.lawallet.wallet.core.token.addressOf
import io.lawallet.wallet.testing.FakeFeeless
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.math.BigInteger

/** USDT on Polygon sent by a signature: what is signed, and what each answer of a free service means. */
class FeelessTest {
    private val fake = FakeFeeless()
    private val key = ByteArray(32).also { it[31] = 1 }
    private val me = TokenNetwork.POLYGON.addressOf(key)
    private val to = "0x52908400098527886E0F7030069857D2E4169EE7"
    private val transfer = fake.transfer { a, h -> assertEquals(me, a); TokenKeys.sign(h, key) }

    @After fun tearDown() = fake.close()

    private fun JsonObject.at(vararg path: String): JsonObject = path.fold(this) { o, k -> o.getValue(k).jsonObject }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun recover(sig: String, digest: ByteArray) = sig.drop(2).hexToBytes().let { Secp256k1.ecdsaRecover(it.copyOf(64), digest, it[64] - 27) }

    /** Worked out apart from this code (keccak and the types by hand), from an order the contract took in a simulation. */
    @Test fun signsWhatTheContractsExpect() {
        assertEquals("654f5fcdb58751e5efc9a41b630d2c175698c026fe317d09f56cc5a71ab7d379", FeelessTransfer.transferDigest(to, 5_000_000, BigInteger.valueOf(258), 1_800_000_120, 1_799_999_400).toHex())
        assertEquals("c77ab12eb34c04e89057ea830ea15e74d0cfd47ec64510755e1863d04683cdc2", CowProvider.permitDigest(me, 5_000_000, BigInteger.valueOf(7), 1_800_000_120, "0x000000000022D473030F116dDEE9F6B43aC78BA3").toHex())
    }

    @Test fun handsOverExactlyThisTransfer() = runBlocking {
        val t = transfer.signed(me, to, 5_000_000)
        val auth = t.body.at("paymentPayload", "payload", "permit2Authorization")
        val permit = t.body.at("paymentPayload", "extensions", "eip2612GasSponsoring", "info")
        assertEquals(fake.time + 120, t.until)
        assertEquals(listOf("5000000", t.until.toString(), to), listOf(auth.at("permitted").s("amount"), auth.s("deadline"), auth.at("witness").s("to")))
        // The approval is for the same amount: nothing is left to take afterwards.
        assertEquals(listOf("5000000", "7", t.until.toString()), listOf("amount", "nonce", "deadline").map { permit.s(it) })
        val pub = TokenKeys.publicKey(key)
        assertArrayEquals(pub, recover(t.body.at("paymentPayload", "payload").s("signature"), FeelessTransfer.transferDigest(to, 5_000_000, BigInteger(auth.s("nonce")), t.until, auth.at("witness").s("validAfter").toLong())))
        assertArrayEquals(pub, recover(permit.s("signature"), CowProvider.permitDigest(me, 5_000_000, BigInteger.valueOf(7), t.until, permit.s("spender"))))
    }

    @Test fun onlyTheChainSaysHowItWent() = runBlocking {
        val t = transfer.signed(me, to, 1)
        assertEquals(TxState.PENDING, transfer.status(me, t.ref).state)
        fake.time = t.until + 10
        assertEquals("another node may be behind", TxState.PENDING, transfer.status(me, t.ref).state)
        fake.time = t.until + 31
        assertEquals(TxState.FAILED, transfer.status(me, t.ref).state)
        fake.made = true
        assertEquals(TxState.CONFIRMED, transfer.status(me, t.ref).state)
    }

    @Test fun takesOnlyWhatItCanSend() = runBlocking {
        val s = fake.service()
        assertTrue(s.takes(to, fake.time))
        fake.credits = "exhausted"
        assertFalse(s.takes(to, fake.time))
        fake.credits = "low"; fake.healthy = false
        assertFalse("it lists the network but can't reach it", s.takes(to, fake.time))
        assertTrue("nothing signed was handed over", fake.settled.isEmpty())
    }

    @Test fun anUnclearAnswerIsAskedAgainWithTheSameTransfer() = runBlocking {
        fake.answers += listOf(MockResponse().setResponseCode(502).setBody("gateway"), FakeFeeless.refused("settlement_pending"))
        assertEquals(FakeFeeless.TXID, fake.service().send(transfer.signed(me, to, 1_000_000)))
        assertEquals(3, fake.settled.size)
        assertEquals("never a second transfer", 1, fake.settled.toSet().size)
    }

    @Test fun oneThatRefusesIsLeftAloneForAWhile() = runBlocking {
        fake.answers += FakeFeeless.refused("free_tier_exhausted", 403)
        val s = fake.service()
        assertNull(s.send(transfer.signed(me, to, 1_000_000)))
        assertEquals(1, fake.settled.size)
        assertFalse(s.takes(to, fake.time))
        // Said yes with nothing to show for it: not a transaction.
        fake.answers += FakeFeeless.ok("""{"success":true,"transaction":"0x12"}""")
        val late = FeelessTransfer.Signed("free-1-1", 1, System.currentTimeMillis() - 1, JsonObject(emptyMap()))
        assertNull(fake.service().send(late))
    }

    /** `SWAP_LIVE=1`: a new empty wallet's transfer, only checked, never sent: the one thing wrong with it is the money. */
    @Test fun liveServicesReadTheSignature() = runBlocking {
        assumeTrue(System.getenv("SWAP_LIVE") == "1")
        val http = OkHttpClient()
        val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val from = TokenNetwork.POLYGON.addressOf(fresh)
        val chain = EvmChain(TokenNetwork.POLYGON, TokenNetwork.POLYGON.rpc, http)
        val real = FeelessTransfer(chain::read) { _, h -> TokenKeys.sign(h, fresh) }
        val t = real.signed(from, to, 1_000_000)
        assertEquals(TxState.PENDING, real.status(from, t.ref).state)
        for ((id, base) in listOf("payai" to "https://facilitator.payai.network", "dexter" to "https://x402.dexter.cash")) {
            val takes = FeelessService(id, http, base, credits = id == "payai").takes(to, real.time())
            val said = http.newCall(Request.Builder().url("$base/verify").post(t.body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { it.body.string() }
            println("LIVE $id takes=$takes says=${said.take(160)}")
            if (takes) assertEquals("permit2_insufficient_balance", lenientJson.parseToJsonElement(said).jsonObject.s("invalidReason"))
        }
    }
}
