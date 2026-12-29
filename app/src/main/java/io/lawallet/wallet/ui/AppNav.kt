package io.lawallet.wallet.ui

import io.lawallet.wallet.ui.screens.ServiceScreen
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.theme.LwShape
import androidx.compose.ui.platform.testTag
import io.lawallet.wallet.app.Updater
import io.lawallet.wallet.ui.screens.UpdatesScreen
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.ModalAction
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.lawallet.wallet.R
import io.lawallet.wallet.app.Diagnostics
import io.lawallet.wallet.core.diag.Trail
import io.lawallet.wallet.ui.theme.Glass
import androidx.compose.foundation.shape.CircleShape
import io.lawallet.wallet.ui.screens.DiagnosticsScreen
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.lawallet.wallet.BuildConfig
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.app.AuthState
import io.lawallet.wallet.app.PaymentNotice
import io.lawallet.wallet.ui.components.NavTabBar
import io.lawallet.wallet.ui.components.PaymentNoticePill
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.screens.*
import io.lawallet.wallet.ui.theme.LaWalletTheme
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.BackdropState
import io.lawallet.wallet.ui.theme.Brand
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.theme.ToneBackdrop
import io.lawallet.wallet.ui.theme.only
import io.lawallet.wallet.ui.components.ConfirmDialog
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.LwProgress
import io.lawallet.wallet.ui.theme.LocalHaze
import io.lawallet.wallet.ui.theme.glass
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.lawallet.wallet.ui.theme.LiveBlur
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

val LocalContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }
val LocalNav = staticCompositionLocalOf<NavHostController> { error("NavController not provided") }

/**
 * Suspends until the screen transition in progress has finished (one destination left on screen), capped in case
 * one never settles. Work that would cost frames mid-slide waits for it: the keyboard (imePadding relayouts every
 * frame of its own animation), the camera, network lookups that repaint the screen.
 */
suspend fun NavHostController.awaitSettled() {
    kotlinx.coroutines.withTimeoutOrNull(700) { visibleEntries.first { es -> es.count { it.destination.navigatorName == "composable" } <= 1 } }
}

/** False until this screen's enter transition has finished (see [awaitSettled]). */
@Composable
fun rememberSettled(): Boolean {
    val nav = LocalNav.current
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { nav.awaitSettled(); settled = true }
    return settled
}

/**
 * Leaves this screen when what it shows is gone (a wallet removed, a draft dropped). Pops only while this screen is
 * still on top: when the action that removed it already went back, popping again would take the screen below too.
 */
@Composable
fun LeaveWhenGone() {
    val nav = LocalNav.current
    val entry = androidx.compose.ui.platform.LocalLifecycleOwner.current as? androidx.navigation.NavBackStackEntry
    LaunchedEffect(Unit) { if (entry == null || nav.currentBackStackEntry?.id == entry.id) nav.popBackStack() }
}

/** Shared-element scopes: the layout around the NavHost, and the destination's own enter/exit. */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalDestScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** The user's avatar, which flies between Home's header and the profile screen. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedAvatar(): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val dest = LocalDestScope.current ?: return this
    return with(shared) {
        this@sharedAvatar.sharedElement(
            rememberSharedContentState("me-avatar"), dest,
            boundsTransform = { _, _ -> spring(dampingRatio = 0.82f, stiffness = 380f) },
            clipInOverlayDuringTransition = OverlayClip(CircleShape),
        )
    }
}

/** Home's address pill expands into the Lightning addresses screen's hero card (and folds back). */
@Composable
fun Modifier.sharedAddress(): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val dest = LocalDestScope.current ?: return this
    return with(shared) {
        this@sharedAddress.sharedBounds(
            rememberSharedContentState("me-address"), dest,
            boundsTransform = { _, _ -> spring(dampingRatio = 0.86f, stiffness = 360f) },
            clipInOverlayDuringTransition = OverlayClip(LwShape.Panel),
        )
    }
}

/** Routes mirror /wallet paths. */
/** Where an NFC-tapped payment's own prompt stands in for the app lock. */
private val PAY_ROUTES = setOf(R0.SEND_AMOUNT, R0.SEND_PREVIEW)

