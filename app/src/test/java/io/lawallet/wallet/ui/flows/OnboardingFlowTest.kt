package io.lawallet.wallet.ui.flows

import org.robolectric.util.ReflectionHelpers
import org.junit.Assert.assertFalse
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.core.nostr.Nip19
import io.lawallet.wallet.core.auth.NostrConnectUri
import io.lawallet.wallet.core.Nip46Test
import androidx.compose.ui.test.hasTestTag
import android.view.WindowManager
import android.os.Build
import android.content.ClipboardManager
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.testing.FakeInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

class OnboardingFlowTest : FlowTest() {
    @Test fun createAccountAsksToConfirmTheBackupThenWelcomes() {
        launch(loggedIn = false)
        waitForTag("landing-create")
        shot("landing")
        tag("landing-create").performClick()
        waitForTag("signup-random")
        tag("signup-random").performClick()
        waitForTag("create-continue")
        tag("create-continue").assertIsNotEnabled()
        tag("confirm-saved").performClick()
        tag("create-continue").assertIsEnabled().performClick()

        waitForTag("welcome-enter")
        waitForTag("welcome-logotype")
        shot("welcome")
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertTrue(instance.paths().contains("POST /api/jwt"))
        tag("welcome-enter").performClick()
        waitForTag("home-root")
    }

    @Test fun logInWithAnNsec() {
        val keys = Keys.fromHex(FakeInstance.throwawaySecret())
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-nostr")
        tag("login-nostr").performClick()
        waitForTag("nsec-input")
        tag("nsec-input").performTextInput(keys.nsec)
        tag("nsec-submit").performClick()

        waitForTag("home-root")
        assertEquals(keys.secretHex, c.session.secretHex())
        assertEquals("nsec", c.prefs.loginMethod)
    }

    @Test fun aKeyThatIsNotOneStaysOnTheLoginScreen() {
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-nostr")
        tag("login-nostr").performClick()
        waitForTag("nsec-input")
        tag("nsec-input").performTextInput("nsec1notakey")
        tag("nsec-submit").performClick()

        waitForText("Failed to login")
        assertNull(c.session.secretHex())
        assertTrue(instance.paths().none { it == "POST /api/jwt" })
        shot("login_nostr_error")
    }

    /**
     * LaWallet's own instance: the landing shows the logo, never the name typed beside the isotype. A cleared community
     * name comes back from the instance as "", which is no community too.
     */
    @Test fun landingWithoutACommunityShowsTheLogo() {
        instance.settings = instance.settings + ("community_name" to "")
        launch(loggedIn = false)
        // After the launch: the container's own first fetch may still land with the old settings.
        kotlinx.coroutines.runBlocking { c.session.refreshSettings() }
        waitForTag("landing-logo")
        assertTrue(rule.onAllNodes(hasText("Test Community")).fetchSemanticsNodes().isEmpty())
        shot("landing_lawallet")
    }

    @Config(qualifiers = "+es")
    @Test fun landingInSpanish() {
        launch(loggedIn = false)
        waitForTag("landing-create")
        shot("landing")
    }

    private fun secureWindow() = c.activityBridge.activity!!.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    // regression: d5b19e0 fix(security): keep secrets out of screenshots and clipboard previews
    @Test fun regression_d5b19e0_theNewKeyIsKeptOutOfScreenshots() {
        launch(loggedIn = false)
        waitForTag("landing-create")
        assertFalse(secureWindow())
        tag("landing-create").performClick()
        waitForTag("signup-random")
        tag("signup-random").performClick()
        waitForTag("nsec")
        rule.runOnIdle { assertTrue(secureWindow()) }
    }

    // blur() draws nothing different before Android 12.
    // regression: d5b19e0 fix(security): keep secrets out of screenshots and clipboard previews
    @Test fun regression_d5b19e0_beforeAndroid12TheHiddenKeyIsNotDrawn() {
        val sdk = Build.VERSION.SDK_INT
        launch(loggedIn = false)
        waitForTag("landing-create")
        tag("landing-create").performClick()
        waitForTag("signup-random")
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
        try {
            tag("signup-random").performClick()
            waitForTag("nsec")
            val modifiers = tag("nsec").fetchSemanticsNode().layoutInfo.getModifierInfo().map { it.modifier.toString() }
            assertTrue(modifiers.toString(), modifiers.any { "alpha=0.0" in it })
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk) }
    }

    /** The bunker login's QR tab, answered with a bare "ack" by an older signer. */
    private fun answeredWithAck(): Nip46Test.FakeBunker {
        val b = Nip46Test.FakeBunker(nip44 = true).start()
        c.prefs.bunkerRelays = listOf(b.relayUrl)
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-nostr")
        tag("login-nostr").performClick()
        waitForTag("login-bunker")
        tag("login-bunker").performScrollTo().performClick()
        waitForTag("bunker-tab-1")
        tag("bunker-tab-1").performClick()
        waitForTag("bunker-status")
        rule.onNode(hasText("Copy")).performScrollTo().performClick()
        val uri = NostrConnectUri.parse(context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        b.scanNostrConnect(uri.copy(secret = "ack"))
        waitForTag("bunker-confirm")
        waitForText(Nip19.npub(b.userKeys.pubkey), substring = true)
        assertFalse("POST /api/jwt" in instance.paths())
        return b
    }

    // regression: 3dc352d fix(bunker): confirm the account when a signer does not echo the secret
    @Test fun regression_3dc352d_anOlderSignersAccountIsConfirmedBeforeLoggingIn() {
        val b = answeredWithAck()
        tag("modal-action").performClick()
        waitForTag("home-root")
        assertEquals(b.userKeys.pubkey, c.session.signer.value?.pubkey)
        b.server.shutdown()
    }

    // regression: 3dc352d fix(bunker): confirm the account when a signer does not echo the secret
    @Test fun regression_3dc352d_anAccountThatIsNotTheUsersIsNotLoggedInTo() {
        val b = answeredWithAck()
        androidx.test.espresso.Espresso.pressBack()
        waitForTag("bunker-status") // a fresh code
        assertTrue(rule.onAllNodes(hasTestTag("bunker-confirm")).fetchSemanticsNodes().isEmpty())
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
        assertFalse("POST /api/jwt" in instance.paths())
        b.server.shutdown()
    }

    // regression: dbbe667 fix(nav): follow notifications after logging in without a restart
    @Test fun regression_dbbe667_aNotificationOpensAfterLoggingInInTheSameProcess() {
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-nostr")
        tag("login-nostr").performClick()
        waitForTag("nsec-input")
        tag("nsec-input").performTextInput(Keys.fromHex(FakeInstance.throwawaySecret()).nsec)
        tag("nsec-submit").performClick()
        waitForTag("home-root")
        Intents.routes.trySend(R0.SETTINGS)
        waitForTag("settings-locking")
    }
}
