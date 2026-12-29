package io.lawallet.wallet.core.token

import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Ethereum-style addresses: 0x + 20 bytes, EIP-55 mixed-case checksum. */
object EvmAddress {
    fun fromPub(pub65: ByteArray): String = checksum(keccak256(pub65.copyOfRange(1, 65)).copyOfRange(12, 32).toHex())

    /** EIP-55 form of 40 hex chars (any case). */
    fun checksum(hex40: String): String {
        val lower = hex40.lowercase()
        val hash = keccak256(lower.toByteArray()).toHex()
        return "0x" + lower.mapIndexed { i, c -> if (c in 'a'..'f' && hash[i] >= '8') c.uppercaseChar() else c }.joinToString("")
    }

    /** The 20 bytes, or null. All-lower or all-upper is accepted unchecked; mixed case must match its checksum. */
    fun decode(s: String): ByteArray? {
        if (!s.startsWith("0x") || s.length != 42) return null
        val body = s.substring(2)
        if (body.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
        val mixed = body.any { it in 'a'..'f' } && body.any { it in 'A'..'F' }
        if (mixed && checksum(body) != s) return null
        return body.lowercase().hexToBytes()
    }
}

/** Recursive Length Prefix, just enough for typed transactions: byte strings and lists. */
object Rlp {
    fun bytes(b: ByteArray): ByteArray =
        if (b.size == 1 && (b[0].toInt() and 0xff) < 0x80) b else prefix(0x80, b.size) + b

    fun int(n: BigInteger): ByteArray = bytes(unsigned(n))
    fun int(n: Long): ByteArray = int(BigInteger.valueOf(n))

    fun list(vararg items: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { items.forEach { write(it) } }.toByteArray()
        return prefix(0xc0, body.size) + body
    }

    private fun prefix(offset: Int, len: Int): ByteArray =
        if (len < 56) byteArrayOf((offset + len).toByte())
        else unsigned(BigInteger.valueOf(len.toLong())).let { byteArrayOf((offset + 55 + it.size).toByte()) + it }
}

/** An EIP-1559 (type 2) contract call with no value: what an ERC-20 transfer is. */
data class Eip1559(val chainId: Long, val nonce: Long, val tip: BigInteger, val maxFee: BigInteger, val gas: Long, val to: ByteArray, val data: ByteArray, val value: BigInteger = BigInteger.ZERO) {
    private fun fields() = arrayOf(Rlp.int(chainId), Rlp.int(nonce), Rlp.int(tip), Rlp.int(maxFee), Rlp.int(gas), Rlp.bytes(to), Rlp.int(value), Rlp.bytes(data), Rlp.list())

    fun signingHash(): ByteArray = keccak256(byteArrayOf(2) + Rlp.list(*fields()))

    /** The signed raw transaction (0x02 ‖ rlp), ready for eth_sendRawTransaction. */
    fun sign(priv: ByteArray): ByteArray {
        val (sig, recid) = TokenKeys.sign(signingHash(), priv)
        val r = BigInteger(1, sig.copyOfRange(0, 32))
        val s = BigInteger(1, sig.copyOfRange(32, 64))
        return byteArrayOf(2) + Rlp.list(*fields(), Rlp.int(recid.toLong()), Rlp.int(r), Rlp.int(s))
    }
}

/** USDT on an EVM network over plain JSON-RPC (no indexer, no API key). */
class EvmChain(override val network: TokenNetwork, private val rpc: String, private val http: OkHttpClient) : TokenChain {
    private val token = EvmAddress.decode(network.contract)!!
    private var id = 0

    internal suspend fun call(method: String, vararg params: JsonElement): JsonElement {
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", ++id); put("method", method); put("params", JsonArray(params.toList()))
        }
        val res = http.json(rpc, body.toString()).jsonObject
        res["error"]?.takeIf { it !is JsonNull }?.let {
            val msg = (it as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            throw TokenException(if (msg?.contains("insufficient funds") == true) TokenException.Reason.NO_FEE else TokenException.Reason.RPC, msg)
        }
        return res["result"] ?: JsonNull
    }

