package io.lawallet.wallet.core.plugin

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.nwc.NwcException
import io.lawallet.wallet.testing.FakeAndroidKeyStore
import io.lawallet.wallet.testing.FakePluginServer
import io.lawallet.wallet.testing.FakeQuickJs
import io.lawallet.wallet.testing.JsError
import io.lawallet.wallet.testing.JsFun
import io.lawallet.wallet.testing.ShadowQuickJs
import io.lawallet.wallet.testing.ShadowQuickJsLoader
import io.lawallet.wallet.testing.TestContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Installing, updating, running and removing plugins (docs/plugins.md), with [FakeQuickJs] as the engine. */
@RunWith(AndroidJUnit4::class)
@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])
class PluginRegistryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = FakePluginServer()
    private val registry = registry()
    /** A new one reads what the last one saved, as after an app start. */
    private fun registry(allowHttp: Boolean = true) = PluginRegistry(context, server.http(), scope, allowHttp)

    @Before fun keystore() = FakeAndroidKeyStore.install()
    @After fun stop() { scope.cancel(); server.close(); FakeQuickJs.reset() }

    private fun manifest(id: String = ID, version: String = "1.0.0", icon: String? = null, wallet: Boolean = true) = PluginManifest(
        id, "Test", version = version, icon = icon, provides = if (wallet) listOf("wallet") else emptyList(),
        wallet = PluginManifest.WalletSpec(listOf("get_balance")).takeIf { wallet },
        permissions = PluginManifest.Permissions(secrets = true, webLogin = PluginManifest.WebLogin("https://login.example.com")),
    )

    private fun balance(msat: Long): Pair<String, JsFun> = "request" to { json("""{"balance":$msat}""") }
    private fun json(s: String) = Json.parseToJsonElement(s)
    private suspend fun PluginRegistry.add(url: String) = install(resolver.resolve(PluginSource.parse(url)!!).single())
    /** Publishes a plugin with these functions and installs it. */
    private fun install(vararg exports: Pair<String, JsFun>, m: PluginManifest = manifest(), dir: String = m.id) =
        runBlocking { registry.add(server.publish(m, FakeQuickJs.bundle(*exports), dir)) }
    private fun secret(id: String = ID) = registry.host.sync(manifest(id), "secrets.get", """["token"]""")
    private fun keep(id: String = ID) { registry.host.sync(manifest(id), "secrets.set", """["token","t0"]""") }
    private fun eventually(what: () -> Boolean) = runBlocking { withTimeout(10_000) { while (!what()) kotlinx.coroutines.delay(10) } }

    // ---- install and update ----

    @Test fun anInstalledPluginRunsAndIsStillThereAfterARestart() = runBlocking {
        install(balance(21_000), m = manifest(icon = "icon.png"))
        for (r in listOf(registry, registry())) {
            assertEquals(21_000L, r.wallet(ID)!!.getBalanceMsat())
            assertEquals("icon of $ID", r.icon(ID)!!.readText())
            assertEquals("1.0.0", r.get(ID)!!.manifest.version)
        }
    }

    @Test fun aBundleChangedOnTheDeviceNeverRuns() = runBlocking {
        install(balance(21_000))
        File(context.filesDir, "plugins/$ID/index.js").writeText(FakeQuickJs.bundle(balance(1), "login" to { null }))
        assertNull(registry.wallet(ID))
        assertFalse(registry.login(ID))
        assertEquals(0, FakeQuickJs.engines.size)
    }

    @Test fun anUpdateKeepsWhatThePluginStoredAndRunsTheNewCode() = runBlocking {
        install(balance(1_000))
        keep()
        val old = registry.wallet(ID)!!
        assertSame("one instance for everyone", old, registry.wallet(ID))
        install(balance(2_000), m = manifest(version = "2.0.0"))
        val new = registry.wallet(ID)!!
        assertNotSame(old, new)
        assertEquals(2_000L, new.getBalanceMsat())
        assertEquals("\"t0\"", secret())
        eventually { FakeQuickJs.running == 1 } // the old one's engine is gone
        assertThrows(NwcException::class.java) { runBlocking { old.getBalanceMsat() } }
        assertEquals(1, registry.installed.value.size)
    }

    @Test fun aFailedUpdateLeavesTheInstalledOneAlone() = runBlocking {
        install(balance(1_000))
        keep()
        val url = server.publish(manifest(version = "2.0.0"), "x")
        server.files["/$ID/index.js"] = { MockResponse().setResponseCode(500) }
        assertThrows(PluginSourceException::class.java) { runBlocking { registry.add(url) } }
        assertEquals("1.0.0", registry.get(ID)!!.manifest.version)
        assertEquals(1_000L, registry.wallet(ID)!!.getBalanceMsat())
        assertEquals("\"t0\"", secret())
    }

    @Test fun theSameIdFromAnotherSourceStartsClean() {
        install("account" to { json("""{"signedIn":true}""") })
        keep()
        runBlocking { registry.refreshAccount(ID) }
        install(m = manifest(version = "9.9.9"), dir = "elsewhere")
        assertNull(secret())
        assertEquals(emptyMap<String, PluginAccount>(), registry.accounts.value)
        assertEquals(1, registry.installed.value.size)
    }

    @Test fun releaseBuildsOnlyInstallOverHttps() {
        val url = server.publish(manifest(), FakeQuickJs.bundle())
        assertThrows(PluginSourceException::class.java) { runBlocking { registry(allowHttp = false).add(url) } }
        val c = PluginCandidate(manifest(), "s", "not a url")
        assertThrows(PluginSourceException::class.java) { runBlocking { registry.install(c) } }
        assertEquals(emptyList<InstalledPlugin>(), registry.installed.value)
    }

    @Test fun anUpdateWithoutAnIconDropsTheOldOne() {
        install(m = manifest(icon = "icon.png"))
        assertNotNull(registry.icon(ID))
        install(m = manifest(version = "2.0.0"))
        assertNull(registry.icon(ID))
    }

    @Test fun anIconThatDidNotArriveIsFetchedOnTheNextStart() {
        val url = server.publish(manifest(icon = "icon.png"), FakeQuickJs.bundle())
        val icon = server.files.remove("/$ID/icon.png")!!
        runBlocking { registry.add(url) }
        assertNull(registry.icon(ID))
        server.files["/$ID/icon.png"] = icon
        val next = registry()
        eventually { next.icon(ID) != null && next.iconVersion.value > 0 }
    }

    // ---- enable, disable, remove ----

    @Test fun aPluginTurnedOffStopsAndStaysOff() = runBlocking {
        install(balance(1_000))
        registry.wallet(ID)!!.getBalanceMsat()
        registry.setEnabled(ID, false)
        assertNull(registry.wallet(ID))
        eventually { FakeQuickJs.running == 0 }
        install(balance(2_000), m = manifest(version = "2.0.0"))
        assertFalse("an update doesn't turn it on", registry().get(ID)!!.enabled)
        registry.setEnabled(ID, true)
        assertEquals(2_000L, registry.wallet(ID)!!.getBalanceMsat())
    }

    @Test fun removingWipesEverythingOfThatPluginOnly() = runBlocking {
        install(balance(1_000), "account" to { json("""{"signedIn":true,"label":"ana"}""") }, m = manifest(icon = "icon.png"))
        install(balance(2_000), m = manifest(OTHER))
        keep(); keep(OTHER)
        registry.wallet(ID)!!.getBalanceMsat()
        registry.refreshAccount(ID)
        assertEquals(PluginAccount(true, "ana"), registry.accounts.value[ID])
        registry.remove(ID)
        assertNull(registry.wallet(ID))
        assertFalse(File(context.filesDir, "plugins/$ID").exists())
        assertNull(secret())
        assertNull(registry.accounts.value[ID])
        eventually { FakeQuickJs.running == 0 }
        assertEquals(listOf(OTHER), registry().installed.value.map { it.id })
        assertEquals("\"t0\"", secret(OTHER))
        assertEquals(2_000L, registry.wallet(OTHER)!!.getBalanceMsat())
    }

    @Test fun aPluginThatIsNotAWalletHasNone() = runBlocking {
        install("request" to { null }, m = manifest(wallet = false))
        assertNull(registry.wallet(ID))
        assertNull(registry.wallet("com.example.unknown"))
    }

    @Test fun aStuckPluginIsRebuiltOnTheNextUse() = runBlocking {
        val stuck = CountDownLatch(1)
        var first = true
        install("request" to { if (first) { first = false; stuck.await(30, TimeUnit.SECONDS) }; json("""{"balance":5000}""") })
        val w = registry.wallet(ID)!!
        assertEquals("TIMEOUT", assertThrows(NwcException::class.java) { runBlocking { w.request("get_balance", timeoutMs = 300) } }.code)
        try { assertEquals(5_000L, registry.wallet(ID)!!.getBalanceMsat()) } finally { stuck.countDown() }
    }

    // ---- the account ----

    @Test fun signingInAndOut() = runBlocking {
        install(
            "login" to { secretSet("token", webLogin("https://login.example.com/start")); null },
            "logout" to { secretSet("token", null); null },
            "account" to { json(secretGet("token").let { """{"signedIn":${it != null},"label":${JsonPrimitive(it)}}""" }) },
        )
        val login = async(Dispatchers.Default) { registry.login(ID) }
        val asked = withTimeout(10_000) { registry.loginRequest.filterNotNull().first() }
        assertEquals("Test" to "https://login.example.com/start", asked.pluginName to asked.url)
        asked.result.complete("ana")
        assertTrue(login.await())
        assertNull(registry.loginRequest.value)
        assertEquals(PluginAccount(true, "ana"), registry.accounts.value[ID])
        assertEquals("kept for the next start", PluginAccount(true, "ana"), registry().accounts.value[ID])
        assertTrue(registry.logout(ID))
        assertEquals(false, registry.accounts.value[ID]?.signedIn)
        eventually { FakeQuickJs.running == 0 } // each ran on an engine of its own
    }

    @Test fun aCancelledSignInFails() = runBlocking {
        install("login" to { webLogin("https://login.example.com"); null }, "account" to { json("""{"signedIn":false}""") })
        val login = async(Dispatchers.Default) { registry.login(ID) }
        withTimeout(10_000) { registry.loginRequest.filterNotNull().first() }.result.complete(null)
        assertFalse(login.await())
        assertEquals(false, registry.accounts.value[ID]?.signedIn)
    }

    @Test fun signingOutOfAPluginWithoutLogoutWipesWhatItStored() = runBlocking {
        install("account" to { json("""{"signedIn":true}""") }, balance(1))
        keep()
        registry.wallet(ID)
        assertTrue(registry.logout(ID))
        assertNull(secret())
    }

    @Test fun aPluginThatNeverSaysWhoIsSignedInStillSignsOut() = runBlocking {
        install("logout" to { null }) // no `account()`
        assertTrue(registry.logout(ID))
        assertEquals(PluginAccount(false), registry.accounts.value[ID])
    }

    @Test fun aFailedSignOutKeepsTheSession() = runBlocking {
        install("logout" to { throw JsError("NETWORK", "offline") }, "account" to { json("""{"signedIn":true}""") })
        keep()
        assertFalse(registry.logout(ID))
        assertEquals("\"t0\"", secret())
        assertEquals(true, registry.accounts.value[ID]?.signedIn)
    }

    @Test fun aSessionTheWalletRefusesIsSignedOutUntilALogin() = runBlocking {
        install("request" to { throw JsError("UNAUTHORIZED", "expired") }, "login" to { null })
        assertThrows(NwcException::class.java) { runBlocking { registry.wallet(ID)!!.getBalanceMsat() } }
        assertEquals(PluginAccount(false), registry.accounts.value[ID])
        registry.refreshAccount(ID) // no `account()`: nothing says it's back
        assertEquals(PluginAccount(false), registry.accounts.value[ID])
        assertTrue(registry.login(ID))
        assertNull(registry.accounts.value[ID])
    }

    @Test fun aPluginWithoutAnAccountIsAskedOnce() = runBlocking {
        install(balance(1))
        repeat(3) { registry.refreshAccount(ID) }
        assertEquals(1, FakeQuickJs.engines.size)
        assertNull(registry.accounts.value[ID])
    }

    @Test fun aMalformedAccountIsUnknown() = runBlocking {
        for (a in listOf("7", "\"ana\"", """{"signedIn":"maybe"}""", "[]")) {
            install("account" to { json(a) })
            registry.refreshAccount(ID)
            assertNull(a, registry.accounts.value[ID])
        }
    }

    @Test fun aPromptSaysWhichPluginAsks() = runBlocking {
        install("login" to { prompt(); null })
        val login = async(Dispatchers.Default) { registry.login(ID) }
        val asked = withTimeout(10_000) { registry.promptRequest.filterNotNull().first() }
        assertEquals(ID to "Test", asked.pluginId to asked.pluginName)
        asked.result.complete("123456")
        assertTrue(login.await())
        assertNull(registry.promptRequest.value)
    }

    // ---- regressions ----

    // regression: 4265d41 fix(plugins): a removed plugin stops at once and leaves nothing for the next one with its id
    @Test fun regression_4265d41_aSignInUnderWayStoresNothingAfterItsPluginIsRemoved() = runBlocking {
        val answered = CompletableDeferred<String?>()
        install("login" to {
            webLogin("https://login.example.com")
            val r = runCatching { secretSet("token", "late") }
            answered.complete((r.exceptionOrNull() as? JsError)?.code ?: "stored")
            null
        })
        val login = async(Dispatchers.Default) { registry.login(ID) }
        val asked = withTimeout(10_000) { registry.loginRequest.filterNotNull().first() }
        registry.remove(ID)
        assertFalse(withTimeout(5_000) { login.await() }) // it doesn't wait for the page to close
        asked.result.complete("session")
        eventually { FakeQuickJs.running == 0 }
        install()
        assertNull(secret())
        assertEquals(emptyMap<String, PluginAccount>(), registry.accounts.value)
        assertTrue("never told it was stored", !answered.isCompleted || answered.await() != "stored")
    }

    @Test fun regression_4265d41_whatWasLeftBehindIsNotTheNextOnesToRead() {
        keep() // left by a plugin that isn't installed any more
        install()
        assertNull(secret())
    }

    // regression: b709627 fix(plugins): keep a plugin working while its update fetches the icon
    @Test fun regression_b709627_aPluginWorksWhileItsIconDownloads() = runBlocking {
        install(balance(1_000))
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val url = server.publish(manifest(version = "2.0.0", icon = "icon.png"), FakeQuickJs.bundle(balance(2_000)))
        val icon = server.files["/$ID/icon.png"]!!
        server.files["/$ID/icon.png"] = { asked.countDown(); go.await(20, TimeUnit.SECONDS); icon() }
        val update = async(Dispatchers.Default) { registry.add(url) }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        val w = registry.wallet(ID)
        go.countDown()
        assertEquals(2_000L, w?.getBalanceMsat())
        update.await()
        assertNotNull(registry.icon(ID))
    }

    /** Publishes 2.0.0, whose bundle isn't served until [then] has run, and starts updating to it. */
    private suspend fun duringAnUpdate(then: () -> Unit): Result<InstalledPlugin> = kotlinx.coroutines.coroutineScope {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val url = server.publish(manifest(version = "2.0.0", icon = "icon.png"), FakeQuickJs.bundle(balance(2_000)))
        val bundle = server.files["/$ID/index.js"]!!
        server.files["/$ID/index.js"] = { asked.countDown(); go.await(20, TimeUnit.SECONDS); bundle() }
        val update = async(Dispatchers.Default) { runCatching { registry.add(url) } }
        try { assertTrue(asked.await(10, TimeUnit.SECONDS)); then() } finally { go.countDown() }
        update.await()
    }

    // regression: 363ba80 fix(plugins): a plugin removed while it's being updated stays removed
    @Test fun regression_363ba80_aPluginRemovedDuringItsUpdateStaysRemoved() = runBlocking {
        install("account" to { json("""{"signedIn":true}""") })
        keep()
        registry.refreshAccount(ID)
        val update = duringAnUpdate { registry.remove(ID) }
        assertTrue(update.exceptionOrNull().toString(), update.exceptionOrNull() is PluginSourceException)
        for (r in listOf(registry, registry())) {
            assertEquals(emptyList<InstalledPlugin>(), r.installed.value)
            assertEquals(emptyMap<String, PluginAccount>(), r.accounts.value)
        }
        assertFalse(File(context.filesDir, "plugins/$ID").exists())
        assertNull(secret())
        server.publish(manifest(), FakeQuickJs.bundle(balance(1_000))) // served at once again
        install(balance(1_000)) // and it can be installed again
        assertEquals(1_000L, registry.wallet(ID)!!.getBalanceMsat())
    }

    @Test fun aPluginTurnedOffDuringItsUpdateStaysOff() = runBlocking {
        install(balance(1_000))
        assertTrue(duringAnUpdate { registry.setEnabled(ID, false) }.isSuccess)
        assertEquals("2.0.0", registry.get(ID)!!.manifest.version)
        assertFalse(registry.get(ID)!!.enabled)
        assertNull(registry.wallet(ID))
    }

    // regression: 543d246 fix(plugins): don't run a plugin that is turned off to ask who is signed in
    @Test fun regression_543d246_aPluginTurnedOffIsNotAskedWhoIsSignedIn() = runBlocking {
        install("account" to { json("""{"signedIn":true}""") })
        registry.refreshAccount(ID)
        registry.setEnabled(ID, false)
        val before = FakeQuickJs.engines.size
        registry.refreshAccount(ID)
        assertEquals(before, FakeQuickJs.engines.size)
        assertEquals("what was known stays", true, registry.accounts.value[ID]?.signedIn)
    }

    // regression: f05036b fix(plugins): stop downloading a bundle, icon or manifest at its size limit
    @Test fun regression_f05036b_aBundlePastItsLimitIsRefusedWithoutReadingTheRest() {
        val url = server.publish(manifest(icon = "icon.png"), "x")
        // Announces 200 MB, sends 3 and goes quiet: reading on would end in a socket error, not in the limit.
        fun endless() = MockResponse().setBody(Buffer().write(ByteArray(3 * 1024 * 1024))).setHeader("Content-Length", 200L * 1024 * 1024).setSocketPolicy(SocketPolicy.KEEP_OPEN)
        server.files["/$ID/index.js"] = ::endless
        assertEquals("Plugin is too large", assertThrows(PluginSourceException::class.java) { runBlocking { registry.add(url) } }.message)
        assertNull(registry.get(ID))
        val code = FakeQuickJs.bundle(balance(1))
        server.put("/$ID/index.js", code + " ".repeat(2 * 1024 * 1024 - code.length)) // exactly the limit
        server.files["/$ID/icon.png"] = ::endless
        runBlocking { registry.add(url) }
        assertNull("an icon too large isn't kept", registry.icon(ID))
    }

    // regression: 7eadb41 fix(plugins): say a bundle doesn't load instead of taking its functions for missing
    @Test fun regression_7eadb41_aBundleThatDoesNotLoadSaysSoEveryTimeAndKeepsItsData() = runBlocking {
        registry.add(server.publish(manifest(), "not a module"))
        keep()
        val w = registry.wallet(ID)!!
        repeat(2) { assertEquals("INTERNAL", assertThrows(NwcException::class.java) { runBlocking { w.getBalanceMsat() } }.code) }
        assertFalse(registry.logout(ID))
        assertEquals("\"t0\"", secret())
        assertEquals(0, FakeQuickJs.running)
    }

    // regression: a9cb7fc fix(plugins): don't crash a sign-in whose plugin was removed meanwhile
    @Test fun regression_a9cb7fc_aSignInOfARemovedPluginJustFails() = runBlocking {
        assertFalse(registry.login("com.example.unknown"))
        assertFalse(registry.logout("com.example.unknown"))
    }

    private companion object {
        const val ID = "com.example.test"
        const val OTHER = "com.example.other"
    }
}
