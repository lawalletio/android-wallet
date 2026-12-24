package io.lawallet.wallet.ui.flows

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.api.WalletAddress
import io.lawallet.wallet.core.store.Contact
import io.lawallet.wallet.core.auth.FakePasskeys
import io.lawallet.wallet.core.auth.PasskeyPrf
import io.lawallet.wallet.core.auth.Passkeys
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.core.nostr.Nip19
import io.lawallet.wallet.core.nostr.NostrEvent
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.Payload
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/** Signing in by an emailed link, with a NIP-55 signer and with a passkey: accepted, refused and unanswered. */
class SignInFlowTest : FlowTest() {
    private val keys = Keys.fromHex(FakeInstance.throwawaySecret())
    private val token = "t".repeat(43)

    private fun click(text: Int) = rule.onNode(hasText(context.getString(text))).performClick()
    private fun waitFor(text: Int) = waitForText(context.getString(text))
    private fun asked(path: String) = instance.requests.filter { it.path == path }
    private fun shown(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // ---------- the email link ----------

    private fun openEmailForm() {
        instance.settings = instance.settings + ("email_login_enabled" to "true")
        launch(loggedIn = false)
        runBlocking { c.session.refreshSettings() }
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-email")
        tag("login-email").performClick()
        waitForTag("email-input")
    }

    @Test fun aLinkIsAskedForOnceAndTheAddressCanBeCorrected() {
        instance.answer = { if (it.path == "/api/auth/email/request") instance.ok("{}") else null }
        openEmailForm()
        tag("email-input").performTextInput("ana@")
        tag("email-send").assertIsNotEnabled()
        tag("email-input").performTextInput("Wallet.example")
        tag("email-send").performClick()
        waitForTag("email-sent")
        assertTrue(asked("/api/auth/email/request").single().body, "\"ana@wallet.example\"" in asked("/api/auth/email/request").single().body)
        tag("email-resend").assertIsNotEnabled() // for a minute
        click(R.string.email_change)
        waitForTag("email-send")
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
    }

    @Test fun aLinkThatCouldNotBeSentSaysWhyAndCanBeAskedForAgain() {
        var reply: () -> MockResponse = { instance.error(429, "Too many links, wait a minute") }
        instance.answer = { if (it.path == "/api/auth/email/request") reply() else null }
        openEmailForm()
        tag("email-input").performTextInput("ana@wallet.example")
        tag("email-send").performClick()
        waitForText("Too many links, wait a minute")
        instance.offline = true
        tag("email-send").performClick()
        waitFor(R.string.email_send_failed)
        assertFalse(shown("email-sent"))
        instance.offline = false
        reply = { instance.ok("{}") }
        tag("email-send").performClick()
        waitForTag("email-sent")
    }

    /** Opens the emailed link for [host]; the server says who it signs in as, and hands over [keys] when it's used. */
    private fun openLink(isNew: Boolean = false, host: String = instance.host, loggedIn: Boolean = false, preview: () -> MockResponse? = { null }) {
        instance.answer = {
            when (it.path) {
                "/api/auth/email/preview" -> preview() ?: instance.ok("""{"isNew":$isNew,"email":"ana@wallet.example","pubkey":"${keys.pubkey}","displayName":"Ana"}""")
                "/api/auth/email/verify" -> instance.ok("""{"secretHex":"${keys.secretHex}","pubkey":"${keys.pubkey}","isNew":$isNew}""")
                else -> null
            }
        }
        launch(loggedIn)
        waitForTag(if (loggedIn) "home-root" else "landing-login")
        Intents.payloads.trySend(Payload("http://$host/wallet/auth/email#token=$token"))
    }

    @Test fun aLinkSignsInOnlyOnceItsConfirmed() {
        openLink()
        waitForTag("email-auth-confirm")
        waitForText("Ana")
        assertTrue(asked("/api/auth/email/verify").isEmpty()) // looking doesn't use it up
        assertNull(c.session.secretHex())
        tag("email-auth-confirm").performClick()
        waitForTag("home-root")
        assertEquals(keys.secretHex, c.session.secretHex())
        assertEquals("email", c.prefs.loginMethod)
        assertTrue(token in asked("/api/auth/email/verify").single().body)
    }

    @Test fun aNewAddressGetsItsWalletAndAWelcome() {
        openLink(isNew = true)
        waitFor(R.string.email_auth_new_title)
        tag("email-auth-confirm").performClick()
        waitForTag("welcome-enter")
        assertEquals(keys.secretHex, c.session.secretHex())
    }

    @Test fun aUsedLinkLeadsToANewOne() {
        openLink { instance.error(410, "gone") }
        waitFor(R.string.email_auth_invalid_title)
        assertFalse(shown("email-auth-confirm"))
        tag("email-new-link").performClick()
        waitForTag("email-input")
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
    }

    @Test fun aLinkOpenedOfflineIsStillGoodLater() {
        instance.offline = true
        openLink()
        waitFor(R.string.email_auth_offline_title)
        instance.offline = false
        click(R.string.common_retry)
        waitForTag("email-auth-confirm")
    }

    @Test fun anotherCommunitysLinkIsNotSentToThisOne() {
        openLink(host = "other.example")
        waitFor(R.string.email_auth_other_title)
        assertTrue(instance.requests.none { token in it.body })
        // It can't be reached from here: the app stays where it was.
        rule.onNode(hasText(context.getString(R.string.email_auth_switch, "other.example"))).performClick()
        waitForText("tests only reach localhost")
        assertEquals(instance.url, c.prefs.instanceUrl)
    }

    @Test fun aLinkForAnotherAccountReplacesTheOneOnThePhone() {
        openLink(loggedIn = true)
        waitForTag("email-auth-confirm")
        waitFor(R.string.email_auth_switch_note)
        assertEquals(TEST_SECRET, c.session.secretHex())
        tag("email-auth-confirm").performClick()
        waitUntil { c.session.secretHex() == keys.secretHex }
        waitForTag("home-root")
        assertEquals("email", c.prefs.loginMethod)
    }

    /** Signed in with a second address in use, a cash-out order, an address locked to its wallet and a saved contact; then a link for another account is confirmed. */
    private fun switchAccount(login: () -> MockResponse?) {
        instance.addresses = instance.addresses + WalletAddress("shop", mode = "IDLE")
        instance.swaps = listOf(Swap("old-order", "bullbitcoin", status = "COMPLETED"))
        openLink(loggedIn = true)
        waitForTag("email-auth-confirm")
        waitUntil { c.wallet.addresses.value.size == 2 && c.wallet.balance.value == 21_000L }
        runBlocking { c.session.refreshSettings() }
        waitUntil { c.swaps.byId("old-order") != null }
        c.wallet.selectAddress("shop")
        c.prefs.setAddressLocked("shop", true)
        c.prefs.contacts = listOf(Contact("pay@wallet.example"))
        val usual = instance.answer
        instance.answer = { usual(it) ?: if (it.path == "/api/jwt") login() else null }
        tag("email-auth-confirm").performClick()
    }

    // regression: 334f488 fix(session): keep the account on the phone until the new sign-in is in
    @Test fun regression_334f488_aFailedSwitchLeavesTheFirstAccountWorking() {
        var refused: MockResponse? = instance.error(503, "Try later")
        switchAccount { refused }
        waitForText("Try later")
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertEquals(TEST_SECRET to "nsec", c.session.secretHex() to c.prefs.loginMethod)
        assertEquals("shop", c.wallet.selectedAddress.value)
        assertEquals(2, c.wallet.addresses.value.size)
        assertNotNull(c.swaps.byId("old-order"))
        assertEquals(setOf("shop"), c.prefs.lockedAddresses.value)
        assertEquals(1, c.prefs.contacts.size)
        // Its token still opens the server, and its wallet still answers.
        val logins = asked("/api/jwt").size
        instance.wallet.balanceMsat = 5_000_000
        c.scope.launch { c.session.refreshMe(); c.wallet.refreshBalance() }
        waitUntil { c.wallet.balance.value == 5_000L }
        assertEquals(logins, asked("/api/jwt").size)
        // The link was used up by the first try: the second signs in with what it gave.
        refused = null
        tag("email-auth-confirm").performClick()
        waitUntil { c.session.secretHex() == keys.secretHex }
        waitForTag("home-root")
        assertEquals(1, asked("/api/auth/email/verify").size)
    }

    // regression: 334f488 fix(session): keep the account on the phone until the new sign-in is in
    @Test fun regression_334f488_nothingOfTheFirstAccountIsLeftForTheSecond() {
        switchAccount {
            // From here on the instance answers for the second one, which has no addresses to give yet.
            instance.adjustMe = { it.copy(userId = "user-2", lightningAddress = "ana@${instance.host}", primaryUsername = "ana") }
            instance.swaps = emptyList()
            instance.addresses = emptyList()
            null
        }
        waitUntil { c.session.secretHex() == keys.secretHex }
        waitForTag("home-root")
        waitUntil { c.wallet.addresses.value.isEmpty() && c.swaps.swaps.value.isEmpty() }
        assertEquals("user-2", c.session.me.value?.userId)
        assertNull(c.wallet.selectedAddress.value)
        assertNull(c.prefs.selectedAddress)
        assertEquals(emptySet<String>(), c.prefs.lockedAddresses.value)
        assertEquals(emptyList<Contact>(), c.prefs.contacts)
        // After a restart it's the second one, alone.
        val restarted = TestContainer.create(context, instance, c.scope)
        waitUntil { restarted.session.auth.value == AuthState.LoggedIn }
        assertEquals(keys.secretHex, restarted.session.secretHex())
        assertEquals("user-2", restarted.session.me.value?.userId)
        assertTrue(restarted.swaps.swaps.value.isEmpty() && restarted.wallet.addresses.value.isEmpty())
    }

    @Test fun aLinkForTheAccountAlreadyHereIsNotUsedUp() {
        val pk = Keys.fromHex(TEST_SECRET).pubkey
        openLink(loggedIn = true) { instance.ok("""{"isNew":false,"email":"ana@wallet.example","pubkey":"$pk"}""") }
        waitUntil { asked("/api/auth/email/preview").isNotEmpty() }
        waitForTag("home-root")
        assertTrue(asked("/api/auth/email/verify").isEmpty())
        assertEquals(TEST_SECRET, c.session.secretHex())
    }

    // ---------- a NIP-55 signer ----------

    private val signerPkg = "org.example.signer"

    private fun openNostrLogin() {
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitForTag("login-nostr")
        tag("login-nostr").performClick()
        waitForTag("nsec-input")
    }

    private fun installSigner() {
        val signer = ComponentName(signerPkg, "$signerPkg.Main")
        shadowOf(context.packageManager).addActivityIfNotPresent(signer)
        shadowOf(context.packageManager).addIntentFilterForActivity(signer, IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("nostrsigner"); addCategory(Intent.CATEGORY_DEFAULT) })
    }

