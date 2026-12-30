package io.lawallet.wallet.e2e

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.lawallet.wallet.LaWalletApp
import io.lawallet.wallet.MainActivity
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.RawTx
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.convert.gasUnits
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeElectrumServer
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.bitcoindevkit.Address
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigInteger

/**
 * Not a test: the app left open in somebody's hands, with made-up funds in every wallet and six made-up providers, to
 * try the swap by touch. Only the price of bitcoin is real, read where the app reads it: nothing here can reach a real
 * wallet, network or provider. Skipped unless asked for:
 *
 *     adb shell pm clear io.lawallet.wallet.e2e
 *     adb shell am instrument -e play 1 -e class io.lawallet.wallet.e2e.SwapPlayground io.lawallet.wallet.e2e.test/androidx.test.runner.AndroidJUnitRunner
 *
 * The provider picked decides how a swap ends: NEAR Intents, BitcoinVN, FixedFloat, Satora (its payment on hold until the last step)
 * and CoW Swap complete it, SideShift holds it for review and sends it back, Exolix stops and asks. It runs until the app is closed from outside (`am force-stop`).
 */
@RunWith(AndroidJUnit4::class)
class SwapPlayground {
    private val app: LaWalletApp = ApplicationProvider.getApplicationContext()
    private val instance = FakeInstance()
    private val electrum = FakeElectrumServer()
    private val feeless = io.lawallet.wallet.testing.FakeFeeless()
    private val providers = listOf(
        FakeConvertProvider("bitcoinvn", Trust.EXCHANGE),
        FakeConvertProvider("fixedfloat", Trust.EXCHANGE, fee = 0.011),
        FakeConvertProvider("nearintents", Trust.BRIDGE, fee = 0.005, lightning = false),
        FakeConvertProvider("exolix", Trust.EXCHANGE, fee = 0.012, lightning = false).also { it.fixed = false },
        FakeConvertProvider("sideshift", Trust.EXCHANGE, fee = 0.02, lightning = false),
        FakeConvertProvider("satora", Trust.ATOMIC, fee = 0.005, pairs = { from, to -> from == Rail.Lightning && to.network == TokenNetwork.POLYGON }),
        FakeConvertProvider("cow", Trust.ATOMIC, signed = true),
    )
    private lateinit var c: AppContainer

