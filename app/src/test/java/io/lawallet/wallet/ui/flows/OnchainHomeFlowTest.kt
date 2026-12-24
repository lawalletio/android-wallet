package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import io.lawallet.wallet.R
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Faucet
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.relaxedJson
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.bitcoindevkit.Address
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Home's Onchain page: its wallets, what's confirming, the fee market and the test coins' faucet. */
class OnchainHomeFlowTest : OnchainFlowTest() {
    private val address = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"
    private val other = "bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g"
    private fun scriptOf(a: String) = Address(a, Chain.MAINNET.bdk).scriptPubkey().toBytes()
    private fun watch(name: String, a: String) = c.onchain.add(OnchainWallet(name = name, watch = WatchKind.ADDRESS, source = a))
    private fun pay(a: String, sats: Long, height: Int = 0) = RawTx(2, listOf(RawTx.In("%02x".format(server.txs.size + 1).repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(sats, scriptOf(a))), 0)
        .also { server.txs[it.txid] = it; server.heights[it.txid] = height }
    private fun open(deck: Boolean = false) {
        if (deck) c.flow.revealOnchain = true
        HomePager.show(PayNetwork.ONCHAIN.page)
        c.onchain.setElectrum(Chain.MAINNET, server.url)
        c.onchainWallets.start()
        launch()
        waitForTag("home-onchain")
    }

    /** What the app asked of sites other than the instance, answered here: a null answer is a site that can't be reached. */
    private val asked = CopyOnWriteArrayList<Pair<Request, String>>()
    @Volatile private var web: (Request) -> Pair<Int, String>? = { null }
    private fun withWeb() {
        val http = TestContainer.localOnlyHttp().newBuilder().apply {
            interceptors().add(0) { chain ->
                val req = chain.request()
                if (req.url.host == "127.0.0.1" || req.url.host == "localhost") return@add chain.proceed(req)
                asked += req to Buffer().also { req.body?.writeTo(it) }.readUtf8()
                val (code, body) = web(req) ?: throw java.io.IOException("unreachable")
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody("application/json".toMediaType())).build()
            }
        }.build()
        c = TestContainer.create(context, instance, http = http)
    }

    // ---------- the wallets ----------

    @Test fun theDeckHoldsEveryWalletAndTheOneInUse() {
        pay(address, 40_000); pay(other, 2_500)
        val a = watch("Savings", address)
        val b = watch("Spending", other)
        open(deck = true)
        waitUntil { c.onchainWallets.state(a.id)?.balance?.total == 40_000L && c.onchainWallets.state(b.id)?.balance?.total == 2_500L }
        waitForTag("onchain-wallet-Savings")
        waitForTag("home-wallets-total")
        tag("onchain-wallet-Savings").assertIsSelected()
        tag("onchain-wallet-Spending").performClick()
        waitUntil { c.onchain.wallets.value.single { it.isPrimary }.id == b.id }
        tag("onchain-wallet-Spending").assertIsSelected()
        assertTrue(tagged("onchain-wallets"))
        // The one in use opens its page.
        tag("onchain-wallet-Spending").performClick()
        waitForTag("onchain-detail-receive")
        waitForText("2,500")
    }

    @Test fun aWalletIsRenamedAndRemovedFromItsMenu() {
        val keep = watch("Savings", address)
        val gone = watch("Spending", other)
        open(deck = true)
        fun menu(name: String, action: String) {
            waitForTag("onchain-wallet-$name")
            tag("onchain-wallet-$name").performTouchInput { longClick() }
            waitForTag("onchain-menu-$action")
            assertFalse(tagged("onchain-menu-backup")) // only watched: there's no phrase
            tag("onchain-menu-$action").performClick()
            waitUntil { !tagged("onchain-wallet-menu") }
        }
        menu("Spending", "rename")
        waitForTag("prompt-field")
        tag("prompt-field").performTextReplacement("Cold")
        press("prompt-save")
        menu("Cold", "remove")
        waitForRes(R.string.onchain_remove_watch)
        assertEquals(2, c.onchain.wallets.value.size)
        press("onchain-remove-confirm")
        waitUntil { c.onchain.wallets.value.map { it.id } == listOf(keep.id) }
        waitUntil { !tagged("onchain-wallet-Cold") && c.onchainWallets.state(gone.id) == null }
        assertTrue(tagged("onchain-wallet-Savings"))
    }

    @Test fun withoutWalletsBothWaysInAreOffered() {
        open()
        waitForTag("onchain-cta-create")
        waitForRes(R.string.onchain_activity_noWallet)
        press("onchain-cta-import")
        waitForTag("onchain-import-field")
        back()
        waitForTag("onchain-cta-create")
        press("onchain-cta-create")
        waitForTag("onchain-create")
    }

    // ---------- its activity ----------

