package io.lawallet.wallet.core.plugin

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.nwc.NwcException
import io.lawallet.wallet.testing.FakeAndroidKeyStore
import io.lawallet.wallet.testing.FakeQuickJs
import io.lawallet.wallet.testing.JsError
import io.lawallet.wallet.testing.JsFun
import io.lawallet.wallet.testing.ShadowQuickJs
import io.lawallet.wallet.testing.ShadowQuickJsLoader
import io.lawallet.wallet.testing.TestContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One plugin's calls, timeouts and host API (docs/plugin-api.md), with [FakeQuickJs] as the engine. */
@RunWith(AndroidJUnit4::class)
@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])
class JsPluginTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer().apply { start() }
    private var answer: String? = null
    private var promptMs = 0L
    private val prompts = mutableListOf<PromptSpec>()
    private val logins = mutableListOf<Pair<String, String>>()
    private var session: String? = null
    private fun host(allowHttp: Boolean = true) = PluginHost(
        context, TestContainer.localOnlyHttp(), allowHttp,
        webLogin = { _, url, js -> logins += url to js; session },
        prompt = { _, spec -> prompts += spec; delay(promptMs); answer },
    )
    private val host = host()

    @Before fun keystore() = FakeAndroidKeyStore.install()
    @After fun stop() { scope.cancel(); server.shutdown(); FakeQuickJs.reset() }

    private fun manifest(id: String = ID, secrets: Boolean = true, pollSec: Int = 0) = PluginManifest(
        id, "Test", version = "1.0.0", provides = listOf("wallet"), wallet = PluginManifest.WalletSpec(listOf("get_balance", "pay_invoice")),
        background = PluginManifest.Background(pollSec),
        permissions = PluginManifest.Permissions(hosts = listOf(server.hostName), secrets = secrets, webLogin = PluginManifest.WebLogin("https://login.example.com/start")),
    )

    private fun plugin(vararg exports: Pair<String, JsFun>, m: PluginManifest = manifest(), host: PluginHost = this.host) = JsPlugin(m, FakeQuickJs.bundle(*exports), host, scope)
    private fun JsPlugin.go(fn: String, vararg args: String, timeoutMs: Long = 10_000) = runBlocking { call(fn, JsonArray(args.map(::JsonPrimitive)), timeoutMs) }
    private fun failure(block: suspend () -> Unit) = assertThrows(NwcException::class.java) { runBlocking { block() } }
    private fun code(block: suspend () -> Unit) = failure(block).code
    private fun json(s: String) = Json.parseToJsonElement(s)
    /** What a plugin's function [f] ends in, as a code. */
    private fun outcome(m: PluginManifest = manifest(), host: PluginHost = this.host, f: JsFun) = code { plugin("f" to f, m = m, host = host).call("f", JsonArray(emptyList()), 10_000) }

    // ---- calls ----

    @Test fun aWalletCallGoesToRequestWithItsMethodAndParams() = runBlocking {
        val asked = mutableListOf<JsonArray>()
        val w = JsWallet(plugin("request" to { a ->
            asked += a
            if (a[0].jsonPrimitive.content == "get_balance") json("""{"balance":21000}""") else throw JsError("RATE_LIMITED", "slow down")
        }))
        assertEquals(21_000L, w.getBalanceMsat())
        val e = failure { w.payInvoice("lnbc1", 5_000) }
        assertEquals("RATE_LIMITED" to "slow down", e.code to e.message) // the plugin's own
        assertEquals("pay_invoice", asked[1][0].jsonPrimitive.content)
        assertEquals(json("""{"invoice":"lnbc1","amount":5000}"""), asked[1][1])
        assertEquals("not in the manifest: never reaches the plugin", "NOT_IMPLEMENTED", code { w.lookupInvoice("00") })
        assertEquals(2, asked.size)
        assertEquals("one engine for every call", 1, FakeQuickJs.engines.size)
    }

    @Test fun whatAPluginThrowsBecomesACode() {
        assertEquals("INTERNAL", outcome { error("plain") })
        assertEquals("INTERNAL", outcome { throw JsError(null, "no code") })
        assertEquals("NOT_IMPLEMENTED", code { plugin().call("account", JsonArray(emptyList()), 10_000) })
        assertEquals("NOT_IMPLEMENTED", outcome { call("camera") }) // no such host function
        assertEquals("null", plugin("f" to { null }).go("f"))
    }

    @Test fun theLimitsAreSetBeforeThePluginsCodeRuns() {
        plugin("f" to { null }).go("f")
        val e = FakeQuickJs.engines.single()
        assertTrue(e.limitedBeforeCode)
        assertEquals(32 * 1024 * 1024, e.memoryLimit)
        assertEquals(512 * 1024, e.stackLimit)
    }

    // regression: 8ff823e fix(plugins): give up on a plugin stuck in a loop instead of waiting for it
    @Test fun regression_8ff823e_aHungCallTimesOutAndABusyLoopStopsThePlugin() {
        val stuck = CountDownLatch(1)
        val p = plugin("hang" to { suspendCancellableCoroutine<Unit> { }; null }, "spin" to { stuck.await(10, TimeUnit.SECONDS); stuck.countDown(); null }, "ok" to { null })
        assertEquals("TIMEOUT", code { p.call("hang", JsonArray(emptyList()), 300) })
        assertFalse("only waiting: its thread is free", p.dead)
        assertEquals("null", p.go("ok"))
        assertEquals("TIMEOUT", code { p.call("spin", JsonArray(emptyList()), 300) })
        assertEquals("the call gave up, the plugin didn't", 1L, stuck.count)
        assertTrue(p.dead)
        assertEquals("INTERNAL", code { p.call("ok", JsonArray(emptyList()), 300) })
        stuck.countDown()
    }

    @Test fun closingDestroysTheEngine() {
        val p = plugin("ok" to { null })
        p.go("ok")
        p.close()
        assertEquals("INTERNAL", code { p.call("ok", JsonArray(emptyList()), 300) })
        val until = System.currentTimeMillis() + 10_000
        while (FakeQuickJs.running > 0 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(0, FakeQuickJs.running)
    }

    @Test fun theWalletTracksItsConnectionAndItsSession() = runBlocking {
        var next: JsError? = JsError("NETWORK", "no route")
        var signedOut = 0
        val w = JsWallet(plugin("request" to { next?.let { throw it }; json("""{"balance":1000}""") })) { signedOut++ }
        assertEquals(ID, w.id)
        assertTrue(w.connected.value)
        assertEquals("NETWORK", code { w.getBalanceMsat() })
        assertFalse(w.connected.value)
        assertEquals("no route", w.lastError.value)
        next = JsError("UNAUTHORIZED", "expired")
        assertEquals("UNAUTHORIZED", code { w.getBalanceMsat() })
        assertEquals(1, signedOut)
        next = null
        w.getBalanceMsat()
        assertTrue(w.connected.value)
        assertNull(w.lastError.value)
    }

    @Test fun pollGivesPaymentsAndDropsOtherKinds() = runBlocking {
        val w = JsWallet(plugin("poll" to {
            json("""[{"notification_type":"news","notification":{}},{"notification_type":"payment_received","notification":{"payment_hash":"ab","amount":1000}},{"notification_type":"payment_sent","notification":{"payment_hash":"cd"}}]""")
        }, m = manifest(pollSec = 60)))
        assertEquals(listOf("payment_received" to "ab", "payment_sent" to "cd"), w.notifications().take(2).toList().map { it.type to it.tx.paymentHash })
        val quiet = JsWallet(plugin("poll" to { json("[]") }))
        assertNull("no pollSec: never asked", withTimeoutOrNull(300) { quiet.notifications().first() })
        assertEquals(1, FakeQuickJs.engines.size)
    }

    // ---- host.fetch ----

    // regression: 3352f69 fix(plugins): send a plugin's Content-Type as it wrote it
    @Test fun regression_3352f69_fetchSendsWhatThePluginSaysAndGivesTheAnswerBack() {
        server.enqueue(MockResponse().setResponseCode(418).setBody("hi").setHeader("X-Reply", "yes"))
        val p = plugin("f" to { a -> fetch(a[0].jsonPrimitive.content, json("""{"method":"post","headers":{"Content-Type":"application/json","User-Agent":"plugin/1"},"body":"{}"}""").jsonObject) })
        val r = json(p.go("f", server.url("/a?b=c").toString())).jsonObject
        assertEquals(418, r["status"]!!.jsonPrimitive.int) // every status resolves
        assertEquals("hi", r["body"]!!.jsonPrimitive.content)
        assertEquals("yes", r["headers"]!!.jsonObject["x-reply"]!!.jsonPrimitive.content) // lowercased
        val sent = server.takeRequest()
        assertEquals("POST /a?b=c", "${sent.method} ${sent.path}")
        assertEquals("{}", sent.body.readUtf8())
        assertEquals("application/json", sent.getHeader("content-type"))
        assertEquals("plugin/1", sent.getHeader("user-agent"))
        assertNull(sent.getHeader("cookie"))
    }

    @Test fun aPostWithoutABodySendsAnEmptyOne() {
        server.enqueue(MockResponse())
        plugin("f" to { a -> fetch(a[0].jsonPrimitive.content, json("""{"method":"POST","body":null}""").jsonObject) }).go("f", server.url("/").toString())
        assertEquals(0L, server.takeRequest().bodySize)
    }

    @Test fun fetchReachesOnlyTheHostsInTheManifest() {
        val here = server.url("/").toString()
        assertEquals("FORBIDDEN", outcome { fetch("https://example.com/") })
        assertEquals("FORBIDDEN", outcome { fetch("https://${server.hostName}.example.com/") })
        assertEquals("FORBIDDEN", outcome { fetch("file:///etc/hosts") })
        assertEquals("a release build needs HTTPS", "FORBIDDEN", outcome(host = host(allowHttp = false)) { fetch(here) })
        assertEquals(0, server.requestCount)
    }

    @Test fun fetchDoesNotFollowARedirect() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
        val r = json(plugin("f" to { a -> fetch(a[0].jsonPrimitive.content) }).go("f", server.url("/b").toString())).jsonObject
        assertEquals(302, r["status"]!!.jsonPrimitive.int)
        assertEquals(server.url("/elsewhere").toString(), r["headers"]!!.jsonObject["location"]!!.jsonPrimitive.content)
        assertEquals(1, server.requestCount)
    }

    @Test fun aReplyIsCutAtTwoMegabytes() {
        server.enqueue(MockResponse().setBody("x".repeat(2 * 1024 * 1024 + 5)))
        val r = json(plugin("f" to { a -> fetch(a[0].jsonPrimitive.content) }).go("f", server.url("/").toString())).jsonObject
        assertEquals(2 * 1024 * 1024, r["body"]!!.jsonPrimitive.content.length)
    }

    @Test fun aServerThatCantBeReachedIsANetworkError() {
        val url = server.url("/").toString()
        server.shutdown()
        assertEquals("NETWORK", outcome { fetch(url) })
    }

    @Test fun aRequestThatMakesNoSenseIsRefusedNotCrashed() {
        val url = server.url("/").toString()
        assertEquals("INTERNAL", outcome { fetch(url, json("""{"body":"a GET has none"}""").jsonObject) })
        assertEquals("INTERNAL", outcome { fetch(url, json("""{"headers":{"bad header":"x"}}""").jsonObject) })
        assertEquals("INTERNAL", outcome { fetch(url, json("""{"headers":{"x":{}}}""").jsonObject) })
        assertEquals(0, server.requestCount)
    }

    // ---- storage ----

    @Test fun storageIsEachPluginsOwn() {
        val exports: Array<Pair<String, JsFun>> = arrayOf(
            "put" to { storeSet("k", "v1"); secretSet("k", "s3cret"); null },
            "get" to { JsonPrimitive("${storeGet("k")} ${secretGet("k")}") },
            "wipe" to { storeSet("k", null); secretSet("k", null); null },
        )
        val p = plugin(*exports)
        p.go("put")
        assertEquals("\"v1 s3cret\"", p.go("get"))
        val file = context.getSharedPreferences(PluginHost.prefsName(ID), Context.MODE_PRIVATE).all
        assertEquals("v1", file["v:k"])
        assertFalse("wrapped on disk", "s3cret" in file["s:k"].toString())
        assertEquals("\"null null\"", plugin(*exports, m = manifest(OTHER)).go("get"))
        p.go("wipe")
        assertEquals("\"null null\"", p.go("get"))
        p.go("put")
        host.clear(ID)
        assertEquals("\"null null\"", p.go("get"))
    }

    @Test fun secretsNeedThePermission() {
        val m = manifest(OTHER, secrets = false)
        assertEquals("FORBIDDEN", outcome(m) { secretSet("k", "v"); null })
        assertEquals("FORBIDDEN", outcome(m) { secretGet("k"); null })
        val p = plugin("f" to { JsonPrimitive(uuid()) }, m = m)
        assertNotEquals(p.go("f"), p.go("f"))
    }

    // ---- the user ----

    @Test fun aPromptPausesTheTimeout() {
        promptMs = 1_200 // the user typing: longer than the call's own timeout
        answer = "123456"
        val p = plugin("f" to { prompt()["value"] })
        assertEquals("\"123456\"", p.go("f", timeoutMs = 300))
        answer = null
        assertEquals("CANCELLED", code { p.call("f", JsonArray(emptyList()), 300) })
        assertFalse(p.dead)
    }

    @Test fun whatAPromptAsksAndAnswers() {
        answer = PromptSpec.RESEND
        val p = plugin("f" to { a -> prompt(json(a[0].jsonPrimitive.content).jsonObject) })
        assertEquals("""{"action":"resend"}""", p.go("f", """{"title":"Code","message":"${"m".repeat(400)}","input":"code","error":"Wrong","actions":["resend"]}"""))
        assertEquals(PromptSpec("Code", "m".repeat(300), "code", "Wrong", resend = true), prompts.last())
        answer = "ana"
        assertEquals("""{"value":"ana"}""", p.go("f", """{"title":null}"""))
        assertEquals(PromptSpec("Test", null, "text", null, resend = false), prompts.last()) // the plugin's name
    }

    @Test fun aWebLoginOnlyOpensTheSiteInTheManifest() {
        session = "to\"ken"
        val p = plugin("f" to { a -> JsonPrimitive(webLogin(a[0].jsonPrimitive.content, "localStorage.T")) })
        assertEquals("\"to\\\"ken\"", p.go("f", "https://login.example.com/other"))
        assertEquals(listOf("https://login.example.com/other" to "localStorage.T"), logins)
        for (url in listOf("https://example.com/", "https://login.example.com.evil.example/", "javascript:alert(1)")) assertEquals("FORBIDDEN", outcome { webLogin(url); null })
        assertEquals("FORBIDDEN", outcome(manifest().let { it.copy(permissions = it.permissions.copy(webLogin = null)) }) { webLogin("https://login.example.com/"); null })
        assertEquals(1, logins.size)
        session = null
        assertEquals("CANCELLED", outcome { webLogin("https://login.example.com/"); null })
    }

    // regression: c1ec8d5 fix(plugins): keep a plugin's web login on its own site over HTTPS
    @Test fun regression_c1ec8d5_aWebLoginNeverOpensOverPlainHttp() {
        session = "token"
        assertEquals("FORBIDDEN", outcome { webLogin("http://login.example.com/start"); null })
        assertEquals(0, logins.size)
    }

    private companion object {
        const val ID = "io.example.wallet"
        const val OTHER = "io.example.other"
    }
}
