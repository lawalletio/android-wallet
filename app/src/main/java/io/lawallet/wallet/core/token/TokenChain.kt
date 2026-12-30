package io.lawallet.wallet.core.token

import kotlinx.serialization.Serializable
import java.math.BigInteger

/** What a USDT network does for a wallet. One implementation per [Family]; everything above it is network-agnostic. */
interface TokenChain {
    val network: TokenNetwork
    suspend fun balances(address: String): Balances
    /** What one ordinary USDT transfer from [address] costs now, for "≈ N transfers left". */
    suspend fun feeModel(address: String): FeeModel
    /** The fee of this exact transfer. [native] is the sender's fee balance, so [Quote.enough] can be told. */
    suspend fun quote(from: String, to: String, amount: Long): Quote
    /** Withdrawing the fee coin itself: [amount] in native units, or null for all of it less the fee. Sent by [send]. */
    suspend fun quoteNative(from: String, to: String, amount: BigInteger?): Quote
    /**
     * Builds and signs [quote] here (never trusting the node with the recipient or amount); returns the txid. Throws
     * only when nothing was sent: a broadcast without a clear answer may have been accepted, and [status] tells.
     */
    suspend fun send(priv: ByteArray, quote: Quote): String
    suspend fun status(txid: String): Status
    /** Whether a transaction sent at [sentAt], over [LOST_MS] ago and still pending, was never taken and won't be. */
    suspend fun lost(txid: String, sentAt: Long): Boolean = false
    /** USDT transfers in and out of [address]. [since]: the cursor a previous call returned (null: from now). */
    suspend fun history(address: String, since: Long?): History
    /** Whether [history] also lists fee-coin top-ups ([TokenTx.native]); if not, they're inferred from balance rises. */
    val indexesNative: Boolean get() = false
}

/** How long a transaction the network doesn't show may take before it can be [TokenChain.lost]. */
const val LOST_MS = 5 * 60_000L

data class Balances(val usdt: Long, val native: BigInteger)

/**
 * The cost of one typical transfer in native units, and how many transfers resources already paid for
 * (Tron staked energy) cover for free. [price]: the network's going rate, in native base units per unit of work
 * (Tron: sun per energy; EVM: wei per gas), zero when unknown.
 */
data class FeeModel(val perTransfer: BigInteger, val free: Int = 0, val price: BigInteger = BigInteger.ZERO) {
    fun transfersLeft(native: BigInteger): Int {
        if (perTransfer.signum() <= 0) return MANY
        val paid = native.max(BigInteger.ZERO) / perTransfer
        return (paid.min(BigInteger.valueOf(MANY.toLong())).toInt() + free).coerceAtMost(MANY)
    }

    companion object { const val MANY = 999 }
}

/** The fee meter's four steps, by transfers left: none, 1–4, 5–16, more. */
enum class GasLevel(val bars: Int) {
    EMPTY(0), LOW(1), MEDIUM(2), HIGH(3);

    companion object {
        fun of(left: Int): GasLevel = when {
            left <= 0 -> EMPTY
            left < 5 -> LOW
            left <= 16 -> MEDIUM
            else -> HIGH
        }
    }
}

/** What [txs] paid in fees, in native units, and how many transfers that was (only those whose fee we know). */
fun feesPaid(txs: List<TokenTx>): Pair<BigInteger, Int> = txs
    .filter { !it.incoming && it.native == null && it.state != TxState.PENDING }
    .mapNotNull { it.fee?.toBigIntegerOrNull() }
    .let { fees -> fees.fold(BigInteger.ZERO, BigInteger::add) to fees.size }

/**
 * One transfer, priced. [fee]: the most it can cost in native units (what the balance must cover). [gas], [maxFee],
 * [tip]: EVM gas terms; [limit]: Tron's fee_limit (the most energy it may burn). [value]: set for a fee-coin withdrawal
 * (native units, [amount] then 0).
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
    val value: BigInteger? = null,
) {
    private val needs get() = fee + (value ?: BigInteger.ZERO)
    val enough get() = native >= needs
    /** What the fee balance must still get for this transfer to go. */
    val missing: BigInteger get() = (needs - native).max(BigInteger.ZERO)
}

enum class TxState { PENDING, CONFIRMED, FAILED }

/** [fee]: what was paid, in native units (a failed Tron transfer still burns it). */
data class Status(val state: TxState, val fee: BigInteger? = null)

