package io.lawallet.wallet.ui.flows

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.AmountKeypad
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.GlassIconButton
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.NavTabBar
import io.lawallet.wallet.ui.components.PaymentNoticePill
import io.lawallet.wallet.ui.components.PaymentReceiptCard
import io.lawallet.wallet.ui.components.SwipeButton
import io.lawallet.wallet.ui.components.keypadDisplay
import io.lawallet.wallet.ui.screens.SecretKeyReveal
import io.lawallet.wallet.ui.theme.LaWalletTheme
import io.lawallet.wallet.ui.theme.Lw
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Goldens for the components app/src/androidTest/…/ComponentsTest.kt drives on a device. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w393dp-h852dp-mdpi")
class ComponentsScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        rule.setContent { LaWalletTheme { Column(Modifier.background(Lw.Night).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() } } }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("src/test/screenshots/component_$name.png")
    }

    @Test fun keypad() = shot("keypad") {
        AmountDisplay(keypadDisplay("1200", "SAT"), Currencies.unitLabel("SAT"))
        CurrencyToggle(listOf("SAT", "USD"), "SAT", {})
        AmountKeypad("1200", {}, Currencies.keypadMode("SAT"), Modifier.height(400.dp))
    }

    // A fixed throwaway key, so the golden doesn't change.
    @Test fun secretKeyReveal() = shot("secret_key_reveal") { SecretKeyReveal(Keys.fromHex("11".repeat(32)).nsec, true, {}) }

    @Test fun swipeButton() = shot("swipe_button") { SwipeButton("Swipe to pay", {}, loading = false, done = false) }

    @Test fun buttonVariants() = shot("button_variants") { BtnVariant.entries.forEach { LwButton(it.name, {}, variant = it) } }

    /** Two buttons sharing a card's width (the USDT fee card, in Spanish): the side padding gives way, the label stays whole. */
    @Test fun buttonKeepsItsLabelInANarrowSlot() {
        rule.setContent {
            LaWalletTheme {
                Row(Modifier.width(329.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LwButton("Retirar", {}, Modifier.weight(1f), BtnVariant.Glass, icon = com.composables.icons.lucide.R.drawable.lucide_ic_arrow_up_right)
                    LwButton("Recargar TRX", {}, Modifier.weight(1f), BtnVariant.Glass, icon = com.composables.icons.lucide.R.drawable.lucide_ic_plus)
                }
            }
        }
        val laidOut = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Recargar TRX", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laidOut) }
        assertFalse("label cut", laidOut.single().isLineEllipsized(0))
    }

    @Test fun paymentReceipt() = shot("payment_receipt") {
        PaymentReceiptCard(
            "Payment sent", "settled", 2_100, "SAT", listOf("SAT", "BTC"), null, {},
            rows = listOf("Note" to "coffee"), proofs = listOf("Preimage" to "ab".repeat(32), "Payment hash" to null),
        )
    }

    @Test fun tabBar() = shot("tab_bar") { NavTabBar({}, {}, {}, haze = null) }

    @Test fun iconButtonAndNotice() = shot("icon_button_notice") {
        GlassIconButton(com.composables.icons.lucide.R.drawable.lucide_ic_x, {}, size = 40.dp)
        PaymentNoticePill("payment_sent", 2_100, null)
        PaymentNoticePill("payment_received", 21_000, null)
    }

    /** Home's network status, every reading: fee market (low/mid/high/ultra), LNCurl upkeep (per provider, sats and fiat), the USDT fee coin. */
    @Test fun networkStatus() = shot("network_status") {
        val rates = mapOf("USD" to 100_000.0)
        listOf(0.122, 2.35, 9.5, 25.0, 60.25).forEach { fast ->
            io.lawallet.wallet.ui.screens.FeeMarketBadge(io.lawallet.wallet.core.btc.FeeMarket(io.lawallet.wallet.core.btc.PreciseFees(fast, 0.5, 0.122, 0.122, 0.1), 51_114, 27_428_495, 978_575), "SAT", rates, true) {}
        }
        // In fiat: what a typical payment costs at the next-block rate.
        io.lawallet.wallet.ui.screens.FeeMarketBadge(io.lawallet.wallet.core.btc.FeeMarket(io.lawallet.wallet.core.btc.PreciseFees(2.35, 0.5, 0.122, 0.122, 0.1), null, null, null), "USD", rates, true) {}
        val lol = io.lawallet.wallet.core.api.RemoteWallet("a", "Disposable", provider = "lncurl", lncurlServerUrl = "https://lncurl.lol")
        val masize = lol.copy(lncurlServerUrl = "https://lncurl.masize.com")
        io.lawallet.wallet.ui.screens.LncurlBadge(lol, "SAT", rates, true) {}
        io.lawallet.wallet.ui.screens.LncurlBadge(masize, "SAT", rates, true) {}
        io.lawallet.wallet.ui.screens.LncurlBadge(masize, "USD", rates, true) {}
        listOf(0, 3, 12, 40).forEach { left ->
            val n = io.lawallet.wallet.core.token.TokenNetwork.TRON
            androidx.compose.foundation.layout.Row {
                io.lawallet.wallet.ui.screens.StatusBadge(n.native, io.lawallet.wallet.ui.screens.fuelColor(left), "", "gas-$left", true, {}) {
                    io.lawallet.wallet.ui.screens.GasBattery(io.lawallet.wallet.core.token.GasLevel.of(left), io.lawallet.wallet.ui.screens.fuelColor(left), androidx.compose.ui.Modifier.size(28.dp, 14.dp))
                }
            }
        }
    }
}
