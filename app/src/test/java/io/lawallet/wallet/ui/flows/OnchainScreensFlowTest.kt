package io.lawallet.wallet.ui.flows

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import io.lawallet.wallet.R
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.app.OnchainRepository
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.SendOutcome
import io.lawallet.wallet.core.api.BankAccount
import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.btc.Bip353
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Descriptors
import io.lawallet.wallet.core.btc.PsbtCodec
import io.lawallet.wallet.core.btc.ScriptType
import io.lawallet.wallet.core.btc.SilentPayment
import io.lawallet.wallet.core.btc.WatchKind
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.ui.Intents
import io.lawallet.wallet.ui.R0
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.xbill.DNS.DClass
import org.xbill.DNS.EDNSOption
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Resolver
import org.xbill.DNS.Section
import org.xbill.DNS.TSIG
import org.xbill.DNS.TXTRecord
import org.xbill.DNS.Type
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Who a bitcoin payment goes to and how much of it, what an address to receive with is, payjoins and silent payments. */
class OnchainScreensFlowTest : OnchainFlowTest() {
    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun type(amount: String) = amount.forEach { tag("key-$it").performClick() }
    private fun sendScreen() {
        fundedWallet()
        Intents.routes.trySend(R0.onchainSend(w.id))
        waitForTag("onchain-send-field")
    }
    private fun enter(text: String) = tag("onchain-send-field").performTextReplacement(text)
    private fun grouped(address: String) = address.chunked(4).joinToString(" ")

    // ---------- where to ----------

    @Test fun aRequestIsPaidAsItAsks() {
        sendScreen()
        clip("bitcoin:$to?amount=0.0003&label=Shop")
        tag("onchain-send-paste").performClick()
        tag("onchain-send-continue").performClick()
        waitForTagText("onchain-recipient", grouped(to))
        waitForText("Shop")
        quoted()
        swipe()
        waitForTag("onchain-sent-address")
        assertEquals(30_000L, server.broadcast.single().paid())
    }

    @Test fun whatIsNotAnAddressGoesNowhere() {
        sendScreen()
        // One character changed: the checksum doesn't hold.
        enter(to.replace("w508d", "w508c"))
        waitForText(string(R.string.onchain_send_invalid))
        tag("onchain-send-continue").assertIsNotEnabled()
    }

    // A test coin address and a mainnet wallet: another wallet pays it, or none does.
    @Test fun anAddressOnAnotherChainIsNotPaidFromThisWallet() {
        sendScreen()
        enter("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx")
        waitForText("None of the wallets on this phone", substring = true)
        tag("onchain-send-continue").assertIsNotEnabled()
        val coins = c.onchain.add(OnchainWallet(name = "Test coins", chain = Chain.SIGNET, script = ScriptType.P2WPKH, words = 12), "abandon ".repeat(11) + "about")
        waitForText(string(R.string.onchain_send_otherChain_use, "Test coins"))
        rule.onNode(hasText(string(R.string.onchain_send_otherChain_use, "Test coins"))).performScrollTo().performClick()
        waitForTag("amount-continue")
        assertEquals(coins.id, c.flow.onchainSend?.walletId)
    }

    @Test fun aLightningInvoiceIsPaidOverLightning() {
        c.prefs.setSlideToPay(false)
        sendScreen()
        enter(FakeInstance.invoice(1_000))
        waitForTag("network-card-action")
        tag("onchain-send-continue").assertIsNotEnabled()
        tag("network-card-action").performClick()
        waitForTag("pay-confirm")
        assertTrue(server.broadcast.isEmpty())
    }

    // ---------- payment names ----------

