package io.lawallet.wallet.testing

import io.lawallet.wallet.core.token.Balances
import io.lawallet.wallet.core.token.FeeModel
import io.lawallet.wallet.core.token.History
import io.lawallet.wallet.core.token.Quote
import io.lawallet.wallet.core.token.Status
import io.lawallet.wallet.core.token.TokenChain
import io.lawallet.wallet.core.token.TokenException
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.TxState
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A USDT network in memory: one balance pair for every address on it, a history tests append to, and sends that
 * move the balances. Fees: 6.5 TRX or 0.01 POL a transfer.
 */
class FakeTokenChain(override val network: TokenNetwork) : TokenChain {
    @Volatile var usdt = 0L
    @Volatile var native: BigInteger = BigInteger.ZERO
    val perTransfer: BigInteger = when (network) { TokenNetwork.TRON -> BigInteger.valueOf(6_500_000); TokenNetwork.POLYGON -> BigInteger.TEN.pow(16) }
    val txs = CopyOnWriteArrayList<TokenTx>()
    val sent = CopyOnWriteArrayList<Quote>()
    /** Set: a send goes out, but its answer waits for this. */
    @Volatile var hold: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** What [status] says of every transaction, and whether the pending ones are [lost]. */
    @Volatile var status = Status(TxState.CONFIRMED, perTransfer)
    @Volatile var lost = false
    /** Runs inside [history]: a test can do something while a refresh is under way. */
    @Volatile var duringHistory: suspend () -> Unit = {}

    /** Runs inside [quote]: a test can do something while a payment is being prepared. */
    @Volatile var duringQuote: suspend () -> Unit = {}

    /** Runs before a send goes out: a test can hold it. */
    @Volatile var duringSend: suspend () -> Unit = {}

    override suspend fun balances(address: String) = Balances(usdt, native)
    override suspend fun feeModel(address: String) = FeeModel(perTransfer, price = when (network) { TokenNetwork.TRON -> BigInteger.valueOf(100); TokenNetwork.POLYGON -> BigInteger.TEN.pow(11) })
    override suspend fun quote(from: String, to: String, amount: Long): Quote {
        if (amount > usdt) throw TokenException(TokenException.Reason.NO_USDT)
        duringQuote()
        return Quote(from, to, amount, perTransfer, native)
    }
    override suspend fun quoteNative(from: String, to: String, amount: java.math.BigInteger?) =
        Quote(from, to, 0, NATIVE_FEE, native, value = amount ?: (native - NATIVE_FEE).max(java.math.BigInteger.ZERO))
    override suspend fun send(priv: ByteArray, quote: Quote): String {
        if (!quote.enough) throw TokenException(TokenException.Reason.NO_FEE)
        duringSend()
        sent += quote
        usdt -= quote.amount
        native -= quote.fee + (quote.value ?: java.math.BigInteger.ZERO)
        val txid = "fake-tx-${sent.size}"
        hold?.await()
        return txid
    }
    override suspend fun status(txid: String) = status
    override suspend fun lost(txid: String, sentAt: Long) = lost
    override suspend fun history(address: String, since: Long?) = History(txs.toList(), null).also { duringHistory() }

    companion object {
        val NATIVE_FEE: java.math.BigInteger = java.math.BigInteger.valueOf(1_000)
        /** One per network, fresh for each container [TestContainer.create] builds. */
        val chains = ConcurrentHashMap<TokenNetwork, FakeTokenChain>()
        fun of(n: TokenNetwork) = chains.getOrPut(n) { FakeTokenChain(n) }
    }
}
