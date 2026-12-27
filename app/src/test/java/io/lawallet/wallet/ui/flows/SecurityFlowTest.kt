package io.lawallet.wallet.ui.flows

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.auth.FakePasskeys
import io.lawallet.wallet.core.auth.PasskeyPrf
import io.lawallet.wallet.core.auth.Passkeys
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.Nip19
import io.lawallet.wallet.core.store.LockPrefs
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.util.ReflectionHelpers

/** What the device lock guards, and Settings → Security: the key, passkeys, connected apps and deleting the account. */
class SecurityFlowTest : FlowTest() {
    private val nsec = Keys.fromHex(TEST_SECRET).nsec

    /** Whether the device has a screen lock. */
    private fun deviceLock(set: Boolean) {
        ShadowBiometricPrompt.reset()
        Shadow.extract<ShadowBiometricManager>(context.getSystemService(BiometricManager::class.java)).run {
            setCanAuthenticate(set)
            if (set) setAuthenticatorType(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        }
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(set)
    }
    private fun prompted() = waitUntil { ShadowBiometricPrompt.getCurrentPrompt() != null }
    private fun pass() { prompted(); ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully(); rule.waitForIdle() }
    private fun cancel() { prompted(); ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.ERROR_USER_CANCELED, "Cancelled"); rule.waitForIdle() }

    private fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts(text: String, substring: Boolean = false) = rule.onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private var passkeys = listOf("""{"id":"pk-1","label":"Old phone"}""", """{"id":"pk-2","label":"Laptop","backedUp":true}""")
    private fun open(route: String = R0.SECURITY, answer: (FakeInstance.Req) -> MockResponse? = { null }) {
        instance.answer = {
            answer(it) ?: when (it.method + " " + it.path) {
                "GET /api/auth/passkey/credentials" -> instance.ok("""{"credentials":$passkeys}""")
                "GET /api/oauth/grants" -> instance.ok("""{"grants":[{"id":"g1","clientName":"Shop","spendLimitSats":5000}]}""")
                "GET /api/jwt" -> instance.ok("""{"valid":true,"role":"ADMIN"}""")
                else -> null
            }
        }
        launch()
        waitForTag("home-root")
        Intents.routes.trySend(route)
        waitForTag(if (route == R0.SECURITY) "npub" else "lock-payments")
    }

    // ---------- the key ----------

    @Test fun theKeyIsShownOnlyPastTheDeviceLock() {
        deviceLock(true)
        open()
        waitForText(Nip19.npub(Keys.fromHex(TEST_SECRET).pubkey))
        press("reveal-secret")
        cancel()
        assertTrue(shown("reveal-secret"))
        assertFalse(shown("nsec"))
        press("reveal-secret")
        pass()
        waitForTag("nsec")
        assertEquals(1, texts(nsec))
    }

    // ---------- the locks ----------

    @Test fun theLockScreenCoversTheAppUntilTheDeviceLockPasses() {
        deviceLock(true)
        c.prefs.setLock(LockPrefs(onStartup = true))
        c.lock.locked.value = true
        launch()
        waitForTag("lock-screen")
        pass()
        waitUntil { !shown("lock-screen") }
        assertFalse(c.lock.locked.value)
    }

    @Test fun cancellingTheLockClosesTheAppStillLocked() {
        deviceLock(true)
        c.prefs.setLock(LockPrefs(onAccess = true))
        c.lock.locked.value = true
        launch()
        waitForTag("lock-screen")
        val activity = c.activityBridge.activity!!
        cancel()
        waitUntil { activity.isFinishing }
        assertTrue(c.lock.locked.value)
    }

    @Test fun lockSettingsNeedTheLockTheyWouldTurnOff() {
        deviceLock(true)
        c.prefs.setLock(LockPrefs(onStartup = true, payments = true))
        launch()
        waitForTag("home-root")
        Intents.routes.trySend(R0.LOCKING)
        prompted()
        assertFalse(shown("lock-startup"))
        cancel()
        waitForTag("home-root")
        assertFalse(shown("lock-startup"))
        assertTrue(c.prefs.lock.value.onStartup)

        ShadowBiometricPrompt.reset()
        Intents.routes.trySend(R0.LOCKING)
        pass()
        waitForTag("lock-startup")
        tag("lock-startup").performClick()
        waitUntil { !c.prefs.lock.value.onStartup }
        assertTrue(c.prefs.lock.value.payments) // the others stay
    }

    // It would ask for nothing and let anybody through, while looking like it's on.
    @Test fun aLockCantBeTurnedOnWithoutOneOnTheDevice() {
        deviceLock(false)
        open(R0.LOCKING)
        listOf("lock-sensitive", "lock-startup", "lock-access", "lock-payments").forEach {
            tag(it).performClick()
            rule.waitForIdle()
            toast(string(R.string.lock_unavailable))
            tag(it).assertIsOff()
        }
        assertEquals(LockPrefs(), c.prefs.lock.value)
    }