object R0 {
    const val LANDING = "landing"
    const val SIGNUP = "signup"
    const val CREATE_ACCOUNT = "create-account"
    const val CREATE_PASSKEY = "create-passkey"
    const val LOGIN = "login"
    const val LOGIN_NOSTR = "login/nostr"
    const val LOGIN_BUNKER = "login/bunker"
    const val LOGIN_EMAIL = "login/email"
    const val EMAIL_AUTH = "auth/email?token={token}&host={host}"
    const val WELCOME = "welcome"
    const val HOME = "home"
    const val PROFILE = "profile"
    const val ADDRESSES = "addresses"
    const val SEND = "send"
    const val SEND_AMOUNT = "send/amount"
    const val SEND_PREVIEW = "send/preview"
    const val SEND_SUMMARY = "send/summary"
    const val CASHOUT_AMOUNT = "cashout/amount"
    const val CASHOUT_REVIEW = "cashout/review"
    fun cashOutOrder(id: String) = "cashout/order/$id"
    /** A swap between the user's wallets; [from]: the rail it starts on (`onchain`, `lightning`, `usdt-tron`) and its [wallet]. */
    fun convert(from: String? = null, wallet: String? = null) = "convert" + (from?.let { "?from=$it" + (wallet?.let { w -> "&wallet=$w" } ?: "") } ?: "")
    const val CONVERT_REVIEW = "convert/review"
    fun convertOrder(id: String) = "convert/order/$id"
    const val RECEIVE = "receive"
    /** Receive opened on its Onchain page. */
    const val RECEIVE_ONCHAIN = "receive/onchain"
    const val RECEIVE_AMOUNT = "receive/amount"
    const val RECEIVE_INVOICE = "receive/invoice"
    const val RECEIVE_SUMMARY = "receive/summary"
    const val SCAN = "scan"
    const val WITHDRAW = "withdraw"
    const val CASHU = "cashu"
    const val CLAIM = "claim-username"
    const val SETTINGS = "settings"
    const val CARDS = "settings/cards"
    const val SECURITY = "settings/security"
    const val LOCKING = "settings/locking"
    const val REMOTE_WALLETS = "settings/remote-wallets"
    const val REMOTE_WALLET_ADD = "settings/remote-wallets-add"
    const val CURRENCIES = "settings/currencies"
    const val PAYMENTS = "settings/payments"
    const val SWAP_PROVIDERS = "settings/swap-providers"
    const val SWAP_PROVIDER = "$SWAP_PROVIDERS/{id}"
    fun swapProvider(id: String) = "$SWAP_PROVIDERS/$id"
    const val INSTANCE = "settings/instance"
    const val DIAGNOSTICS = "settings/diagnostics"
    const val UPDATES = "settings/updates"
    const val FEEDBACK = "settings/feedback"
    const val PLUGINS = "settings/plugins"
    const val PLUGIN_ADD = "settings/plugins/add?url={url}"
    fun pluginAdd(url: String) = "settings/plugins/add?url=${android.net.Uri.encode(url)}"
    fun activity(hash: String) = "activity/$hash"
    fun activate(id: String) = "activate/$id"
    fun emailAuth(token: String, host: String) = "auth/email?token=$token&host=${android.net.Uri.encode(host)}"
    fun remoteWallet(id: String) = "settings/remote-wallets/$id"
    fun addRemoteWallet(step: String) = "$REMOTE_WALLET_ADD?step=$step"
    fun aliasTarget(username: String) = "addresses/forward/$username"
    fun sweep(from: String, to: String) = "sweep/$from/$to"
    const val ONCHAIN_ADD = "onchain/add"
    const val ONCHAIN_CREATE = "onchain/create"
    const val ONCHAIN_IMPORT = "onchain/import"
    fun onchainWallet(id: String) = "onchain/wallet/$id"
    fun onchainBackup(id: String) = "onchain/backup/$id"
    fun onchainReceive(id: String) = "onchain/receive/$id"
    const val ONCHAIN_SEND = "onchain/send"
    /** Send from a given wallet (its detail's Send). */
    fun onchainSend(from: String) = "onchain/send?from=$from"
    const val ONCHAIN_SEND_AMOUNT = "onchain/send/amount"
    const val ONCHAIN_SEND_REVIEW = "onchain/send/review"
    const val ONCHAIN_SENT = "onchain/sent"
    const val ONCHAIN_PAYJOIN = "onchain/payjoin"
    fun onchainTx(walletId: String, txid: String) = "onchain/tx/$walletId/$txid"
    fun onchainPsbt(id: String) = "onchain/psbt/$id"
    const val ONCHAIN_MULTISIG = "onchain/multisig"
    const val ONCHAIN_SETTINGS = "settings/onchain"
    fun poll(slug: String) = "poll/$slug"
    const val USDT_ADD = "usdt/add"
    const val USDT_CREATE = "usdt/create"
    const val USDT_IMPORT = "usdt/import"
    fun usdtWallet(id: String) = "usdt/wallet/$id"
    fun usdtWithdraw(id: String, to: String? = null) = "usdt/withdraw/$id" + (to?.let { "?to=$it" } ?: "")
    /** Everything the wallet holds, USDT and fee coin, to one address. */
    fun usdtSweep(id: String) = "usdt/sweep/$id"
    fun usdtBackup(id: String) = "usdt/backup/$id"
    /** Buying the coin that pays wallet [id]'s network fees, with Lightning or USDT. */
    fun usdtGas(id: String) = "usdt/gas/$id"
    fun usdtReceive(id: String) = "usdt/receive/$id"
    const val USDT_SEND = "usdt/send"
    fun usdtSend(from: String) = "usdt/send?from=$from"
    const val USDT_SEND_AMOUNT = "usdt/send/amount"
    const val USDT_SEND_REVIEW = "usdt/send/review"
    const val USDT_SENT = "usdt/sent"
    fun usdtTx(walletId: String, txid: String) = "usdt/tx/$walletId/$txid"
    const val USDT_SETTINGS = "settings/usdt"
    fun ticker(a: io.lawallet.wallet.core.fx.Asset) = "ticker/${a.name}"
}

/** Deep links / notifications / NFC push routes or raw payloads here; the UI consumes them. */
object Intents {
    // Channels (not SharedFlows) so a link that arrives before the UI subscribes is not lost.
    val routes = Channel<String>(Channel.BUFFERED)
    val payloads = Channel<Payload>(Channel.BUFFERED)
}

/** Something to pay or open. [nfc]: read from a tag, so the pay screen says so and auto-pay may apply. */
data class Payload(val raw: String, val nfc: Boolean = false)

