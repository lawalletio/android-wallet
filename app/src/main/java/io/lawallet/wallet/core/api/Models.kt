package io.lawallet.wallet.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// Shapes follow packages/sdk/src/types.ts (the route implementations), not the OpenAPI snapshot.

@Serializable
data class InstanceSettings(
    val domain: String? = null,
    val endpoint: String? = null,
    val brand_theme: String? = null,
    val brand_rounding: String? = null,
    val community_name: String? = null,
    val logotype_url: String? = null,
    val isotypo_url: String? = null,
    val community_cover_url: String? = null,
    val maintenance_enabled: String? = null,
    val lncurl_enabled: String? = null,
    val lncurl_auto_create: String? = null,
    /** JSON array of Blossom media servers (unset → Blossom.DEFAULT_SERVERS). */
    val blossom_servers: String? = null,
    val email_login_enabled: String? = null,
    /** Cash-out providers and the CBU/alias lookup: "true" when on, absent otherwise. */
    val integration_bullbitcoin: String? = null,
    val integration_wapu: String? = null,
    val integration_alias: String? = null,
    /** Swap providers (between onchain, Lightning and USDT). */
    val integration_fixedfloat: String? = null,
    val integration_nearintents: String? = null,
    val integration_sideshift: String? = null,
    val integration_changelly: String? = null,
    val integration_exolix: String? = null,
    val integration_bitcoinvn: String? = null,
    val integration_satora: String? = null,
    val integration_cow: String? = null,
    /** The SideShift account swaps are credited to: its public id, never its secret. */
    val sideshift_affiliate_id: String? = null,
) {
    /** Whether swap provider [id] is on: those that need the instance's account when it says so, the open ones unless it says "false". */
    fun convertOn(id: String) = when (id) {
        "fixedfloat" -> integration_fixedfloat == "true"; "sideshift" -> integration_sideshift == "true"; "changelly" -> integration_changelly == "true"
        "nearintents" -> integration_nearintents != "false"; "exolix" -> integration_exolix != "false"; "bitcoinvn" -> integration_bitcoinvn != "false"; "satora" -> integration_satora != "false"; "cow" -> integration_cow != "false"
        else -> false
    }
    val swapsEnabled get() = integration_bullbitcoin == "true" || integration_wapu == "true"
    val bankLookupEnabled get() = integration_alias == "true"
    /** Onchain BTC → ARS: Bull Bitcoin only. */
    val onchainSwapsEnabled get() = integration_bullbitcoin == "true"
    /** USDT → ARS (a Polygon USDT deposit): Wapu only. */
    val usdtSwapsEnabled get() = integration_wapu == "true"
    val emailLoginEnabled get() = email_login_enabled == "true"
    val lncurlAutoCreate get() = lncurl_auto_create == "true"
    val lncurlEnabled get() = lncurl_enabled == "true"
}

/** [email] is masked (`a•••e@example.com`); [displayName]/[picture] are null for a new or nameless account. */
@Serializable data class EmailLoginPreview(val isNew: Boolean = false, val email: String = "", val pubkey: String? = null, val displayName: String? = null, val picture: String? = null)
@Serializable data class EmailLoginVerify(val secretHex: String, val pubkey: String, val isNew: Boolean = false)

@Serializable data class VersionInfo(val currentVersion: String? = null)
@Serializable data class JwtResponse(val token: String, val expiresIn: JsonElement? = null)
@Serializable data class JwtInfo(val valid: Boolean = false, val pubkey: String? = null, val role: String? = null, val expiresAt: String? = null)

@Serializable data class CurrencyPrefs(val active: List<String>, val selected: String)

@Serializable
data class CurrentUser(
    val userId: String,
    val lightningAddress: String? = null,
    val nwcString: String? = null,
    val effectiveNwcString: String? = null,
    val primaryAddressMode: String? = null,
    val primaryUsername: String? = null,
    val currencyPrefs: CurrencyPrefs? = null,
    /** Null on servers without card recovery — hide the Security toggle. */
    val cardRecoveryEnabled: Boolean? = null,
    /** Set when a card recovery moved this account away; shown until dismissed. */
    val accountTransfer: AccountTransfer? = null,
) {
    /** The connection the wallet uses: effectiveNwcString || nwcString (wallet-nwc.ts). */
    val nwc: String? get() = effectiveNwcString?.takeIf { it.isNotBlank() } ?: nwcString?.takeIf { it.isNotBlank() }
}