    /** DNS that proves google.com isn't signed (recorded, at the time it was), and answers any TXT with [record]. */
    private fun unsignedNames(record: String?) {
        val lines = File("src/test/resources/bip353/insecure.txt").readLines().filter { it.isNotBlank() }
        val answers = lines.drop(1).associate { it.substringBefore('\t') to Base64.getDecoder().decode(it.substringAfter('\t')) }
        val head = object : Resolver {
            override fun setPort(port: Int) {}
            override fun setTCP(flag: Boolean) {}
            override fun setIgnoreTruncation(flag: Boolean) {}
            override fun setEDNS(version: Int, payloadSize: Int, flags: Int, options: List<EDNSOption>?) {}
            override fun setTSIGKey(key: TSIG?) {}
            override fun setTimeout(timeout: Duration) {}
            override fun sendAsync(query: Message, executor: Executor): CompletableFuture<Message> {
                val name: Name = query.question.name
                if (query.question.type == Type.TXT && record != null) return CompletableFuture.completedFuture(Message(query.header.id).apply {
                    header.setFlag(org.xbill.DNS.Flags.QR.toInt())
                    addRecord(query.question, Section.QUESTION)
                    addRecord(TXTRecord(name, DClass.IN, 300, record), Section.ANSWER)
                })
                val bytes = answers["${name.toString().lowercase()} ${Type.string(query.question.type)}"] ?: return CompletableFuture.failedFuture(IOException("offline"))
                return CompletableFuture.completedFuture(Message(bytes).apply { header.id = query.header.id })
            }
        }
        val at = Instant.ofEpochSecond(lines.first().removePrefix("time ").toLong())
        ReflectionHelpers.setField(c, "bip353\$delegate", lazyOf(Bip353(head, Clock.fixed(at, ZoneOffset.UTC))))
    }

    // The network could have swapped the address: it takes a yes, and saying no pays nobody.
    @Test fun anUnsignedNameIsPaidOnlyOnAYes() {
        unsignedNames("bitcoin:$to")
        sendScreen()
        enter("shop@google.com")
        waitForTag("onchain-send-name")
        tag("onchain-send-continue").performClick()
        waitForText(string(R.string.onchain_send_name_insecure_title), 20_000)
        androidx.test.espresso.Espresso.pressBack()
        waitUntil { !shown("onchain-send-insecure") }
        assertTrue(shown("onchain-send-field"))
        assertEquals(null, c.flow.onchainSend)

        tag("onchain-send-continue").performClick()
        waitForText(string(R.string.onchain_send_name_payAnyway), 20_000)
        rule.onNode(hasText(string(R.string.onchain_send_name_payAnyway))).performClick()
        waitForTag("amount-continue")
        assertEquals(to to "₿shop@google.com", c.flow.onchainSend?.let { it.address to it.label })
    }

    @Test fun aNameThatCannotBeLookedUpSaysWhy() {
        unsignedNames(null)
        sendScreen()
        enter("shop@google.com")
        tag("onchain-send-continue").performClick()
        waitForText(string(R.string.onchain_send_name_offline, "₿shop@google.com"), 20_000)
        // It resolves, but to a Lightning-only record: nothing to pay here.
        unsignedNames("bitcoin:?lno=lno1fake")
        tag("onchain-send-continue").performClick()
        waitForText(string(R.string.onchain_send_name_noOnchain, "₿shop@google.com"), 20_000)
        assertEquals(null, c.flow.onchainSend)
    }

    // ---------- how much ----------

    private fun amountScreen() {
        fundedWallet()
        c.flow.onchainSend = FlowStore.OnchainSend(w.id, to)
        Intents.routes.trySend(R0.ONCHAIN_SEND_AMOUNT)
        waitForTag("amount-continue")
    }

    @Test fun moreThanTheWalletHoldsCannotBeSent() {
        amountScreen()
        tag("amount-continue").assertIsNotEnabled()
        type("100001")
        waitForText(string(R.string.send_preview_notEnoughBalance))
        tag("amount-continue").assertIsNotEnabled()
        // All of it fits, but not with the fee on top: the review says so and sends nothing.
        tag("key-backspace").performClick()
        repeat(5) { tag("key-backspace").performClick() }
        type("100000")
        tag("amount-continue").performClick()
        waitForText(string(R.string.onchain_err_noFunds))
        swipe()
        settle()
        assertTrue(server.broadcast.isEmpty())
    }