fun NavHostController.goHome() = navigate(R0.HOME) { popUpTo(0) { inclusive = true }; launchSingleTop = true }

/** After a login: resume a pending card activation (1h TTL), else [fallback] (postAuthPath). */
fun NavHostController.afterAuth(container: AppContainer, fallback: String = R0.HOME) {
    navigate(resumeRoute(container.prefs.pendingActivation) ?: fallback) { popUpTo(0) { inclusive = true } }
}

/** The card activation left pending before the login (id, saved-at ms), while it's under an hour old. */
internal fun resumeRoute(pending: Pair<String, Long>?, now: Long = System.currentTimeMillis()): String? =
    pending?.takeIf { now - it.second < 3_600_000 }?.first?.let { R0.activate(it) }

@Composable
fun LaWalletRoot(container: AppContainer) {
    val settings by container.session.settings.collectAsState()
    // The community keeps its name and images; its colours no longer style the app (the page tones do).
    // A cleared name comes back as "" (the instance stores the trimmed field): no community, so LaWallet's own logo.
    val brand = settings.let { Brand(it?.community_name?.trim()?.takeIf(String::isNotBlank), it?.logotype_url?.takeIf(String::isNotBlank), it?.isotypo_url?.takeIf(String::isNotBlank)) }
    LaWalletTheme(brand) {
        CompositionLocalProvider(LocalContainer provides container) {
            Box(Modifier.fillMaxSize().background(Lw.Night).semantics { testTagsAsResourceId = true }) {
                val auth by container.session.auth.collectAsState()
                when (auth) {
                    // The launch screen is the logo on Night, like the system splash before it: the light arrives with the app.
                    AuthState.Loading -> LoadingScreen()
                    else -> {
                        val loggedIn = auth == AuthState.LoggedIn
                        AppNavHost(container, loggedIn = loggedIn)
                        val locked by container.lock.locked.collectAsState()
                        // Nothing to guard before login (a lock left on from a removed wallet is reset with it).
                        LaunchedEffect(loggedIn) { if (!loggedIn) container.lock.locked.value = false }
                        val nfcHold by container.lock.nfcHold.collectAsState()
                        val nfcPaying by container.lock.nfcPaying.collectAsState()
                        if (locked && loggedIn && !nfcPaying) LockScreen(prompt = !nfcHold)
                        // On a tapped payment standing in for the lock, back asks for the lock before any other screen
                        // shows (predictive back would preview the one underneath). Composed after the NavHost, so it wins.
                        if (locked && loggedIn && nfcPaying) BackHandler { container.lock.nfcPaying.value = false }
                    }
                }
                // Outside the `when`: switching instances asks while the loading screen shows. Never over the app lock.
                val originPrompt by container.session.originPrompt.collectAsState()
                val covered by container.lock.locked.collectAsState()
                originPrompt?.takeIf { !covered || auth != AuthState.LoggedIn }?.let { p ->
                    val (from, to) = listOf(p.instance, p.origin).map { it.substringAfter("://") }
                    ConfirmDialog(
                        stringResource(R.string.auth_origin_body, from, to), stringResource(R.string.auth_origin_trust, to),
                        { p.answer(true) }, { p.answer(false) }, Modifier.testTag("origin-prompt"),
                        title = stringResource(R.string.auth_origin_title), destructive = true,
                    )
                }
            }
        }
    }
}

// Shared-axis fades: the leaving screen is gone before the arriving one shows, so the two never
// cross-fade over each other (Receive's white QR ghosted over Home's balance card). Time-based, so a
// slow first frame (Home recomposing on pop) can't stretch the overlap back in.
private val ScreenOut = fadeOut(tween(90, easing = FastOutLinearInEasing))
private val ScreenIn = fadeIn(tween(210, delayMillis = 90, easing = LinearOutSlowInEasing))
private val ProfileFadeIn = fadeIn(tween(260, delayMillis = 60, easing = LinearOutSlowInEasing))
private val ProfileFadeOut = fadeOut(tween(160, easing = FastOutLinearInEasing))
private val PopIn = ScreenIn + slideInHorizontally(tween(280, easing = EaseOutCubic)) { -it / 14 }
private val PopOut = ScreenOut + slideOutHorizontally(tween(280, easing = EaseOutCubic)) { it / 10 }

