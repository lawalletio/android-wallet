package io.lawallet.wallet.core.token

import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.math.BigInteger

/** The fee coins' USD prices, from CoinGecko's free simple-price API (no key). Networks it doesn't answer for are left out. */
suspend fun nativeUsd(http: OkHttpClient, base: String = "https://api.coingecko.com"): Map<TokenNetwork, Double> {
    val ids = TokenNetwork.entries.joinToString(",") { it.priceId }
    val body = http.json("$base/api/v3/simple/price?ids=$ids&vs_currencies=usd", null).jsonObject
    return TokenNetwork.entries.mapNotNull { n ->
        body[n.priceId]?.jsonObject?.get("usd")?.jsonPrimitive?.doubleOrNull?.takeIf { it > 0 }?.let { n to it }
    }.toMap()
}

/** [units] of the fee coin in sats, through its USD price and BTC's ([rates] are per BTC); null without either. */
fun TokenNetwork.nativeToSats(units: BigInteger, usd: Double?, rates: Map<String, Double>?): Double? {
    val btcUsd = rates?.get("USD")?.takeIf { it.isFinite() && it > 0 } ?: return null
    return usd?.let { nativeDouble(units) * it / btcUsd * 1e8 }
}
