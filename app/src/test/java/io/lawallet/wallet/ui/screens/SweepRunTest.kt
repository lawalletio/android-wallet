package io.lawallet.wallet.ui.screens

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.lawallet.wallet.core.FakeNwcWallet
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.wallet.PaymentUnconfirmedException
import io.lawallet.wallet.core.ln.InvoiceAmountException
import io.lawallet.wallet.testing.FakeInstance
import io.lawallet.wallet.testing.TestContainer
import io.lawallet.wallet.testing.loginThrowaway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SweepRunTest {
    /** Sweeps [source] into [dest] until the run ends. */
    private fun sweep(source: FakeNwcWallet, dest: FakeNwcWallet): SweepRun {
        val instance = FakeInstance().start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            instance.connections = instance.connections + mapOf("a" to source.connectionString, "b" to dest.connectionString)
            instance.remoteWallets = listOf(RemoteWallet("a", "Old"), RemoteWallet("b", "New"))
            val c = TestContainer.create(ApplicationProvider.getApplicationContext(), instance, scope)
            runBlocking { c.loginThrowaway() }
            val run = SweepRun(instance.remoteWallets[0], instance.remoteWallets[1])
            run.start(c)
            val until = System.currentTimeMillis() + 30_000
            while (!run.finished && System.currentTimeMillis() < until) Thread.sleep(20)
            assertTrue("still running", run.finished)
            return run
        } finally {
            scope.cancel()
            instance.close()
            listOf(source, dest).forEach { it.dropConnections(); runCatching { it.server.shutdown() } }
        }
    }
    private fun wallet() = FakeNwcWallet(nip44 = true).start().apply { invoiceExtraMsat = 0 }

    // regression: 07e9f6f fix(sweep): check each invoice's amount and stop when a payment is unclear
    @Test fun regression_07e9f6f_anInvoiceForAnotherAmountIsNotPaid() {
        val source = wallet()
        val run = sweep(source, wallet().apply { invoiceExtraMsat = 5_000 })
        assertEquals(emptyList<String>(), source.payRequests)
        assertEquals(SweepRun.Phase.Failed, run.phase)
        assertTrue(run.error is InvoiceAmountException)
    }

    // regression: 07e9f6f fix(sweep): check each invoice's amount and stop when a payment is unclear
    // With the balance out of reach, an unclear error counted as "not paid" and a second invoice was paid.
    @Test fun regression_07e9f6f_anUnclearPaymentIsNotReplacedByAnother() {
        val source = wallet().apply { payError = "INTERNAL"; lookupState = "pending"; hideBalanceAfterPaying = true }
        val run = sweep(source, wallet())
        assertEquals(1, source.payRequests.size)
        assertEquals(SweepRun.Phase.Failed, run.phase)
        assertTrue(run.error is PaymentUnconfirmedException)
    }

    // The wallet's record says it settled: the sweep goes on from there.
    @Test fun aPaymentTheWalletSettledIsCountedOnce() {
        val source = wallet().apply { balanceMsat = 1_000_000; payError = "INTERNAL"; lookupState = "settled" }
        val run = sweep(source, wallet())
        assertEquals(SweepRun.Phase.Done, run.phase)
        assertEquals(1, source.payRequests.size)
        assertEquals(1_000L, run.moved)
    }

    @Test fun smallRemaindersStepDownBySats() {
        // 1 sat left over: 10 → 9 → 7 → 3 (steps of 1, 2, 4 sats)
        var amt = 10L; var step = 1L
        val tries = mutableListOf(amt)
        repeat(3) { amt = SweepRun.smaller(amt, step); step *= 2; tries += amt }
        assertEquals(listOf(10L, 9L, 7L, 3L), tries)
    }

    @Test fun bigAmountsStepDownByPercent() {
        // 0.5% then 1% of the amount, never less than the sat step.
        assertEquals(99_500L, SweepRun.smaller(100_000, 1))
        assertEquals(98_010L, SweepRun.smaller(99_000, 2))
    }

    @Test fun reserveIsOnePercentAtLeastOneSat() {
        assertEquals(1L, SweepRun.reserveFor(50))
        assertEquals(5_920L, SweepRun.reserveFor(591_929))
    }
}
