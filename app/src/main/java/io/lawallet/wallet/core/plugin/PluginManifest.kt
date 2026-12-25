package io.lawallet.wallet.core.plugin

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** `manifest.json` of a plugin. Contract: docs/plugin-api.md. */
@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val description: String = "",
    val version: String,
    val api: Int = 1,
    val main: String = "index.js",
    val icon: String? = null,
    val provides: List<String> = emptyList(),
    val wallet: WalletSpec? = null,
    val background: Background? = null,
    val permissions: Permissions = Permissions(),
) {
    @Serializable data class WalletSpec(val methods: List<String> = emptyList())
    @Serializable data class Background(val pollSec: Int = 0)
    @Serializable data class Permissions(val hosts: List<String> = emptyList(), val secrets: Boolean = false, val webLogin: WebLogin? = null)
    @Serializable data class WebLogin(val url: String)

    val isWallet get() = "wallet" in provides && wallet != null

    /** Seconds between background polls; 0 = none. Floored so a plugin can't keep the radio awake. */
    val pollSec get() = background?.pollSec?.takeIf { it > 0 }?.coerceAtLeast(MIN_POLL_SEC) ?: 0

    /** Whether installing this over [old] gives it more than the user agreed to: they are asked again. */
    fun asksMoreThan(old: PluginManifest): Boolean {
        val had = old.permissions
        return !had.hosts.map { it.lowercase() }.containsAll(permissions.hosts.map { it.lowercase() }) ||
            permissions.secrets && !had.secrets || permissions.webLogin != null && permissions.webLogin != had.webLogin ||
            pollSec > 0 && (old.pollSec == 0 || pollSec < old.pollSec) || isWallet && !old.isWallet
    }

    companion object {
        const val API = 1
        const val MIN_POLL_SEC = 15
        private val ID = Regex("^[a-z0-9]+(\\.[a-z0-9-]+)+$")
        private val json = io.lawallet.wallet.core.relaxedJson

        /** Parses and validates; null when the manifest isn't one this app can run. */
        fun parse(text: String): PluginManifest? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.valid() }
    }

    fun valid(): Boolean =
        ID.matches(id) && name.isNotBlank() && version.isNotBlank() && api == API &&
            relativePath(main) && (icon == null || relativePath(icon)) &&
            permissions.hosts.all { it.isNotBlank() && '/' !in it && ':' !in it } &&
            permissions.webLogin?.url?.toHttpUrlOrNull()?.isHttps != false
}

/**
 * A path inside the plugin's own folder. Plain names only: a URL parser also leaves the folder on `\`, `%2e%2e`, a
 * scheme or a leading space.
 */
internal fun relativePath(p: String) = PATH.matches(p) && p.split('/').none { it == ".." }
private val PATH = Regex("[A-Za-z0-9._@+-]+(/[A-Za-z0-9._@+-]+)*")

/**
 * Whether a plugin may call [url]: its host must be listed in the manifest, over HTTPS. [allowHttp] (debug builds)
 * also allows plain HTTP, so a plugin can be tried against a LAN server.
 */
fun hostAllowed(url: String, hosts: List<String>, allowHttp: Boolean = false): Boolean {
    val u = url.toHttpUrlOrNull() ?: return false
    if (!u.isHttps && !allowHttp) return false
    return u.host.lowercase() in hosts.map { it.lowercase() }
}