    /** A contract's answer to [data], as of the last block that can't be undone. */
    suspend fun read(contract: String, data: ByteArray): ByteArray =
        call("eth_call", buildJsonObject { put("to", contract); put("data", "0x" + data.toHex()) }, JsonPrimitive("finalized")).jsonPrimitive.content.removePrefix("0x").hexToBytes()

    private fun JsonElement.big(): BigInteger = jsonPrimitive.content.let { BigInteger(it.removePrefix("0x").ifEmpty { "0" }, 16) }
    private fun hex(n: Long) = JsonPrimitive("0x" + n.toString(16))
    private fun hex(b: ByteArray) = JsonPrimitive("0x" + b.toHex())

    private fun callObj(from: String?, data: ByteArray) = buildJsonObject {
        if (from != null) put("from", from)
        put("to", network.contract); put("data", "0x" + data.toHex())
    }

    override suspend fun balances(address: String): Balances {
        val a = EvmAddress.decode(address) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        val usdt = call("eth_call", callObj(null, BALANCE_OF + word(a)), JsonPrimitive("latest")).big()
        val native = call("eth_getBalance", JsonPrimitive(address), JsonPrimitive("latest")).big()
        return Balances(usdt.toLong(), native)
    }

    private suspend fun prices(): Pair<BigInteger, BigInteger> {
        val base = call("eth_getBlockByNumber", JsonPrimitive("latest"), JsonPrimitive(false)).jsonObject["baseFeePerGas"]!!.big()
        val tip = runCatching { call("eth_maxPriorityFeePerGas").big() }.getOrDefault(MIN_TIP).max(MIN_TIP)
        return tip to base * BigInteger.valueOf(2) + tip
    }

    override suspend fun feeModel(address: String): FeeModel = prices().second.let { FeeModel(BigInteger.valueOf(TYPICAL_GAS) * it, price = it) }

    override suspend fun quote(from: String, to: String, amount: Long): Quote {
        val dest = EvmAddress.decode(to) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        if (to.equals(from, ignoreCase = true)) throw TokenException(TokenException.Reason.SELF)
        val bal = balances(from)
        if (bal.usdt < amount) throw TokenException(TokenException.Reason.NO_USDT)
        val estimate = runCatching { call("eth_estimateGas", callObj(from, transferData(dest, amount))).big().toLong() }.getOrDefault(TYPICAL_GAS)
        val gas = estimate + estimate / 5
        val (tip, maxFee) = prices()
        return Quote(from, to, amount, BigInteger.valueOf(gas) * maxFee, bal.native, gas = gas, maxFee = maxFee, tip = tip)
    }

    override suspend fun quoteNative(from: String, to: String, amount: BigInteger?): Quote {
        val dest = EvmAddress.decode(to) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        if (to.equals(from, ignoreCase = true)) throw TokenException(TokenException.Reason.SELF)
        val native = balances(from).native
        // A plain value transfer; a contract recipient may need more than 21k, which the estimate tells.
        val estimate = runCatching {
            call("eth_estimateGas", buildJsonObject { put("from", from); put("to", "0x" + dest.toHex()); put("value", "0x" + (amount ?: BigInteger.ONE).toString(16)) }).big().toLong()
        }.getOrDefault(NATIVE_GAS)
        val gas = if (estimate <= NATIVE_GAS) NATIVE_GAS else estimate + estimate / 5
        val (tip, maxFee) = prices()
        val fee = BigInteger.valueOf(gas) * maxFee
        val value = amount ?: (native - fee).max(BigInteger.ZERO)
        return Quote(from, to, 0, fee, native, gas = gas, maxFee = maxFee, tip = tip, value = value)
    }

    override suspend fun send(priv: ByteArray, quote: Quote): String {
        val nonce = call("eth_getTransactionCount", JsonPrimitive(quote.from), JsonPrimitive("pending")).big().toLong()
        val tx = if (quote.value != null) Eip1559(network.chainId, nonce, quote.tip, quote.maxFee, quote.gas, EvmAddress.decode(quote.to)!!, ByteArray(0), quote.value)
            else Eip1559(network.chainId, nonce, quote.tip, quote.maxFee, quote.gas, token, transferData(EvmAddress.decode(quote.to)!!, quote.amount))
        val raw = tx.sign(priv)
        val txid = "0x" + keccak256(raw).toHex()
        try { call("eth_sendRawTransaction", hex(raw)) } catch (e: Exception) {
            // Refused, but maybe for being there already (a resend after a dropped connection).
            if (!unanswered(e) && !runCatching { known(txid) }.getOrDefault(false)) throw e
        }
        return txid
    }

