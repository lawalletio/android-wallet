package io.lawallet.wallet.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.R as L
import io.lawallet.wallet.R
import io.lawallet.wallet.core.ln.HttpStatusException
import io.lawallet.wallet.app.Diagnostics
import io.lawallet.wallet.core.fx.Asset
import io.lawallet.wallet.core.fx.ChartRange
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.LivePrices
import io.lawallet.wallet.core.fx.Market
import io.lawallet.wallet.core.fx.PricePoint
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.GlassIconButton
import io.lawallet.wallet.ui.components.KeyValueRow
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.TabSwitch
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Inter
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Bitcoin's ₿, Lightning's bolt for a sat, Tether's ₮. */
@Composable
internal fun AssetMark(a: Asset, size: Dp) = when (a) {
    Asset.BTC -> LwIcon(L.drawable.lucide_ic_bitcoin, size = size, tint = Lw.Bitcoin)
    Asset.SAT -> LwIcon(L.drawable.lucide_ic_zap, size = size, tint = Lw.Lightning)
    Asset.USDT -> Image(painterResource(R.drawable.ic_usdt), null, Modifier.size(size))
}

private val Asset.unit get() = when (this) { Asset.BTC -> "BTC"; Asset.SAT -> "sat"; Asset.USDT -> "USDT" }

@Composable
private fun Asset.label() = stringResource(when (this) { Asset.BTC -> R.string.ticker_name_btc; Asset.SAT -> R.string.ticker_name_sat; Asset.USDT -> R.string.ticker_name_usdt })

/**
 * A Home page's ticker, top right across from its network status: one bitcoin (Onchain), one sat (Lightning) or one
 * USDT in the picked currency (where that's sats or BTC, the switcher's last fiat). Hidden without a rate; tap for the chart.
 */
@Composable
internal fun TickerBadge(asset: Asset, code: String, active: List<String>, rates: Rates?, enabled: Boolean) {
    val quote = Market.quote(asset, code, active)
    val p = Market.price(asset, quote, rates) ?: return
    val nav = LocalNav.current
    val text = Market.short(p, quote) + " " + Currencies.unitLabel(quote)
    StatusBadge(text, Lw.Foreground, stringResource(R.string.ticker_badge, asset.unit, text), "ticker-badge-${asset.name.lowercase()}", enabled, { nav.navigate(R0.ticker(asset)) { launchSingleTop = true } }) {
        AssetMark(asset, 16.dp)
        Spacer(Modifier.width(5.dp))
        Txt(asset.unit, size = 12.sp, weight = FontWeight.SemiBold, color = Lw.MutedFg)
    }
}

