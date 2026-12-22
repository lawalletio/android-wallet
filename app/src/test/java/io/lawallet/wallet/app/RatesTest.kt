package io.lawallet.wallet.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.lawallet.wallet.core.fx.YadioRates
import io.lawallet.wallet.core.ln.HttpStatusException
import io.lawallet.wallet.core.store.Prefs
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Yadio decoding, and the 60 s refresh loop on virtual time (the fetch itself runs on a real IO thread). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RatesTest {
    private val server = MockWebServer().apply { start() }
    // Yadio's URL is fixed: every request goes to the mock server instead, path kept.
    private val http = OkHttpClient.Builder().addInterceptor { ch -> ch.proceed(ch.request().newBuilder().url(server.url(ch.request().url.encodedPath)).build()) }.build()
    private val yadio = YadioRates(http)

    @After fun tearDown() = server.shutdown()

    private fun rates(json: String) = MockResponse().setBody("""{"BTC":$json,"base":"BTC","timestamp":1}""")

    @Test fun fetchKeepsNumericRatesOnly() = runBlocking {
        server.enqueue(rates("""{"USD":100000.5,"ARS":120000000,"XYZ":"n/a","EUR":null}"""))
        assertEquals(mapOf("USD" to 100000.5, "ARS" to 1.2e8), yadio.fetch())
        assertEquals("/exrates/BTC", server.takeRequest().path)
    }

    @Test fun fetchSurfacesHttpErrors() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"slow down"}"""))
        assertEquals(429, assertThrows(HttpStatusException::class.java) { runBlocking { yadio.fetch() } }.status)
    }

    @Test fun comingBackToTheFrontAsksAtOnceUnlessTheRatesAreFresh() {
        val scope = TestScope()
        val repo = RatesRepository(yadio, Prefs(ApplicationProvider.getApplicationContext()), scope)
        fun requests(n: Int) { val end = System.currentTimeMillis() + 5_000; while (server.requestCount < n && System.currentTimeMillis() < end) { scope.testScheduler.runCurrent(); Thread.sleep(10) }; assertEquals(n, server.requestCount) }
        try {
            scope.testScheduler.runCurrent()
            server.enqueue(MockResponse().setResponseCode(500))
            repo.active.value = true
            requests(1)
            Thread.sleep(200); scope.testScheduler.runCurrent()
            repo.active.value = false; scope.testScheduler.runCurrent()
            // That one failed, so coming back asks again without waiting for the minute.
            server.enqueue(rates("""{"USD":2.0}"""))
            repo.active.value = true
            requests(2)
            val end = System.currentTimeMillis() + 5_000
            while (repo.rates.value == null && System.currentTimeMillis() < end) { scope.testScheduler.runCurrent(); Thread.sleep(10) }
            repo.active.value = false; scope.testScheduler.runCurrent()
            repo.active.value = true; scope.testScheduler.runCurrent()
            Thread.sleep(200); scope.testScheduler.runCurrent()
            assertEquals(2, server.requestCount) // just answered: not again
        } finally { scope.cancel() }
    }

    // regression: 73beea4 fix(rates): keep refreshing when the phone's clock is set back
    // With the phone's clock set back an hour, the next refresh waited that hour too.
    @Test fun regression_73beea4_aClockSetBackDoesNotStopTheRefresh() {
        val scope = TestScope()
        var now = 10_000_000L
        val repo = RatesRepository(yadio, Prefs(ApplicationProvider.getApplicationContext()), scope) { now }
        fun settle(until: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!until() && System.nanoTime() < end) { scope.testScheduler.runCurrent(); Thread.sleep(10) } }
        try {
            server.enqueue(rates("""{"USD":2.0}"""))
            repo.active.value = true
            settle { repo.rates.value == mapOf("USD" to 2.0) }
            repo.active.value = false; scope.testScheduler.runCurrent()
            now -= 3_600_000
            server.enqueue(rates("""{"USD":3.0}"""))
            repo.active.value = true; scope.testScheduler.runCurrent()
            scope.testScheduler.advanceTimeBy(60_000L)
            settle { repo.rates.value == mapOf("USD" to 3.0) }
            assertEquals(mapOf("USD" to 3.0), repo.rates.value)
        } finally { scope.cancel() }
    }

    @Test fun refreshesEveryMinuteOnlyWhileActiveAndKeepsTheLastGoodRates() {
        val prefs = Prefs(ApplicationProvider.getApplicationContext()).apply { ratesJson = """{"USD":1.0}""" }
        val scope = TestScope()
        val repo = RatesRepository(yadio, prefs, scope)
        fun settle(until: () -> Boolean) { val end = System.currentTimeMillis() + 5_000; while (!until() && System.currentTimeMillis() < end) { scope.testScheduler.runCurrent(); Thread.sleep(10) } }
        try {
            assertEquals(mapOf("USD" to 1.0), repo.rates.value) // the persisted value, before any fetch
            scope.testScheduler.runCurrent()
            scope.testScheduler.advanceTimeBy(5 * 60_000L)
            assertEquals(0, server.requestCount) // in background: no requests

            server.enqueue(rates("""{"USD":2.0}"""))
            repo.active.value = true
            scope.testScheduler.advanceTimeBy(60_000L); scope.testScheduler.runCurrent()
            settle { repo.rates.value == mapOf("USD" to 2.0) }
            assertEquals(mapOf("USD" to 2.0), repo.rates.value)
            assertEquals("""{"USD":2.0}""", prefs.ratesJson)

            server.enqueue(MockResponse().setResponseCode(500))
            scope.testScheduler.advanceTimeBy(60_000L); scope.testScheduler.runCurrent()
            settle { server.requestCount == 2 }
            Thread.sleep(100); scope.testScheduler.runCurrent()
            assertEquals(2, server.requestCount) // one per minute
            assertEquals(mapOf("USD" to 2.0), repo.rates.value) // a failed refresh keeps what we had
        } finally { scope.cancel() }
    }
}
