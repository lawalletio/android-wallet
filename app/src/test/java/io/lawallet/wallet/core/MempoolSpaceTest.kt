package io.lawallet.wallet.core

import io.lawallet.wallet.core.btc.FeeLevel
import io.lawallet.wallet.core.btc.MempoolSpace
import io.lawallet.wallet.ui.screens.preciseRate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MempoolSpaceTest {
    private val server = MockWebServer().apply { start() }
    @After fun stop() = server.shutdown()

    private fun serve(mempoolDown: Boolean = false) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/api/v1/fees/precise" -> MockResponse().setBody("""{"fastestFee":1,"halfHourFee":0.5,"hourFee":0.122,"economyFee":0.122,"minimumFee":0.1}""")
                "/api/mempool" -> if (mempoolDown) MockResponse().setResponseCode(503)
                    else MockResponse().setBody("""{"count":51114,"vsize":27428495,"total_fee":3311861,"fee_histogram":[[1.2071428,50824],[0.0,290789]]}""")
                "/api/blocks/tip/height" -> MockResponse().setBody("978575")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun market() = runBlocking { MempoolSpace.market(OkHttpClient(), server.url("/").toString().trimEnd('/')) }

    @Test fun readsPreciseFeesTheMempoolAndTheTip() {
        serve()
        val m = market()
        assertEquals(0.122, m.fees.hourFee, 0.0)
        assertEquals(51_114L, m.count)
        assertEquals(27_428_495L, m.vsize)
        assertEquals(978_575, m.tip)
        assertEquals(FeeLevel.LOW, m.level)
    }

    @Test fun theMempoolIsOptional() {
        serve(mempoolDown = true)
        val m = market()
        assertNull(m.vsize)
        assertEquals(1.0, m.fees.fastestFee, 0.0)
    }

    @Test fun ratesKeepTheirDecimals() {
        assertEquals(listOf("0.122", "1.00", "2.35", "60.25", "120.5"), listOf(0.122, 1.0, 2.35, 60.25, 120.5).map { preciseRate(it) })
    }

    @Test fun finePricesKeepTheirDecimals() {
        val rates = mapOf("USD" to 100_000.0)
        val en = java.util.Locale.US
        assertEquals("0.25", io.lawallet.wallet.core.fx.Currencies.formatFine(0.25, "SAT", rates, en))
        assertEquals("180", io.lawallet.wallet.core.fx.Currencies.formatFine(180.0, "SAT", rates, en))
        // 0.25 sat at $100k/BTC is $0.00025; a 141 vB payment at 2.35 sat/vB is 331 sats, $0.33.
        assertEquals("0.00025", io.lawallet.wallet.core.fx.Currencies.formatFine(0.25, "USD", rates, en))
        assertEquals("0.33", io.lawallet.wallet.core.fx.Currencies.formatFine(2.35 * 141, "USD", rates, en))
        assertEquals("—", io.lawallet.wallet.core.fx.Currencies.formatFine(1.0, "EUR", rates, en))
    }

    @Test fun lncurlPricesByProvider() {
        assertEquals(1.0, io.lawallet.wallet.core.nwc.Lncurl.satsPerHour("https://lncurl.lol"), 0.0)
        assertEquals(0.25, io.lawallet.wallet.core.nwc.Lncurl.satsPerHour("https://lncurl.masize.com"), 0.0)
        assertEquals(1.0, io.lawallet.wallet.core.nwc.Lncurl.satsPerHour(null), 0.0)
    }
}
