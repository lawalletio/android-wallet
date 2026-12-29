package io.lawallet.wallet.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.MainActivity
import io.lawallet.wallet.R
import io.lawallet.wallet.app.OnchainTx
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.PaymentNotice
import io.lawallet.wallet.app.Tx
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.isEntryRoute
import io.lawallet.wallet.testing.FakeInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** What a payment notification says, what it keeps to itself, and where tapping it goes. */
@RunWith(RobolectricTestRunner::class)
class NotificationsTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm = app.getSystemService(NotificationManager::class.java)

    private val hash = "ab".repeat(32)
    private val preimage = "cd".repeat(32)
    private val invoice = FakeInstance.invoice(2_100, "Coffee")
    private val address = "bcrt1qthrowaway0address0for0tests0only000000"
    private fun notice(type: String = "payment_received", description: String? = "Coffee", hash: String = this.hash) =
        PaymentNotice(hash, type, Tx(if (type == "payment_received") "incoming" else "outgoing", 2_100, 1, description, hash, preimage, 1, 1, "settled", invoice))
    private val wallet = OnchainWallet(name = "Savings", source = address)
    private fun tx(delta: Long) = OnchainTx(hash, delta, 141, 1.0, 900_000, 1, address, false)
    private val swap = Swap("swap-1", "test", destination = "0000003100010000000001", holderName = "Ana", amountArs = 15_000.4, amountSats = 9_000, bolt11 = invoice, paymentHash = hash, status = "COMPLETED")

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notifications.createChannels(app)
    }

    private fun shown() = nm.activeNotifications.map { it.notification }
    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    private val Notification.route get() = shadowOf(contentIntent).savedIntent.getStringExtra("route")!!

    private fun showAll() {
        Notifications.showPayment(app, notice())
        Notifications.showConfirmed(app, wallet, tx(5_000))
        Notifications.showSwap(app, swap)
    }

    @Test fun aPaymentSaysHowMuchAndWhichWay() {
        Notifications.showPayment(app, notice())
        shown().single().let {
            assertEquals(app.getString(R.string.shared_tx_received) + " · +2,100 sats", it.title)
            assertEquals("Coffee", it.text)
        }
        nm.cancelAll()
        Notifications.showPayment(app, notice("payment_sent", description = null))
        shown().single().let {
            assertEquals(app.getString(R.string.shared_tx_sent) + " · −2,100 sats", it.title)
            assertEquals(app.getString(R.string.app_name), it.text)
        }
    }

    @Test fun theSamePaymentIsOneNotificationAndTwoAreTwo() {
        Notifications.showPayment(app, notice())
        Notifications.showPayment(app, notice())
        assertEquals(1, shown().size)
        assertTrue(shown().single().flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        Notifications.showPayment(app, notice(hash = "ef".repeat(32)))
        assertEquals(setOf("activity/$hash", "activity/" + "ef".repeat(32)), shown().map { it.route }.toSet()) // each opens its own
    }

    @Test fun severalMissedAreOneThatSaysHowMuchEachWay() {
        val txs = listOf(notice().tx, notice(hash = "ef".repeat(32)).tx, notice("payment_sent", hash = "01".repeat(32)).tx)
        Notifications.showMissed(app, txs)
        shown().single().let {
            assertEquals("3 payments while you were away", it.title)
            assertEquals("Received +4,200 sats · Sent −2,100 sats", it.text)
            assertEquals(Notification.VISIBILITY_PRIVATE, it.visibility)
            assertNull(shadowOf(it.contentIntent).savedIntent.extras) // opens the app, on Home
        }
        // Another reconnect adds its own; one way only says only that.
        Notifications.showMissed(app, txs.take(2))
        assertEquals(setOf("Received +4,200 sats · Sent −2,100 sats", "Received +4,200 sats"), shown().map { it.text }.toSet())
    }

    // A phone set to hide sensitive notifications on its lock screen only hides those that aren't public.
    @Test fun aLockedPhoneCanHideEveryAmount() {
        showAll()
        assertEquals(3, shown().size)
        shown().forEach {
            assertEquals(it.title, Notification.VISIBILITY_PRIVATE, it.visibility)
            assertNull(it.publicVersion)
        }
        assertFalse(nm.getNotificationChannel(Notifications.CHANNEL_PAYMENTS).lockscreenVisibility == Notification.VISIBILITY_PUBLIC)
    }

    @Test fun noNotificationShowsAKeyAnInvoiceOrAnAddress() {
        showAll()
        shown().forEach { n ->
            val said = n.extras.keySet().mapNotNull { @Suppress("DEPRECATION") n.extras.get(it) as? CharSequence } + listOfNotNull(n.tickerText)
            listOf(hash, preimage, invoice, address, swap.destination).forEach { secret -> assertTrue("${n.title}: $said", said.none { secret in it }) }
            // Nor does the tap carry more than the screen to open.
            assertEquals(setOf("route"), shadowOf(n.contentIntent).savedIntent.extras!!.keySet())
        }
    }

    @Test fun tappingOneOpensItsOwnScreen() {
        showAll()
        assertEquals(setOf("activity/$hash", "onchain/tx/${wallet.id}/$hash", "cashout/order/swap-1"), shown().map { it.route }.toSet())
        shown().forEach {
            assertTrue(it.route, isEntryRoute(it.route, debug = false)) // a release build takes it
            assertTrue(it.contentIntent.isImmutable) // no other app can redirect it
            assertEquals(MainActivity::class.java.name, shadowOf(it.contentIntent).savedIntent.component!!.className)
            assertTrue(it.flags and Notification.FLAG_AUTO_CANCEL != 0)
        }
    }

    @Test fun aConfirmationSaysWhichWallet() {
        Notifications.showConfirmed(app, wallet, tx(-5_141))
        shown().single().let {
            assertEquals(app.getString(R.string.onchain_notif_confirmed, "−5,000"), it.title) // what was sent, without its fee
            assertEquals(app.getString(R.string.onchain_notif_confirmedBody, "Savings"), it.text)
        }
    }

    // A failed cash-out that read as done would leave someone waiting for pesos that aren't coming.
    @Test fun aFailedCashOutDoesNotReadAsDone() {
        Notifications.showSwap(app, swap)
        assertEquals(app.getString(R.string.swap_notifCompleted, "15,000"), shown().single().title)
        assertEquals(app.getString(R.string.swap_notifTo, "Ana"), shown().single().text)
        Notifications.showSwap(app, swap.copy(status = "FAILED", holderName = null))
        shown().single().let { // in place of the other
            assertEquals(app.getString(R.string.cashOut_status_FAILED), it.title)
            assertEquals(app.getString(R.string.cashOut_failedBody), it.text)
        }
    }

    @Test fun openingTheAppClearsPaymentsAndKeepsTheListener() {
        showAll()
        nm.notify(1, Notification.Builder(app, Notifications.CHANNEL_LISTENER).setSmallIcon(R.drawable.ic_notification).build())
        Notifications.clearPayments(app)
        assertEquals(listOf(Notifications.CHANNEL_LISTENER), shown().map { it.channelId })
    }

    @Test fun withoutPermissionNothingIsPosted() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        showAll()
        assertTrue(shown().isEmpty())
    }
}
