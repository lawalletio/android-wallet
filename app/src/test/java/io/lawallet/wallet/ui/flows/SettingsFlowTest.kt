package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performTouchInput
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.convert.Trust
import io.lawallet.wallet.testing.FakeConvertProvider
import android.hardware.biometrics.BiometricManager
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.app.Diagnostics
import io.lawallet.wallet.app.Updater
import io.lawallet.wallet.core.store.CurrencyState
import io.lawallet.wallet.core.store.LockPrefs
import io.lawallet.wallet.core.store.NfcAutoPay
import io.lawallet.wallet.ui.R0
import java.util.Locale
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class SettingsFlowTest : FlowTest() {
    private fun openSettings() {
        launch()
        waitForTag("home-settings")
        tag("home-settings").performClick()
        waitForTag("settings-locking")
    }

    /** Settings shows the instance's host, whose port changes every run: allow that much difference. */
    private fun settingsShot() {
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(
            "src/test/screenshots/settings_${Locale.getDefault().language}.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.005f)),
        )
    }

    /** Whether the device has a screen lock. */
    private fun biometrics(available: Boolean) =
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(context.getSystemService(BiometricManager::class.java)).run {
            setCanAuthenticate(available)
            org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(available)
            setAuthenticatorType(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        }

    @Test fun settingsScreen() {
        openSettings()
        settingsShot()
    }

    @Config(qualifiers = "+es")
    @Test fun settingsInSpanish() {
        openSettings()
        settingsShot()
    }

    /** Each provider has its own switch: off, no new swap asks it, here or after a restart. All off, no swaps at all. */
    private fun swapProviders() {
        c.convert.providers = listOf("nearintents", "bitcoinvn", "satora", "cow", "fixedfloat").map { io.lawallet.wallet.testing.FakeConvertProvider(it) }
        openSettings()
        fun on() = c.convert.enabled().map { it.id }
        tag("settings-swap-providers").performScrollTo().performClick()
        waitForTag("provider-satora")
        // The instance has this one off: not the user's to switch on.
        tag("provider-fixedfloat").assertDoesNotExist()
        assertEquals(listOf("nearintents", "bitcoinvn", "satora", "cow"), on())
        tag("provider-bitcoinvn-switch").performClick()
        waitUntil { on() == listOf("nearintents", "satora", "cow") }
        shot("settings_swap_providers")
        assertEquals("kept", setOf("bitcoinvn"), io.lawallet.wallet.core.store.Prefs(context).swapProvidersOff.value)
        listOf("nearintents", "satora", "cow").forEach { tag("provider-$it-switch").performClick() }
        waitForTag("providers-all-off")
        assertTrue(on().isEmpty())
        tag("provider-satora-switch").performClick()
        waitUntil { on() == listOf("satora") && !tagged("providers-all-off") }
    }
    @Test fun swapProvidersEnglish() = swapProviders()
    @Config(qualifiers = "+es") @Test fun swapProvidersSpanish() = swapProviders()

    /** Each service tells what it is; the next is a swipe or a tap on its mark away. */
    private fun serviceInfo() {
        val fakes = listOf("nearintents", "bitcoinvn", "exolix").map { FakeConvertProvider(it, lightning = it != "nearintents") } + FakeConvertProvider("satora", Trust.ATOMIC, pairs = { from, to -> from == Rail.Lightning && to.network == TokenNetwork.POLYGON })
        c.convert.providers = fakes
        openSettings()
        tag("settings-swap-providers").performScrollTo().performClick()
        waitForTag("provider-satora")
        tag("provider-satora").performClick()
        waitForTag("service-satora")
        tag("service-trustless-satora").assertExists()
        // The least it takes, as it says it.
        tag("service-to-satora-usdt-polygon").performScrollTo()
        waitUntil { rule.onAllNodesWithText("356 sats", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        tag("service-satora").performTouchInput { swipeDown() }
        waitUntil { !textShown(str(R.string.service_checking)) }
        shot("service_atomic")
        // Another by its mark, then the next by a swipe.
        tag("service-tab-nearintents").performClick()
        waitForTag("service-trusted-nearintents")
        waitUntil { !tagged("service-satora") }
        tag("service-from-nearintents-usdt-tron").performScrollTo().performClick()
        waitForTag("service-to-nearintents-onchain")
        tag("service-to-nearintents-usdt-tron").assertDoesNotExist()
        tag("service-pager").performTouchInput { swipeLeft() }
        waitForTag("service-trusted-bitcoinvn")
        waitUntil { !tagged("service-nearintents") }
        waitUntil { !textShown(str(R.string.service_checking)) }
        shot("service_exchange")
        // Off: it isn't asked anything any more.
        tag("service-switch-bitcoinvn").performScrollTo().performClick()
        waitUntil { "bitcoinvn" in c.prefs.swapProvidersOff.value }
        tag("header-back").performClick()
        waitForTag("provider-bitcoinvn")
    }
    @Test fun serviceInfoEnglish() = serviceInfo()
    @Config(qualifiers = "+es") @Test fun serviceInfoSpanish() = serviceInfo()

    @Test fun paymentToggles() {
        openSettings()
        tag("settings-payments").performClick()
        waitForTag("slide-to-pay")
        tag("slide-to-pay").performClick()
        waitUntil { !c.prefs.slideToPay.value }
        tag("nfc-autopay").performClick()
        waitUntil { c.prefs.nfcAutoPay.value.enabled }
        shot("settings_payments")
        tag("slide-to-pay").performClick()
        waitUntil { c.prefs.slideToPay.value }
    }

    @Test fun lockPaymentsFromAnAmount() {
        biometrics(true)
        openSettings()
        tag("settings-locking").performClick()
        waitForTag("lock-payments")
        tag("lock-payments").performClick()
        waitForTag("lock-min-amount")
        tag("lock-min-amount").performTextReplacement("5000")
        waitUntil { c.prefs.lock.value == LockPrefs(payments = true, paymentsMinSats = 5_000) }
        tag("lock-sensitive").performClick()
        waitUntil { c.prefs.lock.value.sensitive }
        shot("locking")
        assertTrue(c.lock.paymentNeedsAuth(5_000))
        assertFalse(c.lock.paymentNeedsAuth(4_999))
    }

    @Test fun removeTheWalletLogsOut() {
        openSettings()
        // Its own click action: scrolled into view, the row can sit under the floating tab bar.
        tag("settings-remove").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitForTag("confirm-remove")
        tag("confirm-remove").performClick()
        waitUntil { c.session.auth.value == AuthState.LoggedOut }
        waitForTag("landing-create")
        assertEquals(null, c.prefs.signerSecretBlob)
    }

    // regression: d5b19e0 fix(security): keep secrets out of screenshots and clipboard previews
    @Test fun regression_d5b19e0_aRevealedWalletConnectionIsKeptOutOfScreenshots() {
        fun secure() = c.activityBridge.activity!!.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        launch()
        waitForTag("home-root")
        io.lawallet.wallet.ui.Intents.routes.trySend(io.lawallet.wallet.ui.R0.remoteWallet("w1"))
        waitForText("Reveal")
        org.junit.Assert.assertFalse(secure())
        rule.onNode(androidx.compose.ui.test.hasText("Reveal")).performScrollTo().performClick()
        waitUntil { secure() }
        rule.onNode(androidx.compose.ui.test.hasText("Reveal")).performClick()
        waitUntil { !secure() }
    }

    // ---------- instance ----------

    private fun page(route: String, tag: String) { launch(); waitForTag("home-root"); go(route); waitForTag(tag) }

    @Test fun anotherInstanceIsCheckedBeforeTheWalletMovesToIt() {
        val before = instance.url.trimEnd('/')
        page(R0.INSTANCE, "instance-input")
        fun refused(url: String) {
            tag("instance-input").performTextReplacement(url)
            press("instance-save")
            waitForText(str(R.string.instance_invalid), substring = true)
            assertEquals(before, c.session.instanceUrl)
            assertEquals(AuthState.LoggedIn, c.session.auth.value)
        }
        refused("not a url")
        val closed = java.net.ServerSocket(0).use { it.localPort }
        refused("http://localhost:$closed")
        // Up, but not a LaWallet: its settings answer isn't one.
        okhttp3.mockwebserver.MockWebServer().use { web ->
            repeat(4) { web.enqueue(okhttp3.mockwebserver.MockResponse().setBody("<html>")) }
            web.start()
            refused(web.url("/").toString())
        }
        assertTrue(instance.wallet.requests.isNotEmpty() && c.wallet.client.value != null) // the wallet is still there
    }

    // regression: b0899f5 fix(instance): finish signing in to the new instance once its settings page is gone
    @Test fun regression_b0899f5_switchingInstanceSignsInThereWithTheSameKey() {
        val other = io.lawallet.wallet.testing.FakeInstance().start()
        try {
            other.wallet.balanceMsat = 7_000_000
            page(R0.INSTANCE, "instance-input")
            waitUntil { c.wallet.balance.value == 21_000L }
            val key = c.session.secretHex()
            tag("instance-input").performTextReplacement(other.url)
            press("instance-save")
            waitForTag("home-root")
            waitUntil { c.wallet.balance.value == 7_000L } // the account there, not the old one's figure
            assertEquals(other.url.trimEnd('/'), c.session.instanceUrl)
            assertEquals(key, c.session.secretHex())
            assertEquals(AuthState.LoggedIn, c.session.auth.value)
            assertTrue(other.requests.any { it.path == "/api/jwt" })
        } finally { other.close() }
    }

    // ---------- currencies ----------

    private fun currencyPrefs() = instance.requests.filter { it.path == "/api/users/me/currency-prefs" && it.method == "PUT" }.map { it.body }

    @Test fun currenciesAreAddedAndRemovedButNeverSats() {
        c.prefs.setCurrencies(CurrencyState(active = listOf("SAT", "USD"), selected = "USD"))
        page(R0.CURRENCIES, "active-SAT")
        assertFalse(tagged("remove-SAT"))
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextReplacement("zzz")
        waitForRes(R.string.settings_currenciesScreen_noMatch)
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextReplacement("ars")
        waitForTag("add-ARS")
        press("add-ARS")
        waitForTag("active-ARS")
        assertEquals(listOf("SAT", "USD", "ARS"), c.prefs.currencies.value.active)
        assertEquals("USD", c.prefs.currencies.value.selected)
        waitUntil { currencyPrefs().any { "ARS" in it } }
        // Taking away the one amounts are shown in goes back to sats, not to a currency that isn't there.
        instance.answer = { if (it.path == "/api/users/me/currency-prefs") instance.error(500, "down") else null }
        press("remove-USD")
        waitUntil { !tagged("active-USD") }
        assertEquals(listOf("SAT", "ARS") to "SAT", c.prefs.currencies.value.let { it.active to it.selected })
        assertTrue(c.prefs.currencies.value.localEdit) // the server missed it: the phone's choice stands
    }

    // A USDT wallet is shown in dollars.
    @Test fun dollarsStayWhileThereIsADollarWallet() {
        val address = "0x" + "11".repeat(20)
        c.tokens.add(io.lawallet.wallet.app.TokenWallet(name = "Dollars", network = io.lawallet.wallet.core.token.TokenNetwork.POLYGON, address = address, createdAt = 0), io.lawallet.wallet.app.TokenStore.KEY + "00".repeat(31) + "01")
        page(R0.CURRENCIES, "active-SAT")
        waitForTag("locked-USD")
        assertFalse(tagged("remove-USD"))
        assertTrue("USD" in c.prefs.currencies.value.active)
    }

    // ---------- the rest ----------

    @Test fun theTapToPayLimitIsAWholeNumberAndNoneMeansNever() {
        page(R0.PAYMENTS, "nfc-autopay")
        press("nfc-autopay")
        waitForTag("nfc-autopay-max")
        tag("nfc-autopay-max").performTextReplacement("1.500 sats")
        waitUntil { c.prefs.nfcAutoPay.value == NfcAutoPay(enabled = true, maxSats = 1_500) }
        assertTrue(c.prefs.reserveNfcAutoPay(1_499))
        tag("nfc-autopay-max").performTextReplacement("")
        waitUntil { c.prefs.nfcAutoPay.value.maxSats == 0L }
        assertFalse(c.prefs.reserveNfcAutoPay(1))
        press("sound-off")
        waitUntil { c.prefs.paymentSound.value == "off" }
    }

    @Test fun theAppExitsAreListedAndTheReportCopied() {
        c.prefs.exitLog = listOf(
            Diagnostics.ExitRecord(1_700_000_000_000, "low_memory", 400, 0, 150_000, "", ""),
            Diagnostics.ExitRecord(1_700_000_100_000, "anr", 125, 0, 300_000, "fgs=1", "slow"),
        ).map { it.line() }
        page(R0.DIAGNOSTICS, "exit-1")
        waitForText("ANR") // newest first
        assertTrue(textShown("LOW MEMORY"))
        press("diag-copy")
        val copied = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertEquals(Diagnostics.report(c.prefs).lines().first(), copied.lines().first())
        assertTrue(copied, "anr" in copied && TEST_SECRET !in copied)
    }

    // Nothing answers the update check in a test: it says so, and asking again asks again.
    @Test fun anUpdateCheckThatFailsCanBeRepeated() {
        page(R0.UPDATES, "update-status")
        waitUntil { c.updater.state.value is Updater.State.Failed }
        waitForText(str(R.string.update_failed, (c.updater.state.value as Updater.State.Failed).reason))
        assertFalse(tagged("update-start"))
        val seen = java.util.concurrent.CopyOnWriteArrayList<Updater.State>()
        c.scope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { c.updater.state.collect { seen += it } }
        waitForEnabled("update-check")
        press("update-check")
        waitUntil { seen.any { it is Updater.State.Checking } && seen.last() is Updater.State.Failed }
    }

    @Test fun notificationsInTheBackgroundCanBeTurnedOff() {
        openSettings()
        assertTrue(c.prefs.backgroundListener.value)
        pressRes(R.string.bg_listener_title)
        waitUntil { !c.prefs.backgroundListener.value }
    }
}