/** Publishes this tab screen's enter/exit progress (ScreenIn/ScreenOut timing) for the tab bar's alpha. */
@Composable
private fun AnimatedContentScope.TrackTab(route: String, into: MutableMap<String, State<Float>>) {
    val shown = transition.animateFloat(
        { if (targetState == EnterExitState.Visible) tween(210, delayMillis = 90, easing = LinearOutSlowInEasing) else tween(90, easing = FastOutLinearInEasing) },
        label = "tab",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    DisposableEffect(shown) { into[route] = shown; onDispose { into.remove(route) } }
}

/**
 * The bar's alpha is the tab screens' own enter/exit progress, so it moves with them, back swipe
 * included (`route` only flips once the swipe is released, so a route-driven bar lagged behind).
 * Its own composable: [shown] changes mid-swipe, and recomposing AppNavHost then breaks NavHost's
 * gesture seek (Receive went back to sitting opaque over Home).
 */
@Composable
private fun TabBar(route: String?, shown: Map<String, State<Float>>, nav: NavHostController, haze: HazeState?, modifier: Modifier) {
    if (shown.isEmpty()) return
    val c = LocalContainer.current
    val client by c.wallet.client.collectAsState()
    val settings by c.session.settings.collectAsState()
    // Home's activity sheet rising swaps the tabs for search + filters, 1:1 with the finger.
    // Only Lightning has the sheet: swiping to Onchain swaps the search back to the tabs, 1:1 with the pager.
    val sheet = { if (route == R0.HOME) ActivitySearch.sheet * HomePager.weight(LIGHTNING) else ActivitySearch.sheet }
    // The Lightning wallet list open reaches down here: the bar fades and drops out for it.
    val deck = { if (route == R0.HOME) io.lawallet.wallet.ui.screens.HomeLightningAddress.deck().coerceIn(0f, 1f) * HomePager.weight(LIGHTNING) else 0f }
    val deckOut by remember(route) { derivedStateOf { deck() >= 0.5f } }
    val tabs by remember(route) { derivedStateOf { sheet() < 1f } }
    val search by remember(route) { derivedStateOf { sheet() > 0f } }
    val context = LocalContext.current
    // On Onchain and USDT, Home's Receive / Send act for that page's primary wallet (or add one).
    // derivedStateOf: HomePager.page reads the live swipe offset, which would recompose the bar every swipe frame.
    val homePage by remember { derivedStateOf { HomePager.page } }
    val usdtPage = route == R0.HOME && homePage == USDT
    val tokenWallets by c.tokens.wallets.collectAsState()
    val usdtPrimary = tokenWallets.firstOrNull { it.isPrimary }
    val onchainPage = route == R0.HOME && homePage == ONCHAIN
    val onchainWallets by c.onchain.wallets.collectAsState()
    val onchainPrimary = onchainWallets.firstOrNull { it.isPrimary }
    // Home's address drop-down covers everything: the bar fades out under it (and leaves once gone, taking no taps).
    val overlay by animateFloatAsState(if (route == R0.HOME && AddressPickerOverlay.open) 1f else 0f, tween(180), label = "pickerOverlay")
    // Both tabs composed = switching tabs: the bar stays put.
    Box(modifier.graphicsLayer {
        val d = deck()
        alpha = (if (shown.size > 1) 1f else shown.values.maxOfOrNull { it.value } ?: 0f) * (1f - overlay) * (1f - (d * 2f).coerceAtMost(1f))
        translationY = d * 48.dp.toPx()
    }, contentAlignment = Alignment.BottomCenter) {
        if (tabs && overlay < 1f && !deckOut) NavTabBar(
            onReceive = {
                when {
                    usdtPage -> nav.navigate(usdtPrimary?.let { R0.usdtReceive(it.id) } ?: R0.USDT_ADD) { launchSingleTop = true }
                    onchainPage -> nav.navigate(R0.RECEIVE_ONCHAIN) { launchSingleTop = true }
                    else -> nav.navigate(R0.RECEIVE) { launchSingleTop = true }
                }
            },
            onSend = {
                when {
                    usdtPage -> { c.flow.usdtSend = null; nav.navigate(usdtPrimary?.let { R0.usdtSend(it.id) } ?: R0.USDT_ADD) { launchSingleTop = true } }
                    onchainPage -> nav.navigate(if (onchainPrimary == null) R0.ONCHAIN_ADD else R0.ONCHAIN_SEND) { launchSingleTop = true }
                    else -> nav.navigate(R0.SEND) { launchSingleTop = true }
                }
            },
            onScan = { nav.navigate(R0.SCAN) { launchSingleTop = true } },
            haze = haze,
            // On Lightning, a free address has nothing to receive into or send from; an alias only forwards.
            canReceive = usdtPage || onchainPage || (!(route == R0.HOME && HomeLightningAddress.free) && (client != null || settings?.lncurlAutoCreate == true)),
            canSend = usdtPage || onchainPage || (!(route == R0.HOME && (HomeLightningAddress.free || HomeLightningAddress.alias)) && client != null),
            // Home tints it with the page tone, blending 1:1 with the swipe (Bitcoin orange ⇄ Lightning blue).
            accent = if (route == R0.HOME) ({ pageTone() }) else null,
            modifier = Modifier.graphicsLayer {
                val p = sheet()
                alpha = (1f - p * 2f).coerceIn(0f, 1f)
                translationY = p * 56.dp.toPx()
                scaleX = 1f - 0.1f * p; scaleY = scaleX
            },
        )
        // Outside the NavHost, so it takes Home's page tone here.
        if (search) CompositionLocalProvider(LocalTone provides PAGE_TONES[homePage]) { ActivitySearchBar(
            haze,
            Modifier.graphicsLayer {
                val p = sheet()
                alpha = ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
                translationY = (1f - p) * 56.dp.toPx()
            },
        ) }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun AppNavHost(container: AppContainer, loggedIn: Boolean) {
    val nav = rememberNavController()
    // Also with a plugin already installed: its wallet's card opens the Plugins screen.
    val plugins = remember { BuildConfig.DEBUG || BuildConfig.PLUGINS || container.plugins.installed.value.isNotEmpty() }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    // The route pattern (`activity/{hash}`), never its arguments. Traced over the transition and
    // the screen's first load; the transaction waits for its `nwc.request` children (deadline in Diagnostics.screen).
    LaunchedEffect(route) {
        route ?: return@LaunchedEffect
        Trail.add("navigation", route)
        io.lawallet.wallet.core.diag.Perf.screen(route)
        val tx = Diagnostics.screen(route)
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            nav.awaitSettled()
            // The enter transition's frames (count, jank, p90/p99, main thread vs GPU) on the screen's transaction.
            io.lawallet.wallet.core.diag.Perf.settled().forEach { (k, v) -> tx?.setMeasurement(k, v) }
            delay((1000 - (android.os.SystemClock.elapsedRealtime() - t0)).coerceAtLeast(0))
        } finally { tx?.finish() }
    }
    var notice by remember { mutableStateOf<PaymentNotice?>(null) }
    // A plugin asked to sign in (Settings → Plugins, or a session that expired): its web login opens over everything.
    val pluginLogin by container.plugins.loginRequest.collectAsState()
    pluginLogin?.let { PluginLoginDialog(it) }
    // A plugin waiting on an answer (a security code before a payment…): asked right where the user is.
    val pluginPrompt by container.plugins.promptRequest.collectAsState()
    pluginPrompt?.let { CompositionLocalProvider(LocalNav provides nav) { PluginPromptDialog(it) } } // its field focuses itself

    // Logging in navigates from the auth screens themselves (welcome / pending activation);
    // here we only bounce to the landing page when the session ends.
    LaunchedEffect(loggedIn) {
        if (!loggedIn && route != null && route !in PUBLIC_ROUTES) nav.navigate(R0.LANDING) { popUpTo(0) { inclusive = true } }
    }
    LaunchedEffect(Unit) {
        Intents.routes.receiveAsFlow().collect { r ->
            // Already there: even launchSingleTop swaps in a fresh copy of the screen (state lost, a fade).
            if (nav.currentDestination?.route == r) return@collect
            // Read now: this collector outlives a login (restarting it could drop a route it had already taken).
            if (container.session.auth.value == AuthState.LoggedIn || r.startsWith("activate/")) nav.navigate(r) { launchSingleTop = true }
        }
    }
    LaunchedEffect(loggedIn) {
        Intents.payloads.receiveAsFlow().collect { p ->
            handleScanPayload(container, nav, p.raw, viaNfc = p.nfc)
            container.lock.nfcRouted(nav.currentDestination?.route in PAY_ROUTES)
        }
    }
    LaunchedEffect(route) { route?.let { container.lock.onRoute(it in PAY_ROUTES) } }
    LaunchedEffect(loggedIn) {
        if (loggedIn) container.wallet.notices.collect { n -> notice = n; delay(2660); if (notice?.id == n.id) notice = null }
    }

    val haze = if (LiveBlur) rememberHazeState() else null
    val tabShown = remember { mutableStateMapOf<String, State<Float>>() }
    // The page's light: the route's tone, cross-fading as the route changes. Home and Receive follow their pager, 1:1
    // with the swipe. Read at draw time only: recomposing AppNavHost mid-transition breaks NavHost's gesture seek (see TabBar).
    val backdrop = remember { BackdropState() }
    LaunchedEffect(route) {
        backdrop.show(
            when (route) {
                null -> return@LaunchedEffect
                R0.HOME -> ({ pageWeight(it, HomePager.position) })
                R0.RECEIVE, R0.RECEIVE_ONCHAIN -> ({ pageWeight(it, ReceivePager.position) })
                else -> only(toneOf(route, entry?.arguments))
            },
        )
    }
    CompositionLocalProvider(LocalNav provides nav, LocalHaze provides haze) {
        Box(Modifier.fillMaxSize()) {
          // Everything the floating glass (tab bar, notices) frosts over: the light + the current screen.
          Box(Modifier.fillMaxSize().then(if (haze != null) Modifier.hazeSource(haze) else Modifier)) {
            ToneBackdrop(weight = backdrop::weight)
            // Fixed for the NavHost's lifetime: changing it would reset the back stack on login
            // (skipping the welcome screen / pending activation).
            val start = remember { if (loggedIn) R0.HOME else R0.LANDING }
            SharedTransitionLayout(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalSharedScope provides this) {
            NavHost(
                nav, startDestination = start, modifier = Modifier.fillMaxSize().safeDrawingPadding(),
                enterTransition = { ScreenIn + slideInHorizontally(tween(280, easing = EaseOutCubic)) { it / 10 } },
                exitTransition = { ScreenOut + slideOutHorizontally(tween(280, easing = EaseOutCubic)) { -it / 14 } },
                popEnterTransition = { PopIn },
                popExitTransition = { PopOut },
                // The back *gesture* (gesture nav + predictive back) has its own transitions, which
                // default to something else: Receive stayed opaque over Home for the whole swipe.
                predictivePopEnterTransition = { PopIn },
                predictivePopExitTransition = { PopOut },
            ) {
                screen(R0.LANDING) { LandingScreen() }
                screen(R0.SIGNUP) { SignupChoiceScreen() }
                screen(R0.CREATE_ACCOUNT) { CreateAccountScreen() }
                screen(R0.CREATE_PASSKEY) { CreatePasskeyScreen() }
                screen(R0.LOGIN) { LoginScreen() }
                screen(R0.LOGIN_NOSTR) { NostrLoginScreen() }
                screen(R0.LOGIN_BUNKER) { BunkerLoginScreen() }
                screen(R0.LOGIN_EMAIL) { EmailLoginScreen() }
                screen(R0.EMAIL_AUTH) { EmailAuthScreen(it.arguments?.getString("token").orEmpty(), it.arguments?.getString("host").orEmpty()) }
                screen(R0.WELCOME) { WelcomeScreen() }
                // Home ↔ profile is a plain cross-fade, so the avatar flying between them is the motion.
                screen(
                    R0.HOME,
                    // Profile and Addresses grow out of Home's header (shared elements): plain fades around them.
                    exitTransition = { if (targetState.destination.route in setOf(R0.PROFILE, R0.ADDRESSES)) ProfileFadeOut else null },
                    popEnterTransition = { if (initialState.destination.route in setOf(R0.PROFILE, R0.ADDRESSES)) ProfileFadeIn else null },
                ) { TrackTab(R0.HOME, tabShown); CompositionLocalProvider(LocalDestScope provides this) { HomeScreen() } }
                screen(
                    R0.PROFILE,
                    enterTransition = { ProfileFadeIn }, popExitTransition = { ProfileFadeOut },
                ) { CompositionLocalProvider(LocalDestScope provides this) { ProfileScreen() } }
                screen(
                    R0.ADDRESSES,
                    enterTransition = { ProfileFadeIn }, popExitTransition = { ProfileFadeOut },
                ) { CompositionLocalProvider(LocalDestScope provides this) { LightningAddressesScreen() } }
                screen("activity/{hash}") { ActivityDetailScreen(it.arguments?.getString("hash").orEmpty()) }
                screen(R0.SEND) { SendRecipientScreen() }
                screen(R0.SEND_AMOUNT) { SendAmountScreen() }
                screen(R0.SEND_PREVIEW) { SendPreviewScreen() }
                screen(R0.SEND_SUMMARY) { SendSummaryScreen() }
                screen(R0.CASHOUT_AMOUNT) { CashOutAmountScreen() }
                screen(R0.CASHOUT_REVIEW) { CashOutReviewScreen() }
                screen("cashout/order/{id}") { CashOutOrderScreen(it.arguments?.getString("id").orEmpty()) }
                screen("convert?from={from}&wallet={wallet}", arguments = listOf(navArgument("from") { nullable = true; defaultValue = null }, navArgument("wallet") { nullable = true; defaultValue = null })) {
                    ConvertScreen(it.arguments?.getString("from"), it.arguments?.getString("wallet"))
                }
                screen(R0.CONVERT_REVIEW) { ConvertReviewScreen() }
                screen("convert/order/{id}") { ConvertOrderScreen(it.arguments?.getString("id").orEmpty()) }
                screen(R0.RECEIVE) { ReceiveScreen(LIGHTNING) }
                screen(R0.RECEIVE_ONCHAIN) { ReceiveScreen(ONCHAIN) }
                screen(R0.RECEIVE_AMOUNT) { ReceiveAmountScreen() }
                screen(R0.RECEIVE_INVOICE) { ReceiveInvoiceScreen() }
                screen(R0.RECEIVE_SUMMARY) { ReceiveSummaryScreen() }
                screen(R0.SCAN) { ScanScreen() }
                screen(R0.WITHDRAW) { WithdrawScreen() }
                screen(R0.CASHU) { CashuScreen() }
                screen("${R0.CLAIM}?from={from}&bonus={bonus}") { ClaimUsernameScreen(it.arguments?.getString("from"), it.arguments?.getString("bonus") == "1") }
                screen("activate/{id}") { ActivateScreen(it.arguments?.getString("id").orEmpty()) }
                screen(R0.SETTINGS) { TrackTab(R0.SETTINGS, tabShown); SettingsScreen() }
                screen(R0.CARDS) { CardsScreen() }
                screen(R0.SECURITY) { SecurityScreen() }
                screen(R0.LOCKING) { LockingScreen() }
                screen(R0.REMOTE_WALLETS) { RemoteWalletsScreen() }
                screen("${R0.REMOTE_WALLET_ADD}?step={step}") { AddRemoteWalletScreen(it.arguments?.getString("step")) }
                screen("sweep/{from}/{to}") { SweepScreen(it.arguments?.getString("from").orEmpty(), it.arguments?.getString("to").orEmpty()) }
                screen("addresses/forward/{username}") { AliasTargetScreen(it.arguments?.getString("username").orEmpty()) }
                screen("settings/remote-wallets/{id}") { RemoteWalletDetailScreen(it.arguments?.getString("id").orEmpty()) }
                screen(R0.ONCHAIN_ADD) { AddOnchainWalletScreen() }
                screen(R0.ONCHAIN_CREATE) { CreateOnchainWalletScreen() }
                screen(R0.ONCHAIN_IMPORT) { ImportOnchainWalletScreen() }
                screen("onchain/wallet/{id}") { OnchainWalletDetailScreen(it.arguments?.getString("id").orEmpty()) }
                screen("onchain/backup/{id}") { OnchainBackupScreen(it.arguments?.getString("id").orEmpty()) }
                screen("onchain/receive/{id}") { OnchainReceiveScreen(it.arguments?.getString("id").orEmpty()) }
                screen("${R0.ONCHAIN_SEND}?from={from}", arguments = listOf(navArgument("from") { nullable = true; defaultValue = null })) { OnchainSendScreen(it.arguments?.getString("from")) }
                screen(R0.ONCHAIN_SEND_AMOUNT) { OnchainSendAmountScreen() }
                screen(R0.ONCHAIN_SEND_REVIEW) { OnchainSendReviewScreen() }
                screen(R0.ONCHAIN_SENT) { OnchainSentScreen() }
                screen(R0.ONCHAIN_PAYJOIN) { OnchainPayjoinScreen() }
                screen("onchain/tx/{wallet}/{txid}") { OnchainTxScreen(it.arguments?.getString("wallet").orEmpty(), it.arguments?.getString("txid").orEmpty()) }
                screen("onchain/psbt/{id}") { OnchainPsbtScreen(it.arguments?.getString("id").orEmpty()) }
                screen(R0.ONCHAIN_MULTISIG) { CreateMultisigScreen() }
                screen(R0.ONCHAIN_SETTINGS) { OnchainSettingsScreen() }
                screen("ticker/{asset}") { TickerScreen(it.arguments?.getString("asset").orEmpty()) }
                screen(R0.USDT_ADD) { AddUsdtWalletScreen() }
                screen(R0.USDT_CREATE) { CreateUsdtWalletScreen() }
                screen(R0.USDT_IMPORT) { ImportUsdtWalletScreen() }
                screen("usdt/wallet/{id}") { UsdtWalletScreen(it.arguments?.getString("id").orEmpty()) }
                screen("usdt/backup/{id}") { UsdtBackupScreen(it.arguments?.getString("id").orEmpty()) }
                screen("usdt/gas/{id}") { BuyGasScreen(it.arguments?.getString("id").orEmpty()) }
                screen("usdt/receive/{id}") { UsdtReceiveScreen(it.arguments?.getString("id").orEmpty()) }
                screen("${R0.USDT_SEND}?from={from}", arguments = listOf(navArgument("from") { nullable = true; defaultValue = null })) { UsdtSendScreen(it.arguments?.getString("from")) }
                screen(R0.USDT_SEND_AMOUNT) { UsdtSendAmountScreen() }
                screen(R0.USDT_SEND_REVIEW) { UsdtSendReviewScreen() }
                screen(R0.USDT_SENT) { UsdtSentScreen() }
                screen("usdt/withdraw/{id}?to={to}") { UsdtWithdrawScreen(it.arguments?.getString("id").orEmpty(), it.arguments?.getString("to").orEmpty()) }
                screen("usdt/sweep/{id}") { UsdtSweepScreen(it.arguments?.getString("id").orEmpty()) }
                screen("usdt/tx/{wallet}/{txid}") { UsdtTxScreen(it.arguments?.getString("wallet").orEmpty(), it.arguments?.getString("txid").orEmpty()) }
                screen(R0.USDT_SETTINGS) { UsdtSettingsScreen() }
                screen(R0.CURRENCIES) { CurrenciesScreen() }
                screen(R0.PAYMENTS) { PaymentsScreen() }
                screen(R0.SWAP_PROVIDERS) { SwapProvidersScreen() }
                screen(R0.SWAP_PROVIDER) { ServiceScreen(it.arguments?.getString("id").orEmpty()) }
                screen(R0.INSTANCE) { InstanceScreen() }
                screen(R0.DIAGNOSTICS) { DiagnosticsScreen() }
                screen(R0.UPDATES) { UpdatesScreen() }
                screen(R0.FEEDBACK) { FeedbackScreen() }
                if (plugins) {
                    screen(R0.PLUGINS) { PluginsScreen() }
                    screen(R0.PLUGIN_ADD) { PluginAddScreen(it.arguments?.getString("url").orEmpty()) }
                }
                screen("poll/{slug}") { PollScreen(it.arguments?.getString("slug").orEmpty()) }
            }
            }
            }
          }
            TabBar(route, tabShown, nav, haze, Modifier.align(Alignment.BottomCenter))
            // Over the header row (avatar/logo), so the pill never covers the balance it is announcing.
            val offline by container.session.offline.collectAsState()
            AnimatedVisibility(offline && loggedIn, Modifier.align(Alignment.TopCenter).statusBarsPadding(), enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.clip(CircleShape).background(Glass.Dialog).testTag("offline-badge")) { io.lawallet.wallet.ui.components.Pill(stringResource(R.string.offline_mode), Lw.Warning) }
            }
            // Only read while a notice shows; derived so a page swipe doesn't recompose the NavHost's parent every frame.
            val offLightning by remember { derivedStateOf { HomePager.page != LIGHTNING } }
            // Home shows payments on its own balance (cue + odometer), so the pill stays away there.
            // …except on its Onchain page, where the Lightning balance is out of sight.
            AnimatedVisibility(notice != null && (route != R0.HOME || offLightning), Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 14.dp), enter = fadeIn() + slideInVertically { -it }, exit = fadeOut() + slideOutVertically { -it }) {
                notice?.let { PaymentNoticePill(it.type, it.tx.amountSats, haze) }
            }
        }
    }
    // A card recovery moved this account to another key: tell the old owner until they acknowledge.
    val me by container.session.me.collectAsState()
    if (loggedIn) me?.accountTransfer?.let { AccountTransferredDialog(it) }
    // The last run ended in a crash / ANR / kill and reports are off: ask once.
    val crashed by Diagnostics.prompt.collectAsState()
    if (crashed.isNotEmpty()) CrashReportDialog()
    // Checked on every app open (LaWalletApp); "Later" keeps that version quiet, a newer one prompts again.
    // Local debug builds are always "1.0.0" and can't install a release over themselves: no prompt (-PselfUpdate keeps it).
    val update by container.updater.state.collectAsState()
    val laterTapped by container.updater.dismissed.collectAsState()
    val localDebug = BuildConfig.DEBUG && !BuildConfig.SELF_UPDATE
    (update as? Updater.State.Available)?.takeIf { !localDebug && it.version != laterTapped && route != R0.UPDATES }?.let { UpdateDialog(it, container, nav) }
}

