package io.lawallet.wallet.ui.flows

import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.net.toUri
import io.lawallet.wallet.R
import io.lawallet.wallet.core.plugin.PluginManifest
import io.lawallet.wallet.core.plugin.PluginSource
import io.lawallet.wallet.testing.FakePluginServer
import io.lawallet.wallet.testing.FakeQuickJs
import io.lawallet.wallet.testing.JsError
import io.lawallet.wallet.testing.JsFun
import io.lawallet.wallet.testing.ShadowQuickJs
import io.lawallet.wallet.testing.ShadowQuickJsLoader
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Settings → Plugins: installing, updating, signing in and removing plugins, and what they ask the user. */
@Config(shadows = [ShadowQuickJs::class, ShadowQuickJsLoader::class])
class PluginsFlowTest : FlowTest() {
    private val server = FakePluginServer()

    @Before fun usePlugins() {
        c.scope.cancel()
        c = TestContainer.create(context, instance, http = server.http())
        okhttp3.OkHttp.initialize(context) // its domain list, which a startup provider sets up in the app
    }
    @After fun stopPlugins() { server.close(); FakeQuickJs.reset() }

    private fun manifest(version: String = "1.0.0", id: String = ID, login: Boolean = true, hosts: List<String> = listOf("api.example.com")) = PluginManifest(
        id, "Kiosk", "Pays from a kiosk.", version, provides = listOf("wallet"), wallet = PluginManifest.WalletSpec(listOf("get_balance", "pay_invoice")),
        permissions = PluginManifest.Permissions(hosts, secrets = true, webLogin = PluginManifest.WebLogin(LOGIN).takeIf { login }),
    )
    private fun json(s: String) = Json.parseToJsonElement(s)

    /** A plugin with a session: it signs in on the web and says who that is. */
    private val session: Array<Pair<String, JsFun>> = arrayOf(
        "login" to { secretSet("token", webLogin(LOGIN, "localStorage.TOKEN")); null },
        "logout" to { secretSet("token", null); null },
        "account" to { json(secretGet("token").let { """{"signedIn":${it != null},"label":${JsonPrimitive(it)}}""" }) },
        "request" to { json("""{"balance":123456000}""") },
    )
    private fun publish(m: PluginManifest = manifest(), vararg exports: Pair<String, JsFun> = session) = server.publish(m, FakeQuickJs.bundle(*exports))
    private fun install(m: PluginManifest = manifest(), vararg exports: Pair<String, JsFun> = session) =
        runBlocking { c.plugins.install(c.plugins.resolver.resolve(PluginSource.parse(publish(m, *exports))!!).single()) }
    private fun signedIn(token: String? = "ana") = c.plugins.host.sync(manifest(), "secrets.set", """["token",${JsonPrimitive(token)}]""")
    private fun version(id: String = ID) = c.plugins.get(id)?.manifest?.version

    private fun open() { launch(); waitForTag("balance"); go(R0.PLUGINS); waitForTag("plugins-add") }
    /** The plugin's dialog. */
    private fun openPlugin() { open(); press("plugin-$ID"); waitForRes(R.string.plugins_check_update) }

    // ---------- the web login ----------

    private fun find(v: View?): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun web(): WebView { var w: WebView? = null; waitUntil { w = find(ShadowDialog.getLatestDialog()?.window?.decorView); w != null }; return w!! }
    /** The page's script gives [value] the next time it runs. */
    private fun WebView.answers(value: String) {
        val web = shadowOf(this)
        waitUntil { web.lastEvaluatedJavascriptCallback != null }
        rule.runOnUiThread { web.lastEvaluatedJavascriptCallback.onReceiveValue(value) }
    }

    // ---------- installing ----------

