package io.lawallet.wallet.core.store

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PrefsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sp get() = context.getSharedPreferences("lawallet", Context.MODE_PRIVATE)
    private val cache get() = context.getSharedPreferences("lawallet-cache", Context.MODE_PRIVATE)
    private lateinit var prefs: Prefs

    @Before fun setUp() {
        sp.edit().clear().commit()
        cache.edit().clear().commit()
        prefs = Prefs(context)
    }

    @Test fun setSeenKeepsTheNewest200() {
        prefs.setSeen("k", (1..250).map { "p$it" })
        assertEquals((51..250).map { "p$it" }, prefs.seen("k"))
        assertEquals(emptyList<String>(), prefs.seen("other"))
    }

    @Test fun cachedBalanceIsNullUntilSetAndZeroIsABalance() {
        assertNull(prefs.cachedBalance("k"))
        prefs.setCachedBalance("k", 0)
        assertEquals(0L, prefs.cachedBalance("k"))
        prefs.setCachedBalance("k", 21_000)
        assertEquals(21_000L, Prefs(context).cachedBalance("k"))
    }

    @Test fun notePrimaryKeepsAMostRecentFirstHistoryWithoutDuplicates() {
        prefs.notePrimary("a"); prefs.notePrimary("b"); prefs.notePrimary("b"); prefs.notePrimary("a")
        assertEquals(listOf("a", "b"), prefs.primaryHistory)
        (1..30).forEach { prefs.notePrimary("w$it") }
        assertEquals(20, prefs.primaryHistory.size)
        assertEquals("w30", prefs.primaryHistory.first())
    }

    @Test fun pendingActivationRoundTripsAndClears() {
        assertNull(prefs.pendingActivation)
        prefs.pendingActivation = "tok" to 1_700_000_000_000
        assertEquals("tok" to 1_700_000_000_000, Prefs(context).pendingActivation)
        prefs.pendingActivation = null
        assertNull(prefs.pendingActivation)
    }

    @Test fun clearSessionKeepsOnlyTheInstanceDisplayAndDiagnostics() {
        fillEverything()
        prefs.clearSession()
        assertEquals(
            setOf("instance", "payment-sound", "currencies", "bg-listener", "slide-to-pay", "lncurl-provider", "crash-prompt-declined", "last-exit-ts", "exit-log", "last-anr-trace"),
            sp.all.keys,
        )
        assertEquals(emptySet<String>(), cache.all.keys)
        // The in-memory flows go with the disk.
        assertEquals(LockPrefs(), prefs.lock.value)
        assertEquals(NfcAutoPay(), prefs.nfcAutoPay.value)
        assertEquals(emptyMap<String, PaymentDestination>(), prefs.paymentDestinations.value)
        assertNull(prefs.loginMethod)
        assertNull(prefs.jwt)
    }

    @Test fun clearInstanceCachesKeepsTheKeyAndDevicePrefsButNotTheSession() {
        fillEverything()
        prefs.clearInstanceCaches()
        assertEquals(
            setOf(
                "instance", "payment-sound", "currencies", "bg-listener", "slide-to-pay", "lncurl-provider", "login-method", "signer-secret",
                "ext-signer-pubkey", "ext-signer-pkg", "lock", "nfc-autopay", "nfc-autopay-spent", "settings:https://old.example", "crash-prompt-declined", "last-exit-ts", "exit-log", "last-anr-trace",
            ),
            sp.all.keys,
        )
        assertEquals(emptySet<String>(), cache.all.keys)
        assertEquals(LockPrefs(onStartup = true), prefs.lock.value)
        assertEquals(emptyMap<String, PaymentDestination>(), prefs.paymentDestinations.value)
        assertNull(prefs.jwt)
        assertEquals("nsec", prefs.loginMethod)
    }

    /** One value under every kind of key: session, caches, per-wallet state, device prefs, diagnostics. */
    private fun fillEverything() {
        prefs.instanceUrl = "https://old.example"
        prefs.settingsCache = "{}"
        prefs.loginMethod = "nsec"
        prefs.signerSecretBlob = "blob"
        prefs.externalSigner = "pk" to "pkg"
        prefs.jwt = "jwt"
        prefs.setPaymentSound("coin")
        prefs.setCurrencies(CurrencyState(selected = "ARS"))
        prefs.setBackgroundListener(false)
        prefs.setSlideToPay(false)
        prefs.lncurlProvider = "https://lncurl.example"
        prefs.setHideBalance(true)
        prefs.setAddressLocked("satoshi", true)
        prefs.setLock(LockPrefs(onStartup = true))
        prefs.setNfcAutoPay(NfcAutoPay(enabled = true))
        prefs.reserveNfcAutoPay(1)
        prefs.crashPromptDeclined = true
        prefs.lastExitTs = 1
        prefs.exitLog = listOf("exit")
        prefs.lastAnrTrace = "trace"
        prefs.contacts = listOf(Contact("bob@example.com"))
        prefs.setCached("addresses", ListSerializer(String.serializer()), listOf("a"))
        prefs.rememberDestination("hash", PaymentDestination("bob@example.com", savedAt = 1))
        prefs.setCachedBalance("k", 1)
        prefs.setActivityCache("k", "[]")
        prefs.setLastSeen("k", 1)
        prefs.setSeen("k", listOf("p"))
        prefs.pendingActivation = "tok" to 1
        prefs.notePrimary("w1")
        prefs.bonusSats = 1
        prefs.selectedAddress = "alias"
        prefs.ratesJson = "{}"
        prefs.setNwcEncryption("wallet-pubkey", "NIP44")
    }

    /** An install from before the caches had their own file, updated. */
    @Test fun theCachesMoveToTheirOwnFileAndNothingIsLost() {
        val old = mapOf(
            "rates" to "{}", "profile-cache" to """{"pk":{"picture":"pic","fetchedAt":7}}""", "activity:k" to "[]", "cache:addresses" to """["a"]""",
            "payment-destinations" to """{"hash":{"address":"bob@example.com","savedAt":1}}""",
        )
        sp.edit().apply { old.forEach { (k, v) -> putString(k, v) } }.putLong("balance:k", 5).putLong("last-seen:k", 9).putString("jwt", "jwt").commit()
        val updated = Prefs(context)
        assertEquals("{}", updated.ratesJson)
        assertEquals("pic", updated.profileCache["pk"]?.picture)
        assertEquals("[]", updated.activityCache("k"))
        assertEquals(listOf("a"), updated.cached("addresses", ListSerializer(String.serializer())))
        assertEquals("bob@example.com", updated.paymentDestinations.value["hash"]?.address)
        assertEquals(5L, updated.cachedBalance("k"))
        assertEquals(setOf("last-seen:k", "jwt"), sp.all.keys) // the login and what was notified stay
        updated.clearSession()
        assertEquals(emptySet<String>(), cache.all.keys)
    }

    /** Killed after the copy and before the old keys went: what was written since wins. */
    @Test fun aMoveThatRunsTwiceKeepsTheNewerValue() {
        prefs.setCachedBalance("k", 8)
        sp.edit().putLong("balance:k", 5).commit()
        assertEquals(8L, Prefs(context).cachedBalance("k"))
    }

    @Test fun aWalletsEncryptionIsKeptUnderAHashOfItsKey() {
        prefs.setNwcEncryption("wallet-pubkey", "NIP44")
        assertEquals("NIP44", Prefs(context).nwcEncryption("wallet-pubkey"))
        assertTrue(cache.all.keys.none { "wallet-pubkey" in it })
        prefs.setNwcEncryption("wallet-pubkey", null)
        assertNull(prefs.nwcEncryption("wallet-pubkey"))
    }

    // regression: 800c65b fix(nfc): treat a payment as a tap only when a tag was read
    @Test fun regression_800c65b_autoPaysAddUpToADailyLimit() {
        prefs.setNfcAutoPay(NfcAutoPay(enabled = true, maxSats = 1_000))
        repeat(5) { assertTrue(prefs.reserveNfcAutoPay(900, day = 1)) }
        assertFalse(prefs.reserveNfcAutoPay(900, day = 1))
        assertTrue(prefs.reserveNfcAutoPay(500, day = 1)) // what's left still fits: the refusal counted nothing
        assertFalse(Prefs(context).reserveNfcAutoPay(1, day = 1)) // nor does a restart start over
        assertTrue(prefs.reserveNfcAutoPay(900, day = 2))
    }
}