    private var signs = 0
    /** What the signer does when it's opened to sign. */
    private fun signsWith(k: Keys?) {
        c.activityBridge.launch = { i, done ->
            signs++
            done(k?.let {
                val e = NostrEvent.json.parseToJsonElement(Uri.decode(i.data.toString()).removePrefix("nostrsigner:")).jsonObject
                Intent().putExtra("event", NostrEvent.sign(it, e["kind"]!!.jsonPrimitive.int, e["content"]!!.jsonPrimitive.content, e["tags"]!!.jsonArray.map { t -> t.jsonArray.map { v -> v.jsonPrimitive.content } }).toJson())
            })
        }
    }

    /** Asks the signer who the user is; it answers with [result]. */
    private fun askAmber(result: Intent?) {
        rule.onNode(hasText(context.getString(R.string.login_amber))).performScrollTo().performClick()
        rule.waitForIdle()
        val shadow = shadowOf(c.activityBridge.activity as Activity)
        val request = shadow.nextStartedActivityForResult.intent
        assertEquals("get_public_key", request.getStringExtra("type"))
        rule.runOnUiThread { shadow.receiveResult(request, if (result != null) Activity.RESULT_OK else Activity.RESULT_CANCELED, result) }
    }
    private fun account() = Intent().putExtra("result", Nip19.npub(keys.pubkey)).putExtra("package", signerPkg)

