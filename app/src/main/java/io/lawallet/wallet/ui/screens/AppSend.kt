package io.lawallet.wallet.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.LocalContainer
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** A screen's payment: [busy] while it's asked for or going out; [start] sends it once Locking lets this many sats go. */
internal class AppSend<T : Any>(val busy: Boolean, val start: (sats: Long, send: suspend () -> T) -> Unit)

/**
 * A payment on the app's scope: leaving the screen doesn't cancel it, and back is blocked while it goes out. Its result
 * waits for the screen, so one recreated meanwhile (a theme change) finds it still under way and then gets [onEnd].
 */
@Composable
internal fun <T : Any> rememberAppSend(onEnd: (Result<T>) -> Unit): AppSend<T> {
    val c = LocalContainer.current
    val scope = rememberCoroutineScope()
    val paymentGate = rememberPaymentGate()
    var asking by remember { mutableStateOf(false) }
    val key = rememberSaveable { UUID.randomUUID().toString() }
    val sends by c.flow.sends.collectAsState()
    val job = sends[key]
    val end by rememberUpdatedState(onEnd)
    LaunchedEffect(job) {
        val result = job?.await() ?: return@LaunchedEffect
        c.flow.sends.update { it - key }
        @Suppress("UNCHECKED_CAST") end(result as Result<T>)
    }
    BackHandler(job != null) {}
    return AppSend(asking || job != null) { sats, send ->
        if (!asking && key !in c.flow.sends.value) {
            asking = true
            scope.launch {
                try {
                    if (paymentGate(sats)) c.flow.sends.update { it + (key to c.scope.async { runCatching { send() } }) }
                } finally { asking = false }
            }
        }
    }
}