    @Test fun installingShowsWhatItAsksForThenSignsIn() {
        val url = publish()
        open()
        assertTrue(textShown(str(R.string.plugins_empty)))
        press("plugins-add")
        waitForTag("plugin-url")
        tag("plugin-url").performTextInput("https://example.com/index.js")
        assertTrue("not a plugin source", disabled("plugin-continue"))
        tag("plugin-url").performTextReplacement(url)
        waitForEnabled("plugin-continue")
        press("plugin-continue")
        waitForTag("candidate-$ID")
        assertNull("nothing installed by looking", c.plugins.get(ID))
        press("candidate-$ID")
        waitForTag("plugin-install")
        for (line in listOf(str(R.string.plugins_perm_hosts, "api.example.com"), str(R.string.plugins_perm_login, "login.example.com"), str(R.string.plugins_perm_secrets)))
            assertTrue(line, textShown("• $line"))
        assertTrue(textShown(str(R.string.plugins_perm_warning)))
        press("plugin-install")
        val w = web()
        assertEquals(LOGIN, shadowOf(w).lastLoadedUrl)
        assertTrue(textShown(str(R.string.plugins_login_host, "login.example.com")))
        w.answers("null") // still typing the password
        w.answers("\"ana\"")
        toast(str(R.string.plugins_signed_in, "Kiosk"))
        waitForTag("plugin-signed-in-$ID")
        assertTrue(textShown("ana"))
        assertFalse(tagged("plugin-login-web"))
    }

    @Test fun closingTheSheetInstallsNothing() {
        val url = publish()
        open()
        go(R0.pluginAdd(url))
        waitForTag("candidate-$ID")
        press("candidate-$ID")
        waitForTag("plugin-install")
        closeDialog()
        assertNull(c.plugins.get(ID))
        assertFalse(server.paths.any { it.endsWith("index.js") })
    }

