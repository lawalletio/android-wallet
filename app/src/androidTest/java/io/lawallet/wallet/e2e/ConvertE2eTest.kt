package io.lawallet.wallet.e2e

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import io.lawallet.wallet.R
import io.lawallet.wallet.app.TokenStore
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.convert.ConvertOrder.Status
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.testing.FakeConvertProvider
import io.lawallet.wallet.testing.FakeTokenChain
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

/** A swap from Home to the funds landing, on a fake provider: nothing here can be paid with real funds. */
class ConvertE2eTest : E2eTest() {
    private val ff = FakeConvertProvider("fixedfloat", Trust.EXCHANGE)
    /** `-e pace <ms>` holds each screen that long, for a recording somebody watches. */
    private val pace = InstrumentationRegistry.getArguments().getString("pace")?.toLongOrNull() ?: 0
    private fun look() { rule.waitForIdle(); if (pace > 0) Thread.sleep(pace) }

    // Token wallets and swap orders live apart from the account's prefs, which the base clears.
    @After fun forget() {
        c.tokens.wallets.value.forEach { c.tokens.remove(it.id) }
        app.getSharedPreferences("convert", 0).edit().clear().commit()
    }

    @Test fun satsToDollarsFromHomeUntilTheyLand() {
        instance.settings = instance.settings + ("integration_fixedfloat" to "true")
        c.convert.providers = listOf(ff)
        c.prefs.ratesJson = """{"USD":100000.0}"""
        c.prefs.setSlideToPay(false)
        FakeTokenChain.of(TokenNetwork.POLYGON).also { it.usdt = 12_000_000; it.native = BigInteger.TEN.pow(18) }
        // A made-up key (1): nobody's wallet.
        val dollars = c.tokens.add(TokenWallet(name = "Dollars", network = TokenNetwork.POLYGON, address = "0x7E5F4552091A69125d5DfCb7b8C2659029395Bdf", createdAt = 0), TokenStore.KEY + "00".repeat(31) + "01")
        runBlocking { c.tokenWallets.refresh(dollars.id) }
        launch()
        runBlocking { c.session.refreshSettings() }
        waitForTagText("balance", sats(21_000))
        waitForTag("home-swap")
        look()

        tag("home-swap").performClick()
        waitForTag("convert-from")
        look()
        "20000".forEach { tag("key-$it").performClick() }
        waitForText(string(R.string.convert_receive, "19.70 USDT"))
        look()
        tag("convert-continue").performClick()
        waitForTag("convert-pay")
        look()
        tag("convert-pay").performClick()

        waitForTagText("convert-status", string(R.string.convert_status_PAID))
        val order = ff.created.single()
        assertEquals(dollars.address, ff.payouts[order.id])
        assertEquals(listOf(order.deposit), instance.wallet.payRequests.toList())
        look()

        // The provider moves on: the watched order's poll picks each step up.
        ff.statuses[order.id] = Status.EXCHANGING
        waitForTagText("convert-status", string(R.string.convert_status_EXCHANGING))
        look()
        // Home pins it while it moves.
        tag("convert-done").performClick()
        waitForTag("pending-convert")
        look()
        rule.onAllNodesWithTag("pending-convert", useUnmergedTree = true).onFirst().performClick()
        waitForTag("convert-status")
        ff.statuses[order.id] = Status.DONE
        waitForTagText("convert-status", string(R.string.convert_status_DONE))
        look()
        tag("convert-done").performClick()
        waitUntil { !has("pending-convert") }
        look()
    }
}
