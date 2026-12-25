package io.lawallet.wallet.core.wallet

import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.nwc.NwcException
import io.lawallet.wallet.core.nwc.PayResult
import io.lawallet.wallet.core.nwc.RelayException
import io.lawallet.wallet.core.nwc.RelayNoOkException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The payment was sent to the wallet and nobody could say how it ended: it may have gone through. */
class PaymentUnconfirmedException : Exception("The payment may have gone through")

/**
 * One invoice being paid, remembered across retries. After an error that doesn't say whether the sats left (a timeout,
 * mostly) the next try first asks the wallet that got the request, and pays the same invoice: never a second one.
 * [amountMsat]: only for an invoice without an amount. [comment]: the note its issuer took with it, for the receipt.
 * [asked]: the wallet that may have paid it, when that was before this app start.
 */
class InvoicePayment(val bolt11: String, private val amountMsat: Long? = null, val comment: String? = null, private var asked: Wallet? = null) {
    private val invoice = runCatching { Bolt11.decode(bolt11) }.getOrNull()
    val paymentHash: String? get() = invoice?.paymentHash
    private val expired get() = invoice != null && invoice.expiresAtMs <= System.currentTimeMillis()

    private var paid: PayResult? = null

    /**
     * How an earlier try ended: its result when it paid, null when it's safe to pay again. Throws
     * [PaymentUnconfirmedException] while that can't be told.
     */
    suspend fun check(): PayResult? {
        paid?.let { return it }
        val wallet = asked ?: return null
        val tx = try {
            lookUp(wallet)
        } catch (e: NwcException) {
            // It doesn't know this payment (or can't look one up): the same invoice can be tried again, it's only ever
            // paid once. An expired one can't, and replacing it is safe only when the wallet says it never paid it.
            if (e.code == "TIMEOUT" || (expired && e.code != "NOT_FOUND")) throw PaymentUnconfirmedException()
            return null
        } ?: throw PaymentUnconfirmedException()
        if (tx.failed) { asked = null; return null }
        return paid ?: throw PaymentUnconfirmedException()
    }

    /** True when a retry must reuse this invoice: a try is unresolved and it can still be paid. */
    val reusable get() = asked != null && !expired

    /** It was paid, or nobody could say it wasn't. */
    val maybePaid get() = paid != null || asked != null

    suspend fun pay(wallet: Wallet): PayResult {
        check()?.let { return it }
        try {
            return wallet.payInvoice(bolt11, amountMsat).also { paid = it }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // cancelled ourselves, not a failed payment
            if (e is NwcException && e.code in REFUSED || e is RelayException && e !is RelayNoOkException) throw e
            asked = wallet
            val found = runCatching { lookUp(wallet) }
            paid?.let { return it }
            val tx = found.getOrNull()
            val code = (e as? NwcException)?.code
            val neverMade = (found.exceptionOrNull() as? NwcException)?.code == "NOT_FOUND"
            val failed = when {
                tx?.failed == true -> true
                code == "PAYMENT_FAILED" -> tx?.state != "pending" // its own word, unless the sats are still on their way
                code == null || code == "TIMEOUT" -> false
                else -> neverMade // INTERNAL, NETWORK, OTHER…: only once the wallet says it has no such payment
            }
            if (!failed) throw PaymentUnconfirmedException()
            asked = null
            throw e
        }
    }

    /** The wallet's record of this payment, kept as [paid] once settled; null without a payment hash to ask by. */
    private suspend fun lookUp(wallet: Wallet) = paymentHash?.let { hash ->
        try {
            wallet.lookupInvoice(hash)
        } catch (e: NwcException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw PaymentUnconfirmedException()
        }
    }?.also { if (it.settled) paid = PayResult(it.preimage.orEmpty(), it.feesPaid) }

    private companion object {
        /** NIP-47 errors that say the wallet never tried to pay, and a plugin's when the user closed the code it asked for. */
        val REFUSED = setOf("INSUFFICIENT_BALANCE", "QUOTA_EXCEEDED", "RESTRICTED", "UNAUTHORIZED", "RATE_LIMITED", "NOT_IMPLEMENTED", "UNSUPPORTED_ENCRYPTION", "CANCELLED")
    }
}
