package io.lawallet.wallet.core.token

import io.lawallet.wallet.core.ln.lenientJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON = "application/json".toMediaType()

/** POST (or GET when [body] is null) JSON to a node. Non-2xx and unparsable answers are [TokenException.Reason.RPC]; [NoAnswerException] unless the node (or its gateway) refused. */
internal suspend fun OkHttpClient.json(url: String, body: String?, headers: Map<String, String> = emptyMap()): JsonElement =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("accept", "application/json").apply {
            headers.forEach { (k, v) -> header(k, v) }
            if (body != null) post(body.toRequestBody(JSON))
        }.build()
        newCall(req).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) throw if (res.code >= 500) NoAnswerException("HTTP ${res.code}") else TokenException(TokenException.Reason.RPC, "HTTP ${res.code}")
            runCatching { lenientJson.parseToJsonElement(text) }.getOrElse { throw NoAnswerException("invalid JSON") }
        }
    }

/** Whether a broadcast that ended in [e] may still have been accepted: the node never said no. */
internal fun unanswered(e: Exception) = e is java.io.IOException || e is NoAnswerException || e is IllegalArgumentException // not the JSON it answers with

/** 32-byte big-endian word, as ABI arguments are. */
internal fun word(b: ByteArray): ByteArray = ByteArray(32 - b.size) + b
internal fun word(n: java.math.BigInteger): ByteArray = word(unsigned(n))
/** Minimal big-endian bytes (no sign byte); zero is empty. */
internal fun unsigned(n: java.math.BigInteger): ByteArray =
    if (n.signum() == 0) ByteArray(0) else n.toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }

/** ERC-20 / TRC-20 `transfer(address,uint256)` call data for a 20-byte recipient. */
internal fun transferData(to20: ByteArray, amount: Long): ByteArray =
    byteArrayOf(0xa9.toByte(), 0x05, 0x9c.toByte(), 0xbb.toByte()) + word(to20) + word(java.math.BigInteger.valueOf(amount))
