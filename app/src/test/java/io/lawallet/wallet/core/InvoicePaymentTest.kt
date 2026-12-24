package io.lawallet.wallet.core

import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.ln.InvoiceAmountException
import io.lawallet.wallet.core.nwc.NwcException
import io.lawallet.wallet.core.nwc.NwcNotification
import io.lawallet.wallet.core.nwc.RelayException
import io.lawallet.wallet.core.nwc.RelayNoOkException
import io.lawallet.wallet.core.wallet.InvoicePayment
import io.lawallet.wallet.core.wallet.PaymentUnconfirmedException
import io.lawallet.wallet.core.wallet.Wallet
import io.lawallet.wallet.testing.FakeInstance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invoice amounts, and what a retry does after a payment nobody could say the end of. */
class InvoicePaymentTest {
    /** Answers pay_invoice with [pay] and lookup_invoice with [lookup] (JSON, or the exception it throws). */
    private class Scripted(var pay: Any, var lookup: Any) : Wallet {
        val calls = mutableListOf<String>()
        override suspend fun request(method: String, params: JsonObject, timeoutMs: Long): JsonElement {
            calls += method
            val answer = if (method == "pay_invoice") pay else lookup
            if (answer is Exception) throw answer
            return apiJson.parseToJsonElement(answer as String)
        }
        override fun notifications(): Flow<NwcNotification> = emptyFlow()
        override val connected = MutableStateFlow(true)
        override val lastError = MutableStateFlow<String?>(null)
        val pays get() = calls.count { it == "pay_invoice" }
    }

    private fun tx(state: String) = """{"type":"outgoing","state":"$state","amount":21000,"preimage":"ab","fees_paid":3}"""
    private fun nwc(code: String) = NwcException(code, code)
    private fun payment(expiry: Long = 3600) = InvoicePayment(FakeInstance.invoice(21, expirySeconds = expiry))
    private fun InvoicePayment.go(w: Wallet) = runBlocking { pay(w) }

    // regression: 82ce7ae fix(payments): check the invoice is for the confirmed amount
    @Test fun regression_82ce7ae_theInvoiceMustAskForTheConfirmedAmount() {
        fun check(invoice: String, msat: Long, slack: Long = 0) = Bolt11.requireAmount(invoice, msat, slack)
        assertEquals(21_000L, check(FakeInstance.invoice(21), 21_000).amountMsat)
        assertEquals(21_999L, check(FakeInstance.invoice(21, extraMsat = 999), 21_000, 999).amountMsat)
        for ((invoice, slack) in listOf(
            FakeInstance.invoice(22) to 0L, FakeInstance.invoice(20) to 0L, FakeInstance.invoice(0) to 0L, "lnbc1nope" to 0L,
            FakeInstance.invoice(21, extraMsat = 1) to 0L, FakeInstance.invoice(22) to 999L, FakeInstance.invoice(20) to 999L,
        )) assertThrows(InvoiceAmountException::class.java) { check(invoice, 21_000, slack) }
    }

    // regression: b1e5ffc fix(payments): look an unconfirmed payment up before trying it again
    @Test fun regression_b1e5ffc_aTimedOutPaymentThatSettledIsNotPaidAgain() {
        val w = Scripted(nwc("TIMEOUT"), nwc("TIMEOUT"))
        val p = payment()
        assertThrows(PaymentUnconfirmedException::class.java) { p.go(w) }
        assertTrue(p.reusable)
        assertThrows("still unknown: no second try", PaymentUnconfirmedException::class.java) { p.go(w) }
        assertEquals(1, w.pays)
        w.lookup = tx("settled")
        assertEquals("ab", p.go(w).preimage)
        p.go(w)
        assertEquals(1, w.pays)
    }

    @Test fun regression_b1e5ffc_aPaymentStillOnItsWayIsNotPaidAgain() {
        val w = Scripted(RelayNoOkException(), tx("pending"))
        val p = payment()
        repeat(2) { assertThrows(PaymentUnconfirmedException::class.java) { p.go(w) } }
        assertEquals(1, w.pays)
    }

