package io.lawallet.wallet.core.ln

import io.lawallet.wallet.core.api.BankOwner
import io.lawallet.wallet.core.api.Swap
import io.lawallet.wallet.core.btc.Bip21
import java.time.Instant

/** Argentine bank destinations for ARS cash-out: same rules as lawallet-nwc's `createSwapSchema`. */
object BankDestination {
    enum class Kind { Cbu, Alias }

    private val CBU = Regex("^\\d{22}$")
    private val ALIAS = Regex("^[a-zA-Z0-9.-]{6,20}$")

    /** A 22-digit CBU/CVU, an alias (6–20 of letters, digits, dots, dashes), or neither. No check digit, as on the server. */
    fun kind(input: String): Kind? {
        val s = input.trim()
        return when {
            CBU.matches(s) -> Kind.Cbu
            ALIAS.matches(s) && !s.all { it.isDigit() } -> Kind.Alias
            else -> null
        }
    }

    /** 22 digits, single spaces/dots/dashes allowed between them (how CBUs get printed), not part of a longer number. */
    private val PRINTED_CBU = Regex("(?<!\\d)\\d(?:[ .-]?\\d){21}(?![ .-]?\\d)")

    /**
     * The first CBU/CVU in OCR'd text whose two check digits hold: a camera misread almost never passes both, so a
     * shown match is worth offering. Lines are joined, since a CBU often wraps after its first block.
     */
    fun findCbu(text: String): String? = PRINTED_CBU.findAll(text.replace('\n', ' ')).map { m -> m.value.filter { it.isDigit() } }.firstOrNull(::validCbu)

    /** BCRA's check digits: one closing the bank/branch block (8 digits), one closing the account block (14). */
    fun validCbu(cbu: String): Boolean {
        if (!CBU.matches(cbu)) return false
        fun ok(block: String, weights: IntArray) = (10 - block.dropLast(1).mapIndexed { i, d -> (d - '0') * weights[i % weights.size] }.sum() % 10) % 10 == block.last() - '0'
        return ok(cbu.take(8), intArrayOf(7, 1, 3, 9)) && ok(cbu.drop(8), intArrayOf(3, 9, 7, 1))
    }

    /** Grouped the way banks print it: bank and branch block (8 digits), then the account block (14). */
    fun formatCbu(cbu: String) = if (cbu.length == 22) "${cbu.take(8)} ${cbu.drop(8)}" else cbu

    /** A person's CUIT shows as their DNI (its middle 8 digits); companies keep the CUIT. */
    fun ownerId(owner: BankOwner): String? {
        val cuit = owner.cuit?.filter { it.isDigit() } ?: return null
        return if (owner.type == "F" && cuit.length == 11) "DNI ${cuit.substring(2, 10)}" else "CUIT $cuit"
    }

    enum class Phase { Awaiting, Transferring, Completed, Failed, Expired, Canceled }

    /**
     * The server only says PENDING; paid and the deadline split it (swap-shared.tsx). [sent]: this phone broadcast the
     * onchain payin, which the exchange may not have seen yet; a tx sent before the deadline still counts after it. A
     * USDT deposit the server saw land on chain ([Swap.payinTx]) counts the same, from whichever wallet it came.
     */
    fun phase(swap: Swap, nowMs: Long = System.currentTimeMillis(), sent: Boolean = false): Phase = when (swap.status) {
        "COMPLETED" -> Phase.Completed
        "FAILED" -> Phase.Failed
        "EXPIRED" -> Phase.Expired
        "CANCELED" -> Phase.Canceled
        else -> when {
            swap.paidAt != null || sent || swap.payinTx != null -> Phase.Transferring
            epochMs(swap.expiresAt)?.let { it < nowMs } == true -> Phase.Expired
            else -> Phase.Awaiting
        }
    }

    /**
     * When the pesos landed. The server has no completedAt: [Swap.updatedAt] is it, since a finished order is never
     * refreshed again (up to one poll late, 10 s to a minute).
     */
    fun deliveredMs(swap: Swap): Long? = if (swap.status == "COMPLETED") epochMs(swap.updatedAt) else null

    /** ARS per BTC the order actually paid: amountArs over the invoice's sats. */
    fun arsPerBtc(swap: Swap): Double? = swap.amountSats.takeIf { it > 0 }?.let { swap.amountArs * 100_000_000.0 / it }

    /**
     * How much more an exchange's rate costs than the reference (Yadio's), in percent: positive pays more sats for the
     * same pesos, negative fewer. Null without both rates.
     */
    fun markupPct(arsPerBtc: Double?, referenceArsPerBtc: Double?): Double? =
        if (arsPerBtc == null || referenceArsPerBtc == null || arsPerBtc <= 0 || referenceArsPerBtc <= 0) null
        else (referenceArsPerBtc / arsPerBtc - 1) * 100

    /** "1%", "-1%", "1.5%": one decimal, dropped when it's zero. */
    fun formatPct(pct: Double): String {
        val r = Math.round(pct * 10) / 10.0
        return (if (r == Math.rint(r)) "%.0f" else "%.1f").format(if (r == 0.0) 0.0 else r) + "%"
    }

    /**
     * An onchain order is paid only with exactly its amount, to its address, and only when its BIP-21 (Bull's own)
     * agrees on both: any drift and the exchange may not match the payment to the order.
     */
    fun exactPayin(swap: Swap, address: String, sats: Long): Boolean {
        val uri = swap.bip21?.let(Bip21::parse)
        return swap.amountSats > 0 && sats == swap.amountSats && address == swap.payinAddress &&
            (uri == null || uri.address.equals(address, ignoreCase = true) && (uri.sats == null || uri.sats == swap.amountSats))
    }

    /**
     * The micro-USDT a USDT order asks for, rounded up to the token's 6 decimals: Wapu matches the deposit to its
     * order and never wires for less. Null when the order has no amount.
     */
    fun usdtMicro(swap: Swap): Long? = usdtMicro(swap.amountUsdt)

    /** [usdt] as micro-USDT, rounded up; null unless positive. */
    fun usdtMicro(usdt: Double?): Long? = usdt?.takeIf { it > 0 && it.isFinite() }?.let {
        java.math.BigDecimal(it.toString()).movePointRight(6).setScale(0, java.math.RoundingMode.UP).longValueExact()
    }

    /** A USDT order is paid only with exactly its amount, to its own deposit address (EVM addresses compare case-blind). */
    fun exactUsdtPayin(swap: Swap, address: String, micro: Long): Boolean {
        val want = usdtMicro(swap) ?: return false
        return micro == want && swap.payinAddress?.equals(address, ignoreCase = true) == true
    }

    /** ARS per USDT the order actually costs, Wapu's fee included. */
    fun arsPerUsdt(swap: Swap): Double? = swap.amountUsdt?.takeIf { it > 0 }?.let { swap.amountArs / it }

    fun epochMs(iso: String?): Long? = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
}
