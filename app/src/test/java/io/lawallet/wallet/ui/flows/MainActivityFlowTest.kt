package io.lawallet.wallet.ui.flows

import android.content.Intent
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import io.lawallet.wallet.LaWalletApp
import io.lawallet.wallet.MainActivity
import io.lawallet.wallet.app.NfcBus
import io.lawallet.wallet.core.api.Ntag424Info
import io.lawallet.wallet.core.api.WalletCard
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.nostr.Bech32
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.NoInternet
import io.lawallet.wallet.testing.fakeTag
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** The app's own activity: what a link, a notification or an NFC tap opens, once each. */
@Config(application = LaWalletApp::class)
class MainActivityFlowTest : FlowTest() {
    private val app get() = context as LaWalletApp
    private val invoice = FakeInstance.invoice(1_500, "Tapped")
    private val uid = byteArrayOf(4, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66)

    @Before fun useTheTestsContainer() { app.container.scope.cancel(); app.container = c }
    @After fun noReader() { NfcBus.consumer = null }

    private fun main(action: String? = null) = Intent(context, MainActivity::class.java).setAction(action)
    private fun link(url: String) = main(Intent.ACTION_VIEW).setData(Uri.parse(url))
    private fun tap(url: String, uid: ByteArray = this.uid) = main(NfcAdapter.ACTION_NDEF_DISCOVERED)
        .putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, arrayOf(NdefMessage(NdefRecord.createUri(url))))
        .putExtra(NfcAdapter.EXTRA_TAG, fakeTag(uid))
    /** Android hands the open app another intent (it's singleTask). */
    private fun deliver(intent: Intent) = onActivity { ReflectionHelpers.callInstanceMethod<Unit>(it, "onNewIntent", ClassParameter.from(Intent::class.java, intent)) }

    private fun payScreen() = waitUntil { c.flow.send.bolt11 == invoice && c.flow.send.amountSats == 1_500L }
    private fun home() { waitForTag("home-root") }
    private fun settle() { val end = System.currentTimeMillis() + 1_000; waitUntil { System.currentTimeMillis() > end } }

    /** A card's link: an LNURL the instance answers as a withdraw voucher. */
    private fun cardLink(): String {
        instance.answer = {
            if (it.path == "/card") instance.ok("""{"tag":"withdrawRequest","callback":"${instance.url}/withdraw","k1":"k1","defaultDescription":"Card","minWithdrawable":1000,"maxWithdrawable":2000000}""") else null
        }
        return "lightning:" + Bech32.encodeBytes("lnurl", "${instance.url}/card?p=secretp&c=secretc".toByteArray())
    }

    @Test fun aTappedInvoiceIsPaidOnceHoweverLongThePhoneStaysOnTheReader() {
        c.prefs.setSlideToPay(false)
        launch(activity = tap("lightning:$invoice"))
        waitForTag("pay-confirm")
        payScreen()
        assertTrue(c.flow.send.viaNfc)
        back()
        home()
        // A shop's phone presents the same invoice again and again while it's near.
        deliver(tap("lightning:$invoice"))
        settle()
        assertFalse(tagged("pay-confirm"))
        assertTrue(instance.wallet.requests.none { it == "pay_invoice" })
    }

    @Test fun aLinkOpensOnceNotAgainWhenTheScreenIsRecreated() {
        c.prefs.setSlideToPay(false)
        launch(activity = link("lightning:$invoice"))
        waitForTag("pay-confirm")
        assertFalse(c.flow.send.viaNfc)
        back()
        home()
        recreate() // the same intent, still attached to the activity
        home()
        settle()
        assertFalse(tagged("pay-confirm"))
    }

    @Test fun theAccountsOwnCardOpensMyCardsOnIt() {
        instance.cards = listOf(WalletCard("card-a", title = "Red"), WalletCard("card-b", title = "Blue", ntag424 = Ntag424Info(cid = "04112233445566")))
        launch(activity = main())
        home()
        deliver(tap(cardLink()))
        waitForTag("cards-deck")
        waitForText("Blue")
        waitUntil { c.flow.focusCard.value == null }
        assertNull(c.flow.withdraw) // nothing is collected from your own card
        assertTrue(sent("GET /card").isEmpty())
    }

    @Test fun someoneElsesCardIsCollectedFrom() {
        instance.cards = listOf(WalletCard("card-a", title = "Red", ntag424 = Ntag424Info(cid = "04999999999999")))
        launch(activity = main())
        home()
        deliver(tap(cardLink()))
        waitForTag("withdraw-cta")
        assertEquals(2_000L, c.flow.withdraw?.maxSats)
    }

    @Test fun aCardTappedOnTheReceiveScreenPaysTheInvoiceShown() {
        val given = mutableListOf<String>()
        launch(activity = main())
        home()
        NfcBus.consumer = { given += it }
        val card = cardLink()
        deliver(tap(card))
        deliver(tap(card)) // still on the reader
        settle()
        assertEquals(listOf(card), given)
        assertTrue(tagged("home-root"))
    }

    // A card's link is as good as the card: it never reaches the trail that a report carries.
    @Test fun aTapLeavesNoLinkBehind() {
        launch(activity = main())
        home()
        val card = cardLink()
        deliver(tap(card))
        waitForTag("withdraw-cta")
        deliver(tap("lightning:$invoice"))
        payScreen()
        deliver(tap("tel:+123")) // nothing to pay on it
        deliver(main(NfcAdapter.ACTION_NDEF_DISCOVERED).putExtra(NfcAdapter.EXTRA_TAG, fakeTag(uid))) // nothing at all
        settle()
        Trail.flush()
        val trail = Trail.tail(false, 200).joinToString("\n")
        assertTrue(trail, "card link tapped" in trail && "invoice tapped" in trail && "no payment link" in trail)
        listOf(card.removePrefix("lightning:"), invoice, "secretp", "k1", "+123", "04112233445566").forEach { assertFalse("$it in $trail", it in trail) }
    }

    @Test fun aNotificationOpensItsScreenOverHome() {
        launch(activity = main().putExtra("route", R0.CARDS))
        waitForRes(io.lawallet.wallet.R.string.settings_cardsScreen_emptyTitle)
        back()
        home()
    }

    @Test fun aClosedActivityIsLetGo() {
        launch(activity = main())
        home()
        assertTrue(c.activityBridge.activity is MainActivity && c.activityBridge.launch != null)
        leaveApp()
        assertNull(c.activityBridge.activity)
        assertNull(c.activityBridge.launch)
    }

    companion object {
        // Robolectric's activities have no display of their own unless asked; MainActivity reads its refresh rate.
        private const val CONTEXTS = "robolectric.createActivityContexts"
        @JvmStatic @BeforeClass fun offline() { NoInternet.install(); System.setProperty(CONTEXTS, "true") }
        @JvmStatic @AfterClass fun online() { NoInternet.restore(); System.clearProperty(CONTEXTS) }
    }
}