/** The ticker's chart: the live price, its move over the range, a chart to scrub, the range's open, high and low. */
@Composable
fun TickerScreen(assetName: String) {
    val asset = Asset.entries.find { it.name == assetName } ?: Asset.BTC
    val c = LocalContainer.current
    val nav = LocalNav.current
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val code = currencies.selected.takeIf { it in currencies.active } ?: "SAT"
    val quote = Market.quote(asset, code, currencies.active)
    var range by rememberSaveable { mutableStateOf(ChartRange.D1) }

    // The live trade, at most once a second, while the screen is in front.
    var live by remember { mutableStateOf(LivePrices()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        nav.awaitSettled()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { c.market.live().conflate().collect { live = it; delay(1_000) } }
    }
    val price = Market.price(asset, quote, rates, live)

    // The range's history, anchored to the price when it lands; the live price rides on as its last point.
    var history by remember { mutableStateOf<List<PricePoint>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val priceNow by rememberUpdatedState(price)
    LaunchedEffect(asset, quote, range, attempt) {
        loading = true; failed = false
        nav.awaitSettled()
        try {
            val h = c.market.history(asset, quote, range)
            history = priceNow?.let { Market.anchor(h, it) } ?: h
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            // Offline or CoinGecko's rate limit isn't a bug.
            if (e !is IOException && e !is HttpStatusException) Diagnostics.nonFatal(e)
            // Never the last range's line under this range's label.
            history = emptyList()
            failed = true
        }
        loading = false
    }
    val pts = remember(history, price) {
        if (price == null || history.isEmpty()) history else history + PricePoint(maxOf(System.currentTimeMillis(), history.last().t), price)
    }

    var scrub by remember { mutableStateOf<Int?>(null) }
    val at = scrub?.let { pts.getOrNull(it) }
    val shown = at?.p ?: price
    val open = pts.firstOrNull()?.p
    val change = if (open != null && shown != null) shown - open else null
    val up = (change ?: 0.0) >= 0
    val tint = if (up) Lw.Green else Lw.Red
    val unit = Currencies.unitLabel(quote)
    fun fmt(v: Double) = Market.full(v, quote)

    Column(Modifier.fillMaxSize().testTag("ticker-screen")) {
        Box(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp)) {
            GlassIconButton(L.drawable.lucide_ic_chevron_left, { nav.popBackStack() }, Modifier.align(Alignment.CenterStart).testTag("header-back"), size = 40.dp, contentDescription = stringResource(R.string.common_back))
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                AssetMark(asset, 22.dp)
                Spacer(Modifier.width(8.dp))
                Txt(asset.label(), size = 17.sp, weight = FontWeight.SemiBold)
            }
            LiveTag(live.btcUsd != null, Modifier.align(Alignment.CenterEnd))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                Txt(stringResource(R.string.ticker_one, asset.unit), size = 14.sp, color = Lw.MutedFg)
                Row(verticalAlignment = Alignment.Bottom) {
                    val figure = shown?.let(::fmt) ?: "—"
                    // Odometer rolls with the live price; a scrub jumps straight to the point under the finger.
                    if (at != null || shown == null) Txt(figure, Modifier.testTag("ticker-price"), size = 40.sp, weight = FontWeight.SemiBold, letterSpacing = (-1).sp, lineHeight = 48.sp, maxLines = 1)
                    else Odometer(figure, Modifier.testTag("ticker-price"), 40.sp, (-1).sp, Lw.Foreground, fromZero = false, lineHeight = 48.sp)
                    Spacer(Modifier.width(8.dp))
                    Txt(unit, Modifier.padding(bottom = 8.dp), size = 18.sp, weight = FontWeight.Medium, color = Lw.MutedFg)
                }
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (change != null && open != null && open > 0) {
                        ChangePill(change / open * 100, tint, up)
                        Spacer(Modifier.width(8.dp))
                        Txt((if (up) "+" else "−") + fmt(abs(change)), size = 14.sp, weight = FontWeight.Medium, color = tint)
                        Spacer(Modifier.width(8.dp))
                    }
                    Txt(at?.let { pointTime(it.t, range) } ?: stringResource(range.past()), size = 14.sp, color = Lw.MutedFg, maxLines = 1)
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().height(260.dp)) {
                if (pts.size >= 2) PriceChart(pts, tint, ::fmt, { scrub }, { scrub = it }, Modifier.fillMaxSize().graphicsLayer { alpha = if (loading) 0.4f else 1f })
                if (failed && pts.size < 2) MutedText(
                    stringResource(R.string.ticker_error), Modifier.align(Alignment.Center).clickable { attempt++ }.padding(24.dp).testTag("ticker-error"),
                    align = TextAlign.Center,
                )
                else if (loading) LoadingBox(Modifier.align(Alignment.Center))
            }
            Spacer(Modifier.height(16.dp))
            Box(Modifier.padding(horizontal = 16.dp)) {
                TabSwitch(ChartRange.entries.map { stringResource(it.short()) }, range.ordinal, "ticker-range") { range = ChartRange.entries[it] }
            }
            if (currencies.active.size >= 2) CurrencyToggle(
                currencies.active, code, { cc -> c.prefs.setCurrencies(currencies.copy(selected = cc, localEdit = true)) },
                Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp),
            )
            if (pts.size >= 2) Column(
                Modifier.padding(16.dp).fillMaxWidth().glass(RoundedCornerShape(20.dp), GlassLevel.Thin).padding(16.dp).testTag("ticker-stats"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KeyValueRow(stringResource(R.string.ticker_open), fmt(pts.first().p) + " " + unit)
                KeyValueRow(stringResource(R.string.ticker_high), fmt(pts.maxOf { it.p }) + " " + unit)
                KeyValueRow(stringResource(R.string.ticker_low), fmt(pts.minOf { it.p }) + " " + unit)
            }
            MutedText(stringResource(R.string.ticker_sources), Modifier.padding(horizontal = 24.dp, vertical = 8.dp).align(Alignment.CenterHorizontally), align = TextAlign.Center, size = 12.sp)
        }
    }
}

