package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.toSats
import kotlinx.serialization.Serializable
import java.math.BigInteger

/*
 * Swaps between the app's own networks (onchain, Lightning, USDT), carried out by a provider. "Swap" on screen;
 * `Convert` in code, where `Swap` already means an ARS cash-out. Amounts are base units: sats on Bitcoin, micro-USDT
 * on USDT, millionths of a coin on gas (POL's own 18 decimals don't fit a Long). None of it (amounts, addresses, invoices, order tokens) goes to logs, breadcrumbs or perf records.
 */

/** One side of a swap: a network the app holds funds on, or the coin that pays a USDT network's fees (only ever bought). */
@Serializable
data class Rail(val kind: Kind, val network: TokenNetwork? = null) {
    enum class Kind { ONCHAIN, LIGHTNING, USDT, GAS }

    /** For routes and test tags: `onchain`, `lightning`, `usdt-tron`, `gas-tron`. */
    val key get() = kind.name.lowercase() + (network?.let { "-${it.name.lowercase()}" } ?: "")

    /** Where the decimal point goes in an amount's base units. */
    val decimals get() = if (kind == Kind.ONCHAIN || kind == Kind.LIGHTNING) 8 else 6

    companion object {
        val Onchain = Rail(Kind.ONCHAIN)
        val Lightning = Rail(Kind.LIGHTNING)
        fun usdt(n: TokenNetwork) = Rail(Kind.USDT, n)
        fun gas(n: TokenNetwork) = Rail(Kind.GAS, n)
        /** What a swap can go between; gas is bought on its own screen. */
        val all get() = listOf(Lightning, Onchain) + TokenNetwork.entries.map(::usdt)
        fun of(key: String?) = all.firstOrNull { it.key == key }
    }
}

/** [amount] of a network's funds in sats: as it is on Bitcoin, at the going rate on USDT (null without one, and on gas). */
fun Rail.sats(amount: Long, rates: Map<String, Double>?): Long? = when (kind) { Rail.Kind.USDT -> Usdt.toSats(amount, rates); Rail.Kind.GAS -> null; else -> amount }

/** A gas [amount] (millionths) in the network's own base units (sun, wei). */
fun TokenNetwork.gasUnits(amount: Long): BigInteger = BigInteger.valueOf(amount) * BigInteger.TEN.pow(nativeDecimals - 6)

/** The fee coin [transfers] take, in millionths, with room for the fee to rise a little before it lands. */
internal fun gasFor(n: TokenNetwork, transfers: Int, fees: FeeModel): Long =
    (fees.perTransfer * BigInteger.valueOf(transfers * 103L) / BigInteger.valueOf(100) / n.gasUnits(1)).toLong() + 1

/** Who holds the funds while they move: the provider itself, a bridge's solvers, or nobody (an atomic swap). */
enum class Trust { EXCHANGE, BRIDGE, ATOMIC }

/** A provider's price for sending [send] on [from] and getting [receive] on [to]. */
@Serializable
data class ConvertQuote(
    val provider: String,
    val from: Rail,
    val to: Rail,
    val send: Long,
    /** What lands in the To wallet, every fee taken: exact when [fixed], else what the rate gives right now. */
    val receive: Long,
    /** The provider's cut, in From units, and what it keeps for the payout's network fee, in To units. */
    val providerFee: Long,
    val networkFee: Long,
    val fixed: Boolean,
    /** Epoch ms: the price holds until then. */
    val expiresAt: Long,
    val etaMinutes: Int,
    val trust: Trust,
    /** The provider's own handle for this price, where its order is opened from it. */
    val ref: String? = null,
    /** Whether a failed swap comes back to the From wallet by itself; false: only through the provider's support. */
    val refunds: Boolean = true,
    /** Gas only: what else lands in the To wallet, in micro-USDT. The provider's least is more than this much gas takes, and the rest stays dollars. */
    val extra: Long = 0,
) {
    /**
     * Everything the swap costs, as a share of what is sent (0.012 = 1.2%): fees and the rate's spread together. Null
     * across Bitcoin and USDT without [rates] to compare them, and for gas.
     */
    fun cost(rates: Map<String, Double>?): Double? {
        val (out, back) = if (from.kind == Rail.Kind.USDT && to.kind == Rail.Kind.USDT) send to receive else (from.sats(send, rates) ?: return null) to (to.sats(receive, rates) ?: return null)
        return if (out <= 0) null else (out - back).toDouble() / out
    }
}

/**
 * An order at a provider. The provider gives [id], [deposit], [depositAmount], [expiresAt], [token] and, as it goes,
 * [status], [received] and [payoutTx]; the rest is the app's: which wallets, and what it paid.
 */