    @Test fun aPaymentIsSettledOnlySixBlocksDeep() {
        server.tip = 800_100
        val old = pay(address, 70_000, 800_000)
        val young = pay(address, 5_000, 800_098)
        val mempool = pay(address, 900)
        val w = watch("Savings", address)
        open()
        waitUntil { c.onchainWallets.state(w.id)?.txs?.size == 3 && c.onchainWallets.tip(Chain.MAINNET).value == 800_100 }
        waitForRes(R.string.onchain_confirming)
        waitForText(str(R.string.onchain_confirmations_of, 3, 6))
        waitForText("+5,000"); waitForText("+900")
        assertEquals(2, rule.onAllNodes(hasTestTag("onchain-pending-row"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(setOf(old.txid, young.txid), c.onchainWallets.state(w.id)!!.txs.filterNot { it.pending }.map { it.txid }.toSet())
        assertEquals(mempool.txid, c.onchainWallets.state(w.id)!!.txs.single { it.pending }.txid)
        // Each opens its own.
        rule.onAllNodes(hasText(str(R.string.onchain_confirmations_of, 3, 6)), useUnmergedTree = true).onFirst().performClick()
        waitUntil { !tagged("home-onchain") }
        waitForText("5,000", substring = true)
    }

    // ---------- the fee market ----------

    private val fees = """{"fastestFee":21.5,"halfHourFee":9.25,"hourFee":3.5,"economyFee":0.75,"minimumFee":0.1}"""

    @Test fun theFeeMarketSaysWhatAPaymentCosts() {
        c.prefs.ratesJson = """{"USD":100000.0}""" // read when the app starts
        withWeb()
        web = { r ->
            when (r.url.encodedPath) {
                "/api/v1/fees/precise" -> 200 to fees
                "/api/mempool" -> 200 to """{"count":51114,"vsize":27428495}"""
                "/api/blocks/tip/height" -> 200 to "978575"
                else -> null
            }
        }
        watch("Savings", address)
        open()
        waitForTag("onchain-market-badge")
        waitForText(str(R.string.onchain_fee_rate, "21.50"))
        press("onchain-market-badge")
        waitForTagText("onchain-market-rate", str(R.string.onchain_fee_rate, "21.50"))
        waitForRes(R.string.onchain_market_high)
        for (rate in listOf("9.25", "3.50", "0.750", "0.100")) assertTrue(rate, textShown(str(R.string.onchain_fee_rate, rate)))
        assertTrue(textShown("51,114") && textShown("978,575"))
        assertTrue(textShown("27.43", substring = true) && textShown("28", substring = true)) // 27.43 MvB: 28 blocks
        // In dollars: 21.5 sat/vB × 141 vB = 3,032 sats.
        rule.runOnIdle { c.prefs.setCurrencies(c.prefs.currencies.value.copy(active = listOf("SAT", "USD"), selected = "USD")) }
        waitForText(str(R.string.onchain_market_perTx, "3.03 USD"))
        waitForTagText("onchain-market-cost", str(R.string.onchain_market_perTxLong, "3.03 USD"))
        assertEquals("3.03", Currencies.formatFine(21.5 * 141, "USD", mapOf("USD" to 100_000.0)))
    }

    // Rates that couldn't be read are never made up; what's only extra may be missing.
    @Test fun aFeeMarketThatCannotBeReadShowsNoRate() {
        withWeb()
        web = { r -> if (r.url.encodedPath == "/api/v1/fees/precise") 503 to "" else null }
        watch("Savings", address)
        open()
        waitUntil { asked.any { it.first.url.encodedPath == "/api/v1/fees/precise" } }
        settle()
        assertFalse(tagged("onchain-market-badge"))
        web = { r -> if (r.url.encodedPath == "/api/v1/fees/precise") 200 to fees else null }
        c.scope.launch { c.onchainWallets.refreshMarket(Chain.MAINNET) }
        waitForTag("onchain-market-badge")
        press("onchain-market-badge")
        waitForTag("onchain-market-rate")
        assertFalse(textShown(str(R.string.onchain_market_mempool)) || textShown(str(R.string.onchain_market_tip)))
    }

    // ---------- the faucet ----------

    @Test fun theFaucetsRefusalIsShownAndItCanBeAskedAgain() {
        withWeb()
        c.onchain.setElectrum(Chain.SHRINCSNET, server.url)
        val w = c.onchain.add(c.onchainWallets.quantumFromPhrase("Quantum", ("abandon ".repeat(11) + "about").split(" "), null, fresh = true, io.lawallet.wallet.core.btc.P2mr.Kind.HASHCOVER).copy(backedUp = true))
        assertEquals(ScriptType.P2MR, w.script)
        web = { r -> if (r.url.encodedPath == "/api/challenge") 200 to """{"challenge":"abc.1.2","bits":8}""" else 429 to """{"error":"One claim every 15 minutes"}""" }
        open()
        waitForTag("onchain-faucet", 20_000)
        press("onchain-faucet")
        toast(str(R.string.onchain_faucet_failed) + " One claim every 15 minutes")
        waitForEnabled("onchain-faucet")
        web = { r -> if (r.url.encodedPath == "/api/challenge") 200 to """{"challenge":"abc.3.4","bits":8}""" else 200 to """{"txid":"${"ab".repeat(32)}"}""" }
        press("onchain-faucet")
        waitUntil { !tagged("onchain-faucet") }
        val claim = relaxedJson.parseToJsonElement(asked.last { it.first.url.encodedPath == "/api/claim" }.second).jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(w.address, claim["address"])
        assertEquals("abc.3.4", claim["challenge"])
        assertTrue(Faucet.leadingZeroBits(sha256("abc.3.4:${claim["nonce"]}".toByteArray())) >= 8)
        assertNull(c.onchainWallets.state(w.id)?.txs?.firstOrNull())
    }
}