private fun ChartRange.short() = when (this) { ChartRange.D1 -> R.string.ticker_range_d1; ChartRange.W1 -> R.string.ticker_range_w1; ChartRange.M1 -> R.string.ticker_range_m1; ChartRange.Y1 -> R.string.ticker_range_y1 }
private fun ChartRange.past() = when (this) { ChartRange.D1 -> R.string.ticker_past_d1; ChartRange.W1 -> R.string.ticker_past_w1; ChartRange.M1 -> R.string.ticker_past_m1; ChartRange.Y1 -> R.string.ticker_past_y1 }

/** A scrubbed point's time, as fine as the range needs: "14:35", "3 Dec 14:35", "3 Dec 2026". */
private fun pointTime(t: Long, range: ChartRange): String {
    val l = Locale.getDefault()
    val skeleton = when (range) { ChartRange.D1 -> "Hm"; ChartRange.W1, ChartRange.M1 -> "MMMdHm"; ChartRange.Y1 -> "yMMMd" }
    return SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(l, skeleton), l).format(Date(t))
}

/** "▲ 5.11%" in green, "▼ 0.42%" in red. */
@Composable
private fun ChangePill(pct: Double, tint: Color, up: Boolean) = Row(
    Modifier.glass(CircleShape, GlassLevel.Thin, tint = tint.copy(alpha = 0.16f)).padding(start = 7.dp, end = 9.dp, top = 3.dp, bottom = 3.dp).testTag("ticker-change"),
    verticalAlignment = Alignment.CenterVertically,
) {
    LwIcon(if (up) L.drawable.lucide_ic_trending_up else L.drawable.lucide_ic_trending_down, size = 14.dp, tint = tint)
    Spacer(Modifier.width(4.dp))
    Txt("%.2f%%".format(abs(pct)), size = 13.sp, weight = FontWeight.SemiBold, color = tint)
}

/** "● Live": the dot breathes while the exchange feed is up, grey while it (re)connects. */
@Composable
private fun LiveTag(on: Boolean, modifier: Modifier) {
    val beat = rememberInfiniteTransition("live").animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), "beat")
    val tint = if (on) Lw.Green else Lw.MutedFg
    Row(modifier.glass(CircleShape, GlassLevel.Thin).padding(horizontal = 10.dp, vertical = 5.dp).testTag("ticker-live"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).drawBehind { drawCircle(tint, alpha = if (on) beat.value else 1f) })
        Spacer(Modifier.width(6.dp))
        Txt(stringResource(R.string.ticker_live), size = 12.sp, weight = FontWeight.SemiBold, color = tint)
    }
}

/**
 * The price line over its range with a fading fill, a dashed line at the open, the high and low marked, and a pulse on
 * the live end. Touch and drag to scrub ([onScrub] gets the point's index, null on release). Colours and the scrub are
 * read while drawing, so neither recomposes the chart.
 */
