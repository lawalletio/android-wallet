package io.lawallet.wallet.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowLog

/** What a copied report, the trail and the phone's log say after something went wrong, and what they never say. */
@RunWith(RobolectricTestRunner::class)
class DiagnosticsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val instance = FakeInstance().start()
    private val key = FakeInstance.throwawaySecret()
    private val invoice = FakeInstance.invoice(2_100, "Coffee")
    private val secrets = listOf(key, invoice, "someone@example.com", "2100 sats", "secret-k1", "10.0.0.7")
    private val everything = "pay $invoice for someone@example.com with $key, 2100 sats at https://10.0.0.7/cb?k1=secret-k1"

    private val handler = Thread.getDefaultUncaughtExceptionHandler()
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var c: AppContainer

    /** The process starts, with what the phone kept. */
    private fun start() {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        c = TestContainer.create(app, instance, scope)
        Diagnostics.start(app, c)
    }

    @After fun tearDown() {
        scope.cancel()
        Thread.setDefaultUncaughtExceptionHandler(handler)
        Trail.sink = null
        instance.close()
    }

    private fun trail() = Trail.run { flush(); tail(false, 200) }.joinToString("\n")
    private fun logged() = ShadowLog.getLogs().joinToString("\n") { "${it.msg}\n${it.throwable?.let(android.util.Log::getStackTraceString).orEmpty()}" }
    private fun assertClean(text: String) = secrets.forEach { assertFalse("$it in: $text", it in text) }

    private fun died(at: Long, reason: Int, description: String = "", trace: String? = null, importance: Int = 125) =
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder().setTimestamp(at).setReason(reason).setDescription(description).setImportance(importance)
                .setPss(200_000).setRss(300_000).setProcessStateSummary("fgs=1;relay=1".toByteArray())
                .setTraceInputStream(trace?.byteInputStream()).build(),
        )

    // regression: 6c6dc2c fix(diag): keep an error's message out of the phone's log
    @Test fun regression_6c6dc2c_anErrorsMessageIsNotLogged() {
        start()
        ShadowLog.clear()
        Diagnostics.nonFatal(IllegalStateException(everything, IllegalArgumentException(everything)))
        val log = logged()
        assertTrue(log, "java.lang.IllegalStateException" in log && "caused by java.lang.IllegalArgumentException" in log)
        assertTrue(log, "DiagnosticsTest" in log) // where it happened is still there
        assertClean(log)
        assertClean(trail())
        assertTrue("error: java.lang.IllegalStateException at " in trail())
    }

    // regression: c263379 fix(diag): log only the kind of error when the exit history can't be read
    @Test fun regression_c263379_anUnreadableExitHistoryIsLoggedWithoutItsMessage() {
        died(1_000, ApplicationExitInfo.REASON_CRASH)
        app.getSharedPreferences("lawallet", 0).edit().putString("last-exit-ts", "not a time").commit()
        ShadowLog.clear()
        start()
        eventually { "exit history" in logged() }
        val log = logged()
        assertTrue(log, "exit history java.lang.ClassCastException" in log)
        assertFalse(log, "cannot be cast" in log)
    }

    @Test fun aCrashIsWrittenDownWithoutItsMessageAndHandedOn() {
        var handed: Throwable? = null
        Thread.setDefaultUncaughtExceptionHandler { _, e -> handed = e }
        start()
        val crash = IllegalStateException(everything)
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread("OkHttp https://10.0.0.7/cb?k1=secret-k1"), crash)
        assertEquals(crash, handed) // Android still ends the app
        assertTrue("E crash: java.lang.IllegalStateException" in trail())
        assertClean(trail())
    }

    @Test fun theLastExitsAreKeptOnceAndTheReportIsSafeToPaste() {
        val main = "\"main\" prio=5 tid=1 Blocked\n  at io.lawallet.wallet.Something($everything)"
        died(1_000, ApplicationExitInfo.REASON_ANR, "Input dispatching timed out $everything", "----- pid 1 -----\n\"OkHttp $everything\"\n  at x\n\n$main\n\n\"other\" $everything\n")
        died(2_000, ApplicationExitInfo.REASON_LOW_MEMORY, importance = 400)
        died(3_000, ApplicationExitInfo.REASON_EXIT_SELF)
        start()
        eventually { Diagnostics.exits(c.prefs).size == 2 }
        val (anr, memory) = Diagnostics.exits(c.prefs)
        assertEquals("anr" to "low_memory", anr.reason to memory.reason)
        assertTrue(anr.abnormal)
        assertFalse(memory.abnormal) // put away by Android while closed: nothing went wrong
        assertEquals("fgs=1;relay=1", anr.state)
        assertTrue(Diagnostics.summary(anr), "importance 125" in Diagnostics.summary(anr) && "292 MB" in Diagnostics.summary(anr))
        eventually { c.prefs.lastAnrTrace != null }
        assertTrue(c.prefs.lastAnrTrace!!.startsWith("\"main\""))
        assertFalse("other" in c.prefs.lastAnrTrace!!)

        Trail.add("nwc", "failed: $everything")
        Trail.flush()
        val report = Diagnostics.report(c.prefs)
        assertTrue(report, "low_memory" in report && "Last ANR, main thread:" in report && "Input dispatching timed out" in report && "This run:" in report)
        assertClean(report)

        // The next start adds only what's new.
        died(4_000, ApplicationExitInfo.REASON_CRASH, everything)
        start()
        eventually { Diagnostics.exits(c.prefs).size == 3 }
        assertEquals(listOf(1_000L, 2_000L, 4_000L), Diagnostics.exits(c.prefs).map { it.at })
        assertClean(c.prefs.exitLog.joinToString())
    }

    // A build without a reports server has nowhere to send them, so it doesn't offer.
    @Test fun withoutAServerNothingIsOffered() {
        org.junit.Assume.assumeFalse(Diagnostics.available)
        died(1_000, ApplicationExitInfo.REASON_CRASH)
        start()
        eventually { Diagnostics.exits(c.prefs).size == 1 }
        assertTrue(Diagnostics.prompt.value.isEmpty())
        assertNull(Diagnostics.screen("home"))
    }

    @Test fun theTrailSaysThatAPaymentCameNotHowMuch() {
        start()
        runBlocking { c.loginThrowaway(key) }
        eventually { "session: auth=loggedin method=nsec" in trail() && "wallet: client ready" in trail() }
        runBlocking { c.wallet.simulatePayment(true, 2_100) }
        eventually { "payment: payment_received" in trail() }
        assertFalse(trail(), "2100" in trail() || "2,100" in trail() || "Dev payment" in trail())
        assertClean(trail())
        // The summary the system keeps for the next start: over 128 bytes it refuses it.
        val state = trail().lines().first { " state: " in it }.substringAfter(" state: ")
        assertTrue(state, state.toByteArray().size <= 128 && state.startsWith("fgs=0;relay="))
    }

    @Test fun switchingReportsOnWithoutAServerSendsNothing() {
        org.junit.Assume.assumeFalse(Diagnostics.available)
        start()
        c.prefs.setCrashReports(true)
        Diagnostics.event("fgs.start_denied")
        assertTrue("E event: fgs.start_denied" in trail())
        assertFalse(io.sentry.Sentry.isEnabled())
    }
}
