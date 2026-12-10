package io.lawallet.wallet.ui.flows

import androidx.compose.ui.test.performClick
import io.lawallet.wallet.core.fx.Asset
import io.lawallet.wallet.core.fx.ChartRange
import io.lawallet.wallet.core.fx.Market
import io.lawallet.wallet.core.fx.PricePoint
import kotlinx.coroutines.cancel
import org.junit.Before
import org.junit.Test
import kotlin.math.sin

class TickerFlowTest : FlowTest() {
    /** USD picked and a fixed rate; tests reach no exchange, so the chart's day comes from the cache. */
    @Before fun ratesAndHistory() {
        // Rates load with the container.
        c.prefs.ratesJson = """{"USD":100000.0,"ARS":120000000.0}"""
        c.scope.cancel()
        c = io.lawallet.wallet.testing.TestContainer.create(context, instance)
        c.prefs.setCurrencies(c.prefs.currencies.value.copy(selected = "USD"))
        // Ends an hour ahead, so the live point lands on the last one and the chart's span never depends on the clock.
        val now = System.currentTimeMillis()
        val day = (0 until 288).map { i -> PricePoint(now + 3_600_000L - (287 - i) * 300_000L, 96_000.0 + i * 14 + 900 * sin(i / 18.0)) }
        c.market.cache[Market.seriesKey(Asset.BTC, "USD", ChartRange.D1)] = now to day
    }

    @Test fun lightningsTickerOpensTheSatsChart() {
        launch()
        waitForTag("ticker-badge-sat")
        waitForText("0.001 USD")
        shot("ticker_home")
        tag("ticker-badge-sat").performClick()
        waitForTag("ticker-chart")
        waitForTag("ticker-stats")
        shot("ticker_chart")
    }

    /** A range that can't load (CoinGecko's rate limit, offline) says so instead of keeping the last range's line. */
    @Test fun aRangeThatFailsShowsTheErrorNotTheLastChart() {
        launch()
        waitForTag("ticker-badge-sat")
        tag("ticker-badge-sat").performClick()
        waitForTag("ticker-chart")
        tag("ticker-range-3").performClick()
        waitForTag("ticker-error")
        waitUntil { rule.onAllNodes(androidx.compose.ui.test.hasTestTag("ticker-chart"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    /** Sats picked: a sat priced in sats says nothing, so the ticker takes the switcher's rightmost fiat (SAT, USD, ARS). */
    @Test fun withSatsPickedTheSatIsPricedInTheSwitchersLastFiat() {
        c.prefs.setCurrencies(c.prefs.currencies.value.copy(selected = "SAT"))
        launch()
        waitForTag("ticker-badge-sat")
        waitForText("1.20 ARS")
    }
}