@Serializable
data class ConvertOrder(
    val id: String,
    val quote: ConvertQuote,
    /** Where the From wallet pays: a BOLT11 invoice or an address, and exactly how much. Empty: nowhere, the provider takes it with a signature ([ConvertProvider.pay]). */
    val deposit: String,
    val depositAmount: Long,
    val expiresAt: Long,
    val status: Status = Status.AWAITING,
    /** What was delivered, once known, and the transaction that delivered it (on Lightning, the payment hash of [payout]: known from the start). */
    val received: Long? = null,
    val payoutTx: String? = null,
    /** The provider's key to this order: Keystore-wrapped on disk, never in the saved list. */
    val token: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Wallet ids; null on Lightning (the wallet in use). */
    val fromWallet: String? = null,
    val toWallet: String? = null,
    /** Where the swap lands and where a refund goes: made on this phone, never taken from a provider. */
    val payout: String = "",
    val refund: String? = null,
    /** The deposit this phone sent: a txid, or a Lightning payment hash. */
    val payin: String? = null,
    /** A deposit went out and nobody could say how it ended: it is never sent again. */
    val maybePaid: Boolean = false,
) {
    enum class Status {
        AWAITING, CONFIRMING, EXCHANGING, SENDING, DONE, EXPIRED,
        /** The provider stopped and asks: a refund, or go on at the market rate. */
        EMERGENCY,
        REFUNDED, FAILED,
        /** The provider holds the deposit while a person checks it: it ends completed or refunded, with nothing to answer. */
        REVIEW,
        /** The provider is sending the deposit back. */
        REFUNDING;

        val open get() = this != DONE && this != EXPIRED && this != REFUNDED && this != FAILED
    }

    val unpaid get() = payin == null && !maybePaid

    /** Whether [ref], a txid or a payment hash, is what paid it or what it paid. Not every source writes a hash's 0x, or its case. */
    fun moved(ref: String): Boolean = ref.isNotEmpty() && listOf(payin, payoutTx).any { it?.removePrefix("0x").equals(ref.removePrefix("0x"), ignoreCase = true) }

    /** Where the provider shows this order to anyone who has its id. */
    val page: String? get() = when (quote.provider) {
        "fixedfloat" -> "https://ff.io/order/$id"
        "sideshift" -> "https://sideshift.ai/orders/$id"
        "nearintents" -> "https://explorer.near-intents.org/transactions/$id"
        "exolix" -> "https://exolix.com/transaction/$id"
        "bitcoinvn" -> "https://bitcoinvn.io/orders/$id"
        "satora" -> "https://app.satora.io/track/$id"
        "cow" -> "https://explorer.cow.fi/pol/orders/$id"
        else -> null
    }

    /** [status], with an order nobody paid in time shown as expired before the provider says so. */
    fun statusAt(nowMs: Long) = if (status == Status.AWAITING && unpaid && expiresAt <= nowMs) Status.EXPIRED else status

    /** Only ever exactly what the order asks, to its own deposit (EVM addresses compare case-blind). */
    fun exactDeposit(address: String, amount: Long) = amount == depositAmount && depositAmount == quote.send && address.equals(deposit, ignoreCase = quote.from.kind == Rail.Kind.USDT)

    /** Gas lands in a USDT wallet: it is that wallet's swap too. */
    fun involves(kind: Rail.Kind, walletId: String?) =
        quote.from.kind == kind && fromWallet == walletId || (quote.to.kind == kind || quote.to.kind == Rail.Kind.GAS && kind == Rail.Kind.USDT) && toWallet == walletId
}

/** [txid] on this network's explorer; Lightning payments have none. */
fun Rail.txUrl(txid: String): String? = when (kind) { Rail.Kind.LIGHTNING -> null; Rail.Kind.ONCHAIN -> Chain.MAINNET.txUrl(txid); else -> network?.txUrl(txid) }

class ConvertException(val reason: Reason, val min: Long? = null, val max: Long? = null) : Exception(reason.name) {
    /** [TOO_SMALL] and [TOO_LARGE] come with the pair's limits, in From units. */
    enum class Reason { TOO_SMALL, TOO_LARGE, UNAVAILABLE, EXPIRED, MISMATCH }
}

/** A service that swaps between rails: quote, an order with somewhere to deposit, then its status until it's done. */
interface ConvertProvider {
    val id: String

    /**
     * The price of sending exactly [amount], or with [receiving] of getting exactly that. Throws [ConvertException] when
     * it has none for this pair. A quote that lands on Lightning is fixed: its invoice needs the amount.
     */
    suspend fun quote(from: Rail, to: Rail, amount: Long, receiving: Boolean = false): ConvertQuote

    /** [payout]: an address of the To wallet, or its invoice for exactly [ConvertQuote.receive]. [refund]: an address of the From wallet, none on Lightning. */
    suspend fun create(quote: ConvertQuote, payout: String, refund: String?): ConvertOrder

    /** Takes the deposit of an [order] that has nowhere to send it: what it gives is already signed. Its reference. */
    suspend fun pay(order: ConvertOrder): String = throw ConvertException(ConvertException.Reason.UNAVAILABLE)

    /** [order] with the provider's side of it brought up to date; a changed [ConvertOrder.token] is kept for the next time. */
    suspend fun status(order: ConvertOrder): ConvertOrder

    /** Answers a stopped order ([ConvertOrder.Status.EMERGENCY]): refund to [refundTo], or with null go on at the market rate. */
    suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder
}
