package io.lawallet.wallet.core.btc

import io.lawallet.wallet.core.nostr.hexToBytes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A wallet.shrincsnet.com backup file (`"format": "shrincsnet-wallet-backup"`): the wallet's public side in the clear,
 * its secrets encrypted with the user's passphrase (PBKDF2-SHA256, then AES-256-GCM; shrincsnet/web wallet/web/store.js).
 * It carries no signing state on purpose, so a wallet restored from it signs statelessly.
 */
class ShrincsBackup(val address: String, val descriptor: String, val shrincsPubkey: String, private val box: JsonObject) {
    /** A kind we can sign (SHRINCS-only PQC leaf); hybrid kinds need P-521 signatures too. */
    val supported get() = P2mr.fromDescriptor(descriptor)?.takeIf { it.address(Chain.SHRINCSNET) == address } != null

    /** The SHRINCS seed (48 bytes) and unbalanced tree depth. */
    class Secrets(val seed: ByteArray, val depth: Int)

    /** Blocking (hundreds of thousands of PBKDF2 rounds). Null on a wrong passphrase or a damaged file. */
    fun open(passphrase: String): Secrets? = runCatching {
        val kdf = box["kdf"]!!.jsonObject
        val salt = b64(kdf["salt"]!!.jsonPrimitive.content)
        val key = P2mr.pbkdf2("HmacSHA256", passphrase.toByteArray(), salt, kdf["iterations"]!!.jsonPrimitive.int)
        val iv = b64(box["cipher"]!!.jsonObject["iv"]!!.jsonPrimitive.content)
        val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            doFinal(b64(box["ciphertext"]!!.jsonPrimitive.content))
        }
        val s = io.lawallet.wallet.core.relaxedJson.parseToJsonElement(plain.decodeToString()).jsonObject
        val structure = s["structure"]!!.jsonPrimitive.content.hexToBytes()
        require(structure.size == 2 && structure[0] == 0.toByte()) // unbalanced trees only: what the web wallet makes
        Secrets(s["shrincs_seed"]!!.jsonPrimitive.content.hexToBytes().also { require(it.size == 48) }, structure[1].toInt() and 0xff)
    }.getOrNull()

    companion object {
        const val FORMAT = "shrincsnet-wallet-backup"

        fun parse(text: String): ShrincsBackup? {
            if (!text.trimStart().startsWith("{") || FORMAT !in text) return null
            val o = runCatching { io.lawallet.wallet.core.relaxedJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
            fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            if (str("format") != FORMAT) return null
            return ShrincsBackup(str("address") ?: return null, str("descriptor") ?: return null, str("shrincs_pubkey") ?: return null, o)
        }

        private fun b64(s: String) = Base64.getDecoder().decode(s)
    }
}