    @Test fun open() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("play") != null)
        instance.start()
        instance.settings = instance.settings + providers.map { "integration_${it.id}" to "true" }
        instance.wallet.apply {
            balanceMsat = 500_000_000
            ledger.clear()
            paidHash = { Bolt11.decode(it).paymentHash!! }
            paidMsat = { Bolt11.decode(it).amountMsat!! }
            holdPayments = true // answered by the loop below: a held one only with its swap
            repeat(200) { server.enqueue(MockResponse().withWebSocketUpgrade(this)) } // hours of coming and going
        }
        // Where the price was on 2026-12-25, until today's arrives. Never a round one: at $100,000 a dollar is 1,000 sats
        // and every USDT amount reads like its sats.
        Prefs(app).ratesJson = """{"USD":49390.49,"ARS":86798890.18}""" // read when the container is built
        InstrumentationRegistry.getInstrumentation().runOnMainSync { c = TestContainer.create(app, instance, http = TestContainer.localOnlyHttp("api.yadio.io")) }
        app.container = c
        c.convert.providers = providers
        c.usdtSends.services = listOf(feeless.service())
        c.usdtSends.transfer = feeless.transfer { a, h -> c.tokenWallets.sign(TokenNetwork.POLYGON, a, h) }

        // Dollars on both networks: Tron with TRX for a few transfers, Polygon with no POL, to meet the missing-fee sheet.
        FakeTokenChain.of(TokenNetwork.TRON).apply { usdt = 250_000_000; native = BigInteger.valueOf(60_000_000) }
        FakeTokenChain.of(TokenNetwork.POLYGON).usdt = 120_000_000
        val key = TokenStore.KEY + "00".repeat(31) + "01" // a made-up key (1): nobody's wallet
        listOf(
            TokenWallet(name = "Tron dollars", network = TokenNetwork.TRON, address = "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY", createdAt = 0),
            TokenWallet(name = "Polygon dollars", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 1),
        ).forEach { c.tokens.add(it, key) }
        // 0.02 BTC on a test phrase, on an Electrum server inside this process.
        val parent = RawTx(2, listOf(RawTx.In("aa".repeat(32), 0, 0xffffffffL)), listOf(RawTx.Out(2_000_200, byteArrayOf(0x51))), 0)
        electrum.genesis(parent, RawTx(2, listOf(RawTx.In(parent.txid, 0, 0xffffffffL)), listOf(RawTx.Out(2_000_000, script("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"))), 0))
        c.onchain.setElectrum(Chain.MAINNET, electrum.url)
        c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, words = 12), "abandon ".repeat(11) + "about")

        runBlocking { c.loginThrowaway(); c.session.refreshSettings() }
        // What LaWalletApp starts when its own container comes to the front.
        c.onchainWallets.start()
        c.tokenWallets.start()
        c.wallet.active.value = true
        c.rates.active.value = true
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        val since = HashMap<String, Long>()
        while (true) { // until the process is stopped
            c.rates.rates.value?.get("USD")?.let { usd -> providers.forEach { it.satsPerUsd = 1e8 / usd } } // they sell at the going rate
            Thread.sleep(500)
            // An order's id is unique across providers, or the app refuses it.
            providers.forEach { p -> p.nextId = "${p.id.uppercase()}${p.created.size + 1}" }
            providers.forEach { p -> p.created.forEach { o -> runCatching { step(p, o.id, since) } } }
            // Only Satora's payment waits for its swap to be over.
            val going = c.convert.order(c.convert.sending.value)
            if (going?.quote?.provider != "satora" || !going.status.open) instance.wallet.run { releasePayments(); holdPayments = true }
        }
    }

    /** Moves a paid order on, each state long enough to be read. */
    private fun step(p: FakeConvertProvider, id: String, since: HashMap<String, Long>) {
        val o = c.convert.order(id)?.takeIf { it.payin != null || p.id == "satora" && it.maybePaid } ?: return
        val now = p.statuses[id] ?: Status.AWAITING
        val next = when (now) {
            Status.AWAITING -> if (p.id == "satora" || p.id == "cow") Status.EXCHANGING else Status.CONFIRMING
            Status.CONFIRMING -> when (p.id) { "sideshift" -> Status.REVIEW; "exolix" -> Status.EMERGENCY; else -> Status.EXCHANGING }
            Status.EXCHANGING -> if (p.id == "cow") Status.DONE else Status.SENDING
            Status.SENDING -> Status.DONE
            Status.REVIEW -> Status.REFUNDING
            Status.REFUNDING -> Status.REFUNDED
            // The refund somebody asked for on a stopped swap.
            Status.REFUNDED -> { if (p.resolved.any { it.first == id } && since.put("$id back", 1) == null) land(o.quote.from, o.depositAmount, p.resolved.last { it.first == id }.second!!, id); return }
            else -> return // ended, or waiting for an answer
        }
        val at = since.getOrPut("$id $now") { System.currentTimeMillis() }
        if (System.currentTimeMillis() - at < if (now == Status.REVIEW) 25_000 else 8_000) return
        if (now == Status.AWAITING && o.quote.from.kind == Rail.Kind.LIGHTNING) instance.wallet.ledger.add(0, tx("outgoing", o.depositAmount, Bolt11.decode(o.deposit).paymentHash!!))
        if (next == Status.DONE && p.id == "cow") FakeTokenChain.of(TokenNetwork.POLYGON).usdt -= o.depositAmount
        if (next == Status.DONE) land(o.quote.to, o.quote.receive, p.payouts[id]!!, id)
        if (next == Status.DONE && o.quote.extra > 0) land(Rail.usdt(o.quote.to.network!!), o.quote.extra, p.payouts[id]!!, id)
        if (next == Status.REFUNDED) land(o.quote.from, o.depositAmount, o.refund!!, id)
        p.statuses[id] = next
    }

    /** The funds, in the wallet they were sent to. */
    private fun land(rail: Rail, amount: Long, address: String, id: String) = when (rail.kind) {
        Rail.Kind.LIGHTNING -> instance.wallet.run {
            balanceMsat += amount * 1000
            tx("incoming", amount, "landed-$id").let { ledger.add(0, it); notify(it) }
        }
        Rail.Kind.USDT -> FakeTokenChain.of(rail.network!!).run { usdt += amount; txs.add(0, TokenTx("landed-$id", amount, FakeConvertProvider.EVM_DEPOSIT, System.currentTimeMillis())); Unit }
        Rail.Kind.GAS -> FakeTokenChain.of(rail.network!!).run { native += rail.network!!.gasUnits(amount) }
        Rail.Kind.ONCHAIN -> {
            // The wallet asks for what a payment spends too: without it, it can't sync.
            val coin = RawTx(2, listOf(RawTx.In(id.encodeToByteArray().joinToString("") { "%02x".format(it) }.padEnd(64, '0'), 0, 0xffffffffL)), listOf(RawTx.Out(amount + 200, script(FakeConvertProvider.ONCHAIN_DEPOSIT))), 0)
            val tx = RawTx(2, listOf(RawTx.In(coin.txid, 0, 0xffffffffL)), listOf(RawTx.Out(amount, script(address))), 0)
            listOf(coin, tx).forEach { electrum.txs[it.txid] = it }
            electrum.push(Descriptors.scripthash(script(address)), "landed-$id")
        }
    }

    private fun tx(type: String, sats: Long, hash: String): JsonObject {
        val now = JsonPrimitive(System.currentTimeMillis() / 1000)
        return JsonObject(FakeNwcWallet.tx(type, sats * 1000, hash, settled = true) + mapOf("created_at" to now, "settled_at" to now, "description" to JsonPrimitive("Swap")))
    }

    private fun script(address: String) = Address(address, Chain.MAINNET.bdk).scriptPubkey().toBytes()
}
