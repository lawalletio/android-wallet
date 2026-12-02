package io.lawallet.wallet.app

import android.content.Context
import androidx.core.content.edit
import io.lawallet.wallet.core.store.SecretStore
import io.lawallet.wallet.core.token.TokenNetwork
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

/**
 * A self-custody USDT wallet on one [network], kept on this device. Its phrase (or imported private key) is
 * Keystore-wrapped in [TokenStore], never in this record. [words] is 0 for a wallet imported from a private key.
 */
@Serializable
data class TokenWallet(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val network: TokenNetwork,
    val address: String,
    val words: Int = 0,
    val passphrase: Boolean = false,
    /** Created here: false until the phrase is verified. */
    val backedUp: Boolean = true,
    val isPrimary: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val imported: Boolean = false,
) {
    val keyOnly get() = words == 0
}

/** Device-local, in its own prefs file like [OnchainStore]: logging out never wipes a phrase. One primary while any exist. */
class TokenStore(context: Context) {
    private val sp = context.getSharedPreferences("tokens", Context.MODE_PRIVATE)
    private val json = io.lawallet.wallet.core.relaxedJson
    private val ser = ListSerializer(TokenWallet.serializer())
    private val _wallets = MutableStateFlow(sp.getString("wallets", null)?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() }.orEmpty())
    val wallets: StateFlow<List<TokenWallet>> = _wallets

    private fun save(list: List<TokenWallet>) {
        val fixed = if (list.isNotEmpty() && list.none { it.isPrimary }) list.mapIndexed { i, w -> w.copy(isPrimary = i == 0) } else list
        _wallets.value = fixed
        sp.edit { putString("wallets", json.encodeToString(ser, fixed)) }
    }

    fun wallet(id: String) = _wallets.value.firstOrNull { it.id == id }
    val primary get() = _wallets.value.firstOrNull { it.isPrimary }

    /** [secret]: the phrase (and passphrase on a second line), or [KEY] + hex. Blocking (Keystore): off the main thread. */
    fun add(w: TokenWallet, secret: String): TokenWallet {
        sp.edit { putString("secret:${w.id}", SecretStore.encrypt(secret)) }
        val added = w.copy(isPrimary = w.isPrimary || _wallets.value.isEmpty())
        save(_wallets.value.map { if (added.isPrimary) it.copy(isPrimary = false) else it } + added)
        return added
    }

    fun update(id: String, f: (TokenWallet) -> TokenWallet) = save(_wallets.value.map { if (it.id == id) f(it) else it })
    fun setPrimary(id: String) = save(_wallets.value.map { it.copy(isPrimary = it.id == id) })
    fun remove(id: String) {
        sp.edit { remove("secret:$id") }
        save(_wallets.value.filter { it.id != id })
    }

    private fun rawSecret(id: String) = sp.getString("secret:$id", null)?.let { runCatching { SecretStore.decrypt(it) }.getOrNull() }

    /** Phrase words and passphrase, or null (also for a key-only wallet). Blocking (Keystore). */
    fun secret(id: String): Pair<List<String>, String?>? = rawSecret(id)?.takeIf { !it.startsWith(KEY) }
        ?.split('\n')?.let { it[0].split(' ') to it.getOrNull(1)?.takeIf(String::isNotEmpty) }

    /** The imported private key (hex), or null. Blocking (Keystore). */
    fun privateKey(id: String): String? = rawSecret(id)?.takeIf { it.startsWith(KEY) }?.removePrefix(KEY)

    // ---- network settings: device-local (which node sees this phone's addresses is about the phone) -----------

    private val _rpc = TokenNetwork.entries.associateWith { MutableStateFlow(sp.getString("rpc:${it.name}", null) ?: it.rpc) }
    fun rpc(n: TokenNetwork): StateFlow<String> = _rpc.getValue(n)
    /** Null resets to the default node. */
    fun setRpc(n: TokenNetwork, url: String?) {
        _rpc.getValue(n).value = url ?: n.rpc
        sp.edit { if (url == null) remove("rpc:${n.name}") else putString("rpc:${n.name}", url) }
    }

    private val _apiKey = TokenNetwork.entries.associateWith { MutableStateFlow(sp.getString("key:${it.name}", null)) }
    /** An API key the node wants (TronGrid's raises its rate limit); null when none. */
    fun apiKey(n: TokenNetwork): StateFlow<String?> = _apiKey.getValue(n)
    fun setApiKey(n: TokenNetwork, key: String?) {
        val k = key?.trim()?.takeIf { it.isNotEmpty() }
        _apiKey.getValue(n).value = k
        sp.edit { if (k == null) remove("key:${n.name}") else putString("key:${n.name}", k) }
    }

    companion object {
        /** How a private-key secret is told from a phrase. */
        const val KEY = "key:"
    }
}
