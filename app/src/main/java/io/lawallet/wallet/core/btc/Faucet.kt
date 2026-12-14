package io.lawallet.wallet.core.btc

import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.nostr.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * SHRINCSnet's faucet (faucet.shrincsnet.com, see shrincsnet.com/llms-full.txt): a challenge, a proof of work on it, a
 * claim. Rate-limited per IP (one claim per 15 minutes, a daily cap): its refusal comes back as [Refused].
 */
object Faucet {
    const val URL = "https://faucet.shrincsnet.com"
    const val SATS = 1_000_000L

    /** The faucet said no: its own words (a cooldown, a cap, a bad address). */
    class Refused(message: String) : IOException(message)

    /** Sends [sats] to [address]; the claim's txid. */
    suspend fun claim(http: OkHttpClient, address: String, sats: Long = SATS): String {
        val challenge = call(http, Request.Builder().url("$URL/api/challenge").build())
        val c = challenge["challenge"]!!.jsonPrimitive.content
        val nonce = withContext(Dispatchers.Default) { solve(c, challenge["bits"]!!.jsonPrimitive.int) }
        val body = JsonObject(mapOf("address" to JsonPrimitive(address), "sats" to JsonPrimitive(sats), "challenge" to JsonPrimitive(c), "nonce" to JsonPrimitive(nonce)))
        val res = call(http, Request.Builder().url("$URL/api/claim").post(body.toString().toRequestBody("application/json".toMediaType())).build())
        return res["txid"]!!.jsonPrimitive.content
    }

    /** The first counter `n` whose `sha256("<challenge>:<n>")` starts with [bits] zero bits. */
    internal suspend fun solve(challenge: String, bits: Int): String {
        var n = 0L
        while (true) {
            if (n % 65_536 == 0L) coroutineContext.ensureActive()
            if (leadingZeroBits(sha256("$challenge:$n".toByteArray())) >= bits) return n.toString()
            n++
        }
    }

    internal fun leadingZeroBits(h: ByteArray): Int {
        for (i in h.indices) { val b = h[i].toInt() and 0xff; if (b != 0) return i * 8 + Integer.numberOfLeadingZeros(b) - 24 }
        return h.size * 8
    }

    private suspend fun call(http: OkHttpClient, req: Request): JsonObject = withContext(Dispatchers.IO) {
        http.newCall(req).execute().use { res ->
            val json = runCatching { lenientJson.parseToJsonElement(res.body.string()).jsonObject }.getOrNull()
            json?.get("error")?.jsonPrimitive?.content?.let { throw Refused(it) }
            if (!res.isSuccessful || json == null) throw IOException("faucet returned ${res.code}")
            json
        }
    }
}