    private suspend fun known(txid: String) = call("eth_getTransactionByHash", JsonPrimitive(txid)) !is JsonNull

    /** Neither in a block nor waiting. Were it to land later after all, a new send has the same nonce: only one can. */
    override suspend fun lost(txid: String, sentAt: Long) = !known(txid)

    override suspend fun status(txid: String): Status {
        val r = call("eth_getTransactionReceipt", JsonPrimitive(txid)).takeIf { it !is JsonNull }?.jsonObject ?: return Status(TxState.PENDING)
        val fee = r["gasUsed"]!!.big() * (r["effectiveGasPrice"]?.big() ?: BigInteger.ZERO)
        return Status(if (r["status"]?.big() == BigInteger.ONE) TxState.CONFIRMED else TxState.FAILED, fee)
    }

    /**
     * Transfer logs to and from [address], [since] (a block) to the tip, in [CHUNK]-block windows.
     * ponytail: plain RPC has no indexed history, so an imported wallet shows transfers from import on and a long
     * offline gap skips to the last [MAX_SPAN] blocks (balances are always right). An explorer API lifts both.
     */
    override suspend fun history(address: String, since: Long?): History {
        val a = EvmAddress.decode(address) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        val tip = call("eth_blockNumber").big().toLong()
        val from = (since ?: tip).coerceAtLeast(tip - MAX_SPAN)
        if (from > tip) return History(emptyList(), since)
        val me = hex(word(a))
        val logs = mutableListOf<JsonObject>()
        var start = from
        while (start <= tip) {
            val end = minOf(start + CHUNK - 1, tip)
            for (topics in listOf(listOf(TRANSFER, me), listOf(TRANSFER, JsonNull, me))) {
                val filter = buildJsonObject {
                    put("address", network.contract); put("fromBlock", hex(start)); put("toBlock", hex(end))
                    put("topics", JsonArray(topics))
                }
                call("eth_getLogs", filter).jsonArray.mapTo(logs) { it.jsonObject }
            }
            start = end + 1
        }
        val times = logs.map { it["blockNumber"]!!.jsonPrimitive.content }.distinct().associateWith { block ->
            call("eth_getBlockByNumber", JsonPrimitive(block), JsonPrimitive(false)).jsonObject["timestamp"]!!.big().toLong() * 1000
        }
        val txs = logs.distinctBy { it["transactionHash"]!!.jsonPrimitive.content + it["logIndex"]?.jsonPrimitive?.content }.map { log ->
            val t = log["topics"]!!.jsonArray.map { it.jsonPrimitive.content }
            val src = t[1].takeLast(40)
            val dst = t[2].takeLast(40)
            val value = log["data"]!!.big().toLong()
            val out = src.equals(a.toHex(), ignoreCase = true)
            TokenTx(
                txid = log["transactionHash"]!!.jsonPrimitive.content,
                amount = if (out) -value else value,
                counterpart = EvmAddress.checksum(if (out) dst else src),
                time = times.getValue(log["blockNumber"]!!.jsonPrimitive.content),
            )
        }
        return History(txs, tip + 1)
    }

    companion object {
        private val BALANCE_OF = byteArrayOf(0x70, 0xa0.toByte(), 0x82.toByte(), 0x31)
        private val TRANSFER = JsonPrimitive("0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef")
        /** A USDT transfer on Polygon uses 35–60k gas; "transfers left" counts this many. */
        const val TYPICAL_GAS = 65_000L
        /** A plain POL transfer to an ordinary account. */
        const val NATIVE_GAS = 21_000L
        /** Polygon's validators skip tips under 25 gwei; 30 lands promptly. */
        private val MIN_TIP = BigInteger.valueOf(30_000_000_000L)
        const val CHUNK = 2_000L
        const val MAX_SPAN = 50_000L
    }
}
