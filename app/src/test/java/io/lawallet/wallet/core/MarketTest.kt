package io.lawallet.wallet.core

import io.lawallet.wallet.core.fx.Asset
import io.lawallet.wallet.core.fx.ChartRange
import io.lawallet.wallet.core.fx.LivePrices
import io.lawallet.wallet.core.fx.Market
import io.lawallet.wallet.core.fx.MarketData
import okhttp3.ResponseBody.Companion.toResponseBody
import io.lawallet.wallet.core.fx.PricePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class MarketTest {
    private val rates = mapOf("USD" to 100_000.0, "ARS" to 120_000_000.0)

    @Test fun quotesInThePickedCurrencyOrUsdForBitcoinUnits() {
        val switcher = listOf("SAT", "USD", "ARS")
        assertEquals("USD", Market.quote(Asset.BTC, "USD", switcher))
        // Sats or BTC picked: the switcher's rightmost fiat, else USD.
        assertEquals("ARS", Market.quote(Asset.SAT, "SAT", switcher))
        assertEquals("ARS", Market.quote(Asset.BTC, "BTC", switcher))
        assertEquals("EUR", Market.quote(Asset.SAT, "SAT", listOf("SAT", "EUR", "BTC")))
        assertEquals("USD", Market.quote(Asset.SAT, "SAT", listOf("SAT", "BTC")))
        assertEquals("SAT", Market.quote(Asset.USDT, "SAT", switcher))
    }

    @Test fun pricesFromYadioMovedByTheLiveTrade() {
        assertEquals(120_000_000.0, Market.price(Asset.BTC, "ARS", rates)!!, 1e-6)
        assertEquals(1.2, Market.price(Asset.SAT, "ARS", rates)!!, 1e-9)
        assertEquals(1_200.0, Market.price(Asset.USDT, "ARS", rates)!!, 1e-6)
        assertEquals(1_000.0, Market.price(Asset.USDT, "SAT", rates)!!, 1e-6)
        assertEquals(1.0, Market.price(Asset.USDT, "USD", rates)!!, 1e-9)
        // BTC/USD trades 10% up: every fiat quote follows; USDT off its peg moves only its own price.
        val live = LivePrices(btcUsd = 110_000.0, usdtUsd = 0.999)
        assertEquals(132_000_000.0, Market.price(Asset.BTC, "ARS", rates, live)!!, 1e-3)
        assertEquals(1_198.8, Market.price(Asset.USDT, "ARS", rates, live)!!, 1e-6)
        assertNull(Market.price(Asset.BTC, "EUR", rates))
        assertNull(Market.price(Asset.BTC, "USD", null))
    }

    @Test fun badgeFiguresStayShort() {
        assertEquals("120.00M", Market.short(120_000_000.0, "ARS", Locale.US))
        assertEquals("100,000", Market.short(100_000.0, "USD", Locale.US))
        assertEquals("1.20", Market.short(1.2, "ARS", Locale.US))
        assertEquals("0.001", Market.short(0.001, "USD", Locale.US))
        assertEquals("0.0009602", Market.full(0.00096018, "USD", Locale.US))
        assertEquals("49,774.50", Market.full(49_774.5, "USD", Locale.US))
        assertEquals("0.00002009", Market.full(0.0000200912, "BTC", Locale.US))
        // USDT's open, high and low used to all read "1.00", so every range looked the same.
        assertEquals("0.9994", Market.full(0.99937, "USD", Locale.US))
        assertEquals("1.200", Market.full(1.2, "ARS", Locale.US))
        assertEquals("1,950", Market.full(1_950.4, "SAT", Locale.US))
        assertEquals("1,620.18", Market.full(1_620.184, "ARS", Locale.US))
    }

    @Test fun historyComesInTheQuoteOrUsdAndEndsAtTheAppsPrice() {
        assertEquals("https://api.coingecko.com/api/v3/coins/bitcoin/market_chart?vs_currency=ars&days=1", Market.historyUrl(Asset.BTC, "ARS", ChartRange.D1))
        assertEquals("https://api.coingecko.com/api/v3/coins/tether/market_chart?vs_currency=sats&days=365", Market.historyUrl(Asset.USDT, "SAT", ChartRange.Y1))
        assertEquals("https://api.coingecko.com/api/v3/coins/bitcoin/market_chart?vs_currency=usd&days=7", Market.historyUrl(Asset.SAT, "VES", ChartRange.W1))
        val month = (0..30).map { PricePoint(it * 86_400_000L, it.toDouble()) }
        assertEquals((23..30).map { it.toDouble() }, Market.lastDays(month, 7).map { it.p })
        val anchored = Market.anchor(listOf(PricePoint(0, 50.0), PricePoint(1, 100.0)), 0.001)
        assertEquals(listOf(0.0005, 0.001), anchored.map { it.p })
    }

    @Test fun newPointsAreThinnedToTheRangesStepAndOldOnesDropOut() {
        val h = 3_600_000L
        val old = (0..3).map { PricePoint(it * h, it.toDouble()) }
        // 5-minute points from CoinGecko's /range: the month keeps one an hour.
        val new = (1..24).map { PricePoint(3 * h + it * 300_000L, 10.0 + it) }
        val merged = Market.merge(old, new, ChartRange.M1, now = 5 * h)
        assertEquals(listOf(0L, h, 2 * h, 3 * h, 4 * h, 5 * h), merged.map { it.t })
        assertEquals(listOf(3 * h), Market.merge(old, emptyList(), ChartRange.D1, now = 3 * h + ChartRange.D1.window).map { it.t })
    }

    /** A kept series opens from disk and is brought up to date with only what came after its last point. */
    @Test fun keptSeriesAreAskedOnlyForWhatsNew() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("charts").toFile()
        val asked = mutableListOf<okhttp3.HttpUrl>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            asked += url
            val now = System.currentTimeMillis()
            val body = if (url.encodedPath.endsWith("/range")) "{\"prices\":[[${now - 60_000},101.0]]}"
                else "{\"prices\":[" + (288 downTo 1).joinToString(",") { "[${now - it * 300_000L},100.0]" } + "]}"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val day = MarketData(http, dir).history(Asset.BTC, "USD", ChartRange.D1)
        assertEquals(288, day.size)
        // A new process: nothing in memory; the file is there but was asked for over a step ago.
        val key = Market.seriesKey(Asset.BTC, "USD", ChartRange.D1)
        val f = java.io.File(dir, "$key.txt")
        f.writeText(f.readLines().let { listOf((it.first().toLong() - ChartRange.D1.step).toString()) + it.drop(1) }.joinToString("\n"))
        val again = MarketData(http, dir).history(Asset.BTC, "USD", ChartRange.D1)
        assertEquals(2, asked.size)
        assertEquals("/api/v3/coins/bitcoin/market_chart/range", asked[1].encodedPath)
        assertEquals(101.0, again.last().p, 0.0)
        // Fresh within the step: no call at all.
        MarketData(http, dir).history(Asset.BTC, "USD", ChartRange.D1)
        assertEquals(2, asked.size)
    }
}