    @Test fun aRepositoryListsItsPluginsAndWhatIsInstalled() {
        val a = manifest(login = false)
        val b = manifest(id = "com.example.other", login = false).copy(name = "Other")
        val url = server.commit("o/r", "c1", Triple("a", a, FakeQuickJs.bundle()), Triple("b", b, FakeQuickJs.bundle()))
        open()
        go(R0.pluginAdd(url))
        waitForTag("candidate-${b.id}")
        press("candidate-$ID")
        waitForTag("plugin-install")
        press("plugin-install")
        waitForTag("plugin-$ID") // back on the list
        assertEquals("c1", c.plugins.get(ID)!!.candidate.ref)
        go(R0.pluginAdd(url))
        waitForTag("candidate-$ID")
        waitForRes(R.string.plugins_is_installed)
        assertFalse(tag("candidate-$ID").fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
        assertTrue(textShown(str(R.string.plugins_install)))
        // The same version from a newer commit is an update.
        server.commit("o/r", "c2", Triple("a", a, FakeQuickJs.bundle()))
        back()
        go(R0.pluginAdd("$url/"))
        waitForRes(R.string.plugins_update)
    }

    @Test fun aSourceThatIsNotOneSaysWhy() {
        open()
        go(R0.pluginAdd("https://github.com/o/nothing"))
        waitForText("Not found")
        server.offline = true
        back()
        go(R0.pluginAdd(server.url("/x/manifest.json")))
        waitForText("offline")
    }

    @Test fun anInstallThatFailsKeepsTheSheet() {
        val url = publish()
        server.files["/$ID/index.js"] = { MockResponse().setResponseCode(503) }
        open()
        go(R0.pluginAdd(url))
        waitForTag("candidate-$ID")
        press("candidate-$ID")
        waitForTag("plugin-install")
        press("plugin-install")
        waitUntil { ShadowToast.getTextOfLatestToast() != null }
        assertNull(c.plugins.get(ID))
        waitForEnabled("plugin-install")
    }

    // regression: 54f24bc fix(plugins): updating a plugin from its URL doesn't ask to sign in again
    @Test fun regression_54f24bc_anUpdateFromTheUrlKeepsTheSession() {
        install()
        signedIn()
        val url = publish(manifest("2.0.0"))
        open()
        waitForTag("plugin-signed-in-$ID")
        go(R0.pluginAdd(url))
        waitForRes(R.string.plugins_update)
        press("candidate-$ID")
        waitForTag("plugin-install")
        press("plugin-install")
        waitUntil { version() == "2.0.0" }
        waitForTag("plugins-add")
        waitForTag("plugin-signed-in-$ID")
        assertNull(c.plugins.loginRequest.value)
    }

    // ---------- updating ----------

    @Test fun checkingForUpdates() {
        install()
        openPlugin()
        pressRes(R.string.plugins_check_update)
        toast(str(R.string.plugins_up_to_date, "Kiosk"))
        publish(manifest("2.0.0", hosts = emptyList())) // asks for less: no question
        waitUntil { rule.onAllNodes(androidx.compose.ui.test.hasText(str(R.string.plugins_check_update)) and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        pressRes(R.string.plugins_check_update)
        toast(str(R.string.plugins_updated, "Kiosk", "2.0.0"))
        assertEquals("2.0.0", version())
    }

    @Test fun anUpdateThatIsNotThereAnyMoreFails() {
        install()
        server.files.clear()
        openPlugin()
        pressRes(R.string.plugins_check_update)
        toast(str(R.string.plugins_install_failed))
        assertEquals("1.0.0", version())
    }

    // regression: 0036fa8 fix(plugins): ask before an update gives a plugin more permissions
    @Test fun regression_0036fa8_anUpdateThatAsksForMoreShowsItFirst() {
        install()
        publish(manifest("2.0.0", hosts = listOf("api.example.com", "more.example.com")))
        openPlugin()
        pressRes(R.string.plugins_check_update)
        waitForTag("plugin-install")
        assertTrue(textShown("• " + str(R.string.plugins_perm_hosts, "api.example.com, more.example.com")))
        assertEquals("nothing changed yet", "1.0.0", version())
        press("modal-close")
        waitForRes(R.string.plugins_check_update) // back on the plugin, as it was
        assertEquals("1.0.0", version())
        pressRes(R.string.plugins_check_update)
        waitForTag("plugin-install")
        press("plugin-install")
        toast(str(R.string.plugins_updated, "Kiosk", "2.0.0"))
        assertEquals(2, c.plugins.get(ID)!!.manifest.permissions.hosts.size)
    }

    @Test fun regression_0036fa8_closingTheDialogDuringAnUpdateDoesNotCallItFailed() {
        install()
        publish(manifest("2.0.0"))
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val file = server.files["/$ID/index.js"]!!
        server.files["/$ID/index.js"] = { asked.countDown(); go.await(20, TimeUnit.SECONDS); file() }
        openPlugin()
        pressRes(R.string.plugins_check_update)
        waitUntil { asked.count == 0L }
        closeDialog()
        go.countDown()
        toast(str(R.string.plugins_updated, "Kiosk", "2.0.0"))
        assertFalse(ShadowToast.showedToast(str(R.string.plugins_install_failed)))
        assertEquals("2.0.0", version())
    }

    // regression: 363ba80 fix(plugins): a plugin removed while it's being updated stays removed
    @Test fun regression_363ba80_removingOneDuringItsUpdateIsNotAFailedInstall() {
        install()
        publish(manifest("2.0.0"))
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val file = server.files["/$ID/index.js"]!!
        server.files["/$ID/index.js"] = { asked.countDown(); go.await(20, TimeUnit.SECONDS); file() }
        openPlugin()
        val jobs = c.scope.coroutineContext[kotlinx.coroutines.Job]!!
        val before = jobs.children.toSet()
        pressRes(R.string.plugins_check_update)
        waitUntil { asked.count == 0L }
        val update = jobs.children.toSet() - before
        assertTrue(update.isNotEmpty())
        press("plugin-remove")
        press("plugin-remove-confirm")
        waitUntil { c.plugins.get(ID) == null }
        go.countDown()
        waitUntil { update.all { it.isCompleted } } // over, whatever it decided
        rule.waitForIdle()
        assertNull(c.plugins.get(ID))
        assertFalse(tagged("plugin-$ID"))
        assertFalse(ShadowToast.showedToast(str(R.string.plugins_install_failed)))
        assertFalse(ShadowToast.showedToast(str(R.string.plugins_updated, "Kiosk", "2.0.0")))
    }

    // ---------- on, off, gone ----------

    @Test fun turningOneOffAndRemovingIt() {
        install()
        signedIn()
        open()
        waitForTag("plugin-signed-in-$ID")
        rule.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState) and hasAnyAncestor(hasTestTag("plugin-$ID")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnClick)
        waitUntil { !tagged("plugin-signed-in-$ID") }
        assertFalse(c.plugins.get(ID)!!.enabled)
        press("plugin-$ID")
        waitForTag("plugin-remove")
        press("plugin-remove")
        waitForTag("plugin-remove-confirm")
        press("modal-close")
        assertEquals("1.0.0", version())
        waitForTag("plugin-remove")
        press("plugin-remove")
        waitForTag("plugin-remove-confirm")
        press("plugin-remove-confirm")
        waitForRes(R.string.plugins_empty)
        assertNull(c.plugins.get(ID))
        assertNull(c.plugins.host.sync(manifest(), "secrets.get", """["token"]"""))
    }

    // ---------- the session ----------

    @Test fun signingInAndOutFromItsDialog() {
        install()
        openPlugin()
        waitForTag("plugin-sign-in")
        assertTrue(textShown(str(R.string.plugins_signed_out)))
        assertFalse(tagged("plugin-balance"))
        press("plugin-sign-in")
        web().answers("\"ana\"")
        toast(str(R.string.plugins_signed_in, "Kiosk"))
        press("plugin-$ID")
        waitForText(str(R.string.plugins_signed_in_as, "ana"))
        waitForText("0.00123456 BTC")
        press("plugin-sign-out")
        toast(str(R.string.plugins_signed_out_of, "Kiosk"))
        waitForTag("plugin-sign-in")
    }

    @Test fun leavingTheWebLoginSaysItDidNotSignIn() {
        install()
        openPlugin()
        waitForTag("plugin-sign-in")
        press("plugin-sign-in")
        web()
        rule.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        toast(str(R.string.plugins_sign_in_failed, "Kiosk"))
        waitUntil { c.plugins.loginRequest.value == null }
    }

    @Test fun aSignOutThatFailsSaysSo() {
        install(manifest(), "account" to { json("""{"signedIn":true}""") }, "logout" to { throw JsError("NETWORK", "no route") }, "request" to { throw JsError("NETWORK", "no route") })
        openPlugin()
        waitForText(str(R.string.plugins_signed_in_as, "Kiosk")) // no label: its own name
        waitForText(str(R.string.plugins_balance_failed, "no route"))
        press("plugin-sign-out")
        toast(str(R.string.plugins_sign_out_failed, "Kiosk"))
    }

    private fun request(url: String, mainFrame: Boolean = true) = object : WebResourceRequest {
        override fun getUrl() = url.toUri()
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    // regression: c1ec8d5 fix(plugins): keep a plugin's web login on its own site over HTTPS
    @Test fun regression_c1ec8d5_theWebLoginStaysOnItsSite() {
        install()
        openPlugin()
        waitForTag("plugin-sign-in")
        press("plugin-sign-in")
        val w = web()
        val client = shadowOf(w).webViewClient
        fun blocked(url: String, mainFrame: Boolean = true) = client.shouldOverrideUrlLoading(w, request(url, mainFrame))
        for (u in listOf("https://login.example.com/2fa", "https://example.com/", "https://sso.example.com/x")) assertFalse(u, blocked(u))
        for (u in listOf("https://evil.example/", "http://login.example.com/", "https://example.com.evil.example/", "intent://x")) assertTrue(u, blocked(u))
        assertFalse("a captcha's frame", blocked("https://captcha.example.net/", mainFrame = false))

        // A form's post isn't asked about: its page is stopped, and the script never runs in it.
        waitUntil { shadowOf(w).lastEvaluatedJavascript != null }
        rule.runOnUiThread { w.loadUrl("https://evil.example/") }
        val before = shadowOf(w).lastEvaluatedJavascriptCallback
        rule.runOnUiThread { client.onPageStarted(w, "https://evil.example/", null) }
        val end = System.currentTimeMillis() + 2_500
        waitUntil { System.currentTimeMillis() > end }
        assertTrue(before === shadowOf(w).lastEvaluatedJavascriptCallback)
        assertTrue("still asking", c.plugins.loginRequest.value != null)
    }

    @Test fun aLoginPageThatCrashesEndsTheSignIn() {
        install()
        openPlugin()
        waitForTag("plugin-sign-in")
        press("plugin-sign-in")
        val w = web()
        val client = shadowOf(w).webViewClient
        rule.runOnUiThread {
            // What the log gets on the way: none of it ends the sign-in.
            client.onPageStarted(w, LOGIN, null); client.onPageFinished(w, LOGIN); client.doUpdateVisitedHistory(w, "$LOGIN#2fa", false)
            client.onReceivedHttpError(w, request(LOGIN), android.webkit.WebResourceResponse("text/html", "utf-8", 500, "Oops", emptyMap(), null))
        }
        assertTrue(c.plugins.loginRequest.value != null)
        rule.runOnUiThread { assertTrue(client.onRenderProcessGone(w, object : android.webkit.RenderProcessGoneDetail() { override fun didCrash() = true; override fun rendererPriorityAtExit() = 0 })) }
        toast(str(R.string.plugins_sign_in_failed, "Kiosk"))
    }

    // ---------- host.prompt ----------

    // regression: 4766daa fix(plugins): don't crash when a plugin asks for a code
    @Test fun regression_4766daa_aPluginAsksForACode() {
        val answers = java.util.concurrent.CopyOnWriteArrayList<String>()
        install(manifest(), "login" to {
            for (error in listOf("null", "\"Wrong code\"")) answers += prompt(json("""{"title":"Your code","message":"We sent it by email","input":"code","error":$error,"actions":["resend"]}""") as kotlinx.serialization.json.JsonObject).toString()
            answers += runCatching { prompt() }.exceptionOrNull().let { (it as JsError).code!! }
            null
        }, "account" to { json("""{"signedIn":false}""") })
        openPlugin()
        waitForTag("plugin-sign-in")
        press("plugin-sign-in")
        waitForTag("plugin-prompt-input")
        assertTrue(textShown(str(R.string.plugins_prompt_from, "Kiosk"))) // which plugin asks
        assertTrue(textShown("Your code") && textShown("We sent it by email"))
        assertTrue(disabled("plugin-prompt-continue"))
        press("plugin-prompt-resend")
        waitForText("Wrong code")
        tag("plugin-prompt-input").performTextInput("12 34-56")
        tag("plugin-prompt-input").performImeAction()
        waitUntil { answers.size == 2 }
        waitForTagText("plugin-prompt-input", "") // a new question starts empty
        waitUntil { textShown("Kiosk") && !tagged("plugin-prompt-resend") }
        closeDialog()
        waitUntil { answers.size == 3 }
        assertEquals(listOf("""{"action":"resend"}""", """{"value":"123456"}""", "CANCELLED"), answers.toList())
    }

    // ---------- the developer's own ----------

    @Test fun theDevServersPluginsInstallAndReloadInOneTap() {
        open()
        waitForText(str(R.string.plugins_local_offline, io.lawallet.wallet.BuildConfig.PLUGINS_DEV_URL))
        server.develop()
        press("local-refresh")
        waitForRes(R.string.plugins_local_empty)
        publish(manifest())
        server.develop(ID)
        press("local-refresh")
        waitForTag("local-install-$ID")
        press("local-install-$ID")
        web().answers("\"ana\"")
        waitForTag("plugin-signed-in-$ID")
        publish(manifest("1.0.1"))
        press("local-refresh")
        waitForText(str(R.string.plugins_version, "1.0.1"))
        assertTrue(textShown(str(R.string.plugins_reload)))
        press("local-install-$ID")
        waitUntil { version() == "1.0.1" }
        waitForTag("plugin-signed-in-$ID") // the session is kept, and it isn't asked for again
        assertNull(c.plugins.loginRequest.value)
        server.files["/$ID/index.js"] = { MockResponse().setResponseCode(500) }
        waitForEnabled("local-install-$ID")
        press("local-install-$ID")
        toast("HTTP 500")
        assertEquals("1.0.1", version())
    }

    private companion object {
        const val ID = "com.example.kiosk"
        const val LOGIN = "https://login.example.com/start"
    }
}
