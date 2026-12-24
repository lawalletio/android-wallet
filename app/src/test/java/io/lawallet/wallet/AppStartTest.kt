package io.lawallet.wallet

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.store.Prefs
import io.lawallet.wallet.service.BootReceiver
import io.lawallet.wallet.service.Notifications
import io.lawallet.wallet.service.PaymentListenerService
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.NoInternet
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The real [LaWalletApp]: when it listens for payments, and what it says about one that arrives while it's closed.
 * It builds its own container and HTTP client, so [NoInternet] stands between it and the outside.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = LaWalletApp::class)
class AppStartTest {
    private val app: LaWalletApp = ApplicationProvider.getApplicationContext()
    private val instance = FakeInstance().start()
    private val nm = app.getSystemService(NotificationManager::class.java)
    private val c: AppContainer get() = app.container
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        idle()
        c.scope.cancel() // the first start's: logged out, on the default instance
        stopped()
        Prefs(app).instanceUrl = instance.url
    }

    @After fun tearDown() {
        leave()
        c.prefs.setBackgroundListener(false) // the process observers outlive the test
        c.scope.cancel()
        // Whatever was asked to start runs its course: the service keeps its state in statics.
        Robolectric.buildService(PaymentListenerService::class.java).create().destroy()
        Thread.setDefaultUncaughtExceptionHandler(handler)
        instance.close()
    }

    /** The process starts, with what the phone kept. */
    private fun start(loggedIn: Boolean = true, listener: Boolean = true) {
        Prefs(app).setBackgroundListener(listener)
        app.onCreate()
        if (loggedIn) runBlocking { c.loginThrowaway() }
        idle()
    }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun eventually(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) { idle(); if (check()) return; Thread.sleep(20) }
        throw AssertionError(what)
    }
    // Android's own signal: a screen of the app came to the front, or the last one left.
    private val process = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
    private fun open() { process.handleLifecycleEvent(Lifecycle.Event.ON_START); idle() }
    private fun leave() { process.handleLifecycleEvent(Lifecycle.Event.ON_STOP); idle() }
    private fun asked() = generateSequence { shadowOf(app).nextStartedService }.toList()
    private fun stopped() = generateSequence { shadowOf(app).nextStoppedService }.toList()
    private fun service() = Robolectric.buildService(PaymentListenerService::class.java)
    private fun payments() = nm.activeNotifications.map { it.notification }.filter { it.channelId == Notifications.CHANNEL_PAYMENTS }
    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    // ---------- when it listens ----------

    @Test fun itListensOnceTheAppIsOpenedWithAWallet() {
        start()
        eventually("wallet") { c.wallet.client.value != null }
        assertTrue(asked().isEmpty()) // Android refuses a service started from the background
        open()
        assertEquals(PaymentListenerService::class.java.name, asked().last().component!!.className)
        val s = service().create()
        assertTrue(PaymentListenerService.running)
        val n = shadowOf(s.get()).lastForegroundNotification
        assertEquals(Notifications.CHANNEL_LISTENER, n.channelId)
        assertEquals(app.getString(R.string.notif_listener_title), n.title) // no account, no balance
        s.destroy()
        assertFalse(PaymentListenerService.running)
    }

    @Test fun loggingOutStopsListening() {
        start(); open()
        eventually("asked to listen") { asked().isNotEmpty() }
        val s = service().create()
        stopped()
        c.session.logout()
        eventually("stopped") { stopped().isNotEmpty() }
        s.destroy()
    }

    @Test fun switchedOffItNeverStarts() {
        start(listener = false); open()
        eventually("wallet") { c.wallet.client.value != null }
        assertTrue(asked().isEmpty())
        c.prefs.setBackgroundListener(true)
        eventually("switched on") { asked().isNotEmpty() }
    }

    // Android kills an app whose service is stopped between being asked for and showing its notification.
    @Test fun aStopWhileItIsStartingWaitsForItToStart() {
        PaymentListenerService.start(app)
        PaymentListenerService.stop(app)
        assertTrue(stopped().isEmpty())
        val s = service().create()
        assertTrue(shadowOf(s.get()).isStoppedBySelf)
        s.destroy()
        // Asked for again meanwhile, it stays.
        PaymentListenerService.start(app)
        PaymentListenerService.stop(app)
        PaymentListenerService.start(app)
        assertFalse(shadowOf(service().create().get()).isStoppedBySelf)
    }

    @Test fun refusedByAndroidItGivesUpAndCanStartAgain() {
        PaymentListenerService.start(app)
        val s = service()
        shadowOf(s.get()).setThrowInStartForeground(ForegroundServiceStartNotAllowedException("test"))
        s.create()
        assertTrue(shadowOf(s.get()).isStoppedBySelf)
        assertFalse(PaymentListenerService.running)
        PaymentListenerService.stop(app) // not "starting" any more: a real stop
        assertEquals(1, stopped().size)
        service().create()
        assertTrue(PaymentListenerService.running)
    }

    @Test fun afterARebootItListensOnlyForAnAccountThatAskedFor() {
        fun boot(action: String = Intent.ACTION_BOOT_COMPLETED) = asked().let { BootReceiver().onReceive(app, Intent(action)); asked().size }
        start(loggedIn = false)
        assertEquals(0, boot())
        runBlocking { c.loginThrowaway() }
        assertEquals(1, boot())
        assertEquals(0, boot(Intent.ACTION_MY_PACKAGE_REPLACED))
        c.prefs.setBackgroundListener(false)
        assertEquals(0, boot())
    }

    // ---------- what it says ----------

    private fun receive(hash: String, sats: Long) = instance.wallet.notify(FakeNwcWallet.tx("incoming", sats * 1000, hash, settled = true))
    private fun listening() = eventually("subscribed") { instance.wallet.subscribedTo(23196) || instance.wallet.subscribedTo(23197) }

    @Test fun aPaymentWithTheAppClosedIsNotifiedAndOneWithItOpenIsNot() {
        start(); open(); listening()
        receive("a1".repeat(32), 100)
        eventually("seen") { c.wallet.recent.value.any { it.paymentHash == "a1".repeat(32) } }
        assertTrue(payments().isEmpty())
        leave()
        receive("b2".repeat(32), 250)
        eventually("notified") { payments().isNotEmpty() }
        assertTrue(payments().single().title, payments().single().title.endsWith("+250 sats"))
        // Opened again, it was seen.
        open()
        assertTrue(payments().isEmpty())
    }

    @Test fun inTheBackgroundItStopsAskingForBalancesAndRates() {
        start(); open()
        assertTrue(c.wallet.active.value && c.rates.active.value)
        leave()
        assertFalse(c.wallet.active.value || c.rates.active.value)
    }

    // ---------- updates ----------

    @Test fun updatesAreLookedForWhenTheAppIsOpenedNotBefore() {
        NoInternet.asked.clear()
        start()
        assertFalse("api.github.com" in NoInternet.asked)
        open()
        eventually("looked") { "api.github.com" in NoInternet.asked }
        eventually("offline") { c.updater.state.value is io.lawallet.wallet.app.Updater.State.Failed }
    }

    companion object {
        @JvmStatic @BeforeClass fun offline() = NoInternet.install()
        @JvmStatic @AfterClass fun online() = NoInternet.restore()
    }
}