@Serializable
data class WalletAddress(
    val username: String,
    val mode: String = "IDLE",
    val redirect: String? = null,
    val remoteWalletId: String? = null,
    val remoteWalletName: String? = null,
    val isPrimary: Boolean = false,
    val nwcMode: String = "NONE",
    val createdAt: String? = null,
)

@Serializable data class UsernameAvailability(val available: Boolean, val username: String = "")

@Serializable
data class RegistrationInvoice(
    val id: String = "",
    val bolt11: String = "",
    val paymentHash: String = "",
    val amountSats: Long = 0,
    val verify: String? = null,
    val expiresAt: String? = null,
    val free: Boolean = false,
)

@Serializable data class ClaimInvoiceResult(val success: Boolean = false, val lightningAddress: String? = null)

@Serializable
data class RemoteWallet(
    val id: String,
    val name: String,
    val type: String = "NWC",
    val status: String = "ACTIVE",
    val isDefault: Boolean = false,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val diedAt: String? = null,
    val diedReason: String? = null,
    val provider: String? = null,
    val lncurlServerUrl: String? = null,
    val receiveCapabilities: ReceiveCapabilities? = null,
    val isOwner: Boolean? = null,
    /** Where its credentials are kept, as the instance says ("local" / "backend" / "both"); read through [custody]. */
    @SerialName("custody") val custodyName: String? = null,
) {
    /** Who holds this wallet's credentials. The instance's own wallets (NWC, LNCurl) are [Custody.BOTH] unless it says otherwise. */
    val custody: Custody get() = Custody.entries.find { it.name.equals(custodyName, ignoreCase = true) } ?: Custody.BOTH
    val isActive: Boolean get() = status == "ACTIVE"
    /** A disposable LNCurl wallet (the instance's or one minted here), as opposed to a plain NWC connection. */
    val isLncurl: Boolean get() = provider == "lncurl"
    /** A wallet plugin's card in the deck (local, never on LaWallet): id `plugin:<plugin id>`, provider = plugin id. */
    val isPlugin: Boolean get() = type == PLUGIN

    companion object {
        const val PLUGIN = "PLUGIN"
        const val PLUGIN_PREFIX = "plugin:"
        /** The plugin id behind a deck card id, or null for a LaWallet wallet. */
        fun pluginIdOf(walletId: String) = walletId.takeIf { it.startsWith(PLUGIN_PREFIX) }?.removePrefix(PLUGIN_PREFIX)
    }
}

/** Where a remote wallet's credentials (its NWC connection, a plugin's session) are kept. The backend is always the LaWallet instance. */
enum class Custody {
    /** Only on this phone: the instance never holds a copy (a plugin wallet, like Fiwind). */
    LOCAL,
    /** Only on the instance, never revealed: the phone can't fetch them, so it can't pay from it. */
    BACKEND,
    /** On both: the instance keeps them, and the phone fetches and caches them to pay. */
    BOTH,
}

@Serializable data class ReceiveCapabilities(val lud21: Boolean = true, val nip57: Boolean = false, val receiptPubkey: String? = null, val reason: String? = null)
@Serializable data class ConnectionString(val connectionString: String)
@Serializable data class WalletBalance(val balanceSats: Long)

@Serializable data class CardDesign(val id: String = "", val imageUrl: String? = null, val description: String? = null)
@Serializable data class Ntag424Info(val cid: String? = null, val ctr: Long? = null)

@Serializable
data class WalletCard(
    val id: String,
    val design: CardDesign? = null,
    val ntag424: Ntag424Info? = null,
    val createdAt: String? = null,
    val title: String? = null,
    val lastUsedAt: String? = null,
    val username: String? = null,
    val remoteWalletId: String? = null,
    val defaultRemoteWalletId: String? = null,
    val kind: String = "SIMPLE",
    val blocked: Boolean = false,
    val disabled: Boolean = false,
)

@Serializable
data class ActivationPreview(
    val tokenId: String = "",
    val qrKind: String = "ONE_TIME",
    val status: String = "PENDING",
    val card: ActivationCard? = null,
    /** `RECOVER` for a card-manager recovery QR. Never trust the URL's `?tag`; this decides. */
    val purpose: String = "ACTIVATE",
)

