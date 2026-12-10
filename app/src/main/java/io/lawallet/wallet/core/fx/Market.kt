package io.lawallet.wallet.core.fx

import io.lawallet.wallet.core.ln.HttpStatusException
import io.lawallet.wallet.core.ln.getJsonObject
import io.lawallet.wallet.core.ln.lenientJson
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.io.IOException
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** What a ticker prices: one bitcoin (Onchain), one sat (Lightning), one USDT. */
enum class Asset(val coin: String) { BTC("bitcoin"), SAT("bitcoin"), USDT("tether") }

/**
 * A chart's span, as CoinGecko's `days` (its public API serves a year at most): [window] millis of history, a point
 * every [step] millis (CoinGecko's own granularity for it).
 */
enum class ChartRange(val days: String, val window: Long, val step: Long) {
    D1("1", 86_400_000L, 300_000L), W1("7", 7 * 86_400_000L, 3_600_000L), M1("30", 30 * 86_400_000L, 3_600_000L), Y1("365", 365 * 86_400_000L, 86_400_000L),
}

/** A price at epoch millis [t]. */
data class PricePoint(val t: Long, val p: Double)

/** The exchange feed's last trades in USD; null until the first tick. */
data class LivePrices(val btcUsd: Double? = null, val usdtUsd: Double? = null)

object Market {
    /**
     * The currency [asset] is quoted in: the picked one; where that's sats or BTC (a sat in sats says nothing) the last
     * fiat on the currency switcher ([active], left to right), else USD.
     */
    fun quote(asset: Asset, code: String, active: List<String>) =
        if (asset == Asset.USDT || Currencies.isFiat(code)) code else active.lastOrNull(Currencies::isFiat) ?: "USD"

    /**
     * One [asset] in [quote]: Yadio's rate (the one every amount in the app uses), moved by the live BTC/USD trade when
     * there is one. USDT goes through USD at its live peg, 1 without a feed. Null without a rate for [quote].
     */
    fun price(asset: Asset, quote: String, rates: Rates?, live: LivePrices = LivePrices()): Double? {
        val yUsd = rates?.get("USD")?.takeIf { it.isFinite() && it > 0 } ?: return null
        val usd = live.btcUsd ?: yUsd
        val btc = when (quote) {
            "SAT" -> 1e8
            "BTC" -> 1.0
            else -> rates[quote]?.takeIf { it.isFinite() && it > 0 }?.let { it * usd / yUsd } ?: return null
        }
        return when (asset) {
            Asset.BTC -> btc
            Asset.SAT -> btc / 1e8
            Asset.USDT -> (live.usdtUsd ?: 1.0) / usd * btc
        }
    }

    /** A price short enough for a badge: "86.88M", "49,775", "0.87", "0.00050". */
    fun short(v: Double, quote: String, locale: Locale = Locale.getDefault()): String = when {
        v >= 1e6 -> DecimalFormat("#,##0.00", DecimalFormatSymbols(locale)).format(v / 1e6) + "M"
        v >= 1000 -> NumberFormat.getIntegerInstance(locale).format(v)
        else -> Currencies.formatFineValue(v, quote, locale)
    }

    /**
     * A price in full: at least four significant digits, never fewer decimals than the currency's own. "49,774.50",
     * "0.9994" (USDT off its peg), "1.200" ARS a sat, "0.0009602", "1,950" sats, "0.00002009" BTC.
     */
    fun full(v: Double, quote: String, locale: Locale = Locale.getDefault()): String {
        if (v <= 0 || quote == "BTC") return Currencies.formatFineValue(v, quote, locale)
        val d = maxOf(if (quote == "SAT") 0 else 2, 3 - kotlin.math.floor(kotlin.math.log10(v)).toInt())
        return DecimalFormat("#,##0", DecimalFormatSymbols(locale)).apply { minimumFractionDigits = d; maximumFractionDigits = d }.format(v)
    }

    // CoinGecko's vs_currencies among the app's catalog.
    private val GECKO = setOf("USD", "ARS", "BRL", "CLP", "EUR", "GBP", "JPY", "MXN", "BTC")

    private fun vs(quote: String) = when (quote) { "SAT" -> "sats"; in GECKO -> quote.lowercase(); else -> "usd" }

    /** Where a series is kept: one per coin, CoinGecko currency and range ("bitcoin-ars-D1"). */
    fun seriesKey(asset: Asset, quote: String, range: ChartRange) = "${asset.coin}-${vs(quote)}-${range.name}"

    fun historyUrl(asset: Asset, quote: String, range: ChartRange) =
        "https://api.coingecko.com/api/v3/coins/${asset.coin}/market_chart?vs_currency=${vs(quote)}&days=${range.days}"

    /** Only what's new since [from]: under a day CoinGecko answers in 5-minute points, [merge] thins them to the range's step. */
    fun sinceUrl(asset: Asset, quote: String, from: Long, to: Long) =
        "https://api.coingecko.com/api/v3/coins/${asset.coin}/market_chart/range?vs_currency=${vs(quote)}&from=${from / 1000}&to=${to / 1000}"

    /**
     * [new] points after [old]'s last, one per [ChartRange.step] (up to a minute early: CoinGecko's timestamps drift),
     * nothing older than the range's window before [now]. The newest always ends it: closer than a step to the one
     * before, it stands in for the next and is replaced until a step has passed, like a trading chart's open candle.
     */
    fun merge(old: List<PricePoint>, new: List<PricePoint>, range: ChartRange, now: Long): List<PricePoint> {
        val out = old.toMutableList()
        val step = range.step - minOf(60_000L, range.step / 10)
        for (p in new.sortedBy { it.t }) {
            if (out.isNotEmpty() && p.t <= out.last().t) continue
            if (out.size >= 2 && out.last().t - out[out.size - 2].t < step) out[out.lastIndex] = p else out += p
        }
        return out.filter { it.t >= now - range.window }
    }

