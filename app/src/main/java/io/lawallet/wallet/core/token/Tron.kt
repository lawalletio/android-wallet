package io.lawallet.wallet.core.token

import io.lawallet.wallet.core.btc.Base58
import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.sha256
import io.lawallet.wallet.core.nostr.toHex
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Tron addresses: Base58Check of 0x41 ‖ the last 20 bytes of keccak(pubkey), like Ethereum's with a prefix. */
object TronAddress {
    fun fromPub(pub65: ByteArray): String = Base58.encodeCheck(byteArrayOf(0x41) + keccak256(pub65.copyOfRange(1, 65)).copyOfRange(12, 32))

    /** The 21 bytes (0x41 ‖ 20), or null. */
    fun decode(s: String): ByteArray? = Base58.decodeCheck(s.trim())?.takeIf { it.size == 21 && it[0] == 0x41.toByte() }
}

/** Just enough protobuf to write a Tron transaction. Fields must go in field-number order (txID hashes the bytes). */
internal class Pb {
    private val out = ByteArrayOutputStream()
    private fun varint(v: Long) {
        var x = v
        while (x and 0x7FL.inv() != 0L) { out.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        out.write(x.toInt())
    }
    fun int(field: Int, v: Long) = apply { if (v != 0L) { varint((field shl 3).toLong()); varint(v) } }
    fun bytes(field: Int, b: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(b.size.toLong()); out.write(b) }
    fun msg(field: Int, m: Pb) = bytes(field, m.bytes())
    fun bytes(): ByteArray = out.toByteArray()
}

/** A TRC-20 transfer as Tron's `Transaction.raw` (one TriggerSmartContract), built here so the node can't alter it. */
internal object TronTx {
    private const val TRANSFER_CONTRACT = 1L
    private const val TRIGGER_SMART_CONTRACT = 31L

    /** [blockNum]/[blockId]: a recent block the transaction refers to (TaPoS); it expires [expiration] ms since epoch. */
    fun raw(owner: ByteArray, contract: ByteArray, data: ByteArray, blockNum: Long, blockId: ByteArray, expiration: Long, timestamp: Long, feeLimit: Long): ByteArray =
        raw(TRIGGER_SMART_CONTRACT, "TriggerSmartContract", Pb().bytes(1, owner).bytes(2, contract).bytes(4, data), blockNum, blockId, expiration, timestamp, feeLimit)

    /** A plain TRX transfer (TransferContract) of [sun] from [owner] to [to]. */
    fun rawTransfer(owner: ByteArray, to: ByteArray, sun: Long, blockNum: Long, blockId: ByteArray, expiration: Long, timestamp: Long): ByteArray =
        raw(TRANSFER_CONTRACT, "TransferContract", Pb().bytes(1, owner).bytes(2, to).int(3, sun), blockNum, blockId, expiration, timestamp, 0)

    private fun raw(type: Long, name: String, payload: Pb, blockNum: Long, blockId: ByteArray, expiration: Long, timestamp: Long, feeLimit: Long): ByteArray {
        val any = Pb().bytes(1, "type.googleapis.com/protocol.$name".toByteArray()).msg(2, payload)
        val c = Pb().int(1, type).msg(2, any)
        val num = BigInteger.valueOf(blockNum).toByteArray().let { ByteArray(8 - minOf(8, it.size)) + it.takeLast(8) }
        return Pb()
            .bytes(1, num.copyOfRange(6, 8))
            .bytes(4, blockId.copyOfRange(8, 16))
            .int(8, expiration)
            .msg(11, c)
            .int(14, timestamp)
            .int(18, feeLimit)
            .bytes()
    }

    fun txid(raw: ByteArray): String = sha256(raw).toHex()

