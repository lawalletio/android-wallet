package io.lawallet.wallet.core.convert

import kotlinx.serialization.json.JsonArray
import io.lawallet.wallet.core.convert.ConvertException.Reason
import io.lawallet.wallet.core.ln.lenientJson
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigDecimal
import java.math.RoundingMode

/** What every provider's client needs: JSON over HTTP, and answers read without trusting them. */
internal class ProviderApi(private val http: OkHttpClient, private val base: String, private val headers: Map<String, String> = emptyMap()) {
    /** GET, or POST with [body]. [refused] says what a refusal means here, from its JSON where it has any. A list answers with its first. [text]: a good answer isn't an object, and doesn't matter. */
    suspend fun call(path: String, body: JsonObject? = null, text: Boolean = false, refused: (JsonObject?) -> ConvertException = { ConvertException(Reason.UNAVAILABLE) }): JsonObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(base + path).header("accept", "application/json").apply { headers.forEach { (k, v) -> header(k, v) }; if (body != null) post(body.toString().toRequestBody(JSON)) }.build()
            http.newCall(request).execute().use { res ->
                val raw = res.body.string()
                val answer = runCatching { lenientJson.parseToJsonElement(raw).let { if (it is JsonArray) it.first() else it }.jsonObject }.getOrNull()
                if (!res.isSuccessful) throw refused(answer)
                answer ?: if (text) JsonObject(emptyMap()) else throw ConvertException(Reason.UNAVAILABLE)
            }
        }

    private companion object { val JSON = "application/json".toMediaType() }
}

/** Reads a provider's answer: anything not as documented is [reason], never a crash and never a guess. */
internal fun <T> reading(reason: Reason, block: () -> T): T =
    try { block() } catch (e: RuntimeException) { throw e as? ConvertException ?: ConvertException(reason) }

internal fun JsonObject.opt(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.str(key: String) = opt(key) ?: throw IllegalArgumentException(key)
internal fun JsonObject.obj(key: String) = this[key] as? JsonObject ?: throw IllegalArgumentException(key)

/** [units] of this rail as the decimal amount providers write ("0.0002"). */
internal fun Rail.decimal(units: Long): BigDecimal = BigDecimal.valueOf(units, decimals).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }

/** This rail's units of a decimal amount: exact, unless [mode] says which way a fraction of a unit goes. */
internal fun Rail.units(amount: String, mode: RoundingMode = RoundingMode.UNNECESSARY): Long {
    require(AMOUNT.matches(amount))
    return BigDecimal(amount).movePointRight(decimals).setScale(0, mode).longValueExact()
}

/** [address] as somewhere this rail can pay: its shape only, the wallet that pays checks the rest. */
internal fun Rail.deposit(address: String): String = address.also { require((if (kind == Rail.Kind.LIGHTNING) INVOICE else ADDRESS).matches(it)) }

/** A well-formed address of nobody the app knows, for prices that must name one before there is an order. */
internal val Rail.anyAddress get() = when {
    kind == Rail.Kind.ONCHAIN -> "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    network == TokenNetwork.TRON -> "TLa2f6VPqDgRE67v1736s7bJ8Ray5wYjU7"
    else -> "0x52908400098527886E0F7030069857D2E4169EE7"
}

/** A price that isn't tied to its order may move this much between the two before the user is asked again: half a percent. */
internal fun moved(quoted: Long, now: Long) = now < quoted - quoted / 200

private val AMOUNT = Regex("[0-9]{1,18}(\\.[0-9]{1,20})?([eE][+-]?[0-9]{1,2})?")
private val ADDRESS = Regex("[A-Za-z0-9]{14,90}")
private val INVOICE = Regex("[lL][nN][A-Za-z0-9]{20,4000}")
internal val HASH = Regex("[A-Za-z0-9]{1,128}")