    /** The last [days] days of [series]. */
    fun lastDays(series: List<PricePoint>, days: Int): List<PricePoint> {
        val from = (series.lastOrNull()?.t ?: return series) - days * 86_400_000L
        return series.filter { it.t >= from }
    }

    /**
     * [series] scaled so it ends at [now]: CoinGecko's ARS is the official rate, Yadio's the one people trade at, and a
     * sat is a bitcoin over 10^8; the shape is the market's, the level the app's.
     * ponytail: COP, PEN, UYU and VES come as USD history scaled once, so their own FX moves are missing from the curve.
     */
    fun anchor(series: List<PricePoint>, now: Double): List<PricePoint> {
        val last = series.lastOrNull()?.p?.takeIf { it > 0 } ?: return series
        val k = now / last
        return series.map { it.copy(p = it.p * k) }
    }
}

/**
 * Price history (CoinGecko) and the live trade (Kraken), straight from the device like Yadio's rates. Each series is
 * kept in memory and in [dir] (`files/charts`) with when it was asked for: a chart opens from it at once, and a refresh
 * asks only for what came after its last point.
 */
class MarketData(private val http: OkHttpClient, private val dir: File) {
    /** By [Market.seriesKey]: when it was last asked for, and its points. */
    internal val cache = ConcurrentHashMap<String, Pair<Long, List<PricePoint>>>()

    /**
     * The range's prices. CoinGecko's public API answers a handful of calls a minute: a kept series is asked again
     * once per step (the live price draws the end meanwhile) and then only for what's new; a week is the month's last
     * seven days. A rate-limited call falls back to the kept copy, else waits out the minute and tries again.
     */
    suspend fun history(asset: Asset, quote: String, range: ChartRange): List<PricePoint> {
        if (range == ChartRange.W1) return Market.lastDays(history(asset, quote, ChartRange.M1), 7)
        val key = Market.seriesKey(asset, quote, range)
        val kept = cache[key] ?: load(key)?.also { cache[key] = it }
        val now = System.currentTimeMillis()
        if (kept != null && now - kept.first < range.step) return kept.second
        val last = kept?.second?.lastOrNull()?.t
        val pts = try {
            if (last == null || now - last > range.window) fetch(Market.historyUrl(asset, quote, range), kept != null)
            else Market.merge(kept.second, fetch(Market.sinceUrl(asset, quote, last + 1, now), true), range, now)
        } catch (e: RateLimited) { return kept!!.second }
        val v = now to pts
        cache[key] = v
        save(key, v)
        return pts
    }

    private class RateLimited : Exception()

    /** [url]'s prices; on CoinGecko's rate limit, [RateLimited] when there's a kept copy to show, else retries. */
    private suspend fun fetch(url: String, hasKept: Boolean): List<PricePoint> {
        for (attempt in 0..2) {
            try {
                return http.getJsonObject(url)["prices"]!!.jsonArray.map { e -> e.jsonArray.let { PricePoint(it[0].jsonPrimitive.long, it[1].jsonPrimitive.double) } }
            } catch (e: HttpStatusException) {
                if (e.status != 429 || attempt == 2) throw e
                if (hasKept) throw RateLimited()
                delay(20_000L * (attempt + 1))
            }
        }
        error("unreachable")
    }

    // One file per series: the time it was asked for, then a "<millis> <price>" line per point.
    private suspend fun load(key: String) = withContext(Dispatchers.IO) {
        runCatching {
            val lines = File(dir, "$key.txt").takeIf { it.exists() }?.readLines() ?: return@runCatching null
            lines.first().toLong() to lines.drop(1).map { l -> l.split(' ').let { PricePoint(it[0].toLong(), it[1].toDouble()) } }
        }.getOrNull()
    }

    private suspend fun save(key: String, v: Pair<Long, List<PricePoint>>) = withContext(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$key.tmp")
            tmp.writeText(buildString { append(v.first).append('\n'); v.second.forEach { append(it.t).append(' ').append(it.p).append('\n') } })
            tmp.renameTo(File(dir, "$key.txt"))
        }
    }

    /** BTC/USD and USDT/USD as they trade on Kraken, while collected; reconnects after a drop. */
    fun live(): Flow<LivePrices> = callbackFlow {
        var state = LivePrices()
        val ws = http.newWebSocket(Request.Builder().url("wss://ws.kraken.com/v2").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"method":"subscribe","params":{"channel":"ticker","symbol":["BTC/USD","USDT/USD"]}}""")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                // Status, heartbeats and acks are skipped; so is anything shaped otherwise.
                runCatching {
                    val o = lenientJson.parseToJsonElement(text).jsonObject
                    if (o["channel"]?.jsonPrimitive?.contentOrNull != "ticker") return
                    o["data"]?.jsonArray?.forEach { d ->
                        val t = d.jsonObject
                        val last = t["last"]?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 } ?: return@forEach
                        state = when (t["symbol"]?.jsonPrimitive?.contentOrNull) {
                            "BTC/USD" -> state.copy(btcUsd = last)
                            "USDT/USD" -> state.copy(usdtUsd = last)
                            else -> state
                        }
                    }
                    trySend(state)
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(IOException("live feed: ${t.javaClass.simpleName}")) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close(IOException("live feed closed")) }
        })
        awaitClose { ws.cancel() }
    }.retryWhen { e, attempt -> e is IOException && run { delay(minOf(30_000L, 2_000L shl attempt.toInt().coerceAtMost(4))); true } }
}