    /** The signed `Transaction` (raw_data, one 65-byte signature r ‖ s ‖ 27+recid). */
    fun signed(raw: ByteArray, priv: ByteArray): ByteArray {
        val (sig, recid) = TokenKeys.sign(sha256(raw), priv)
        return Pb().bytes(1, raw).bytes(2, sig + byteArrayOf((27 + recid).toByte())).bytes()
    }
}

/** USDT on Tron over TronGrid's HTTP API (any java-tron full node with the /wallet API, plus /v1 for history). */
class TronChain(override val network: TokenNetwork, rpc: String, private val apiKey: String?, private val http: OkHttpClient) : TokenChain {
    private val base = rpc.trimEnd('/')
    private val headers get() = apiKey?.takeIf { it.isNotBlank() }?.let { mapOf("TRON-PRO-API-KEY" to it) }.orEmpty()
    /** The network's fees and when they were read: votes change them, so they're kept an hour. */
    @Volatile private var params: Pair<Long, Map<String, Long>>? = null

    private suspend fun post(path: String, body: JsonObject): JsonObject =
        http.json("$base$path", body.toString(), headers).jsonObject.also { o ->
            o["Error"]?.jsonPrimitive?.contentOrNull?.let { throw TokenException(TokenException.Reason.RPC, it) }
        }

    private suspend fun constant(owner: String, selector: String, parameter: ByteArray): JsonObject = post("/wallet/triggerconstantcontract", buildJsonObject {
        put("owner_address", owner); put("contract_address", network.contract)
        put("function_selector", selector); put("parameter", parameter.toHex()); put("visible", true)
    })

