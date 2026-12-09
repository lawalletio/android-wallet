package io.lawallet.wallet.core.token

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/** How a network's transactions are built and signed: one [TokenChain] implementation per family. */
enum class Family { TRON, EVM }

/**
 * A network USDT lives on. The wallet holds USDT ([contract], 6 decimals everywhere); the network's own coin
 * ([native]) only pays its fees. New networks (Liquid, Taproot Assets) add an entry and, if new, a [Family].
 * Every entry states its [umaLayer], so paying `user@domain` in USDT covers it from day one.
 */
enum class TokenNetwork(
    val family: Family,
    val label: String,
    /** The token standard users see next to the network ("TRC-20"), so they pick the right one when withdrawing. */
    val standard: String,
    val native: String,
    val nativeDecimals: Int,
    val contract: String,
    /** SLIP-44 coin type: keys derive at m/44'/coin'/0'/0/0, as every common wallet for the network does. */
    val coin: Int,
    /** Default RPC endpoint; users can point it elsewhere (TokenStore.setRpc). */
    val rpc: String,
    private val explorerTx: String,
    /**
     * The UMA `settlementLayer` name for this network ("tron", "polygon"; Tether Wallet also uses "ethereum",
     * "arbitrum", "plasma", "solana"), so a `user@domain` that settles USDT here can be paid (`Lnurl.settlementAddress`).
     * Null when UMA has no name for the network: such a recipient can't be paid there by name. No default on purpose.
     */
    val umaLayer: String?,
    val chainId: Long = 0,
) {
    TRON(Family.TRON, "Tron", "TRC-20", "TRX", 6, "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t", 195,
        "https://api.trongrid.io", "https://tronscan.org/#/transaction/", umaLayer = "tron"),
    POLYGON(Family.EVM, "Polygon", "ERC-20", "POL", 18, "0xc2132D05D31c914a87C6611C10748AEb04B58e8F", 60,
        "https://polygon-bor-rpc.publicnode.com", "https://polygonscan.com/tx/", umaLayer = "polygon", chainId = 137);

    val path get() = "m/44'/$coin'/0'/0/0"
    /** The fee coin's id on CoinGecko, for its USD price (fees in the user's currency). */
    val priceId get() = when (this) { TRON -> "tron"; POLYGON -> "polygon-ecosystem-token" }
    fun txUrl(txid: String) = explorerTx + txid

    companion object {
        /** The network a UMA `settlementLayer` names, or null. */
        fun ofUmaLayer(layer: String): TokenNetwork? = entries.firstOrNull { it.umaLayer != null && it.umaLayer.equals(layer, ignoreCase = true) }
    }
}

/** USDT amounts are micro-USDT (6 decimals) on every network. */
object Usdt {
    const val DECIMALS = 6
    const val UNIT = 1_000_000L

    /** "12.50" (always 2 decimals, more only when the amount has them, up to 6). */
    fun format(micro: Long): String {
        val d = BigDecimal.valueOf(micro, DECIMALS).stripTrailingZeros()
        return d.setScale(maxOf(2, d.scale()), RoundingMode.DOWN).toPlainString()
    }

    /** "12.5" → 12_500_000, or null (negative, more than 6 decimals, not a number). */
    fun parse(s: String): Long? = runCatching {
        BigDecimal(s.trim().replace(',', '.')).takeIf { it.signum() >= 0 && it.stripTrailingZeros().scale() <= DECIMALS }
            ?.movePointRight(DECIMALS)?.longValueExact()
    }.getOrNull()
}

/** A native amount (sun, wei) as "23.5", rounded down to [max] decimals. */
fun TokenNetwork.formatNative(units: BigInteger, max: Int = 4): String =
    BigDecimal(units, nativeDecimals).setScale(max, RoundingMode.DOWN).stripTrailingZeros().let {
        if (it.signum() == 0) "0" else it.toPlainString()
    }

/** "1.5" → native base units (sun, wei), or null (negative, too many decimals, not a number). */
fun TokenNetwork.parseNative(s: String): BigInteger? = runCatching {
    BigDecimal(s.trim().replace(',', '.')).takeIf { it.signum() >= 0 }?.movePointRight(nativeDecimals)?.toBigIntegerExact()
}.getOrNull()

/** The going rate in the unit people quote it in: "210 sun/energy" on Tron, "62.4 gwei" on EVM chains. */
fun TokenNetwork.formatGasPrice(price: BigInteger): String = when (family) {
    Family.TRON -> "$price sun/energy"
    Family.EVM -> BigDecimal(price, 9).setScale(if (price < BigInteger.TEN.pow(10)) 2 else 1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " gwei"
}

/** The native amount as a double (only for display math such as converting a fee to fiat). */
fun TokenNetwork.nativeDouble(units: BigInteger): Double = BigDecimal(units, nativeDecimals).toDouble()

/** [micro] USDT in sats at the BTC/USD rate ([rates] are per BTC), for showing USDT in the user's other currencies. */
fun Usdt.toSats(micro: Long, rates: Map<String, Double>?): Long? =
    rates?.get("USD")?.takeIf { it.isFinite() && it > 0 }?.let { (micro / 1e6 / it * 1e8).toLong() }
