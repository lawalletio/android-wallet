package io.lawallet.wallet.ui.flows

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import android.content.ComponentName
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import io.lawallet.wallet.ui.LaWalletRoot
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.TimeZone

/**
 * The whole app (LaWalletRoot: its NavHost, LocalContainer and LocalNav) on Robolectric, against a [FakeInstance].
 * Screenshots: `./gradlew recordRoborazziDebug` writes them to app/src/test/screenshots, `verifyRoborazziDebug` diffs.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w393dp-h852dp-mdpi")
abstract class FlowTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var scenario: ActivityScenario<FragmentActivity>? = null
    private var main = false
    protected fun onActivity(block: (FragmentActivity) -> Unit) { scenario!!.onActivity(block); rule.waitForIdle() }
    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected lateinit var instance: FakeInstance
    protected lateinit var c: AppContainer

    @Before fun startInstance() {
        // Dates in activity rows render the same everywhere.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        // Home's page lives in a global: every test starts on Lightning, whatever the one before switched to.
        io.lawallet.wallet.ui.screens.HomePager.show(io.lawallet.wallet.ui.screens.LIGHTNING)
        io.lawallet.wallet.ui.screens.HomePager.pending = null
        instance = FakeInstance().start()
        c = TestContainer.create(context, instance)
        // No image loading at all (avatars, domain logos): nothing leaves the machine and screenshots don't wait on it.
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(context).components {
                add(coil3.intercept.Interceptor { chain -> coil3.request.ErrorResult(null, chain.request, java.io.IOException("no images in tests")) })
            }.build(),
        )
    }

    @After fun stopInstance() {
        scenario?.close()
        c.scope.cancel()
        instance.close()
    }

    /**
     * Shows the app; [loggedIn] first logs in with a fixed throwaway key (the same avatar in every screenshot).
     * [activity]: the app's own activity, started with this intent (it shows the content itself), instead of a bare one.
     */
    protected fun launch(loggedIn: Boolean = true, activity: android.content.Intent? = null) {
        if (loggedIn) runBlocking { c.loginThrowaway(TEST_SECRET) }
        // In the foreground, as LaWalletApp's process observer sets it: balance polling runs.
        c.wallet.active.value = true
        // Unconfined: runs in the writer's thread, so no value is conflated away before it's recorded.
        c.scope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { c.wallet.balance.collect { balances += it } }
        io.lawallet.wallet.core.diag.Trail.open(java.nio.file.Files.createTempDirectory("trail").toFile(), "flow test")
        // Screens prompt for the device lock through a FragmentActivity, as MainActivity is.
        if (activity != null) { main = true; scenario = ActivityScenario.launch(activity); return }
        shadowOf(context.packageManager).addActivityIfNotPresent(ComponentName(context, FragmentActivity::class.java))
        scenario = ActivityScenario.launch(FragmentActivity::class.java).onActivity(::show)
    }

    // One call site for both: saved state is keyed by where in the code it's composed.
    private fun show(activity: FragmentActivity) {
        c.activityBridge.activity = activity
        activity.setContent { LaWalletRoot(c) }
    }

    /** Android recreates the activity (font size, language, dark mode): screens come back from their saved state. */
    protected fun recreate() {
        scenario!!.recreate().let { if (!main) it.onActivity(::show) }
        rule.waitForIdle()
    }

    /**
     * [rule].waitUntil, but a timeout says where the wallet stood: CI has timed out waiting on NWC replies that never
     * fail locally, and the plain ComposeTimeoutException says nothing about them.
     */
    /** Every balance Home was given, in order (a timeout's message: was the new one there and then replaced?). */
    private val balances = java.util.concurrent.CopyOnWriteArrayList<Long?>()

    private fun await(timeoutMs: Long, condition: () -> Boolean) = try {
        // Each check first runs what's due on the main looper: the app's scope resumes there after a wallet reply,
        // and on CI a reply that had arrived was still waiting there when the wait timed out.
        rule.waitUntil(timeoutMs) { shadowOf(android.os.Looper.getMainLooper()).idle(); condition() }
    } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
        val relay = (c.wallet.client.value as? io.lawallet.wallet.core.nwc.NwcClient)?.relay
        throw AssertionError(
            "balance=${c.wallet.balance.value} error=${c.wallet.relayError.value} client=${c.wallet.client.value != null} " +
                "connected=${relay?.connected?.value} open=${relay?.openSubIds()} queued=${relay?.queuedSubIds()} " +
                "balances=$balances wallet: requests=${instance.wallet.requests} ${instance.wallet.state()} " +
                "mainLooper idle=${shadowOf(android.os.Looper.getMainLooper()).isIdle} trail:\n" +
                io.lawallet.wallet.core.diag.Trail.run { flush(); tail(false, 40) }.joinToString("\n"), e,
        )
    }

    protected fun waitForTag(tag: String, timeoutMs: Long = 10_000) =
        await(timeoutMs) { rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    protected fun waitForText(text: String, timeoutMs: Long = 10_000, substring: Boolean = false) =
        await(timeoutMs) { rule.onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    protected fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) = await(timeoutMs, condition)

    /** The system back button. */
    protected fun back() { scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

    /** A dialog is a window of its own, which [back] doesn't reach: its close button. */
    protected fun closeDialog() { tag("modal-close").performClick(); waitUntil { !tagged("modal-close") } }

    /** Android destroys the activity (the user left it): every screen and its scope are gone, the app's stay. */
    protected fun leaveApp() { scenario?.close(); scenario = null }

    /** [waitUntil] without a screen to wait on: after [leaveApp]. */
    protected fun eventually(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) { shadowOf(android.os.Looper.getMainLooper()).idle(); if (condition()) return; Thread.sleep(20) }
        throw AssertionError("condition not met")
    }

    /** Settles animations, then records/compares `<name>_<lang>.png`. [slack]: the share of pixels allowed to differ, for a screen with a running countdown. */
    protected fun shot(name: String, slack: Float? = null) {
        rule.waitForIdle()
        val file = "src/test/screenshots/${name}_${Locale.getDefault().language}.png"
        if (slack == null) rule.onRoot().captureRoboImage(file)
        else rule.onRoot().captureRoboImage(file, RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = slack)))
    }

    /** The node tagged [tag], looked up in the unmerged tree (clickable rows merge their children's tags away). */
    protected fun tag(tag: String): SemanticsNodeInteraction = rule.onNode(hasTestTag(tag), useUnmergedTree = true)

    protected fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String = context.getString(id, *args)
    protected fun tap(@androidx.annotation.StringRes text: Int) = rule.onNode(hasText(str(text)) and androidx.compose.ui.test.hasClickAction()).performClick()
    /** By its own click action: scrolled into view, a control can still sit under a bar. */
    protected fun press(tag: String) = tag(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    protected fun pressRes(@androidx.annotation.StringRes text: Int) =
        rule.onNode(hasText(str(text)) and androidx.compose.ui.test.hasClickAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    protected fun disabled(tag: String) = rule.onAllNodes(hasTestTag(tag) and androidx.compose.ui.test.isNotEnabled(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    protected fun textShown(text: String, substring: Boolean = false) = rule.onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    protected fun waitForRes(@androidx.annotation.StringRes text: Int) = waitForText(str(text))
    protected fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** The node tagged [tag] is there and takes taps (nothing it does is still under way). */
    protected fun waitForEnabled(tag: String) = waitUntil { rule.onAllNodes(hasTestTag(tag) and androidx.compose.ui.test.isEnabled(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    protected fun toast(text: String) = waitUntil { org.robolectric.shadows.ShadowToast.getTextOfLatestToast() == text }
    /** The server's refusal to remove a wallet that holds [sats] (null: it did not answer). */
    protected fun heldRefusal(sats: Long?) = okhttp3.mockwebserver.MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
        """{"error":{"message":"Still holds sats","code":"CONFLICT","details":{"reason":"BALANCE_NOT_CONFIRMED","balanceSats":$sats}}}""")
    /** The requests [call] ("METHOD /path") got so far. */
    protected fun sent(call: String) = instance.requests.filter { "${it.method} ${it.path}" == call }
    /** Opens a route over Home, as a notification or a link does. */
    protected fun go(route: String) { io.lawallet.wallet.ui.Intents.routes.trySend(route); rule.waitForIdle() }

    /** Waits until the node tagged [tag] shows exactly [text]. */
    protected fun waitForTagText(tag: String, text: String, timeoutMs: Long = 10_000) = await(timeoutMs) {
        rule.onAllNodes(hasTestTag(tag) and hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    companion object {
        /** A throwaway key, fixed so avatars and anything derived from it look the same in every run. */
        val TEST_SECRET = "7e".repeat(32)
    }
}