@Serializable data class ActivationCard(val id: String = "", val title: String? = null, val kind: String = "SIMPLE", val design: CardDesign? = null)

@Serializable
data class ActivationClaim(
    val qrKind: String = "ONE_TIME",
    val card: ActivationCard? = null,
    val bonuses: ActivationBonuses? = null,
    val needsLightningAddress: Boolean = false,
    /** RECOVER only: `recovered`, or `same-account` (the card was already ours; nothing moved). */
    val outcome: String? = null,
    val recovery: RecoveredAccount? = null,
)

/** Addresses are full `user@domain`. */
@Serializable data class RecoverySide(val lightningAddresses: List<String> = emptyList(), val cards: Int = 0, val remoteWallets: Int = 0)

@Serializable
data class RecoveryCheck(
    val sameAccount: Boolean = false,
    val mergeRequired: Boolean = false,
    val existing: RecoverySide = RecoverySide(),
    val incoming: RecoverySide = RecoverySide(),
)

@Serializable data class RecoveredCard(val id: String, val title: String? = null, val designImageUrl: String? = null)
@Serializable data class RecoveredWallet(val id: String, val name: String, val isDefault: Boolean = false)

@Serializable
data class RecoveredAccount(
    val lightningAddresses: List<String> = emptyList(),
    val primaryAddress: String? = null,
    val cards: List<RecoveredCard> = emptyList(),
    val remoteWallets: List<RecoveredWallet> = emptyList(),
    val vouchers: Int = 0,
    val mergedIntoExisting: Boolean = false,
)

@Serializable
data class AccountTransfer(
    val id: String,
    val transferredAt: String,
    val cardTitle: String? = null,
    val lightningAddresses: List<String> = emptyList(),
    val cards: Int = 0,
    val remoteWallets: Int = 0,
)

@Serializable data class CardRecoverySetting(val cardRecoveryEnabled: Boolean)

@Serializable data class ActivationBonuses(val freeLightningAddress: Boolean = false, val sats: SatsBonus? = null)
@Serializable data class SatsBonus(val granted: Boolean = false, val amountSats: Long? = null)

@Serializable
data class PasskeyCredential(
    val id: String,
    val label: String? = null,
    val deviceType: String? = null,
    val backedUp: Boolean = false,
    val pubkey: String? = null,
    val createdAt: String? = null,
    val lastUsedAt: String? = null,
)

@Serializable data class PasskeyCredentials(val credentials: List<PasskeyCredential> = emptyList())
@Serializable data class PasskeyOptions(val options: JsonObject)

@Serializable
data class OAuthGrant(
    val id: String,
    val clientName: String,
    val scopes: List<String> = emptyList(),
    val spendLimitSats: Long? = null,
    val createdAt: String? = null,
    val lastUsedAt: String? = null,
)

@Serializable data class OAuthGrants(val grants: List<OAuthGrant> = emptyList())

@Serializable
data class NostrProfile(
    val pubkey: String,
    val name: String? = null,
    val displayName: String? = null,
    val picture: String? = null,
    val nip05: String? = null,
    val lud16: String? = null,
)

@Serializable data class NostrProfiles(val profiles: List<NostrProfile> = emptyList())

@Serializable
data class WalletNotification(
    val id: String,
    val name: String = "",
    val channel: String = "WEBHOOK",
    val action: String = "RECEIVED",
    val enabled: Boolean = true,
    val webhookUrl: String? = null,
    val kind: Int? = null,
    val pTag: String? = null,
    val relays: List<String>? = null,
    val nip44: Boolean? = null,
)

@Serializable data class ForwardDestination(val address: String, val allocationBps: Int)
@Serializable data class ForwardRevision(val number: Int = 0, val feeBps: Int = 0, val baseFeeSats: Double = 0.0, val destinations: List<ForwardDestination> = emptyList())

@Serializable
data class ReceiveAction(
    val eligible: Boolean = false,
    val reason: String? = null,
    val configured: Boolean = false,
    val enabled: Boolean = false,
    val pendingReceipts: Int = 0,
    val pendingAmountMsats: Long = 0,
    val revision: ForwardRevision? = null,
)