@Composable
private fun UpdateDialog(available: Updater.State.Available, container: AppContainer, nav: NavHostController) {
    val activity = androidx.activity.compose.LocalActivity.current
    LwAlertDialog(
        onDismissRequest = { container.updater.dismissed.value = available.version },
        title = { DialogTitle(stringResource(R.string.update_prompt_title)) },
        text = {
            Txt(
                if (available.via == Updater.Via.PLAY) stringResource(R.string.update_available_play)
                else stringResource(R.string.update_prompt_body, available.version, BuildConfig.VERSION_NAME),
                color = Lw.Text2,
            )
        },
        confirmButton = {
            ModalAction(stringResource(R.string.update_prompt_update), {
                container.updater.dismissed.value = available.version
                // The download shows its progress on the Updates screen.
                if (available.via == Updater.Via.DOWNLOAD) nav.navigate(R0.UPDATES) { launchSingleTop = true }
                activity?.let { container.updater.start(it, container.scope) }
            }, Modifier.testTag("update-prompt-update"))
        },
    )
}

@Composable
private fun CrashReportDialog() {
    val context = LocalContext.current
    LwAlertDialog(
        onDismissRequest = { Diagnostics.decline() },
        title = { DialogTitle(stringResource(R.string.diag_prompt_title)) },
        text = { Txt(stringResource(R.string.diag_prompt_body), color = Lw.Text2) },
        confirmButton = { ModalAction(stringResource(R.string.diag_prompt_send), { Diagnostics.accept(context) }) },
    )
}

