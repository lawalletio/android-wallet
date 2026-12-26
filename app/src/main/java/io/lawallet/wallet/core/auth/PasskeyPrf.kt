package io.lawallet.wallet.core.auth

import io.lawallet.wallet.core.nostr.hexToBytes
import io.lawallet.wallet.core.nostr.toHex
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/**
 * Port of apps/web/lib/client/passkey-prf.ts. CONSENSUS-CRITICAL: these constants must
 * match the web exactly or the same passkey derives a different Nostr identity.
 */
object PasskeyPrf {
    /** sha256("lawallet-nsec-prf-v1") */
    const val SALT_HEX = "8ee22949c1045c627e14236f1d06cf730b46b4cf309cbf4ede25a446cf33ad8d"
    private const val INFO = "lawallet-nsec-v1"

    private val TAG = "4e504b".hexToBytes()
    private val OURS = "4e504b010102".hexToBytes()

    /**
     * Whether the passkey with this user [handle] derives a LaWallet key. The others hold an imported key or derive theirs
     * another way (apps/web/lib/passkey-handle.ts): deriving from one of those opens a different, empty account.
     */
    fun derivesOurKey(handle: ByteArray?): Boolean = when {
        handle == null -> true
        // Before the tag: a raw public key can start with the same bytes.
        handle.size == 32 || (handle.size == 33 && handle[0] == 3.toByte()) -> false
        handle.startsWith(TAG) -> handle.size == 22 && handle.startsWith(OURS)
        else -> true // made before handles were tagged
    }

    private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    fun salt(): ByteArray = SALT_HEX.hexToBytes()

    /** HKDF-SHA256(ikm = prfOutput, salt = SALT, info = INFO) → 32-byte secret, hex. */
    fun deriveSecretHex(prfOutput: ByteArray): String {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(prfOutput, salt(), INFO.toByteArray()))
        return ByteArray(32).also { gen.generateBytes(it, 0, 32) }.toHex()
    }
}
