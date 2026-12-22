package io.lawallet.wallet.app

import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.core.fx.YadioRates
import io.lawallet.wallet.core.store.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Yadio rates with a 60s TTL and a persisted last value (use-yadio-ticker.ts). */
class RatesRepository(private val yadio: YadioRates, private val prefs: Prefs, scope: CoroutineScope, now: () -> Long = System::currentTimeMillis) {
    private val ser = MapSerializer(String.serializer(), Double.serializer())
    private val _rates = MutableStateFlow(prefs.ratesJson?.let { runCatching { Json.decodeFromString(ser, it) }.getOrNull() })
    val rates: StateFlow<Rates?> = _rates
    val active = MutableStateFlow(false)

    init {
        scope.launch {
            var fetchedAt = 0L
            // Coming to the front asks at once, unless the last answer is under a minute old.
            active.collectLatest { on ->
                if (on) delay((fetchedAt + TTL_MS - now()).coerceAtMost(TTL_MS)) // the clock may have been set back
                while (on) {
                    runCatching { yadio.fetch() }.onSuccess {
                        _rates.value = it
                        prefs.ratesJson = Json.encodeToString(ser, it)
                        fetchedAt = now()
                    }
                    delay(TTL_MS)
                }
            }
        }
    }

    private companion object { const val TTL_MS = 60_000L }
}
