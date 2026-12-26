package io.lawallet.wallet.core.convert

import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.toSats
import kotlinx.serialization.Serializable

/*
 * Swaps between the app's own networks (onchain, Lightning, USDT), carried out by a provider. "Swap" on screen;
 * `Convert` in code, where `Swap` already means an ARS cash-out. Amounts are base units: sats on Bitcoin, micro-USDT
 * on USDT. None of it (amounts, addresses, invoices, order tokens) goes to logs, breadcrumbs or perf records.
 */

/** One side of a swap: a network the app holds funds on. */
@Serializable
data class Rail(val kind: Kind, val network: TokenNetwork? = null) {
    enum class Kind { ONCHAIN, LIGHTNING, USDT }

    /** For routes and test tags: `onchain`, `lightning`, `usdt-tron`. */
    val key get() = network?.let { "usdt-${it.name.lowercase()}" } ?: kind.name.lowercase()

    companion object {
        val Onchain = Rail(Kind.ONCHAIN)
        val Lightning = Rail(Kind.LIGHTNING)
        fun usdt(n: TokenNetwork) = Rail(Kind.USDT, n)
        val all get() = listOf(Lightning, Onchain) + TokenNetwork.entries.map(::usdt)
        fun of(key: String?) = all.firstOrNull { it.key == key }
    }
}

/** [amount] of a network's funds in sats: as it is on Bitcoin, at the going rate on USDT (null without one). */
fun Rail.sats(amount: Long, rates: Map<String, Double>?): Long? = if (kind == Rail.Kind.USDT) Usdt.toSats(amount, rates) else amount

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
) {
    /**
     * Everything the swap costs, as a share of what is sent (0.012 = 1.2%): fees and the rate's spread together. Null
     * across Bitcoin and USDT without [rates] to compare them.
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
    /** Where the From wallet pays: a BOLT11 invoice or an address, and exactly how much. */
    val deposit: String,
    val depositAmount: Long,
    val expiresAt: Long,
    val status: Status = Status.AWAITING,
    /** What was delivered, once known, and the transaction that delivered it. */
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

    /** [status], with an order nobody paid in time shown as expired before the provider says so. */
    fun statusAt(nowMs: Long) = if (status == Status.AWAITING && unpaid && expiresAt <= nowMs) Status.EXPIRED else status

    /** Only ever exactly what the order asks, to its own deposit (EVM addresses compare case-blind). */
    fun exactDeposit(address: String, amount: Long) = amount == depositAmount && depositAmount == quote.send && address.equals(deposit, ignoreCase = quote.from.kind == Rail.Kind.USDT)

    fun involves(kind: Rail.Kind, walletId: String?) = quote.from.kind == kind && fromWallet == walletId || quote.to.kind == kind && toWallet == walletId
}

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

    /** [order] with the provider's side of it brought up to date. */
    suspend fun status(order: ConvertOrder): ConvertOrder

    /** Answers a stopped order ([ConvertOrder.Status.EMERGENCY]): refund to [refundTo], or with null go on at the market rate. */
    suspend fun resolve(order: ConvertOrder, refundTo: String?): ConvertOrder
}
