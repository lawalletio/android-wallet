package io.lawallet.wallet.ui.flows

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import com.sparrowwallet.hummingbird.UR
import com.sparrowwallet.hummingbird.UREncoder
import io.lawallet.wallet.R
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.core.nostr.Bech32
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.screens.HomePager
import io.lawallet.wallet.ui.screens.PayNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

/** What each kind of code opens from the scanner, pasted: the camera needs a phone, what it reads goes the same way. */
class ScanFlowTest : FlowTest() {
    private val invoice = FakeInstance.invoice(1_500, "Lunch")
    private val abandon = ("abandon ".repeat(11) + "about").split(" ")
    private val mainnet = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"

    private fun scanner(on: PayNetwork = PayNetwork.LIGHTNING) {
        HomePager.show(on.page)
        launch()
        waitForTag("home-root")
        go(R0.SCAN)
        waitForRes(R.string.scan_paste)
    }

    private fun scan(code: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", code))
        pressRes(R.string.scan_paste)
    }

    private fun lnurl(path: String) = "lightning:" + Bech32.encodeBytes("lnurl", "${instance.url}$path".toByteArray())
    private fun watch(name: String, chain: Chain) =
        c.onchain.add(OnchainWallet(name = name, watch = WatchKind.XPUB, chain = chain, descriptors = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, chain)))

    @Test fun whatIsNotUnderstoodSaysWhyAndTheNextCodeWorks() {
        c.prefs.setSlideToPay(false)
        scanner()
        scan("   ")
        assertFalse(textShown(str(R.string.scan_readingCode)))
        scan("not a payment")
        waitForText("Unsupported recipient", substring = true)
        scan(invoice)
        waitForTag("pay-confirm")
        assertEquals(1_500L, c.flow.send.amountSats)
        assertFalse(c.flow.send.viaNfc) // scanned, not tapped: never paid on its own
        assertTrue("pay_invoice" !in instance.wallet.requests)
    }

    @Test fun aVoucherOpensCollectAndABrokenOneSaysWhy() {
        instance.answer = {
            when (it.path) {
                "/spent" -> instance.ok("""{"status":"ERROR","reason":"This voucher was already used"}""")
                "/page" -> instance.ok("<html>")
                "/voucher" -> instance.ok("""{"tag":"withdrawRequest","callback":"${instance.url}/withdraw","k1":"k1","defaultDescription":"Gift","minWithdrawable":1000,"maxWithdrawable":3000000}""")
                else -> null
            }
        }
        scanner()
        scan(lnurl("/spent"))
        waitForText("This voucher was already used")
        scan(lnurl("/page"))
        waitForText("LNURL endpoint returned an invalid response")
        assertNull(c.flow.withdraw)
        scan(lnurl("/voucher"))
        waitForTag("withdraw-cta")
        assertEquals(3_000L, c.flow.withdraw?.maxSats)
    }

    @Test fun anotherCommunitysCardIsOnlyOpenedThereWhenAsked() {
        val link = "https://other.example/wallet/activate/card-token"
        scanner()
        scan(link)
        waitForText(str(R.string.scan_foreignCard, "other.example", c.session.instanceHost))
        closeDialog()
        assertNull(shadowOf(c.activityBridge.activity).nextStartedActivity?.takeIf { it.action == Intent.ACTION_VIEW })
        scan(link)
        waitForRes(R.string.scan_openLink)
        tap(R.string.scan_openLink)
        var opened: Intent? = null
        waitUntil { opened = shadowOf(c.activityBridge.activity).nextStartedActivity ?: opened; opened?.action == Intent.ACTION_VIEW }
        assertEquals(link, opened?.dataString)
        // This community was never asked about a token that isn't its own.
        assertTrue(instance.requests.none { "card-token" in it.path!! })
    }

    @Test fun thisCommunitysCardOpensItsActivation() {
        scanner()
        scan("${instance.url}/wallet/activate/card-token")
        waitUntil { sent("GET /api/activation-tokens/card-token").isNotEmpty() }
    }

    @Test fun aWalletKeyIsNamedAndTakenToImportNotPaid() {
        val zpub = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.MAINNET).external.substringAfter(']').substringBefore('/')
        scanner()
        scan(zpub)
        waitForTag("onchain-import-field")
        waitForTagText("onchain-import-field", zpub)
        val said = ShadowToast.getTextOfLatestToast()
        assertTrue(said, said.endsWith("detected: add it as an onchain wallet") && zpub !in said)
        assertTrue(c.onchain.wallets.value.isEmpty()) // nothing is added until asked
        assertNull(c.flow.onchainImport) // and it isn't kept for the next visit
    }

    @Test fun aRecoveryPhraseIsNeverShownInTheMessageNorKeptInTheTrail() {
        scanner()
        scan(abandon.joinToString(" "))
        waitForTag("onchain-import-field")
        val said = ShadowToast.getTextOfLatestToast()
        assertTrue(said, "keep it secret" in said && "abandon" !in said)
        Trail.flush()
        assertFalse("abandon" in Trail.tail(false, 200).joinToString())
    }

    @Test fun anInvoiceScannedOnBitcoinAsksBeforeLeavingIt() {
        c.prefs.setSlideToPay(false)
        watch("Savings", Chain.MAINNET)
        scanner(PayNetwork.ONCHAIN)
        scan(invoice)
        waitForTag("network-dialog")
        closeDialog()
        assertNull(HomePager.pending)
        assertFalse(tagged("pay-confirm"))
        assertNull(c.flow.send.bolt11)
        scan(invoice) // turned down once, it can be scanned again
        waitForTag("network-switch")
        press("network-switch")
        waitForTag("pay-confirm")
        assertEquals(invoice, c.flow.send.bolt11)
        assertEquals(PayNetwork.LIGHTNING.page, HomePager.pending ?: HomePager.page)
    }

    // One QR with both: it pays on the network the user is on.
    @Test fun aCodeForBothNetworksPaysOnTheOneInUse() {
        c.prefs.setSlideToPay(false)
        val both = "bitcoin:${mainnet.uppercase()}?amount=0.00001500&lightning=$invoice"
        val w = watch("Savings", Chain.MAINNET)
        scanner(PayNetwork.ONCHAIN)
        scan(both)
        waitUntil { c.flow.onchainSend != null }
        c.flow.onchainSend!!.let { assertEquals(Triple(w.id, mainnet, 1_500L), Triple(it.walletId, it.address.lowercase(), it.sats)) }
        assertNull(c.flow.send.bolt11)
        assertFalse(tagged("network-dialog"))
    }

    @Test fun onLightningACodeForBothPaysTheInvoice() {
        c.prefs.setSlideToPay(false)
        watch("Savings", Chain.MAINNET)
        scanner()
        scan("bitcoin:$mainnet?amount=0.00001500&lightning=$invoice")
        waitForTag("pay-confirm")
        assertEquals(invoice, c.flow.send.bolt11)
        assertNull(c.flow.onchainSend)
    }

    @Test fun anAddressNoWalletHereCanPayOffersToAddOne() {
        val test = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.SIGNET)
        watch("Savings", Chain.MAINNET)
        scanner(PayNetwork.ONCHAIN)
        val address = Descriptors.address(test.external, 5, Chain.SIGNET)
        scan(address)
        waitForTag("wallet-dialog")
        waitForText("None of the wallets on this phone is on Signet. Add one to pay it.")
        closeDialog()
        assertNull(c.flow.onchainSend)
        scan(address)
        waitForTag("wallet-switch")
        press("wallet-switch")
        waitUntil { !textShown(str(R.string.scan_paste)) }
        assertNull(c.flow.onchainSend)
        assertEquals(listOf("Savings"), c.onchain.wallets.value.map { it.name })
    }

    // A code too big for one picture plays as frames: each pass moves the bar until it's whole.
    @Test fun anAnimatedCodeIsReadFrameByFrame() {
        val zpub = Descriptors.fromPhrase(abandon, null, ScriptType.P2WPKH, Chain.MAINNET).external.substringAfter(']').substringBefore('/')
        // Plain bytes, not a tagged key: Robolectric's Android brings an older CBOR library that can't tag (phones don't).
        val frames = UREncoder(UR.fromBytes(zpub.toByteArray()), 30, 10, 0)
        scanner()
        scan(frames.nextPart())
        waitForRes(R.string.scan_animatedHint)
        assertFalse(tagged("onchain-import-field"))
        for (i in 1..200) { if (tagged("onchain-import-field")) break; if (textShown(str(R.string.scan_animatedHint))) scan(frames.nextPart()); rule.waitForIdle() }
        waitForTag("onchain-import-field")
        waitForTagText("onchain-import-field", zpub)
    }

    @Test fun aPluginLinkMustBeFromGithub() {
        scanner()
        scan("lawallet:plugin?url=https%3A%2F%2Fevil.example%2Fplugin")
        waitForRes(R.string.scan_plugin_bad_url)
    }
}
