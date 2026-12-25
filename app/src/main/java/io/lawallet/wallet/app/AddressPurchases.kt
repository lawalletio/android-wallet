package io.lawallet.wallet.app

import io.lawallet.wallet.core.api.RegistrationInvoice
import io.lawallet.wallet.core.ln.Bolt11
import io.lawallet.wallet.core.ln.Lnurl
import io.lawallet.wallet.core.relaxedJson
import io.lawallet.wallet.core.store.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Instant

/** Who asks for which name, and where. Never logged. */
@Serializable data class Buyer(val instance: String, val pubkey: String?, val username: String)

/** An invoice for a Lightning address, and its payment. [buyer]: the only one it can claim for. */
class AddressPurchase(val buyer: Buyer, val invoice: RegistrationInvoice, /** A wallet was told to pay it, and never said it didn't. */ @Volatile var tried: Boolean = false) {
    val run = PayRun()

    /** The server gives nothing for it any more, paid or not. */
    val expired: Boolean get() = (runCatching { Instant.parse(invoice.expiresAt).toEpochMilli() }.recoverCatching { Bolt11.decode(invoice.bolt11).expiresAtMs }.getOrNull() ?: 0) <= System.currentTimeMillis()

    /** Paid, or nobody can say it wasn't, here or from another wallet: another invoice would be paid on top of it. */
    suspend fun mayBePaid(lnurl: Lnurl): Boolean {
        if (run.paying || run.invoice?.maybePaid == true) return true
        val settled = invoice.verify?.let { url -> runCatching { lnurl.verifyOnce(url).first }.getOrNull() }
        return settled == true || (!expired && (tried || (settled == null && invoice.verify != null)))
    }
}

/**
 * The addresses being bought and not claimed yet. Kept on disk too, so an app that dies in between claims with the
 * payment already made. No preimage is stored: the invoice's LUD-21 `verify` URL, or the wallet that paid, gives it
 * again. Keystore-wrapped, and gone from disk with the session: a logout leaves nothing of the account on the phone.
 */
class AddressPurchases(private val session: Session, private val prefs: Prefs) {
    /** This run's, with their payment under way. They outlive a logout, for their buyer coming back. */
    private val live = mutableMapOf<Buyer, AddressPurchase>()

    fun buyer(username: String) = Buyer(session.instanceUrl, session.signer.value?.pubkey, username)

    /** What whoever is signed in has bought, or is buying, for [username]. */
    suspend fun find(username: String): AddressPurchase? {
        val buyer = buyer(username)
        return live[buyer] ?: withContext(Dispatchers.IO) { synchronized(prefs) { saved() } }.find { it.buyer == buyer }
            ?.let { s -> live.getOrPut(buyer) { AddressPurchase(buyer, s.invoice, s.tried) } }
    }

    suspend fun save(p: AddressPurchase) {
        live[p.buyer] = p
        write(p) { it + Saved(p.buyer, p.invoice, p.tried) }
    }

    suspend fun remove(p: AddressPurchase) {
        live.remove(p.buyer)
        write(p) { it }
    }

    /** Under the lock logout wipes under, and only for who is signed in: nothing is written back after it. */
    private suspend fun write(p: AddressPurchase, change: (List<Saved>) -> List<Saved>) = withContext(Dispatchers.IO) {
        // Without a working Keystore it's still remembered for as long as the app runs.
        runCatching {
            synchronized(prefs) {
                if (p.buyer == buyer(p.buyer.username)) prefs.addressPurchases = relaxedJson.encodeToString(LIST, change(saved().filter { it.buyer != p.buyer }).takeLast(20))
            }
        }.onFailure { Diagnostics.nonFatal(it) }
        Unit
    }

    private fun saved() = prefs.addressPurchases?.let { runCatching { relaxedJson.decodeFromString(LIST, it) }.getOrNull() }.orEmpty()

    @Serializable private data class Saved(val buyer: Buyer, val invoice: RegistrationInvoice, val tried: Boolean)
    private companion object { val LIST = ListSerializer(Saved.serializer()) }
}
