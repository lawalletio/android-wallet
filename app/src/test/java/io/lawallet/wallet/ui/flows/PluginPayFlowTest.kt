package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import io.lawallet.wallet.R
import io.lawallet.wallet.core.plugin.PluginManifest
import io.lawallet.wallet.core.plugin.PluginSource
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.FakePluginServer
import io.lawallet.wallet.testing.FakeQuickJs
import io.lawallet.wallet.testing.JsError
import io.lawallet.wallet.testing.ShadowQuickJs
import io.lawallet.wallet.testing.ShadowQuickJsLoader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** A plugin's wallet on Home and as the source of a payment: what it answers decides whether the sats moved. */
@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])
class PluginPayFlowTest : FlowTest() {
    private val server = FakePluginServer()
    @After fun stopPlugins() { server.close(); FakeQuickJs.reset() }

    /** What the plugin's wallet answers, by method: JSON, or the error code it throws. */
    @Volatile private var pay: suspend io.lawallet.wallet.testing.FakeJsHost.() -> String = { """{"preimage":"ab","fees_paid":2000}""" }
    @Volatile private var lookup = "NOT_FOUND"
    @Volatile private var signedIn = true
    private val paid = CopyOnWriteArrayList<String>()
    private fun answer(s: String): JsonElement = if (s.startsWith("{")) Json.parseToJsonElement(s) else throw JsError(s, "said $s")

    private fun install(methods: List<String> = listOf("get_balance", "pay_invoice", "lookup_invoice")) {
        val m = PluginManifest(
            ID, "Kiosk", version = "1.0.0", provides = listOf("wallet"), wallet = PluginManifest.WalletSpec(methods),
            permissions = PluginManifest.Permissions(webLogin = PluginManifest.WebLogin("https://login.example.com")),
        )
        val url = server.publish(m, FakeQuickJs.bundle(
            "account" to { Json.parseToJsonElement("""{"signedIn":$signedIn}""") },
            "login" to { signedIn = true; null },
            "request" to { a ->
                when (a[0].jsonPrimitive.content) {
                    "get_balance" -> answer("""{"balance":7000000}""")
                    "lookup_invoice" -> answer(lookup)
                    else -> { paid += a[1].jsonObject["invoice"]!!.jsonPrimitive.content; answer(pay()) }
                }
            },
        ))
        runBlocking { c.plugins.install(c.plugins.resolver.resolve(PluginSource.parse(url)!!).single()) }
    }

    /** Send → an invoice → paying from the plugin. */
    private fun payFromPlugin() {
        c.prefs.setSlideToPay(false)
        launch()
        waitForTagText("balance", "21,000")
        tag("nav-send").performClick()
        waitForTag("recipient-input")
        tag("recipient-input").performTextInput(FakeInstance.invoice(1_000, "Coffee"))
        tag("recipient-continue").performClick()
        waitForTag("pay-from")
        press("pay-from")
        waitForTag("pay-from-plugin:$ID")
        press("pay-from-plugin:$ID")
        waitForEnabled("pay-confirm")
        press("pay-confirm")
    }
    /** Nothing ever left the account's own wallet. */
    private fun accountUntouched() = assertFalse("pay_invoice" in instance.wallet.requests)

    @Test fun payingFromAPluginLeavesTheAccountsWalletAlone() {
        install()
        payFromPlugin()
        waitForText("Payment sent")
        assertEquals(1, paid.size)
        assertEquals(2L, c.flow.send.result?.feesSats)
        accountUntouched()
    }

    @Test fun anUnclearPaymentIsNeverMadeTwice() {
        install()
        pay = { "NETWORK" }
        lookup = "NETWORK"
        payFromPlugin()
        waitForRes(R.string.pay_unconfirmed)
        // It did go through: the retry finds that out instead of paying.
        lookup = """{"type":"outgoing","state":"settled","amount":1000000,"preimage":"cd"}"""
        waitForEnabled("pay-confirm")
        press("pay-confirm")
        waitForText("Payment sent")
        assertEquals(1, paid.size)
        assertEquals("cd", c.flow.send.result?.preimage)
        accountUntouched()
    }

