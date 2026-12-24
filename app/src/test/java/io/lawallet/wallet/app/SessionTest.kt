package io.lawallet.wallet.app

import kotlinx.coroutines.coroutineScope
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.nostr.Keys
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SessionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var instance: FakeInstance
    private val scopes = mutableListOf<CoroutineScope>()
    private val instances = mutableListOf<FakeInstance>()

    private fun container(i: FakeInstance = instance) = TestContainer.create(context, i, CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it })
    private fun newInstance() = FakeInstance().start().also { instances += it }

    @Before fun setUp() { instance = newInstance() }
    @After fun tearDown() { scopes.forEach { it.cancel() }; instances.forEach { it.close() } }

    @Test fun loginWithNsecMintsAJwtAndLoadsTheAccount() = runBlocking<Unit> {
        val c = container()
        val keys = c.loginThrowaway()
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertNotNull(c.prefs.jwt)
        assertEquals("nsec", c.prefs.loginMethod)
        assertEquals("satoshi@${instance.server.hostName}", c.session.me.value?.lightningAddress)
        assertEquals(keys.secretHex, c.session.secretHex())
        // The NIP-98 header is signed by this key, and the key is stored wrapped, never in the clear.
        assertTrue(instance.requests.single { it.path == "/api/jwt" }.auth!!.startsWith("Nostr "))
        assertFalse(c.prefs.signerSecretBlob!!.contains(keys.secretHex))
    }

    @Test fun aRestartRestoresTheSessionFromTheWrappedKey() = runBlocking<Unit> {
        val keys = container().loginThrowaway()
        val restarted = container()
        withTimeout(5_000) { restarted.session.auth.first { it == AuthState.LoggedIn } }
        withTimeout(5_000) { restarted.session.signer.first { it != null } }
        assertEquals(keys.pubkey, restarted.session.signer.value?.pubkey)
    }

    private fun meAnswers(status: Int) { instance.answer = { if (it.path == "/api/users/me" || it.path == "/api/jwt") instance.error(status, "no") else null } }

    // The key is wiped only when the instance says this account is no longer welcome, not when it is down.
    @Test fun aRestartSignsOutOnlyWhenTheInstanceRefusesTheAccount() = runBlocking<Unit> {
        fun asked() = instance.requests.count { it.path == "/api/users/me" }
        val keys = container().loginThrowaway()
        val before = asked()
        meAnswers(500)
        val down = container()
        withTimeout(5_000) { while (asked() == before) delay(10) } // the start's own check
        repeat(3) { assertTrue(runCatching { down.session.refreshMe() }.isFailure) } // answered after it, so it's been dealt with
        assertEquals(AuthState.LoggedIn, down.session.auth.value)
        assertEquals(keys.secretHex, down.session.secretHex())

        meAnswers(403)
        val refused = container()
        withTimeout(5_000) { while (refused.prefs.signerSecretBlob != null) delay(10) }
        withTimeout(5_000) { refused.session.auth.first { it == AuthState.LoggedOut } }
        assertNull(refused.session.secretHex())
        assertNull(refused.prefs.loginMethod)
    }

    // A Keystore that can't open the key right now: ask to sign in, but don't throw the wrapped key away.
    @Test fun aKeyThatCannotBeOpenedIsNotWiped() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        c.prefs.signerSecretBlob = "damaged"
        val restarted = container()
        withTimeout(5_000) { restarted.session.auth.first { it == AuthState.LoggedOut } }
        assertNull(restarted.session.signer.value)
        assertEquals("damaged", restarted.prefs.signerSecretBlob)
    }

    @Test fun aRefusedLoginLeavesTheAccountThatWasThere() = runBlocking<Unit> {
        val c = container()
        val keys = c.loginThrowaway()
        val stored = c.prefs.signerSecretBlob
        meAnswers(403)
        assertTrue(runCatching { c.session.loginWithSecret(FakeInstance.throwawaySecret(), "passkey") }.isFailure)
        assertEquals(keys.secretHex, c.session.secretHex())
        assertEquals(stored to "nsec", c.prefs.signerSecretBlob to c.prefs.loginMethod)
    }

    // Saved blind, it would replace a profile nobody has read with only what was edited, or sign another account's.
    @Test fun aProfileIsNotPublishedUnreadNorByAnotherKey() = runBlocking<Unit> {
        val c = container()
        assertEquals("Not signed in", runCatching { c.session.saveProfile(mapOf("name" to "Ana")) }.exceptionOrNull()?.message)
        c.loginThrowaway()
        assertEquals("Profile not loaded", runCatching { c.session.saveProfile(mapOf("name" to "Ana")) }.exceptionOrNull()?.message)
        c.session.logout()
        instance.accountPubkey = Keys.generate().pubkey
        c.loginThrowaway()
        assertEquals("This key can't sign the account's profile", runCatching { c.session.saveProfile(mapOf("name" to "Ana")) }.exceptionOrNull()?.message)
    }

    @Test fun openingHomeDoesNotAskForTheAccountTheStartJustRead() = runBlocking<Unit> {
        fun asked() = instance.requests.count { it.path == "/api/users/me" }
        val c = container()
        c.loginThrowaway()
        val before = asked()
        c.session.refreshMeIfOld()
        assertEquals(before, asked())
        c.session.refreshMe()
        assertEquals(before + 1, asked())
        // A failed read doesn't count.
        instance.close()
        assertTrue(runCatching { c.session.refreshMe() }.isFailure)
        assertTrue(runCatching { c.session.refreshMeIfOld() }.isFailure)
    }

    @Test fun logoutClearsTheKeyAndTheSession() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        c.session.logout()
        assertEquals(AuthState.LoggedOut, c.session.auth.value)
        assertNull(c.session.secretHex())
        assertNull(c.session.me.value)
        assertNull(c.prefs.signerSecretBlob)
        assertNull(c.prefs.jwt)
        assertNull(c.prefs.loginMethod)
        assertNull(c.prefs.secretCached("me"))
        // The instance stays.
        assertEquals(instance.url, c.prefs.instanceUrl)
    }

    @Test fun regression_b37563b_aMintFinishingAfterLogoutStoresNoToken() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        fun mints() = instance.requests.count { it.path == "/api/jwt" }
        val before = mints()
        instance.jwtDelayMs = 500
        c.prefs.jwt = null // the next request mints (ours, or a background refresh's)
        val inFlight = async(Dispatchers.Default) { runCatching { c.session.api.value.me() } }
        withTimeout(5_000) { while (mints() == before) delay(10) } // on the wire, its answer held back
        c.session.logout()
        inFlight.await()
        delay(instance.jwtDelayMs) // every mint that was in flight has answered
        assertNull(c.prefs.jwt)
    }

    @Test fun switchInstanceKeepsTheKeyAndLogsInThere() = runBlocking<Unit> {
        val c = container()
        val keys = c.loginThrowaway()
        val other = newInstance().apply { username = "other" }
        assertEquals(other.url, c.session.switchInstance(other.url + "/"))
        assertEquals(other.url, c.prefs.instanceUrl)
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertEquals(keys.secretHex, c.session.secretHex())
        assertTrue(other.requests.any { it.path == "/api/jwt" })
        assertEquals("other@${other.server.hostName}", c.session.me.value?.lightningAddress)
    }

    @Test fun switchInstanceRejectsABadUrlAndKeepsTheCurrentOne() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        try { c.session.switchInstance("  "); fail() } catch (_: IllegalArgumentException) {}
        assertEquals(instance.url, c.prefs.instanceUrl)
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
    }

    @Test fun normalizeUrl() {
        assertEquals("https://lawallet.example", Session.normalizeUrl(" lawallet.example/ "))
        assertEquals("http://localhost:8080", Session.normalizeUrl("http://localhost:8080/"))
        assertEquals("https://lawallet.example:8443", Session.normalizeUrl("https://lawallet.example:8443"))
        assertEquals("https://lawallet.example", Session.normalizeUrl("https://lawallet.example:443"))
        assertNull(Session.normalizeUrl(""))
    }

    // regression: 7711079 fix(offline): leave offline mode as soon as the app is opened
    @Test fun regression_7711079_retryIfOfflineLeavesOfflineModeAsSoonAsTheInstanceAnswers() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        instance.offline = true
        c.session.refreshSettings()
        assertTrue(c.session.offline.value)

        instance.offline = false
        c.session.retryIfOffline()
        // Well before the 15 s background poll.
        withTimeout(3_000) { c.session.offline.first { !it } }
    }

    // regression: 7711079 fix(offline): leave offline mode as soon as the app is opened
    @Test fun regression_7711079_probingAnUnreachableInstanceDoesNotTurnOfflineModeOn() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        val dead = newInstance().apply { offline = true }
        try { c.session.switchInstance(dead.url); fail() } catch (_: java.io.IOException) {}
        assertFalse(c.session.offline.value)
        assertEquals(instance.url, c.prefs.instanceUrl)
    }

    // regression: 143eee5 fix(profile): passkey logins show the account's primary profile
    @Test fun regression_143eee5_aSecondaryKeyShowsTheAccountsPrimaryProfile() = runBlocking<Unit> {
        val primary = Keys.generate().pubkey
        instance.accountPubkey = primary
        val c = container()
        val passkey = c.loginThrowaway()
        assertEquals(passkey.pubkey, c.session.signer.value?.pubkey)
        withTimeout(3_000) { c.session.accountPubkey.first { it == primary } }
    }

    // regression: 143eee5 fix(profile): passkey logins show the account's primary profile
    @Test fun regression_143eee5_aPrimaryKeyShowsItsOwnProfile() = runBlocking<Unit> {
        val c = container()
        val keys = c.loginThrowaway()
        withTimeout(3_000) { c.session.accountPubkey.first { it == keys.pubkey } }
    }

    /** Logged in on the fake [instance] reached at a public name (localhost is exempt from the origin check). */
    private suspend fun publicContainer(): AppContainer {
        val http = TestContainer.localOnlyHttp().newBuilder().apply {
            interceptors().add(0) { chain ->
                val r = chain.request()
                if (r.url.host != "wallet.example") chain.proceed(r)
                else chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("http").host(instance.server.hostName).port(instance.server.port).build()).build())
            }
        }.build()
        val c = TestContainer.create(context, instance, CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }, http)
        c.session.switchInstance(PUBLIC)
        return c
    }

    private fun advertise(origin: String) { instance.settings = instance.settings + ("endpoint" to origin) }

    // regression: f9eafbd fix(session): sign logins for the server being contacted
    @Test fun regression_f9eafbd_aLoginIsSignedForTheServerContactedNotTheOneItAdvertises() = runBlocking<Unit> {
        advertise(OTHER)
        val c = publicContainer()
        c.loginThrowaway()
        assertEquals(setOf(PUBLIC), instance.loginOrigins.toSet())
        assertNull(c.session.originPrompt.value)
    }

    // regression: f9eafbd fix(session): sign logins for the server being contacted
    @Test fun regression_f9eafbd_anotherOriginIsSignedForOnlyOnceTheUserTrustsIt() = runBlocking<Unit> {
        advertise(OTHER)
        instance.acceptedOrigin = OTHER
        val c = publicContainer()
        val login = async(Dispatchers.Default) { c.loginThrowaway() }
        val prompt = withTimeout(5_000) { c.session.originPrompt.first { it != null }!! }
        assertEquals(PUBLIC to OTHER, prompt.instance to prompt.origin)
        assertFalse(OTHER in instance.loginOrigins)
        prompt.answer(true)
        withTimeout(5_000) { login.await() }
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertEquals(OTHER, instance.loginOrigins.last())
        // Remembered: the next token needs no question.
        c.prefs.jwt = null
        withTimeout(5_000) { c.session.refreshMe() }
        assertNull(c.session.originPrompt.value)
    }

    // An account saved before the check: its server only takes logins signed for its other address.
    // regression: f9eafbd fix(session): sign logins for the server being contacted
    @Test fun regression_f9eafbd_decliningTheOtherOriginKeepsTheAccountSignedIn() = runBlocking<Unit> {
        val c = publicContainer()
        c.loginThrowaway()
        advertise(OTHER)
        instance.acceptedOrigin = OTHER
        c.prefs.jwt = null
        val refresh = async(Dispatchers.Default) { runCatching { c.session.refreshMe() } }
        withTimeout(5_000) { c.session.originPrompt.first { it != null }!! }.answer(false)
        assertTrue(withTimeout(5_000) { refresh.await() }.exceptionOrNull() is Session.OriginDeclinedException)
        // Not asked again by every background request, nor signed for behind the user's back.
        assertTrue(withTimeout(5_000) { runCatching { c.session.refreshMe() } }.exceptionOrNull() is Session.OriginDeclinedException)
        assertFalse(OTHER in instance.loginOrigins)
        assertEquals(AuthState.LoggedIn, c.session.auth.value)
        assertNotNull(c.session.secretHex())
    }

    @Test fun aServerOnTheLocalNetworkMayAdvertiseAnotherOriginWithoutAsking() = runBlocking<Unit> {
        advertise(OTHER)
        instance.acceptedOrigin = OTHER
        val c = container()
        c.session.refreshSettings()
        withTimeout(5_000) { c.loginThrowaway() }
        assertEquals(OTHER, instance.loginOrigins.last())
    }

    // regression: 658f7d2 fix(session): don't let an older settings answer replace a newer one
    @Test fun regression_658f7d2_anOlderSettingsAnswerDoesNotReplaceANewerOne() = runBlocking<Unit> {
        val c = container()
        withTimeout(5_000) { c.session.settings.first { it != null } }
        val asked = java.util.concurrent.atomic.AtomicInteger()
        instance.answer = { req ->
            if (req.path != "/api/settings") null
            else if (asked.getAndIncrement() == 0) instance.ok("""{"community_name":"Old"}""").setHeadersDelay(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            else instance.ok("""{"community_name":"New"}""")
        }
        val older = async(Dispatchers.Default) { c.session.refreshSettings() }
        withTimeout(5_000) { while (asked.get() == 0) delay(10) }
        c.session.refreshSettings()
        older.await()
        assertEquals("New", c.session.settings.value?.community_name)
        assertTrue(c.prefs.settingsCache!!.contains("New"))
    }

    /** `/me` asked for on [c] and still unanswered when [change] runs. */
    private suspend fun meAnsweredAfter(c: AppContainer, change: suspend () -> Unit) = coroutineScope {
        fun asked() = instance.requests.count { it.path == "/api/users/me" }
        val before = asked()
        instance.username = "stale"
        instance.meDelayMs = 700
        val inFlight = async(Dispatchers.Default) { runCatching { c.session.refreshMe() } }
        withTimeout(5_000) { while (asked() == before) delay(10) }
        change()
        assertTrue(inFlight.await().isFailure)
    }

    // regression: 1418a42 fix(session): drop account data that arrives after a logout or a switch
    @Test fun regression_1418a42_anAccountAnsweredAfterLogoutIsNotRestored() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        meAnsweredAfter(c) { c.session.logout() }
        assertNull(c.session.me.value)
        assertNull(c.prefs.secretCached("me"))
    }

    // regression: 1418a42 fix(session): drop account data that arrives after a logout or a switch
    @Test fun regression_1418a42_theOldInstancesAccountDoesNotReplaceTheNewOne() = runBlocking<Unit> {
        val c = container()
        c.loginThrowaway()
        val other = newInstance().apply { username = "other" }
        meAnsweredAfter(c) { c.session.switchInstance(other.url) }
        assertEquals("other@${other.server.hostName}", c.session.me.value?.lightningAddress)
        assertTrue(c.prefs.secretCached("me")!!.contains("other@"))
    }

    // regression: e38ba52 fix(session): create what the start uses before starting it
    @Test fun regression_e38ba52_theKeyRestoredWhileTheSessionIsStillBeingBuiltLoadsItsProfile() = runBlocking<Unit> {
        container().loginThrowaway()
        val main = Thread.currentThread()
        // Whatever the constructor launches gets time to finish before the constructor goes on.
        val slowStart = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                Dispatchers.Default.dispatch(context, block)
                if (Thread.currentThread() === main) Thread.sleep(200)
            }
        }
        val escaped = CopyOnWriteArrayList<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + slowStart + CoroutineExceptionHandler { _, e -> escaped += e }).also { scopes += it }
        val c = TestContainer.create(context, instance, scope)
        withTimeout(5_000) { c.session.accountPubkey.first { it != null } }
        assertEquals(emptyList<Throwable>(), escaped)
    }

    private companion object {
        const val PUBLIC = "https://wallet.example"
        const val OTHER = "https://other.example"
    }
}