/**
 * A route's tone, by its subject: Bitcoin for onchain, Tether for USDT, Bank for cashing out to pesos, and Lightning
 * (the default) for Lightning and for LaWallet itself. The scanner keeps the tone of the Home page it opened from.
 */
internal fun toneOf(route: String?, args: android.os.Bundle? = null): Tone = when {
    route == null -> Tone.Lightning
    route.startsWith("onchain/") || route == R0.ONCHAIN_SETTINGS || route == R0.RECEIVE_ONCHAIN -> Tone.Bitcoin
    route.startsWith("usdt/") || route == R0.USDT_SETTINGS || route.startsWith(R0.SWAP_PROVIDERS) || route.startsWith("convert") -> Tone.Tether
    route.startsWith("cashout/") -> Tone.Bank
    route == R0.SCAN -> PAGE_TONES[HomePager.page]
    route.startsWith("ticker/") -> when (args?.getString("asset")) {
        io.lawallet.wallet.core.fx.Asset.USDT.name -> Tone.Tether
        io.lawallet.wallet.core.fx.Asset.BTC.name -> Tone.Bitcoin
        else -> Tone.Lightning // sats: opened from the Lightning page, under its bolt
    }
    route.startsWith("poll/") -> if (args?.getString("slug").orEmpty().startsWith("usdt")) Tone.Tether else Tone.Lightning
    else -> Tone.Lightning
}

