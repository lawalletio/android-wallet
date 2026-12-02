package io.lawallet.wallet.core.token

import fr.acinq.secp256k1.Secp256k1
import io.lawallet.wallet.core.nostr.hexToBytes
import org.bitcoindevkit.DerivationPath
import org.bitcoindevkit.DescriptorSecretKey
import org.bitcoindevkit.Mnemonic
import org.bitcoindevkit.NetworkKind
import org.bouncycastle.crypto.digests.KeccakDigest

fun keccak256(data: ByteArray): ByteArray = KeccakDigest(256).run {
    update(data, 0, data.size)
    ByteArray(32).also { doFinal(it, 0) }
}

/** secp256k1 keys for USDT wallets: BIP-39/32 through BDK (as silent payments do), recoverable ECDSA through acinq. */
object TokenKeys {
    private val secp get() = Secp256k1

    /** The account key at [TokenNetwork.path]. Blocking (key stretching): call off the main thread. */
    fun derive(words: List<String>, passphrase: String?, network: TokenNetwork): ByteArray =
        DescriptorSecretKey(NetworkKind.MAIN, Mnemonic.fromString(words.joinToString(" ")), passphrase?.takeIf { it.isNotEmpty() }).use { root ->
            root.derive(DerivationPath(network.path)).use { it.secretBytes() }
        }

    /** A raw 32-byte private key in hex (with or without 0x), or null. */
    fun parsePrivate(hex: String): ByteArray? {
        val h = hex.trim().removePrefix("0x").removePrefix("0X")
        if (h.length != 64 || h.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
        return h.lowercase().hexToBytes().takeIf { secp.secKeyVerify(it) }
    }

    /** Uncompressed public key, 65 bytes (0x04 ‖ x ‖ y). */
    fun publicKey(priv: ByteArray): ByteArray = secp.pubkeyCreate(priv)

    /** Low-S compact signature (r ‖ s) of [hash] and its recovery id (0..3). */
    fun sign(hash: ByteArray, priv: ByteArray): Pair<ByteArray, Int> {
        val sig = secp.sign(hash, priv)
        val pub = publicKey(priv)
        val recid = (0..3).first { id -> runCatching { secp.ecdsaRecover(sig, hash, id).contentEquals(pub) }.getOrDefault(false) }
        return sig to recid
    }
}
