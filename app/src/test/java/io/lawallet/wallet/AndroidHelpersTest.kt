package io.lawallet.wallet

import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.Payload
import android.nfc.NfcAdapter
import android.nfc.NdefRecord
import android.nfc.NdefMessage
import android.content.ClipboardManager
import android.content.ClipDescription
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.service.TapWakeService
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.resumeRoute
import io.lawallet.wallet.ui.screens.startCashOut
import io.lawallet.wallet.ui.screens.startWithdraw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** Small helpers that need android.net.Uri, resources or an AppContainer. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AndroidHelpersTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun lanHostsArePrivateRangesAndDotLocal() {
        listOf("http://192.168.1.5:3000", "http://10.0.2.2:3052", "http://172.16.0.1", "http://172.31.255.1", "http://127.0.0.1:8080", "http://wallet.local").forEach {
            assertTrue(it, isLanHost(it))
        }
        listOf("https://lawallet.io", "http://10.example.com", "http://192.168.example.com", "http://172.32.0.1", "http://11.0.0.1", "https://local.example.com", "not a url").forEach {
            assertFalse(it, isLanHost(it))
        }
    }

    @Test fun routeBuildersEncodeWhatTheyCarry() {
        assertEquals("settings/plugins/add?url=https%3A%2F%2Fgithub.com%2Fo%2Fr%2Ftree%2Fmain%2Fplugins%2Fx%3Fa%3D1%26b", R0.pluginAdd("https://github.com/o/r/tree/main/plugins/x?a=1&b"))
        assertEquals("auth/email?token=tok_1&host=10.0.2.2%3A3052", R0.emailAuth("tok_1", "10.0.2.2:3052"))
        assertEquals("activate/t1", R0.activate("t1"))
        assertEquals("sweep/a/b", R0.sweep("a", "b"))
        assertEquals("settings/remote-wallets-add?step=lncurl", R0.addRemoteWallet("lncurl"))
    }

    @Test fun afterAuthResumesAnActivationForAnHour() {
        val now = 10_000_000L
        assertEquals("activate/t1", resumeRoute("t1" to now - 3_599_999, now))
        assertNull(resumeRoute("t1" to now - 3_600_000, now))
        assertNull(resumeRoute(null, now))
    }

    private fun container(): Pair<AppContainer, CoroutineScope> {
        Prefs(app).instanceUrl = "http://127.0.0.1:9" // nothing listens: no real instance is reached
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        return AppContainer(app, scope, OkHttpClient()) to scope
    }

    @Test fun startCashOutFallsBackToTheLookedUpHolder() {
        val (c, scope) = container()
        try {
            val account = BankAccount("0000003100010000000001", owners = listOf(BankOwner("F", "27123456784", "Ana Pérez"), BankOwner(name = "Co-owner")))
            assertEquals(R0.CASHOUT_AMOUNT, startCashOut(c, account, "Ana"))
            assertEquals("Ana", c.flow.cashOut.holderName)
            startCashOut(c, account, null)
            assertEquals("Ana Pérez", c.flow.cashOut.holderName)
            assertEquals(account, c.flow.cashOut.account)
            startCashOut(c, BankAccount("ana.mp"), null)
            assertEquals("", c.flow.cashOut.holderName) // unresolved: typed on the next step
        } finally { scope.cancel() }
    }

    @Test fun startWithdrawSendsFromTheOtherWalletIntoTheOneInUse() {
        val (c, scope) = container()
        try {
            val from = RemoteWallet("w-from", "Old")
            val to = RemoteWallet("w-to", "Main", isDefault = true)
            assertEquals(R0.SEND_AMOUNT, startWithdraw(c, from, to))
            val s = c.flow.send
            assertEquals(Destination.Wallet("w-to", "Main"), s.destination)
            assertEquals("w-from" to "Old", s.source to s.sourceLabel)
            assertEquals("Main", s.recipientLabel)
            assertTrue(s.toActive)
        } finally { scope.cancel() }
    }

    // regression: 7debed2 fix(nfc): open the app when a POS reads us instead of us reading it
    @Test fun regression_7debed2_posReadOpensTheWallet() {
        val service = Robolectric.buildService(TapWakeService::class.java).create().get()
        val selectNdef = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, 0x07, 0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01, 0x00)
        assertEquals(listOf(0x6A.toByte(), 0x82.toByte()), service.processCommandApdu(selectNdef, null).toList()) // not a tag: drop the link
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, opened.component?.className)
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    // regression: 3582739 fix(nfc): also answer the NDEF v1 AID so a POS tap opens the wallet
    @Test fun regression_3582739_bothNdefAidsAreClaimed() {
        val info = app.packageManager.getServiceInfo(ComponentName(app, TapWakeService::class.java), PackageManager.GET_META_DATA)
        assertEquals(R.xml.tap_wake_aid, info.metaData.getInt("android.nfc.cardemulation.host_apdu_service"))
        val aids = mutableListOf<String>()
        app.resources.getXml(R.xml.tap_wake_aid).use { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "aid-filter") aids += p.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
            }
        }
        assertEquals(setOf("D2760000850101", "D2760000850100"), aids.toSet())
    }

    // regression: d5b19e0 fix(security): keep secrets out of screenshots and clipboard previews
    @Test fun regression_d5b19e0_aCopiedSecretIsMarkedSensitive() {
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        app.copyToClipboard("a throwaway key", sensitive = true)
        assertTrue(clipboard.primaryClipDescription!!.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        app.copyToClipboard("an address")
        assertNull(clipboard.primaryClipDescription!!.extras)
        assertEquals("an address", clipboard.primaryClip!!.getItemAt(0).text)
    }

    // regression: 78eb3fc fix(nav): open only known routes from an intent
    @Test fun regression_78eb3fc_onlyTheRoutesNotificationsOpenAreTakenFromAnIntent() {
        val id = java.util.UUID.randomUUID().toString()
        listOf(R0.activity("ab".repeat(32)), R0.onchainTx(id, "cd".repeat(32)), R0.usdtTx(id, "0x" + "ef".repeat(32)), R0.usdtWallet(id), R0.cashOutOrder("swap-1"), R0.convertOrder("swap_1-a")).forEach {
            assertTrue(it, isEntryRoute(it, debug = false))
        }
        listOf("", "nope", R0.HOME, R0.PLUGINS, R0.pluginAdd("https://example.com/p"), "settings/security", "activity/", "activity/a/b", "activity/a?x=1", "usdt/wallet/../x", "x/activity/a", "activity/a\n").forEach {
            assertFalse(it, isEntryRoute(it, debug = false))
        }
    }

    private fun ndef(url: String) = Intent(NfcAdapter.ACTION_NDEF_DISCOVERED)
        .putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(NdefMessage(NdefRecord.createUri(url))))

    // regression: 800c65b fix(nfc): treat a payment as a tap only when a tag was read
    @Test fun regression_800c65b_withoutATagAPaymentIsALinkNotATap() {
        val url = "lightning:" + io.lawallet.wallet.testing.FakeInstance.invoice(100)
        assertEquals(Payload(url, nfc = false), linkPayload(ndef(url)))
        assertEquals(Payload("nfc:$url", nfc = false), linkPayload(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("nfc:$url"))))
        // With its tag it is a tap, which goes another way.
        assertNull(linkPayload(ndef(url).putExtra(NfcAdapter.EXTRA_TAG, io.lawallet.wallet.testing.fakeTag())))
    }

    // regression: 1a3a672 fix(brand): stop cropping the bottom of the logo
    @Test fun regression_1a3a672_theLogoHoldsItsWholeWordmark() {
        val android = "http://schemas.android.com/apk/res/android"
        app.resources.getXml(R.drawable.ic_logotype).use { p ->
            var height = 0f
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType != XmlPullParser.START_TAG) continue
                if (p.name == "vector") height = p.getAttributeFloatValue(android, "viewportHeight", 0f)
                if (p.name == "path") break // the wordmark comes first
            }
            // The outline is absolute M, L, C and Z only, so every second number is a y.
            val ys = Regex("-?[0-9.]+").findAll(p.getAttributeValue(android, "pathData")).map { it.value.toFloat() }.filterIndexed { i, _ -> i % 2 == 1 }
            assertTrue("the wordmark ends at ${ys.max()}, the logo at $height", ys.max() <= height)
        }
    }
}