    @Test fun maxSendsEverythingLessTheFee() {
        amountScreen()
        tag("amount-max").performClick()
        waitForTagText("onchain-recipient", grouped(to))
        quoted()
        swipe()
        waitForTag("onchain-sent-address")
        val tx = server.broadcast.single()
        assertEquals("no change left behind", 1, tx.outputs.size)
        val fee = 100_000 - tx.paid()
        assertTrue("fee $fee", fee in 100..1_000)
        waitForText("$fee sats", substring = true)
        // Its receipt closes on Home, not on a payment that could be sent again.
        rule.onNode(hasText(string(R.string.common_done))).performClick()
        waitForTag("home-root")
        assertEquals(null, c.flow.onchainSend)
    }

    private fun review(send: FlowStore.OnchainSend = FlowStore.OnchainSend(w.id, to, 30_000)) {
        c.flow.onchainSend = send
        Intents.routes.trySend(R0.ONCHAIN_SEND_REVIEW)
        waitForTag("onchain-recipient")
        quoted()
    }

    @Test fun aCustomFeeIsTheOnePaid() {
        fundedWallet()
        review()
        val set = { rate: String ->
            tag("fee-custom").performScrollTo().performClick()
            waitForTag("prompt-field")
            tag("prompt-field").performTextReplacement(rate)
            tag("prompt-save").performClick()
            waitUntil { !shown("prompt-field") }
            quoted()
        }
        set("20,5")
        waitForText("sat/vB", substring = true)
        set("0.2") // under what nodes relay: not taken
        swipe()
        waitForTag("onchain-sent-address")
        val tx = server.broadcast.single()
        val vsize = org.bitcoindevkit.Transaction(tx.serialize()).vsize().toLong()
        val rate = (100_000 - tx.outputs.sumOf { it.value }).toDouble() / vsize
        assertTrue("$rate sat/vB", rate in 20.4..21.5)
    }

    // Picked on the review: the payment leaves from there, here from one that signs elsewhere.
    @Test fun anotherWalletCanPay() {
        fundedWallet()
        val keys = Descriptors.fromPhrase(("abandon ".repeat(11) + "about").split(" "), null, ScriptType.P2WPKH, Chain.MAINNET)
        val cold = c.onchain.add(OnchainWallet(name = "Cold", script = ScriptType.P2WPKH, watch = WatchKind.DESCRIPTOR, source = keys.external, descriptors = keys))
        waitUntil(20_000) { c.onchainWallets.state(cold.id)?.balance?.total == 100_000L }
        review()
        tag("onchain-send-from").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitForTag("onchain-from-sheet")
        rule.onNode(hasText("Cold")).performClick()
        waitForTag("onchain-create-psbt")
        quoted()
        tag("onchain-create-psbt").performClick()
        waitForTag("psbt-qr")
        assertEquals(listOf(to to 30_000L), c.onchainWallets.status(cold.id, c.flow.psbt!!).sends)
        assertTrue(server.broadcast.isEmpty())
    }

    // ---------- PSBTs ----------

    @Test fun aPsbtOfAnotherPaymentIsNotMixedIn() {
        fundedWallet()
        c.flow.psbt = runBlocking { c.onchainWallets.draft(w.id, to, 30_000, 2.0) }.psbt
        val shownPsbt = c.flow.psbt
        Intents.routes.trySend(R0.onchainPsbt(w.id))
        waitForTag("psbt-add")
        val add = { text: String -> clip(text); tag("psbt-paste").performScrollTo().performClick() }
        tag("psbt-add").performClick()
        waitForTag("psbt-paste")
        add("not a psbt")
        waitForText(string(R.string.onchain_psbt_invalid))
        add(runBlocking { c.onchainWallets.draft(w.id, to, 40_000, 2.0) }.psbt)
        waitForText(string(R.string.onchain_err_wrongPsbt))
        assertEquals(shownPsbt, c.flow.psbt)
        waitForText("30,000 sats")
    }

