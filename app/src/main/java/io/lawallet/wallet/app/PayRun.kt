package io.lawallet.wallet.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.lawallet.wallet.core.wallet.InvoicePayment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * A payment on its way, for the screen that shows it. It runs on the app's scope, so leaving the screen (or Android
 * recreating it) neither cancels it nor loses how it ended. Kept in [FlowStore] next to what it pays.
 */
@Stable
class PayRun {
    var paying by mutableStateOf(false)
        private set
    var done by mutableStateOf(false)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set

    /** The invoice of a Lightning payment, for a retry to pick up. */
    var invoice: InvoicePayment? = null

    /** Withdraw and Cashu: the other side has the request ([claiming]), then whether the sats [landed], and how many. */
    var claiming by mutableStateOf(false)
    var landed by mutableStateOf(false)
    var sats by mutableLongStateOf(0L)

    fun clearError() { error = null }

    /**
     * Runs [pay] on [app] once [gate] passes; ignored while one runs or after it's done. The gate stays on [ui]: its
     * prompt belongs to the screen and goes away with it.
     */
    fun start(ui: CoroutineScope, app: CoroutineScope, gate: suspend () -> Boolean = { true }, pay: suspend () -> Unit) {
        if (paying || done) return
        paying = true; error = null
        var passed = false
        ui.launch {
            if (!gate()) return@launch
            passed = true
            app.launch {
                try {
                    pay()
                    done = true
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    claiming = false
                    error = e
                } finally {
                    paying = false
                }
            }
        }.invokeOnCompletion { if (!passed) paying = false }
    }
}