    @Test fun regression_b1e5ffc_theWalletThatWasAskedIsTheOneLookedUp() {
        val first = Scripted(nwc("TIMEOUT"), nwc("TIMEOUT"))
        val p = payment()
        assertThrows(PaymentUnconfirmedException::class.java) { p.go(first) }
        first.lookup = tx("settled")
        val second = Scripted("""{"preimage":"cd"}""", nwc("NOT_FOUND"))
        assertEquals("ab", p.go(second).preimage)
        assertEquals(emptyList<String>(), second.calls)
    }

    @Test fun aPaymentTheWalletNeverMadeIsTriedAgain() {
        val w = Scripted(nwc("TIMEOUT"), nwc("TIMEOUT"))
        val p = payment()
        assertThrows(PaymentUnconfirmedException::class.java) { p.go(w) }
        w.lookup = nwc("NOT_FOUND"); w.pay = """{"preimage":"cd"}"""
        assertEquals("cd", p.go(w).preimage)
        assertEquals(2, w.pays)
    }

    @Test fun aDefiniteFailureIsReportedAsItself() {
        for (e in listOf(nwc("INSUFFICIENT_BALANCE"), nwc("UNAUTHORIZED"), RelayException("blocked"))) {
            val w = Scripted(e, tx("settled"))
            val p = payment()
            assertSame(e, assertThrows(e.javaClass) { p.go(w) })
            assertFalse(p.reusable)
            assertEquals(listOf("pay_invoice"), w.calls)
        }
        val failed = nwc("PAYMENT_FAILED")
        assertSame(failed, assertThrows(NwcException::class.java) { payment().go(Scripted(failed, tx("failed"))) })
        assertSame(failed, assertThrows(NwcException::class.java) { payment().go(Scripted(failed, nwc("NOT_FOUND"))) })
    }

    // regression: 26e7edf fix(payments): only take a payment as not made when the wallet says it has none
    @Test fun regression_26e7edf_aLookupThatFailsDoesNotSayThePaymentWasNotMade() {
        for (pay in listOf("NETWORK", "INTERNAL", "OTHER")) for (lookup in listOf("NOT_IMPLEMENTED", "NETWORK", "INTERNAL")) {
            val w = Scripted(nwc(pay), nwc(lookup))
            val p = payment()
            assertThrows("$pay, $lookup", PaymentUnconfirmedException::class.java) { p.go(w) }
            assertTrue("a retry pays the same invoice, never a new one", p.reusable)
        }
        val e = nwc("INTERNAL")
        val p = payment()
        assertSame("its own word that there is none", e, assertThrows(NwcException::class.java) { p.go(Scripted(e, nwc("NOT_FOUND"))) })
        assertFalse(p.maybePaid)
    }

    @Test fun regression_26e7edf_closingAPluginsCodePromptIsNotAPayment() {
        val e = nwc("CANCELLED")
        val w = Scripted(e, nwc("NOT_IMPLEMENTED"))
        val p = payment()
        assertSame(e, assertThrows(NwcException::class.java) { p.go(w) })
        assertFalse(p.maybePaid)
        assertEquals(listOf("pay_invoice"), w.calls)
    }

    @Test fun anExpiredInvoiceIsReplacedOnlyOnceTheWalletSaysItNeverPaidIt() = runBlocking {
        val w = Scripted(nwc("TIMEOUT"), nwc("NOT_IMPLEMENTED"))
        val p = payment(expiry = 0)
        assertThrows(PaymentUnconfirmedException::class.java) { p.go(w) }
        assertFalse(p.reusable)
        assertThrows(PaymentUnconfirmedException::class.java) { runBlocking { p.check() } }
        w.lookup = nwc("NOT_FOUND")
        assertEquals(null, p.check())
    }
}