    // How a signer without a camera or a clipboard gives its signature back.
    @Test fun aSignatureIsTakenFromAFile() {
        fundedWallet()
        val unsigned = runBlocking { c.onchainWallets.draft(w.id, to, 30_000, 2.0) }.psbt
        val signed = runBlocking { c.onchainWallets.sign(w.id, unsigned) }
        c.flow.psbt = unsigned
        Intents.routes.trySend(R0.onchainPsbt(w.id))
        waitForTag("psbt-add")
        tag("psbt-add").performClick()
        waitForTag("psbt-paste")
        val pick = { name: String, bytes: ByteArray ->
            val uri = android.net.Uri.parse("content://files/$name")
            shadowOf(context.contentResolver).registerInputStream(uri, bytes.inputStream())
            rule.onNode(hasText(string(R.string.onchain_psbt_file))).performScrollTo().performClick()
            val screen = shadowOf(c.activityBridge.activity)
            screen.receiveResult(screen.nextStartedActivityForResult.intent, android.app.Activity.RESULT_OK, Intent().setData(uri))
        }
        pick("photo.jpg", byteArrayOf(1, 2, 3))
        waitForText(string(R.string.onchain_psbt_invalid))
        assertEquals(unsigned, c.flow.psbt)
        pick("signed.psbt", PsbtCodec.bytes(signed))
        waitForTag("swipe")
        swipe()
        waitUntil { server.broadcast.size == 1 }
        assertEquals(30_000L, server.broadcast.single().paid())
    }

    // ---------- receiving ----------

    @Test fun theAddressIsSharedWithItsAmountAndANewOneIsAskedFor() {
        fundedWallet()
        Intents.routes.trySend(R0.onchainReceive(w.id))
        waitForTag("onchain-address")
        val first = c.onchainWallets.state(w.id)!!.receive!!
        waitForTagText("onchain-address", grouped(first))
        val copied = { tag("onchain-copy").performScrollTo().performClick(); clipboard.primaryClip!!.getItemAt(0).text.toString() }
        assertEquals(first, copied())

        tag("onchain-receive-amount").performClick()
        waitForTag("onchain-amount-sheet")
        type("25000")
        rule.onNode(hasText(string(R.string.common_done))).performClick()
        waitUntil { !shown("onchain-amount-sheet") }
        assertEquals("bitcoin:$first?amount=0.00025", copied())
        tag("onchain-share").performClick()
        val sent = shadowOf(context as android.app.Application).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("bitcoin:$first?amount=0.00025", sent.getStringExtra(Intent.EXTRA_TEXT))

        tag("onchain-new-address").performClick()
        waitUntil { c.onchainWallets.state(w.id)!!.receive != first }
        val second = c.onchainWallets.state(w.id)!!.receive!!
        waitForTagText("onchain-address", grouped(second))
        // Past the gap a restored wallet wouldn't find its money: it stops, and keeps the last good one.
        repeat(OnchainRepository.GAP + 1) { runCatching { runBlocking { c.onchainWallets.newAddress(w.id) } } }
        val last = c.onchainWallets.state(w.id)!!.receive
        tag("onchain-new-address").performClick()
        waitUntil { ShadowToast.getTextOfLatestToast() == string(R.string.onchain_receive_gap) }
        assertEquals(last, c.onchainWallets.state(w.id)!!.receive)
    }

    // ---------- payjoins ----------

    private val offered get() = FlowStore.OnchainSend(w.id, to, 30_000, payjoin = "https://receiver.invalid/pj")

    @Test fun aPayjoinNobodyJoinsEndsOnARegularPayment() {
        fundedWallet()
        review(offered)
        tag("onchain-payjoin").assertExists()
        swipe()
        waitForTag("payjoin-receipt", 60_000)
        waitForTagText("payjoin-headline", string(R.string.onchain_pj_head_fallback))
        assertEquals(30_000L, server.broadcast.single().paid())
        tag("payjoin-receipt").performClick()
        waitForTag("onchain-sent-address")
        waitForText(string(R.string.onchain_payjoin_regular))
    }