@Composable
private fun PriceChart(pts: List<PricePoint>, tint: Color, label: (Double) -> String, scrub: () -> Int?, onScrub: (Int?) -> Unit, modifier: Modifier) {
    val color by animateColorAsState(tint, label = "chart")
    val pulse = rememberInfiniteTransition("pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(1_600), RepeatMode.Restart), "pulse")
    val measurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val style = TextStyle(fontFamily = Inter, fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    Box(
        modifier.testTag("ticker-chart")
            .pointerInput(pts) {
                fun index(x: Float): Int {
                    val t = pts.first().t + ((x / size.width).coerceIn(0f, 1f) * (pts.last().t - pts.first().t)).toLong()
                    val i = pts.binarySearchBy(t) { it.t }.let { if (it < 0) -it - 1 else it }.coerceIn(0, pts.lastIndex)
                    return if (i > 0 && t - pts[i - 1].t < pts[i].t - t) i - 1 else i
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onScrub(index(down.position.x))
                    while (true) {
                        val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        ch.consume()
                        onScrub(index(ch.position.x))
                    }
                    onScrub(null)
                }
            }
            .drawWithCache {
                val w = size.width
                val h = size.height
                // Room for the high/low labels above and below, the live dot's pulse at the end, labels off the edges.
                val edge = 8.dp.toPx()
                val right = w - 14.dp.toPx()
                val top = 26.dp.toPx()
                val bottom = 26.dp.toPx()
                val t0 = pts.first().t
                val span = (pts.last().t - t0).coerceAtLeast(1).toFloat()
                val hiPt = pts.maxBy { it.p }
                val loPt = pts.minBy { it.p }
                val spread = (hiPt.p - loPt.p).takeIf { it > 0 } ?: (hiPt.p * 0.01).coerceAtLeast(1e-9)
                fun x(t: Long) = (t - t0) / span * right
                fun y(p: Double) = top + (1f - ((p - loPt.p) / spread).toFloat()) * (h - top - bottom)
                val line = Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(x(p.t), y(p.p)) else lineTo(x(p.t), y(p.p)) } }
                val fill = Path().apply { addPath(line); lineTo(x(pts.last().t), h); lineTo(0f, h); close() }
                val hiText = measurer.measure(label(hiPt.p), style)
                val loText = measurer.measure(label(loPt.p), style)
                val gap = 4.dp.toPx()
                val hiAt = Offset((x(hiPt.t) - hiText.size.width / 2f).coerceIn(edge, w - edge - hiText.size.width), y(hiPt.p) - hiText.size.height - gap)
                val loAt = Offset((x(loPt.t) - loText.size.width / 2f).coerceIn(edge, w - edge - loText.size.width), y(loPt.p) + gap)
                val openY = y(pts.first().p)
                val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                val end = Offset(x(pts.last().t), y(pts.last().p))
                onDrawBehind {
                    val c = color
                    drawPath(fill, Brush.verticalGradient(listOf(c.copy(alpha = 0.26f), c.copy(alpha = 0f)), startY = top, endY = h))
                    drawLine(Color.White.copy(alpha = 0.16f), Offset(0f, openY), Offset(w, openY), 1.dp.toPx(), pathEffect = dash)
                    drawPath(line, c, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawText(hiText, Lw.MutedFg, hiAt)
                    drawText(loText, Lw.MutedFg, loAt)
                    val s = scrub()?.let { pts.getOrNull(it) }
                    if (s != null) {
                        val p = Offset(x(s.t), y(s.p))
                        drawLine(Color.White.copy(alpha = 0.35f), Offset(p.x, 0f), Offset(p.x, h), 1.dp.toPx())
                        drawCircle(c.copy(alpha = 0.25f), 12.dp.toPx(), p)
                        drawCircle(Lw.Background, 6.dp.toPx(), p)
                        drawCircle(c, 6.dp.toPx(), p, style = Stroke(2.5.dp.toPx()))
                    } else {
                        val k = pulse.value
                        drawCircle(c, (4 + 12 * k).dp.toPx(), end, alpha = 0.4f * (1 - k))
                        drawCircle(c, 4.dp.toPx(), end)
                    }
                }
            },
    )
}