/** [tone]'s share of the light on a pager of Home's pages at [position]: 1 on its own page, fading over a page's width. */
private fun pageWeight(tone: Tone, position: Float): Float = PAGE_TONES.indexOf(tone).let { if (it < 0) 0f else HomePager.weight(it, position) }

/** A destination in its page tone ([toneOf]), for everything composed in it: buttons, switches, focus lines, dialogs (a field's selection colours follow it too). */
private fun androidx.navigation.NavGraphBuilder.screen(
    route: String,
    arguments: List<androidx.navigation.NamedNavArgument> = emptyList(),
    enterTransition: (AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> EnterTransition?)? = null,
    exitTransition: (AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> ExitTransition?)? = null,
    popEnterTransition: (AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> EnterTransition?)? = enterTransition,
    popExitTransition: (AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> ExitTransition?)? = exitTransition,
    content: @Composable AnimatedContentScope.(androidx.navigation.NavBackStackEntry) -> Unit,
) = composable(route, arguments, enterTransition = enterTransition, exitTransition = exitTransition, popEnterTransition = popEnterTransition, popExitTransition = popExitTransition) { e ->
    CompositionLocalProvider(LocalTone provides toneOf(route, e.arguments)) { content(e) }
}

private val PUBLIC_ROUTES = setOf(R0.LANDING, R0.SIGNUP, R0.CREATE_ACCOUNT, R0.CREATE_PASSKEY, R0.LOGIN, R0.LOGIN_NOSTR, R0.LOGIN_BUNKER, R0.LOGIN_EMAIL, R0.EMAIL_AUTH, "activate/{id}")

/** The launch screen: the logo centred on Night, a progress bar under it, the version at the bottom. */
@Composable
fun LoadingScreen() {
    Box(Modifier.fillMaxSize()) {
        // The system splash's drawable at its own size (the 288dp canvas the system shows it on), so the hand-off doesn't jump.
        Image(painterResource(R.drawable.ic_splash), null, Modifier.align(Alignment.Center))
        LwProgress(Modifier.align(Alignment.Center).offset(y = 100.dp).width(160.dp).testTag("splash-progress"))
        Txt("v${BuildConfig.VERSION_NAME}", Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).testTag("splash-version"), size = 12.sp, color = Lw.Text2)
    }
}