    // regression: 26e7edf fix(payments): only take a payment as not made when the wallet says it has none
    @Test fun regression_26e7edf_aWithdrawalFromAPluginRetriesTheSameInvoice() {
        install(listOf("get_balance", "pay_invoice")) // it can't look a payment up
        instance.wallet.invoiceExtraMsat = 0 // real invoices
        pay = { "NETWORK" }
        c.prefs.setSlideToPay(false)
        launch()
        waitForTagText("balance", "21,000")
        tag("home-lightning").performTouchInput { swipeDown(startY = centerY - 200f, endY = bottom - 10f) }
        waitForTag("home-wallet-Kiosk")
        waitForTag("home-wallet-balance-Kiosk")
        assertEquals(7_000L, runBlocking { c.remoteWallets.spendable("plugin:$ID") })
        tag("home-wallet-Kiosk").performTouchInput { longClick() }
        waitForTag("home-wallet-menu-withdraw")
        press("home-wallet-menu-withdraw")
        waitUntil { c.flow.send.destination != null }
        c.flow.send = c.flow.send.copy(amountSats = 1_000)
        go(io.lawallet.wallet.ui.R0.SEND_PREVIEW)
        waitForEnabled("pay-confirm")
        press("pay-confirm")
        waitForRes(R.string.pay_unconfirmed)
        pay = { """{"preimage":"ab"}""" }
        waitForEnabled("pay-confirm")
        press("pay-confirm")
        waitUntil { paid.size == 2 }
        assertEquals("the same invoice: it can only be paid once", 1, paid.toSet().size)
        assertEquals(1, instance.wallet.requests.count { it == "make_invoice" })
    }

    // regression: 4766daa fix(plugins): don't crash when a plugin asks for a code
    @Test fun regression_4766daa_aPaymentWaitsForTheCodeThePluginAsksFor() {
        install()
        pay = { val code = prompt(JsonObject(mapOf("input" to kotlinx.serialization.json.JsonPrimitive("code"))))["value"]!!.jsonPrimitive.content; """{"preimage":"$code"}""" }
        payFromPlugin()
        waitForTag("plugin-prompt-input")
        tag("plugin-prompt-input").performTextInput("987654")
        press("plugin-prompt-continue")
        waitForText("Payment sent")
        assertEquals("987654", c.flow.send.result?.preimage)
    }

    @Test fun regression_26e7edf_closingTheCodePromptIsNotAPaymentThatMayHaveGoneThrough() {
        install(listOf("get_balance", "pay_invoice"))
        pay = { prompt(); error("closed") }
        payFromPlugin()
        waitForTag("plugin-prompt-input")
        closeDialog()
        waitForText("Cancelled")
        assertFalse(textShown(str(R.string.pay_unconfirmed)))
        accountUntouched()
    }

    @Test fun aSessionThatRanOutOffersItsSignInRightThere() {
        install()
        pay = { if (signedIn) """{"preimage":"ab"}""" else "UNAUTHORIZED" }
        signedIn = false
        payFromPlugin()
        waitForTag("pay-from-sign-in")
        press("pay-from-sign-in")
        toast(str(R.string.plugins_signed_in, "Kiosk"))
        waitForEnabled("pay-confirm")
        press("pay-confirm")
        waitForText("Payment sent")
        assertEquals(2, paid.size)
        accountUntouched()
    }

    @Test fun aPluginTurnedOffMeanwhileDoesNotPayFromAnotherWallet() {
        install()
        pay = { "INSUFFICIENT_BALANCE" }
        payFromPlugin()
        waitForText("said INSUFFICIENT_BALANCE")
        c.plugins.setEnabled(ID, false)
        waitForEnabled("pay-confirm")
        press("pay-confirm")
        waitForText("Kiosk is off")
        assertEquals(1, paid.size)
        accountUntouched()
    }

    @Test fun aPluginThatDoesNotPayIsNotOffered() {
        install(listOf("get_balance"))
        launch()
        waitForTagText("balance", "21,000")
        tag("nav-send").performClick()
        waitForTag("recipient-input")
        tag("recipient-input").performTextInput(FakeInstance.invoice(1_000, "Coffee"))
        tag("recipient-continue").performClick()
        waitForTag("swipe")
        assertFalse(tagged("pay-from"))
    }

    // ---------- Home ----------

    // regression: 0122209 fix(home): read a plugin wallet's balance as soon as its card shows
    @Test fun regression_0122209_itsCardJoinsTheListWithItsBalanceOnceSignedIn() {
        signedIn = false
        install()
        launch()
        waitForTagText("balance", "21,000")
        runBlocking { c.plugins.refreshAccount(ID) }
        tag("home-lightning").performTouchInput { swipeDown(startY = centerY - 200f, endY = bottom - 10f) }
        waitForTag("home-wallet-Main")
        assertFalse(tagged("home-wallet-Kiosk"))
        // The add sheet offers it: picking it signs in, and its card joins the list.
        press("home-wallets-add")
        waitForTag("add-plugin-$ID")
        press("add-plugin-$ID")
        toast(str(R.string.plugins_signed_in, "Kiosk"))
        waitForTag("home-wallet-Kiosk")
        waitForTag("home-wallet-balance-Kiosk")
        assertEquals(7_000L, runBlocking { c.remoteWallets.spendable("plugin:$ID") })
        assertTrue(textShown(str(R.string.plugins_wallet_kind), substring = true))
        press("home-wallet-Kiosk") // a plugin is never the wallet in use: its card opens its settings
        waitForTag("plugin-$ID")
    }

    private companion object { const val ID = "com.example.kiosk" }
}