/**
 * A USDT transfer. [amount] is signed micro-USDT: positive in, negative out. [fee] in native units (as a string).
 * [native]: set instead for the fee coin itself (TRX/POL, signed native units): a top-up in, a withdrawal out;
 * [amount] is then 0. A failed transaction without a [fee] never reached the network.
 */
@Serializable
data class TokenTx(
    val txid: String,
    val amount: Long,
    val counterpart: String,
    val time: Long,
    val state: TxState = TxState.CONFIRMED,
    val fee: String? = null,
    val native: String? = null,
) {
    val topUp get() = native != null && !native.startsWith("-")
    val incoming get() = amount > 0 || topUp
    /** A top-up seen only as a balance rise (no indexed history on the network): no txid to show or look up. */
    val inferred get() = txid.startsWith(INFERRED)
    /** Handed to a service that sends it for free, which hasn't told its transaction: [txid] is only ours until it shows up. */
    val handed get() = txid.startsWith(FREE)

    companion object { const val INFERRED = "topup-"; const val FREE = "free-" }
}

/** [next]: the cursor for the following call. */
data class History(val txs: List<TokenTx>, val next: Long?)

open class TokenException(val reason: Reason, message: String? = null) : Exception(message ?: reason.name) {
    enum class Reason { RPC, NO_USDT, NO_FEE, BAD_ADDRESS, SELF, REJECTED,
        /** Nobody sent it, and nobody can any more. */
        NOT_SENT }
}

/** The node's answer never came, or made no sense: what was asked may have been done. */
class NoAnswerException(message: String) : TokenException(Reason.RPC, message)

/** The address [priv] has on this network. */
fun TokenNetwork.addressOf(priv: ByteArray): String = TokenKeys.publicKey(priv).let { pub ->
    when (family) { Family.TRON -> TronAddress.fromPub(pub); Family.EVM -> EvmAddress.fromPub(pub) }
}

/** Whether [s] is an address on this network (EVM: mixed case must match its checksum). */
fun TokenNetwork.isAddress(s: String): Boolean = when (family) {
    Family.TRON -> TronAddress.decode(s) != null
    Family.EVM -> EvmAddress.decode(s.trim()) != null
}

/** The network an address belongs to, if any. ponytail: one network per family; a second EVM chain needs the user to pick. */
fun networkOf(address: String): TokenNetwork? = TokenNetwork.entries.firstOrNull { it.isAddress(address.trim()) }

/** The [TokenChain] for this network at [rpc] ([apiKey]: Tron's optional TronGrid key). */
fun TokenNetwork.chain(rpc: String, apiKey: String?, http: okhttp3.OkHttpClient): TokenChain = when (family) {
    Family.TRON -> TronChain(this, rpc, apiKey, http)
    Family.EVM -> EvmChain(this, rpc, http)
}

/** A USDT payment request: who, on which network, and maybe how much (micro-USDT). */
data class TokenTarget(val network: TokenNetwork, val address: String, val amount: Long? = null)

/**
 * A scanned or pasted USDT destination: a bare address, `tron:<address>`, or an EIP-681 link
 * (`ethereum:<USDT contract>@137/transfer?address=<to>&uint256=<amount>`, what exchanges show for ERC-20 deposits;
 * `ethereum:<to>@137` too). Null for anything else, including a token or chain other than USDT on our networks.
 */
fun parseTokenTarget(raw: String): TokenTarget? {
    val s = raw.trim()
    networkOf(s)?.let { return TokenTarget(it, s) }
    val lower = s.lowercase()
    if (lower.startsWith("tron:")) return s.substring(5).substringBefore('?').let { a -> TokenTarget(TokenNetwork.TRON, a).takeIf { TokenNetwork.TRON.isAddress(a) } }
    if (!lower.startsWith("ethereum:")) return null
    val body = s.substring(9).removePrefix("pay-")
    val target = body.substringBefore('@').substringBefore('/').substringBefore('?')
    val chainId = body.substringAfter('@', "").substringBefore('/').substringBefore('?').toLongOrNull()
    val network = TokenNetwork.entries.firstOrNull { it.family == Family.EVM && it.chainId == chainId } ?: return null
    val query = body.substringAfter('?', "").split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    return if (body.substringAfter('/', "").startsWith("transfer")) {
        if (!target.equals(network.contract, ignoreCase = true)) return null
        val to = query["address"]?.takeIf { network.isAddress(it) } ?: return null
        TokenTarget(network, to, query["uint256"]?.let { runCatching { java.math.BigDecimal(it).toBigIntegerExact().toLong() }.getOrNull() })
    } else TokenTarget(network, target).takeIf { network.isAddress(target) }
}
