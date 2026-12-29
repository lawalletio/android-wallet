package io.lawallet.wallet.app

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import android.content.Context
import io.lawallet.wallet.core.auth.AmberSigner
import io.lawallet.wallet.core.auth.Passkeys
import io.lawallet.wallet.core.convert.BitcoinVnProvider
import io.lawallet.wallet.core.convert.CowProvider
import io.lawallet.wallet.core.convert.ExolixProvider
import io.lawallet.wallet.core.convert.FeelessService
import io.lawallet.wallet.core.convert.FeelessTransfer
import io.lawallet.wallet.core.convert.FixedFloatProvider
import io.lawallet.wallet.core.convert.NearIntentsProvider
import io.lawallet.wallet.core.convert.SatoraProvider
import io.lawallet.wallet.core.convert.SideShiftProvider
import io.lawallet.wallet.core.token.EvmChain
import io.lawallet.wallet.core.token.TokenNetwork
import io.lawallet.wallet.core.fx.YadioRates
import io.lawallet.wallet.core.ln.BoltcardPay
import io.lawallet.wallet.core.ln.Lnurl
import io.lawallet.wallet.core.ln.ScanRouter
import io.lawallet.wallet.core.store.Prefs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Hand-wired object graph — one instance per process. */
class AppContainer(
    context: Context,
    // Long-lived collectors live here: an exception escaping one is reported, not a process crash.
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Diagnostics.nonFatal(e) }),
    // Tests pass one that reaches a fake instance.
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build(),
) {
    val prefs = Prefs(context).also { io.lawallet.wallet.core.nwc.NwcClient.prefs = it }
    val activityBridge = ActivityBridge()
    val avatars = Avatars(context.applicationContext)
    val session = Session(prefs, http, scope, AmberSigner.Factory(context.applicationContext, activityBridge), avatars) { url ->
        // A remote signer asks for approval in the browser; it may come from a background request.
        runCatching { context.applicationContext.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    val plugins = io.lawallet.wallet.core.plugin.PluginRegistry(context.applicationContext, http, scope, allowHttp = io.lawallet.wallet.BuildConfig.DEBUG)
    val wallet = WalletRepository(session, prefs, http, scope)
    val remoteWallets = RemoteWalletRepository(session, prefs, plugins, http, wallet)
    val addressPurchases = AddressPurchases(session, prefs)
    val swaps = SwapRepository(context.applicationContext, session, prefs, wallet, scope)
    val rates = RatesRepository(YadioRates(http), prefs, scope)
    val market = io.lawallet.wallet.core.fx.MarketData(http, java.io.File(context.filesDir, "charts"))
    val lnurl = Lnurl(http)
    val scanRouter = ScanRouter(lnurl, plugins = io.lawallet.wallet.BuildConfig.DEBUG || io.lawallet.wallet.BuildConfig.PLUGINS) { bip39 }
    val cashuMint = io.lawallet.wallet.core.ln.CashuMint(http)
    val boltcardPay = BoltcardPay(lnurl)
    val passkeys = Passkeys({ session.api.value }, { session.instanceHost.substringBefore(':') })
    val flow = FlowStore()
    val lock = AppLock(prefs, activityBridge)
    val onchain = OnchainStore(context.applicationContext)
    val onchainWallets = OnchainRepository(context.applicationContext, onchain, scope, http)
    val tokens = TokenStore(context.applicationContext)
    val tokenWallets = TokenRepository(context.applicationContext, tokens, scope, http)
    private val polygon: suspend (String, ByteArray) -> ByteArray = { to, data -> (tokenWallets.chain(TokenNetwork.POLYGON) as EvmChain).read(to, data) }
    val convert = ConvertRepository(context.applicationContext, ConvertStore(context.applicationContext), session, wallet, onchainWallets, tokens, tokenWallets, scope)
        .also {
            val cow = CowProvider(http, read = polygon) { address, hash -> tokenWallets.sign(TokenNetwork.POLYGON, address, hash) }
            it.providers = listOf(FixedFloatProvider { method, body -> session.api.value.fixedFloat(method, body) }, SideShiftProvider(http) { session.settings.value?.sideshift_affiliate_id }, NearIntentsProvider(http), ExolixProvider(http), BitcoinVnProvider(http), SatoraProvider(http, cow, sells = { it.enabled().any { p -> p.id == cow.id } }, read = polygon), cow)
        }
    val usdtSends = UsdtSends(prefs, tokens, tokenWallets, convert, FeelessTransfer(polygon) { address, hash -> tokenWallets.sign(TokenNetwork.POLYGON, address, hash) })
        .also { it.services = listOf(FeelessService("payai", http, "https://facilitator.payai.network", credits = true), FeelessService("dexter", http, "https://x402.dexter.cash")) }
    init {
        // USD rides along with the USDT wallets: added with the first, gone with the last (if it came with them).
        scope.launch { tokens.wallets.map { it.isNotEmpty() }.distinctUntilChanged().collect { need ->
            val next = prefs.currencies.value.requireUsd(need)
            if (next != prefs.currencies.value) prefs.setCurrencies(next)
        } }
    }
    val bip353 by lazy { io.lawallet.wallet.core.btc.Bip353(http) }
    val bip39 by lazy { io.lawallet.wallet.core.btc.Bip39(context.resources.openRawResource(io.lawallet.wallet.R.raw.bip39_english).bufferedReader().readLines()) }
    val updater = Updater(context.applicationContext, http)
}
