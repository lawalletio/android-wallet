package io.lawallet.wallet.app

import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.convert.ConvertQuote
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.core.ln.Destination
import io.lawallet.wallet.core.ln.PayMetadata
import io.lawallet.wallet.core.ln.WithdrawParams
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory hand-off between flow steps (wallet-flow-store.ts) — deliberately not persisted. */
class FlowStore {
    /** Set after adding a remote wallet: Home opens its wallet list on return, showing the new one. */
    var revealWallets = false
    /** A transfer (or sweep) between the account's wallets that just went out: Home's wallet list plays it (no sent screen). */
    data class Transfer(val to: String, val sats: Long, val fee: Long, /** Null: the wallet in use (what Send pays from). */ val from: String? = null)
    var transfer: Transfer? = null
    /** A remote wallet just added: the list it lands in plays its entrance (consumed by the first to show it). */
    var newWalletId: String? = null
    /**
     * A wallet being added from Home: its card shows at once under [key] (status PENDING) while LaWallet sets it up,
     * then [created] takes its place under the same key. Cleared once Home closes the list or leaves.
     */
    data class PendingWallet(val key: String, val name: String, val lncurl: Boolean, val selected: Boolean, val created: RemoteWallet? = null, val askName: Boolean = false, val renamed: Boolean = false)
    val pendingWallet = MutableStateFlow<PendingWallet?>(null)
    /** Same, for the Onchain page after adding or backing up an onchain wallet. */
    var revealOnchain = false
    /** Same, for the USDT page. */
    var revealUsdt = false
    /** A USDT transfer in progress: from which wallet, to where, how much (micro-USDT), its quote, then its txid. */
    /** [handle]: the `user@domain` the user typed when [address] came from its UMA settlement options. */
    data class UsdtSend(val walletId: String, val address: String, val amount: Long? = null, val quote: io.lawallet.wallet.core.token.Quote? = null, val txid: String? = null, val handle: String? = null)
    var usdtSend: UsdtSend? = null
    /** One of the account's cards was just tapped on the phone: My Cards brings it to the front, then clears this. */
    val focusCard = MutableStateFlow<String?>(null)

    data class Send(
        val destination: Destination? = null,
        val recipientLabel: String? = null,
        val meta: PayMetadata? = null,
        val amountSats: Long? = null,
        val comment: String? = null,
        val bolt11: String? = null,
        val result: SendResult? = null,
        /** Tapped from an NFC tag / POS rather than scanned or typed. */
        val viaNfc: Boolean = false,
        /** The wallet paying, when it isn't the one in use: a remote wallet id or `plugin:<id>` (Withdraw to active wallet). */
        val source: String? = null,
        val sourceLabel: String? = null,
        /** The destination is the wallet in use: its invoice comes from the open connection, no LaWallet call needed. */
        val toActive: Boolean = false,
        /** This payment's progress. A copy keeps it; another recipient or amount is another payment, with its own. */
        val run: PayRun = PayRun(),
    )

    data class SendResult(val amountSats: Long, val feesSats: Long, val preimage: String?, val paymentHash: String?, val to: String, val note: String?, val at: Long)

    data class Receive(val amountSats: Long? = null, val description: String? = null, val bolt11: String? = null, val paymentHash: String? = null, val paid: Tx? = null)

    /** ARS cash-out: the bank account picked on Send, then the amount, the exchange, the confirmed name and the locked order. */
    data class CashOut(
        val account: io.lawallet.wallet.core.api.BankAccount? = null,
        val amountArs: Double? = null,
        val provider: String? = null,
        val holderName: String = "",
        val order: io.lawallet.wallet.core.api.Swap? = null,
        /** Paid onchain from this wallet (Bull Bitcoin's onchain order) instead of the Lightning wallet in use. */
        val onchainWallet: String? = null,
        /** Ask Bull Bitcoin for a payjoin (BIP-77) deposit. */
        val payjoin: Boolean = true,
        /** Paid in USDT from this USDT wallet (Wapu's USDT order, on the wallet's network) instead of Lightning. */
        val usdtWallet: String? = null,
    )
    var cashOut = CashOut()
        set(v) { if (v.order?.id != field.order?.id) cashOutRun = PayRun(); field = v }
    /** The payment of [cashOut]'s order. */
    var cashOutRun = PayRun()
        private set

    /**
     * A swap between the user's wallets being set up: its two sides (wallet ids; null on Lightning), the quotes it got
     * and the one picked, whether the amount asked for is the one to receive ([receiving]), then its order.
     */
    data class Convert(
        val from: Rail,
        val fromWallet: String?,
        val to: Rail,
        val toWallet: String?,
        val quote: ConvertQuote,
        val quotes: List<ConvertQuote> = listOf(quote),
        val receiving: Boolean = false,
        val orderId: String? = null,
    )
    val convert = MutableStateFlow<Convert?>(null)
    /** The payment of [convert]'s order. */
    var convertRun = PayRun()
        private set
    /** A swap to review, with a payment of its own. */
    fun startConvert(v: Convert) { convertRun = PayRun(); convert.value = v }

    /**
     * An onchain payment in progress: who pays, where to, how much ([max]: everything), the receiver's payjoin endpoint,
     * then the built tx and its id, and whether the payjoin happened ([joined]: null when it wasn't tried).
     */
    data class OnchainSend(
        val walletId: String,
        val address: String,
        val sats: Long? = null,
        val label: String? = null,
        val max: Boolean = false,
        val draft: OnchainDraft? = null,
        val txid: String? = null,
        val payjoin: String? = null,
        val joined: Boolean? = null,
        /** The ARS cash-out order this pays: the payjoin screen ends on the order, not a receipt. */
        val swapId: String? = null,
        /** Its signed PSBT was broadcast with no clear answer: it may be out, so the review must not build another. */
        val maybeSent: Boolean = false,
    )
    var onchainSend: OnchainSend? = null
    /** Wallet material the main scanner found, for onchain import to start from (consumed there). */
    var onchainImport: String? = null
    /** A PSBT on its way between signers (base64), for the PSBT screen. */
    var psbt: String? = null
    /** Payments going out, or done and not yet seen by the screen that sent them (its key): see rememberAppSend. */
    val sends = MutableStateFlow<Map<String, kotlinx.coroutines.Deferred<Result<Any>>>>(emptyMap())

    var send = Send()
    var receive = Receive()
    var withdraw: WithdrawParams? = null
        set(v) { if (v != null) withdrawRun = PayRun(); field = v }
    var withdrawRun = PayRun()
        private set
    var cashu: io.lawallet.wallet.core.ln.CashuToken? = null
        set(v) { if (v != null) cashuRun = PayRun(); field = v }
    var cashuRun = PayRun()
        private set
    var activityDetail: Tx? = null

    /** Who asks for which name, and where. In memory only: never logged or saved. */
    data class Buyer(val instance: String, val pubkey: String?, val username: String)
    /** An invoice for a Lightning address, and its payment. [buyer]: the only one it can claim for. */
    class AddressPurchase(val buyer: Buyer, val invoice: io.lawallet.wallet.core.api.RegistrationInvoice) { val run = PayRun() }
    /** One that may be paid is what claims the address, however its buyer comes back to it. */
    val addressPurchases = mutableMapOf<Buyer, AddressPurchase>()

    fun resetSend() { send = Send() }
    fun resetReceive() { receive = Receive() }
}