    // Sent or not, the pesos are followed on the order.
    @Test fun aCashOutsPayjoinEndsOnItsOrder() {
        fundedWallet()
        val account = BankAccount("0000000000000000000042", alias = "test.alias.ok", bank = "Test Bank", owners = listOf(BankOwner("F", "00-00000000-0", "Ana Test")))
        val order = runBlocking { c.swaps.createOnchain(30_000.0, account, "Ana Test", payjoin = false) }
        val draft = runBlocking { c.onchainWallets.draft(w.id, to, 30_000, 2.0) }
        c.flow.onchainSend = offered.copy(draft = draft, swapId = order.id)
        c.onchainWallets.startPayjoin(draft, offered.payjoin!!)
        Intents.routes.trySend(R0.ONCHAIN_PAYJOIN)
        waitForTag("payjoin-receipt", 60_000)
        tag("payjoin-receipt").performClick()
        waitForTag("cashout-status")
        assertEquals(null, c.flow.onchainSend)
        assertEquals(1, server.broadcast.size)
    }

    // regression: 849d3c5 fix(payjoin): say the payment may be out when its broadcast had no clear answer
    // It said "Couldn't send" while the payment could be out: trying again would have paid twice.
    @Test fun regression_849d3c5_aPayjoinWithNoAnswerSaysItMayBeOut() {
        fundedWallet()
        review(offered)
        server.before = { method, _ -> if (method == "blockchain.transaction.get") throw IOException("dropped") }
        server.dropBroadcastAnswer = true
        swipe()
        waitUntil(60_000) { c.onchainWallets.payjoinRun.value?.error != null }
        assertEquals(1, server.broadcast.size)
        waitForText(string(R.string.pay_maybeSent))
        assertTrue(rule.onAllNodes(hasText(string(R.string.onchain_pj_head_error))).fetchSemanticsNodes().isEmpty())
        rule.onNode(hasText(string(R.string.common_back))).performClick()
        waitForTag("home-root")
    }

    // ---------- a transaction ----------

    @Test fun aSilentPaymentShowsTheAddressToPayAgain() {
        fundedWallet()
        val sp = SilentPayment.Keys(ByteArray(32) { 1 }, fr.acinq.secp256k1.Secp256k1.pubKeyCompress(fr.acinq.secp256k1.Secp256k1.pubkeyCreate(ByteArray(32) { 2 })), null, Chain.MAINNET).address()
        val sent = runBlocking { c.onchainWallets.send(c.onchainWallets.draft(w.id, sp, 30_000, 2.0)) } as SendOutcome.Sent
        Intents.routes.trySend(R0.onchainTx(w.id, sent.txid))
        waitForTag("onchain-tx-sp")
        tag("onchain-tx-sp").performClick()
        waitForTag("onchain-sp-sheet")
        tag("onchain-sp-address").performClick()
        assertEquals(sp, clipboard.primaryClip!!.getItemAt(0).text.toString())
        tag("onchain-sp-ok").performClick()
        waitUntil { !shown("onchain-sp-sheet") }
    }

    @Test fun aSpeedUpWaitsForTheFeeRates() {
        fundedWallet()
        val sent = runBlocking { c.onchainWallets.send(c.onchainWallets.draft(w.id, to, 30_000, 2.0)) } as SendOutcome.Sent
        server.before = { method, _ -> if (method == "blockchain.estimatefee") throw IOException("dropped") }
        Intents.routes.trySend(R0.onchainTx(w.id, sent.txid))
        waitForTag("onchain-speedup")
        tag("onchain-speedup").performClick()
        waitForTag("fees-retry", 30_000)
        tag("onchain-speedup-confirm").assertIsNotEnabled()
        server.before = { _, _ -> }
        tag("fees-retry").performClick()
        waitForText("New fee", 30_000, substring = true)
        assertEquals(1, server.broadcast.size)
        assertFalse(shown("fees-error"))
    }

    private fun io.lawallet.wallet.core.btc.RawTx.paid(): Long {
        val script = org.bitcoindevkit.Address(to, Chain.MAINNET.bdk).scriptPubkey().toBytes()
        return outputs.filter { it.script.contentEquals(script) }.sumOf { it.value }
    }
}
