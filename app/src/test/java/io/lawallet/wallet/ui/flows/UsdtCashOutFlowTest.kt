package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.api.UsdtPayinTx
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeTokenChain
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Pesos to an Argentine alias from a Polygon USDT wallet: picked from the bank suggestions on USDT's Send, Wapu's USDT
 * quote, its order, the exact deposit sent by swipe, then the order following it on chain to the delivered pesos.
 */
class UsdtCashOutFlowTest : FlowTest() {
    /** Made up: a test CBU and alias, not anyone's account. */
    private val account = BankAccount("0000000000000000000042", alias = "test.alias.ok", bank = "Test Bank", owners = listOf(BankOwner("F", "00-00000000-0", "Ana Test")))
    private val polygon get() = FakeTokenChain.of(TokenNetwork.POLYGON)

    /** A Polygon wallet from a fixed key (1): its address is the well-known one for that key. */
    private fun wallet(network: TokenNetwork = TokenNetwork.POLYGON, address: String = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf") =
        c.tokens.add(TokenWallet(name = "Dollars", network = network, address = address, createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")

    /** Wapu on, then a fresh container: the first one already asked for the settings without it. */
    private fun withWapu() {
        instance.settings = instance.settings + ("integration_wapu" to "true")
        instance.bankAccounts = mapOf("test.alias.ok" to account)
        instance.quoteProviders = listOf("bullbitcoin", "wapu")
        instance.arsPerUsdt = 1_500.0
        c.scope.cancel()
        c = io.lawallet.wallet.testing.TestContainer.create(context, instance)
    }

    @Test fun sendPesosToAnAliasFromAPolygonWallet() {
        // Yadio: 1,515 pesos a dollar (per-BTC rates), so Wapu's 1,500 shows a 1% markup.
        c.prefs.ratesJson = """{"ARS":151500000.0,"USD":100000.0}"""
        withWapu()
        polygon.usdt = 50_000_000
        polygon.native = BigInteger.TEN.pow(18)
        val w = wallet()
        runBlocking { c.tokenWallets.refresh(w.id) }
        launch()
        waitUntil { c.session.settings.value?.usdtSwapsEnabled == true }
        Intents.routes.trySend(R0.usdtSend(w.id))
        waitForTag("usdt-send-field")
        tag("usdt-send-field").performTextInput("test.alias.ok")
        waitForText("Ana Test")
        shot("cashout_usdt_alias")

        tag("bank-row").performClick()
        waitForTag("cashout-usdt-from")
        listOf("1", "5", "0", "0", "0").forEach { tag("key-$it").performClick() }
        waitForText("≈ 9.91 USDT") // 15,000 / 1,515, up to the cent
        tag("cashout-amount-continue").performClick()
        waitForTag("provider-wapu")
        tag("provider-bullbitcoin").assertDoesNotExist() // no USDT pay-in
        waitForTagText("provider-usdt", "10.00")
        waitForTagText("markup-wapu", "1%")
        shot("cashout_usdt_provider")

        tag("provider-wapu").performClick()
        waitForTag("cashout-usdt-wallet")
        assertTrue(instance.paths().contains("POST /api/wallet/swaps/usdt"))
        val order = instance.swaps.single()
        assertEquals("polygon", order.network)
        assertEquals(account.cvu, order.destination)
        waitForText("10.00 USDT", substring = true)
        shot("cashout_usdt_review")

        // Slide off: the pay button pays exactly the order, to its deposit address.
        c.prefs.setSlideToPay(false)
        waitForTag("cashout-pay")
        tag("cashout-pay").performClick()
        waitForTag("cashout-status")
        val sent = polygon.sent.single()
        assertEquals(order.payinAddress, sent.to)
        assertEquals(10_000_000L, sent.amount)
        assertEquals(order.id, c.swaps.byHash("fake-tx-1")?.id)
        waitForText("Sent · waiting for it to land on chain")

        // The server sees it on chain, then Wapu wires the pesos.
        instance.swaps = instance.swaps.map { it.copy(payinTx = UsdtPayinTx("0xfeed", 10.0, 3)) }
        runBlocking { c.swaps.refresh(order.id) }
        waitForText("3 confirmations", substring = true)
        shot("cashout_usdt_onchain")
        val now = java.time.Instant.now().toString()
        instance.swaps = instance.swaps.map { it.copy(status = "COMPLETED", paidAt = now, updatedAt = now) }
        runBlocking { c.swaps.refresh(order.id) }
        waitForText("Received by Wapu")
        shot("cashout_usdt_completed")
    }

    @Test fun onlyPolygonWalletsOfferBankAccounts() {
        withWapu()
        val w = wallet(TokenNetwork.TRON, "TPL66VK2gCXNCD7EJg9pgJRfqcRazjhUZY")
        launch()
        waitUntil { c.session.settings.value?.usdtSwapsEnabled == true }
        Intents.routes.trySend(R0.usdtSend(w.id))
        waitForTag("usdt-send-field")
        tag("usdt-send-field").performTextInput("test.alias.ok")
        rule.waitForIdle()
        tag("bank-suggestions").assertDoesNotExist()
    }
}