@Serializable data class PollOption(val id: String, val label: String)
@Serializable
data class Poll(
    val id: String = "",
    val slug: String = "",
    val title: String = "",
    val description: String? = null,
    /** RANKING | SINGLE_CHOICE | TEXT */
    val type: String = "RANKING",
    val options: List<PollOption> = emptyList(),
    val allowCustom: Boolean = false,
    /** False = one-time: locked after the first submit. */
    val updatable: Boolean = true,
    /** DRAFT | OPEN | CLOSED */
    val status: String = "OPEN",
) {
    val ranking get() = type == "RANKING"
    /** TEXT: a free-text question (no options), answered with one `custom:<text>` of up to 280 chars. */
    val freeText get() = type == "TEXT"
    val open get() = status == "OPEN"
}
/** [choices]: option ids, best first, or `custom:<text>`. */
@Serializable data class PollResponse(val choices: List<String> = emptyList(), val updatedAt: String? = null)
@Serializable data class PollState(val poll: Poll, val response: PollResponse? = null) {
    /** Option label for a stored choice (custom entries show their own text). */
    fun label(choice: String) = choice.removePrefix(CUSTOM).takeIf { choice.startsWith(CUSTOM) } ?: poll.options.firstOrNull { it.id == choice }?.label ?: choice
    val locked get() = response != null && !poll.updatable
    companion object { const val CUSTOM = "custom:" }
}
@Serializable data class PollSubmitted(val response: PollResponse)

// ---------- ARS cash-out (swaps.ts / alias.ts) ----------
/** A failed provider still answers, with null numbers and [error]. */
@Serializable data class SwapQuote(
    val provider: String, val sats: Long? = null, val arsPerBtc: Double? = null, val minArs: Double? = null, val error: String? = null,
    /** A USDT pay-in's quote (from [UsdtQuote]): fee-included USDT, and pesos per USDT. */
    val usdt: Double? = null, val arsPerUsdt: Double? = null,
)
/** `GET /api/wallet/swaps/usdt/quote`: fee-included USDT Wapu takes for the pesos; the order's own amount is binding. */
@Serializable data class UsdtQuote(val usdt: Double, val arsPerUsdt: Double, val minArs: Double? = null)
/** A USDT order's deposit as the server saw it land on chain, before Wapu confirms it. */
@Serializable data class UsdtPayinTx(val hash: String, val amountUsdt: Double = 0.0, val confirmations: Int = 0, val explorerUrl: String? = null)
/** [type] F = person, J = company. */
@Serializable data class BankOwner(val type: String? = null, val cuit: String? = null, val name: String = "")
@Serializable data class BankAccount(val cvu: String, val alias: String? = null, val bank: String? = null, val icon: String? = null, val owners: List<BankOwner> = emptyList())

@Serializable
data class Swap(
    val id: String,
    val provider: String,
    val externalId: String? = null,
    val destination: String = "",
    val holderName: String? = null,
    val amountArs: Double = 0.0,
    val amountSats: Long = 0,
    val bolt11: String = "",
    val paymentHash: String? = null,
    /** PENDING | COMPLETED | FAILED | EXPIRED | CANCELED. */
    val status: String = "PENDING",
    val providerStatus: String? = null,
    val receiptUrl: String? = null,
    val expiresAt: String? = null,
    val paidAt: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    /**
     * "lightning" (pays [bolt11]), "bitcoin" (Bull Bitcoin onchain: send [amountSats] to [payinAddress]) or a USDT
     * network such as "polygon" (Wapu: send [amountUsdt] to [payinAddress]).
     */
    val network: String = "lightning",
    val payinAddress: String? = null,
    /** The deposit as a `bitcoin:` URI; Bull Bitcoin's own, with a BIP-77 `pj=` when the order asked for payjoin. */
    val bip21: String? = null,
    /** USDT orders: the exact USDT to deposit, Wapu's fee included. */
    val amountUsdt: Double? = null,
    val payinTx: UsdtPayinTx? = null,
) {
    /** Paid with bitcoin onchain (Bull Bitcoin). */
    val onchain get() = network == "bitcoin"
    /** Paid with USDT on this network (Wapu); null for Lightning and bitcoin orders. */
    val usdtNetwork get() = io.lawallet.wallet.core.token.TokenNetwork.entries.firstOrNull { it.name.equals(network, ignoreCase = true) }
    val usdt get() = usdtNetwork != null
}
@Serializable data class SwapPage(val items: List<Swap> = emptyList(), val total: Int = 0)