    @Test fun aSignerLogsInAndItsKeyNeverReachesTheApp() {
        installSigner()
        openNostrLogin()
        signsWith(keys)
        askAmber(account())
        waitForTag("home-root")
        assertEquals(keys.pubkey, c.session.signer.value?.pubkey)
        assertEquals(1, signs)
        assertNull(c.session.secretHex())
        assertNull(c.prefs.signerSecretBlob)
        // After a restart it's still that signer that's asked.
        val restarted = TestContainer.create(context, instance, c.scope)
        waitUntil { restarted.session.auth.value == AuthState.LoggedIn }
        assertEquals(keys.pubkey, restarted.session.signer.value?.pubkey)
        assertEquals(keys.pubkey to signerPkg, restarted.prefs.externalSigner)
    }

    @Test fun aSignerThatDeclinesLeavesNobodySignedIn() {
        installSigner()
        openNostrLogin()
        signsWith(null)
        askAmber(null) // didn't say who
        assertEquals(0, signs)
        askAmber(account()) // said who, then didn't sign
        waitForText("The signer did not sign the request")
        signsWith(Keys.generate())
        askAmber(account()) // signed as somebody else
        waitForText("The signer returned an invalid signature")
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
        assertNull(c.session.signer.value)
        assertNull(c.prefs.loginMethod)
        assertNull(c.prefs.externalSigner)
        assertTrue(asked("/api/jwt").isEmpty())
    }

