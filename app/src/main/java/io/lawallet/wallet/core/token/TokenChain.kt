package io.lawallet.wallet.core.token

import kotlinx.serialization.Serializable
import java.math.BigInteger

/** What a USDT network does for a wallet. One implementation per [Family]; everything above it is network-agnostic. */
interface TokenChain {
    val network: TokenNetwork
    fun address(priv: ByteArray): String
    fun isAddress(s: String): Boolean
    suspend fun balances(address: String): Balances
    /** What one ordinary USDT transfer from [address] costs now, for "≈ N transfers left". */
    suspend fun feeModel(address: String): FeeModel
    /** The fee of this exact transfer. [native] is the sender's fee balance, so [Quote.enough] can be told. */
    suspend fun quote(from: String, to: String, amount: Long): Quote
    /** Builds and signs [quote] here (never trusting the node with the recipient or amount); returns the txid. */
    suspend fun send(priv: ByteArray, quote: Quote): String
    suspend fun status(txid: String): Status
    /** USDT transfers in and out of [address]. [since]: the cursor a previous call returned (null: from now). */
    suspend fun history(address: String, since: Long?): History
}

data class Balances(val usdt: Long, val native: BigInteger)

/**
 * The cost of one typical transfer in native units, and how many transfers resources already paid for
 * (Tron staked energy) cover for free.
 */
data class FeeModel(val perTransfer: BigInteger, val free: Int = 0) {
    fun transfersLeft(native: BigInteger): Int {
        if (perTransfer.signum() <= 0) return MANY
        val paid = native.max(BigInteger.ZERO) / perTransfer
        return (paid.min(BigInteger.valueOf(MANY.toLong())).toInt() + free).coerceAtMost(MANY)
    }

    companion object { const val MANY = 999 }
}

/**
 * One transfer, priced. [fee]: the most it can cost in native units (what the balance must cover). [gas], [maxFee],
 * [tip]: EVM gas terms; [limit]: Tron's fee_limit (the most energy it may burn).
 */
data class Quote(
    val from: String,
    val to: String,
    val amount: Long,
    val fee: BigInteger,
    val native: BigInteger,
    val gas: Long = 0,
    val maxFee: BigInteger = BigInteger.ZERO,
    val tip: BigInteger = BigInteger.ZERO,
    val limit: Long = 0,
) {
    val enough get() = native >= fee
    /** What the fee balance must still get for this transfer to go. */
    val missing: BigInteger get() = (fee - native).max(BigInteger.ZERO)
}

enum class TxState { PENDING, CONFIRMED, FAILED }

/** [fee]: what was paid, in native units (a failed Tron transfer still burns it). */
data class Status(val state: TxState, val fee: BigInteger? = null)

/** A USDT transfer. [amount] is signed micro-USDT: positive in, negative out. [fee] in native units (as a string). */
@Serializable
data class TokenTx(
    val txid: String,
    val amount: Long,
    val counterpart: String,
    val time: Long,
    val state: TxState = TxState.CONFIRMED,
    val fee: String? = null,
) {
    val incoming get() = amount > 0
}

/** [next]: the cursor for the following call. */
data class History(val txs: List<TokenTx>, val next: Long?)

class TokenException(val reason: Reason, message: String? = null) : Exception(message ?: reason.name) {
    enum class Reason { RPC, NO_USDT, NO_FEE, BAD_ADDRESS, SELF, REJECTED }
}

/** The [TokenChain] for this network at [rpc] ([apiKey]: Tron's optional TronGrid key). */
fun TokenNetwork.chain(rpc: String, apiKey: String?, http: okhttp3.OkHttpClient): TokenChain = when (family) {
    Family.TRON -> TronChain(this, rpc, apiKey, http)
    Family.EVM -> EvmChain(this, rpc, http)
}