    @Test fun everyAccessLockIsSavedAsItsTurnedOn() {
        deviceLock(true)
        open(R0.LOCKING)
        tag("lock-startup").performClick()
        tag("lock-access").performClick()
        tag("lock-sensitive").performClick()
        tag("lock-sensitive").assertIsOn()
        waitUntil { c.prefs.lock.value == LockPrefs(onStartup = true, onAccess = true, sensitive = true) }
    }

    @Test fun aHiddenBalanceIsShownOnlyPastTheLock() {
        deviceLock(true)
        c.prefs.setLock(LockPrefs(sensitive = true))
        c.prefs.setHideBalance(true)
        launch()
        waitForTag("balance-toggle")
        tag("balance-toggle").performClick()
        cancel()
        assertTrue(c.prefs.hideBalance.value)
        tag("balance-toggle").performClick()
        pass()
        waitUntil { !c.prefs.hideBalance.value }
    }

    // ---------- passkeys and connected apps ----------

    @Test fun aPasskeyIsRenamedAndDeletedOnlyOnceTheServerDid() {
        var fail = true
        open {
            when {
                it.path != "/api/auth/passkey/credentials/pk-1" -> null
                fail -> instance.error(500, "Try later")
                it.method == "PATCH" -> { passkeys = listOf("""{"id":"pk-1","label":"New phone"}""", passkeys[1]); instance.ok("{}") }
                else -> { passkeys = passkeys.drop(1); instance.ok("{}") }
            }
        }
        waitForText("Old phone")
        rule.onNode(hasText("Old phone")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForText(string(R.string.settings_passkeysScreen_saveName))
        rule.onNode(hasSetTextAction()).performTextReplacement("New phone")
        tag("modal-action").performClick()
        toast("Try later")
        fail = false
        tag("modal-action").performClick()
        // The dialog's field says it too: closed first, then the list read again.
        waitUntil { !shown("modal-action") }
        waitForText("New phone")

        rule.onNode(hasText("New phone")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForText(string(R.string.settings_passkeysScreen_delete))
        rule.onNode(hasText(string(R.string.settings_passkeysScreen_delete))).performClick()
        waitForText(string(R.string.settings_passkeysScreen_deleteTitle))
        assertTrue(instance.paths().none { it.startsWith("DELETE") })
        tag("modal-action").performClick()
        waitUntil { texts("New phone") == 0 }
        assertEquals(1, texts("Laptop"))
        // The last one: losing it may lock the account out.
        rule.onNode(hasText("Laptop")).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForText(string(R.string.settings_passkeysScreen_delete))
        rule.onNode(hasText(string(R.string.settings_passkeysScreen_delete))).performClick()
        waitForText(string(R.string.settings_passkeysScreen_deleteOnlyTitle))
    }

    @Test fun aPasskeyAddedHereJoinsThisAccountAndLeavesItsKeyAlone() {
        val sheet = FakePasskeys()
        ReflectionHelpers.setField(c, "passkeys", Passkeys({ c.session.api.value }, { "localhost" }) { sheet })
        open {
            when (it.path) {
                "/api/auth/passkey/registration/options" -> instance.ok("""{"options":{"challenge":"Y2g","rp":{"id":"localhost"},"user":{"id":"dQ","name":"me","displayName":"Me"}}}""")
                "/api/auth/passkey/registration/verify" -> { passkeys = passkeys + """{"id":"pk-3","label":"This phone"}"""; instance.ok("{}") }
                else -> null
            }
        }
        val add = { rule.onNode(hasText(string(R.string.settings_passkeysScreen_add))).performScrollTo().performSemanticsAction(SemanticsActions.OnClick) }
        waitForText("Old phone")
        add()
        toast("Passkey request was cancelled")
        sheet.created = { FakePasskeys.credential() }
        add()
        waitForText("This phone")
        val sent = instance.requests.single { it.path.endsWith("/registration/verify") }
        assertTrue(sent.auth!!.startsWith("Bearer ")) // as this account, not a new one
        assertTrue(Keys.fromHex(PasskeyPrf.deriveSecretHex(FakePasskeys.PRF)).pubkey in sent.body)
        assertEquals(TEST_SECRET to "nsec", c.session.secretHex() to c.prefs.loginMethod)
    }

    @Test fun aRevokedAppIsGoneOnlyOnceTheServerRevokedIt() {
        var fail = true
        open { if (it.path == "/api/oauth/grants/g1") (if (fail) instance.error(500, "Try later") else instance.ok("{}")) else null }
        waitForText("Shop")
        val revoke = { rule.onNode(hasText(string(R.string.security_revoke))).performScrollTo().performSemanticsAction(SemanticsActions.OnClick) }
        fun asked() = instance.paths().count { it == "DELETE /api/oauth/grants/g1" }
        revoke()
        waitUntil { asked() == 1 }
        rule.waitForIdle()
        assertEquals(1, texts("Shop"))
        fail = false
        revoke()
        waitUntil { texts("Shop") == 0 }
    }

    // ---------- the account ----------

    @Test fun cardRecoveryGoesBackWhenItCouldNotBeChanged() {
        var on = true
        var fail = true
        instance.adjustMe = { it.copy(cardRecoveryEnabled = on) }
        open { if (it.path == "/api/users/me/card-recovery") (if (fail) instance.error(500, "Try later") else { on = false; instance.ok("""{"cardRecoveryEnabled":false}""") }) else null }
        waitForTag("card-recovery-toggle")
        tag("card-recovery-toggle").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        toast("Try later")
        rule.waitForIdle()
        tag("card-recovery-toggle").assertIsOn()
        fail = false
        tag("card-recovery-toggle").performSemanticsAction(SemanticsActions.OnClick)
        toast(string(R.string.settings_securityScreen_cardRecovery_disabled))
        rule.waitForIdle()
        tag("card-recovery-toggle").assertIsOff()
    }

    private fun deleteAccount() {
        press("delete-account")
        waitForTag("confirm-delete-account")
        tag("confirm-delete-account").performClick()
    }

    // The key is the only way back into an account that still exists.
    @Test fun aKeyIsKeptUntilTheServerDeletedTheAccount() {
        var reply = { instance.error(500, "Try later") }
        open { if (it.path == "/api/account") reply() else null }
        deleteAccount()
        toast("Try later")
        assertEquals(TEST_SECRET, c.session.secretHex())
        // An instance too old to do it says how else.
        reply = { instance.error(404, "not found") }
        waitUntil { !shown("confirm-delete-account") }
        deleteAccount()
        waitForText(string(R.string.security_delete_unsupported))
        assertEquals(TEST_SECRET, c.session.secretHex())
        assertNotNull(c.prefs.signerSecretBlob)
        androidx.test.espresso.Espresso.pressBack()
        waitUntil { texts(string(R.string.security_delete_unsupported)) == 0 }

        reply = { instance.ok("{}") }
        deleteAccount()
        waitForTag("landing-create")
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
        assertNull(c.session.secretHex())
        assertNull(c.prefs.signerSecretBlob)
        assertNull(c.prefs.secretCached("me"))
    }

    @Test fun anAccountWithSatsIsDeletedOnlyOnceTheUserAcceptsLosingThem() {
        fun refused(sats: Long) = MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
            """{"error":{"message":"Move the sats out first","code":"CONFLICT","details":{"reason":"BALANCE_NOT_CONFIRMED","wallets":[{"id":"w1","name":"Savings","balanceSats":$sats},{"id":"w2","name":"Old node","balanceSats":null}]}}}""")
        var reply = { refused(1234) }
        open { if (it.path == "/api/account") reply() else null }
        fun asked() = instance.paths().count { it == "DELETE /api/account" }
        fun listed(sats: String) = string(R.string.security_held_balance, "Savings", sats)
        deleteAccount()
        waitForText(listed("1,234"))
        assertEquals(1, texts(string(R.string.security_held_unknown, "Old node")))
        // Backing out deletes nothing.
        androidx.test.espresso.Espresso.pressBack()
        waitUntil { !shown("confirm-delete-held") }
        assertEquals(1, asked())
        assertEquals(TEST_SECRET, c.session.secretHex())

        deleteAccount()
        waitForText(listed("1,234"))
        // More sats came in meanwhile: it asks again with the new amount.
        reply = { refused(5000) }
        tag("confirm-delete-held").performClick()
        waitForText(listed("5,000"))
        assertEquals(TEST_SECRET, c.session.secretHex())
        reply = { instance.ok("""{"deleted":true}""") }
        tag("confirm-delete-held").performClick()
        waitForTag("landing-create")
        assertEquals(4, asked())
        assertNull(c.session.secretHex())
    }

    @Test fun removingTheWalletFromTheDeviceAsksFirst() {
        open()
        val row = { rule.onNode(hasText(string(R.string.settings_securityScreen_removeDevice))).performScrollTo().performSemanticsAction(SemanticsActions.OnClick) }
        row()
        waitForText(string(R.string.settings_securityScreen_removeConfirm))
        androidx.test.espresso.Espresso.pressBack()
        rule.waitForIdle()
        assertEquals(TEST_SECRET, c.session.secretHex())
        row()
        waitForTag("modal-action")
        tag("modal-action").performClick()
        waitForTag("landing-create")
        assertNull(c.prefs.signerSecretBlob)
        assertTrue(instance.paths().none { it == "DELETE /api/account" }) // the account itself stays
    }
}
