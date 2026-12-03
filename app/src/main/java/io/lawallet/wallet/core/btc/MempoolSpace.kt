package io.lawallet.wallet.core.btc

import io.lawallet.wallet.core.ln.lenientJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** mempool.space's precise (decimal) fee estimates, sat/vB. */
@Serializable
data class PreciseFees(val fastestFee: Double, val halfHourFee: Double, val hourFee: Double, val economyFee: Double, val minimumFee: Double)

/** The fee market as mempool.space sees it: estimates, what's waiting (transactions, vbytes), the tip. */
data class FeeMarket(val fees: PreciseFees, val count: Long?, val vsize: Long?, val tip: Int?) {
    val level get() = FeeLevel.of(fees.fastestFee)
}

/** Home's fee market reading, by the next-block rate. */
enum class FeeLevel {
    LOW, MEDIUM, HIGH, ULTRA;

    /** Under 6 sat/vB low, 6–14 mid, 15–40 high, over 40 ultra. */
    companion object { fun of(satVb: Double) = when { satVb < 6 -> LOW; satVb < 15 -> MEDIUM; satVb <= 40 -> HIGH; else -> ULTRA } }
}

/** mempool.space's REST API at [Chain.explorer] (mainnet or signet). */
object MempoolSpace {
    /** Fees are required; the mempool's size and the tip are extras that may fail on their own. [explorer]: [Chain.explorer]. */
    suspend fun market(http: OkHttpClient, explorer: String): FeeMarket = coroutineScope {
        val base = "$explorer/api"
        val mempool = async { runCatching { lenientJson.parseToJsonElement(get(http, "$base/mempool")).jsonObject }.getOrNull() }
        val tip = async { runCatching { get(http, "$base/blocks/tip/height").trim().toInt() }.getOrNull() }
        val fees = lenientJson.decodeFromString(PreciseFees.serializer(), get(http, "$base/v1/fees/precise"))
        val m = mempool.await()
        FeeMarket(fees, m?.get("count")?.jsonPrimitive?.longOrNull, m?.get("vsize")?.jsonPrimitive?.longOrNull, tip.await())
    }

    private suspend fun get(http: OkHttpClient, url: String): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("mempool.space returned ${res.code}")
            res.body.string()
        }
    }
}