    override suspend fun balances(address: String): Balances {
        val a = TronAddress.decode(address) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        val account = post("/wallet/getaccount", buildJsonObject { put("address", address); put("visible", true) })
        val usdt = constant(address, "balanceOf(address)", word(a.copyOfRange(1, 21)))["constant_result"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
        return Balances(usdt?.takeIf { it.isNotEmpty() }?.let { BigInteger(it, 16).toLong() } ?: 0L, BigInteger.valueOf(account["balance"]?.jsonPrimitive?.longOrNull ?: 0L))
    }

    private suspend fun chainParams(): Map<String, Long> = params?.takeIf { System.currentTimeMillis() - it.first < PARAMS_MS }?.second ?: http.json("$base/wallet/getchainparameters", null, headers).jsonObject["chainParameter"]!!.jsonArray
        .associate { it.jsonObject["key"]!!.jsonPrimitive.content to (it.jsonObject["value"]?.jsonPrimitive?.longOrNull ?: 0L) }.also { params = System.currentTimeMillis() to it }

    /** Energy this account has from staking, and bandwidth left today (free plus staked). */
    private suspend fun resources(address: String): Pair<Long, Long> {
        val r = post("/wallet/getaccountresource", buildJsonObject { put("address", address); put("visible", true) })
        fun n(k: String) = r[k]?.jsonPrimitive?.longOrNull ?: 0L
        return (n("EnergyLimit") - n("EnergyUsed")).coerceAtLeast(0) to
            ((n("freeNetLimit") - n("freeNetUsed")) + (n("NetLimit") - n("NetUsed"))).coerceAtLeast(0)
    }

    /** sun for [energy] (less what staking covers) plus bandwidth, burned only when today's bandwidth ran out. */
    private suspend fun cost(energy: Long, address: String): Pair<BigInteger, Long> {
        val p = chainParams()
        val (energyLeft, bandwidth) = resources(address)
        val burn = (energy - energyLeft).coerceAtLeast(0) * (p["getEnergyFee"] ?: 100)
        val net = if (bandwidth >= TX_BYTES) 0 else TX_BYTES * (p["getTransactionFee"] ?: 1000)
        return BigInteger.valueOf(burn + net) to burn
    }

    override suspend fun feeModel(address: String): FeeModel {
        val p = chainParams()
        val (energyLeft, _) = resources(address)
        // ponytail: assumes no free bandwidth (it's ~1–2 transfers a day) and the common 65k-energy transfer;
        // sending to an address that never held USDT costs about twice that, which the send quote tells exactly.
        val energyFee = p["getEnergyFee"] ?: 100
        val per = TYPICAL_ENERGY * energyFee + TX_BYTES * (p["getTransactionFee"] ?: 1000)
        return FeeModel(BigInteger.valueOf(per), free = (energyLeft / TYPICAL_ENERGY).toInt(), price = BigInteger.valueOf(energyFee))
    }

    override suspend fun quote(from: String, to: String, amount: Long): Quote {
        val dest = TronAddress.decode(to) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        if (to == from) throw TokenException(TokenException.Reason.SELF)
        val bal = balances(from)
        if (bal.usdt < amount) throw TokenException(TokenException.Reason.NO_USDT)
        val sim = constant(from, "transfer(address,uint256)", word(dest.copyOfRange(1, 21)) + word(BigInteger.valueOf(amount)))
        val energy = (sim["energy_used"]?.jsonPrimitive?.longOrNull ?: 0L).takeIf { it > 0 } ?: NEW_HOLDER_ENERGY
        val (fee, burn) = cost(energy, from)
        // fee_limit caps the energy burn: headroom for the contract's dynamic energy changing before it lands.
        val limit = (burn * 3 / 2 + 1_000_000).coerceAtMost(MAX_FEE_LIMIT)
        return Quote(from, to, amount, fee, bal.native, limit = limit)
    }

    override suspend fun quoteNative(from: String, to: String, amount: BigInteger?): Quote {
        TronAddress.decode(to) ?: throw TokenException(TokenException.Reason.BAD_ADDRESS)
        if (to == from) throw TokenException(TokenException.Reason.SELF)
        val native = balances(from).native
        val p = chainParams()
        val (_, bandwidth) = resources(from)
        // A new account costs its activation instead of bandwidth; otherwise bandwidth burns only once today's is gone.
        val fresh = post("/wallet/getaccount", buildJsonObject { put("address", to); put("visible", true) })["address"] == null
        val fee = when {
            fresh -> (p["getCreateNewAccountFeeInSystemContract"] ?: 1_000_000) + (p["getCreateAccountFee"] ?: 100_000)
            bandwidth >= TRX_TX_BYTES -> 0
            else -> TRX_TX_BYTES * (p["getTransactionFee"] ?: 1000)
        }.let(BigInteger::valueOf)
        return Quote(from, to, 0, fee, native, value = amount ?: (native - fee).max(BigInteger.ZERO))
    }

    override suspend fun send(priv: ByteArray, quote: Quote): String {
        val block = http.json("$base/wallet/getnowblock", "{}", headers).jsonObject
        val header = block["block_header"]!!.jsonObject["raw_data"]!!.jsonObject
        val now = System.currentTimeMillis()
        val blockNum = header["number"]!!.jsonPrimitive.longOrNull ?: 0L
        val blockId = block["blockID"]!!.jsonPrimitive.content.hexToBytes()
        val expiration = (header["timestamp"]?.jsonPrimitive?.longOrNull ?: now) + EXPIRY_MS
        val raw = if (quote.value != null) TronTx.rawTransfer(TronAddress.decode(quote.from)!!, TronAddress.decode(quote.to)!!, quote.value.toLong(), blockNum, blockId, expiration, now)
        else TronTx.raw(
            owner = TronAddress.decode(quote.from)!!, contract = TronAddress.decode(network.contract)!!,
            data = transferData(TronAddress.decode(quote.to)!!.copyOfRange(1, 21), quote.amount),
            blockNum = blockNum, blockId = blockId, expiration = expiration, timestamp = now, feeLimit = quote.limit,
        )
        val txid = TronTx.txid(raw)
        val res = try { post("/wallet/broadcasthex", buildJsonObject { put("transaction", TronTx.signed(raw, priv).toHex()) }) } catch (e: Exception) {
            if (unanswered(e)) return txid
            throw e
        }
        val code = res["code"]?.jsonPrimitive?.contentOrNull
        // No code, or "other error", says nothing about whether it was taken; a duplicate says it was.
        if (res["result"]?.jsonPrimitive?.contentOrNull != "true" && code !in setOf(null, "DUP_TRANSACTION_ERROR", "OTHER_ERROR")) {
            val msg = res["message"]?.jsonPrimitive?.contentOrNull?.let { m -> runCatching { String(m.hexToBytes()) }.getOrDefault(m) }
            throw TokenException(if (code == "CONTRACT_VALIDATE_ERROR") TokenException.Reason.NO_FEE else TokenException.Reason.REJECTED, msg)
        }
        return txid
    }

    /** It expired ([EXPIRY_MS]): the node is past that point, and it's still in no block. */
    override suspend fun lost(txid: String, sentAt: Long): Boolean {
        val head = http.json("$base/wallet/getnowblock", "{}", headers).jsonObject["block_header"]?.jsonObject?.get("raw_data")?.jsonObject?.get("timestamp")?.jsonPrimitive?.longOrNull
        return head != null && head > sentAt + LOST_MS && status(txid).state == TxState.PENDING
    }

    override suspend fun status(txid: String): Status {
        val info = post("/wallet/gettransactioninfobyid", buildJsonObject { put("value", txid) })
        if (info["blockNumber"] == null) return Status(TxState.PENDING)
        val fee = BigInteger.valueOf(info["fee"]?.jsonPrimitive?.longOrNull ?: 0L)
        val result = info["receipt"]?.jsonObject?.get("result")?.jsonPrimitive?.contentOrNull
        return Status(if (result == null || result == "SUCCESS") TxState.CONFIRMED else TxState.FAILED, fee)
    }

    /** TronGrid indexes TRC-20 transfers, so this is always the latest [PAGE] (imports get their history too). */
    override suspend fun history(address: String, since: Long?): History {
        val url = "$base/v1/accounts/$address/transactions/trc20".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE.toString()).addQueryParameter("contract_address", network.contract).build()
        val data = http.json(url.toString(), null, headers).jsonObject["data"]?.jsonArray.orEmpty()
        val txs = data.map { it.jsonObject }.filter { it["type"]?.jsonPrimitive?.contentOrNull in setOf(null, "Transfer") }.map { t ->
            val out = t["from"]!!.jsonPrimitive.content == address
            val value = t["value"]!!.jsonPrimitive.content.toBigInteger().toLong()
            TokenTx(
                txid = t["transaction_id"]!!.jsonPrimitive.content,
                amount = if (out) -value else value,
                counterpart = t[if (out) "to" else "from"]!!.jsonPrimitive.content,
                time = t["block_timestamp"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis(),
            )
        }
        return History(txs + trxIn(address), null)
    }

    override val indexesNative get() = true

    /** TRX sent to [address] (fee top-ups): plain TransferContracts that succeeded. */
    private suspend fun trxIn(address: String): List<TokenTx> {
        val url = "$base/v1/accounts/$address/transactions".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE.toString()).addQueryParameter("only_to", "true").addQueryParameter("only_confirmed", "true").build()
        val data = http.json(url.toString(), null, headers).jsonObject["data"]?.jsonArray.orEmpty()
        return data.mapNotNull { el ->
            val t = el.jsonObject
            val c = t["raw_data"]?.jsonObject?.get("contract")?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
            if (c["type"]?.jsonPrimitive?.contentOrNull != "TransferContract") return@mapNotNull null
            if (t["ret"]?.jsonArray?.firstOrNull()?.jsonObject?.get("contractRet")?.jsonPrimitive?.contentOrNull.let { it != null && it != "SUCCESS" }) return@mapNotNull null
            val v = c["parameter"]?.jsonObject?.get("value")?.jsonObject ?: return@mapNotNull null
            fun addr(k: String) = v[k]?.jsonPrimitive?.contentOrNull?.let { h -> runCatching { Base58.encodeCheck(h.hexToBytes()) }.getOrNull() }
            if (addr("to_address") != address) return@mapNotNull null
            TokenTx(
                txid = t["txID"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                amount = 0, counterpart = addr("owner_address").orEmpty(),
                time = t["block_timestamp"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis(),
                native = v["amount"]?.jsonPrimitive?.longOrNull?.toString() ?: return@mapNotNull null,
            )
        }
    }

    companion object {
        /** A transfer to an address that already holds USDT. */
        const val TYPICAL_ENERGY = 65_000L
        /** A transfer to one that never did (a new storage slot), used when the node's simulation says nothing. */
        const val NEW_HOLDER_ENERGY = 131_000L
        /** A signed TRC-20 transfer is ~345 bytes of bandwidth. */
        const val TX_BYTES = 350L
        /** A signed TRX transfer is ~270 bytes. */
        const val TRX_TX_BYTES = 270L
        const val MAX_FEE_LIMIT = 150_000_000L
        const val EXPIRY_MS = 60_000L
        const val PAGE = 50
        const val PARAMS_MS = 60 * 60_000L
    }
}