    @Test fun withoutASignerInstalledItSaysSo() {
        openNostrLogin()
        rule.onNode(hasText(context.getString(R.string.login_amber))).performScrollTo().performClick()
        waitFor(R.string.login_amber_missing)
        assertNull(shadowOf(c.activityBridge.activity as Activity).nextStartedActivityForResult)
    }

    // ---------- the key itself, and passkeys ----------

    @Test fun aLoginTheServerRefusesKeepsNoKey() {
        instance.answer = { if (it.path == "/api/jwt") instance.error(403, "This account is suspended") else null }
        openNostrLogin()
        tag("nsec-input").performTextInput(keys.nsec)
        tag("nsec-submit").performClick()
        waitForText("This account is suspended")
        assertNull(c.session.secretHex())
        assertNull(c.prefs.signerSecretBlob)
        instance.answer = { null }
        tag("nsec-submit").performClick()
        waitForTag("home-root")
        assertEquals(keys.secretHex, c.session.secretHex())
    }

    /** The system's passkey sheet, which only a device has: closed by the user until told otherwise. */
    private fun passkeys() = FakePasskeys().also { p ->
        ReflectionHelpers.setField(c, "passkeys", Passkeys({ c.session.api.value }, { "localhost" }) { p })
    }
    private val passkeyKey = PasskeyPrf.deriveSecretHex(FakePasskeys.PRF)

    @Test fun aPasskeyLogsInOnceTheSheetIsAccepted() {
        val sheet = passkeys()
        launch(loggedIn = false)
        waitForTag("landing-login")
        tag("landing-login").performClick()
        waitFor(R.string.onboarding_login_passkey)
        click(R.string.onboarding_login_passkey)
        waitFor(R.string.auth_passkeyErrors_cancelled)
        sheet.found = { FakePasskeys.credential("{}") } // a provider with no PRF
        click(R.string.onboarding_login_passkey)
        waitFor(R.string.auth_passkeyErrors_prf_unsupported)
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
        sheet.found = { FakePasskeys.credential() }
        click(R.string.onboarding_login_passkey)
        waitForTag("home-root")
        assertEquals(passkeyKey to "passkey", c.session.secretHex() to c.prefs.loginMethod)
    }

    @Test fun anAccountIsCreatedWithAPasskeyTheServerTook() {
        val sheet = passkeys()
        var taken = true
        instance.answer = {
            when (it.path) {
                "/api/auth/passkey/registration/options" -> instance.ok("""{"options":{"challenge":"Y2g","rp":{"id":"localhost"},"user":{"id":"dQ","name":"me","displayName":"Me"}}}""")
                "/api/auth/passkey/registration/verify" -> if (taken) instance.error(400, "That passkey is taken") else instance.ok("{}")
                else -> null
            }
        }
        launch(loggedIn = false)
        waitForTag("landing-create")
        tag("landing-create").performClick()
        waitFor(R.string.onboarding_signup_passkey)
        click(R.string.onboarding_signup_passkey)
        waitFor(R.string.onboarding_passkey_submit)
        click(R.string.onboarding_passkey_submit)
        waitFor(R.string.onboarding_passkey_cancelled)
        sheet.created = { FakePasskeys.credential() }
        click(R.string.onboarding_passkey_submit)
        waitForText("That passkey is taken")
        assertNull(c.session.secretHex())
        taken = false
        click(R.string.onboarding_passkey_submit)
        waitForTag("welcome-enter")
        assertEquals(passkeyKey, c.session.secretHex())
    }
}
