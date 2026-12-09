package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.cancel
import org.junit.Test

/** Pesos to an Argentine alias from the Bitcoin page: Bull Bitcoin's onchain order, payjoin on by default. */
class OnchainCashOutFlowTest : FlowTest() {
    /** Made up: a test CBU and alias, not anyone's account. */
    private val account = BankAccount("0000000000000000000042", alias = "test.alias.ok", bank = "Test Bank", owners = listOf(BankOwner("F", "00-00000000-0", "Ana Test")))

    @Test fun sendPesosToAnAliasFromTheBitcoinWallet() {
        // Yadio at 1% more pesos per BTC than the exchanges quote: a 1% markup. Rates load with the container.
        c.prefs.ratesJson = """{"ARS":101000000.0}"""
        c.scope.cancel()
        c = io.lawallet.wallet.testing.TestContainer.create(context, instance)
        val abandon = ("abandon ".repeat(11) + "about").split(" ")
        c.onchain.add(OnchainWallet(name = "Savings", script = ScriptType.P2WPKH, descriptors = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.MAINNET)))
        instance.bankAccounts = mapOf("test.alias.ok" to account)
        instance.quoteProviders = listOf("bullbitcoin", "wapu")
        HomePager.show(PayNetwork.ONCHAIN.page)
        launch()
        waitUntil { c.session.settings.value?.onchainSwapsEnabled == true }
        tag("nav-send").performClick()
        waitForTag("onchain-send-field")
        tag("onchain-send-field").performTextInput("test.alias.ok")
        waitForText("Ana Test")
        assertTrue(instance.paths().contains("GET /api/wallet/alias/test.alias.ok"))
        shot("cashout_onchain_alias")

        tag("bank-row").performClick()
        waitForTag("cashout-onchain-from")
        listOf("5", "0", "0", "0").forEach { tag("key-$it").performClick() }
        tag("cashout-amount-continue").performClick()
        waitForTag("cashout-payjoin")
        waitForTag("provider-bullbitcoin")
        tag("provider-wapu").assertDoesNotExist() // no onchain pay-in: not offered at all
        waitForTagText("markup-bullbitcoin", "1%")
        shot("cashout_onchain_provider")

        tag("provider-bullbitcoin").performClick()
        waitForTag("cashout-onchain-wallet")
        assertTrue(instance.paths().contains("POST /api/wallet/swaps/onchain"))
        val order = instance.swaps.single()
        assertTrue(order.onchain)
        assertEquals(account.cvu, order.destination)
        assertTrue("payjoin is on by default", order.bip21.orEmpty().contains("pj="))
        assertEquals(order.id, c.flow.cashOut.order?.id)
        shot("cashout_onchain_review")
    }
}
