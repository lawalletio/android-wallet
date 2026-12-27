package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.EmptyState
import io.lawallet.wallet.ui.components.AmountDisplay
import io.lawallet.wallet.ui.components.FieldCaption
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.TabSwitch
import io.lawallet.wallet.ui.components.TextPrompt
import io.lawallet.wallet.ui.components.toastError
import io.lawallet.wallet.ui.components.ConfirmDialog
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.SettingsSwitchRow
import io.lawallet.wallet.ui.components.lwSwitchColors
import io.lawallet.wallet.app.uniqueName
import io.lawallet.wallet.app.needsPrimary
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.key
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.ModalAction
import io.lawallet.wallet.ui.components.GlassIconButton
import io.lawallet.wallet.ui.components.autoFocus
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.AppContainer
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.ForwardDestination
import io.lawallet.wallet.core.api.HeldWallet
import io.lawallet.wallet.core.api.ReceiveAction
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.api.WalletNotification
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nwc.Lncurl
import io.lawallet.wallet.core.nwc.NwcUri
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.goHome
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.LwField
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.components.ErrorText
import io.lawallet.wallet.ui.components.GroupDivider
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.WalletMark
import androidx.compose.ui.draw.alpha
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.SettingsGroup
import io.lawallet.wallet.ui.components.SettingsHeader
import io.lawallet.wallet.ui.components.SettingsRow
import io.lawallet.wallet.ui.components.Spinner
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.copyToClipboard
import io.lawallet.wallet.ui.components.toast
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Glass
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import com.composables.icons.lucide.R as L

/**
 * Refreshes the remote wallets (cached, passed to [onList]) then each active one's balance into [balances] (null =
 * unavailable). Offline, balances load for the cached list. False if the list failed.
 */
internal suspend fun fetchRemoteWallets(c: AppContainer, onList: (List<RemoteWallet>) -> Unit, balances: MutableMap<String, Long?>): Boolean {
    val list = c.remoteWallets.fetch()?.also(onList)
    coroutineScope {
        (list ?: c.remoteWallets.cached).orEmpty().filter { it.isActive }.forEach { w -> launch { readWalletBalance(c, w.id, balances) } }
    }
    return list != null
}

/** Each remote wallet's balance (missing = loading, null = unavailable), filled from the last known figures so the
 *  cards show at once while live reads come in. */
@Composable
internal fun rememberWalletBalances(): SnapshotStateMap<String, Long?> {
    val c = LocalContainer.current
    return remember { mutableStateMapOf<String, Long?>().apply { putAll(c.remoteWallets.balances) } }
}

/** A live read of one wallet's balance into [balances]; a failure keeps the last figure if there is one. */
internal suspend fun readWalletBalance(c: AppContainer, id: String, balances: MutableMap<String, Long?>) {
    runCatching { c.remoteWallets.balance(id) }
        .onSuccess { balances[id] = it }
        .onFailure { if (balances[id] == null) balances[id] = null }
}

@Composable
fun RemoteWalletsScreen() {
    val c = LocalContainer.current
    val nav = LocalNav.current
    var wallets by remember { mutableStateOf(c.remoteWallets.cached) }
    val balances = rememberWalletBalances()
    var failed by remember { mutableStateOf(false) }
    val newId = rememberNewWallet()
    LaunchedEffect(Unit) { failed = !fetchRemoteWallets(c, { wallets = it }, balances) }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_remoteWallets), { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val list = wallets
            when {
                list == null && failed -> Column { Txt(stringResource(R.string.remoteWallets_list_errorTitle), weight = FontWeight.SemiBold); MutedText(stringResource(R.string.remoteWallets_list_tryAgain)) }
                list == null -> LoadingBox()
                list.isEmpty() -> EmptyState(L.drawable.lucide_ic_wallet, stringResource(R.string.remoteWallets_list_emptyTitle), stringResource(R.string.remoteWallets_list_emptyBody), Modifier.padding(vertical = 48.dp))
                else -> {
                    val active = list.filter { it.isActive }
                    val total = active.mapNotNull { balances[it.id] }.sum()
                    val totalReady = active.all { balances.containsKey(it.id) }
                    Column(Modifier.fillMaxWidth().card().padding(vertical = 24.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        MonoLabel(stringResource(R.string.rw_total_balance))
                        Spacer(Modifier.height(4.dp))
                        AmountDisplay(if (totalReady) Currencies.formatSats(total) else "—", "sats", size = 40.sp, unitSize = 16.sp, figureTag = "wallets-total")
                        Spacer(Modifier.height(4.dp))
                        MutedText(pluralStringResource(R.plurals.rw_wallet_count, list.size, list.size), size = 13.sp)
                    }
                    list.sortedWith(compareByDescending<RemoteWallet> { it.isDefault }.thenBy { !it.isActive }).forEach { w ->
                        key(w.id) {
                            NewWalletEntrance(w.id == newId, LwShape.Panel) {
                                WalletCard(w, if (w.isActive) balances[w.id] else null, loading = w.isActive && !balances.containsKey(w.id)) { nav.navigate(R0.remoteWallet(w.id)) }
                            }
                        }
                    }
                }
            }
        }
        LwButton(stringResource(R.string.rw_add), { nav.navigate(R0.REMOTE_WALLET_ADD) }, Modifier.fillMaxWidth().padding(16.dp).testTag("add-wallet"), BtnVariant.Primary, icon = L.drawable.lucide_ic_plus, size = BtnSize.Lg)
    }
}

/** The wallet just added (consumed once: coming back later doesn't replay its entrance). */
@Composable
internal fun rememberNewWallet(): String? {
    val c = LocalContainer.current
    return remember { c.flow.newWalletId.also { c.flow.newWalletId = null } }
}

/**
 * A just-added wallet's card: once [start] returns (the screen has landed), it rises in from below on a soft spring,
 * growing into place, while a halo in the page tone blooms behind it and fades.
 */
@Composable
internal fun NewWalletEntrance(isNew: Boolean, shape: Shape, start: suspend () -> Unit = { delay(320) }, ready: Boolean = true, content: @Composable () -> Unit) {
    if (!isNew) return content()
    val rise = remember { Animatable(0f) }
    val halo = remember { Animatable(0f) }
    var risen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        start()
        risen = true
        rise.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow))
    }
    // The halo blooms once the wallet is [ready]: with the rise for a created one, later for one still setting up.
    LaunchedEffect(risen && ready) {
        if (!risen || !ready) return@LaunchedEffect
        halo.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
        halo.animateTo(0f, tween(1100, delayMillis = 450, easing = LinearOutSlowInEasing))
    }
    val tint = LocalTone.current.base
    Box(
        Modifier
            .graphicsLayer {
                val p = rise.value
                alpha = p.coerceIn(0f, 1f)
                translationY = (1f - p) * 56.dp.toPx()
                scaleX = 0.9f + 0.1f * p; scaleY = scaleX
            }
            .drawBehind {
                if (halo.value <= 0f) return@drawBehind
                val grow = 6.dp.toPx() * halo.value
                val outline = shape.createOutline(Size(size.width + grow * 2, size.height + grow * 2), layoutDirection, this)
                translate(-grow, -grow) { drawOutline(outline, tint.copy(alpha = 0.28f * halo.value)) }
            },
    ) { content() }
}

@Composable
private fun WalletCard(w: RemoteWallet, balance: Long?, loading: Boolean, onClick: () -> Unit) {
    val tone = LocalTone.current
    val lncurl = w.isLncurl
    val accent = walletAccent(w)
    val dim = !w.isActive
    Row(
        Modifier.fillMaxWidth().card(LwShape.Panel)
            .clickable(onClick = onClick).padding(16.dp).testTag("wallet-${w.name}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            WalletMark(lncurl, 20.dp, Modifier.alpha(if (dim) 0.45f else 1f))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Txt(w.name, size = 16.sp, weight = FontWeight.Medium, maxLines = 1, color = if (dim) Lw.Text2 else Lw.Text)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (w.isDefault) Pill(stringResource(R.string.remoteWallets_list_primary), tone.light)
                when (w.status) {
                    "DEAD" -> Pill(stringResource(R.string.rw_dead), Lw.Danger)
                    "DISABLED" -> Pill(stringResource(R.string.remoteWallets_paused), Lw.Text2)
                    else -> Pill(if (lncurl) "LNCurl" else "NWC", accent)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            when {
                loading -> Spinner()
                balance != null -> {
                    Txt(Currencies.formatSats(balance), size = 18.sp, weight = FontWeight.SemiBold, modifier = Modifier.testTag("wallet-balance-${w.name}"))
                    Txt("sats", size = 12.sp, color = Lw.Text3)
                }
                else -> Txt("—", size = 18.sp, color = Lw.Text2)
            }
        }
        Spacer(Modifier.width(4.dp))
        LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.Text2)
    }
}

/** The non-primary address picked on Home's pill, if any. */
private fun pickedAddress(c: AppContainer) = c.wallet.addresses.value.find { it.username == c.wallet.selectedAddress.value && !it.isPrimary }

/** The address picked on Home's pill when it has no wallet of its own (not the primary, not forwarding): a new wallet takes it. */
internal fun unlinkedPickedAddress(c: AppContainer): String? =
    pickedAddress(c)?.takeIf { addressKind(it, c.remoteWallets.cached) == AddressKind.IDLE }?.username

/**
 * Optimistic add from Home: the card shows at once ([io.lawallet.wallet.app.FlowStore.pendingWallet]) while LaWallet
 * sets the wallet up in the app scope (leaving Home doesn't cancel it). Primary when there's none; an unlinked
 * picked address is routed into it. A failure takes the card away and says why.
 */
internal fun addWalletOptimistic(c: AppContainer, appContext: android.content.Context, name: String, lncurl: Boolean, primary: Boolean? = null, askName: Boolean = false, create: suspend (isDefault: Boolean) -> RemoteWallet) {
    val isDefault = primary ?: needsPrimary(c.remoteWallets.cached)
    val link = unlinkedPickedAddress(c)
    // Shown selected where it will be: the primary on the primary address, the picked address's wallet on one it takes.
    val selected = if (pickedAddress(c) != null) link != null else isDefault
    val shownName = uniqueName(name, c.remoteWallets.cached.orEmpty().mapTo(mutableSetOf()) { it.name })
    val pending = io.lawallet.wallet.app.FlowStore.PendingWallet("pending-${System.nanoTime()}", shownName, lncurl, selected, askName = askName)
    c.flow.pendingWallet.value = pending
    c.scope.launch {
        runCatching { create(isDefault) }.onSuccess { made ->
            // Named while it was being set up: the card keeps that name (local first) and LaWallet gets it after.
            val wanted = c.flow.pendingWallet.value?.takeIf { it.key == pending.key && it.renamed }?.name
            val created = c.remoteWallets.upsert(if (wanted != null) made.copy(name = wanted) else made).let { if (wanted != null) it.copy(name = wanted) else it }
            // Routed before the card turns real, so it never flickers unselected in between.
            if (link != null) runCatching { c.session.api.value.routeAddressToWallet(link, created.id) }.onSuccess { c.wallet.refreshAddresses() }
            c.flow.pendingWallet.update { p -> if (p?.key == pending.key) p.copy(created = created) else p }
            if (wanted != null && wanted != made.name) launch {
                runCatching { c.remoteWallets.withFreeName(wanted) { n -> c.session.api.value.updateRemoteWallet(made.id, name = n) } }
                    .onSuccess { c.remoteWallets.upsert(it) }
            }
            runCatching { c.session.refreshMe() } // the app's wallet connection follows a new primary
        }.onFailure { e ->
            if (c.flow.pendingWallet.value?.key == pending.key) c.flow.pendingWallet.value = null
            appContext.toast(e.message ?: appContext.getString(R.string.rw_create_failed))
        }
    }
}

/** Add a remote wallet: pick a source first (import NWC / disposable LNCurl), then fill its form. */
@Composable
fun AddRemoteWalletScreen(initialStep: String? = null) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val start = initialStep?.takeIf { it == "nwc" || it == "lncurl" } // opened from Home's add sheet: the choice is made
    var step by remember { mutableStateOf(start) } // null = choose, "nwc", "lncurl"
    var name by remember { mutableStateOf("") }
    var conn by remember { mutableStateOf("") }
    // Primary is opt-in, except for the first wallet (it has to be the primary). Cached list first, then the server's.
    var primary by remember { mutableStateOf(needsPrimary(c.remoteWallets.cached)) }
    var primaryTouched by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { c.session.api.value.remoteWallets() }.onSuccess { if (!primaryTouched) primary = needsPrimary(it) } }
    val fromHome = nav.previousBackStackEntry?.destination?.route == R0.HOME
    val appContext = LocalContext.current.applicationContext
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(start == "nwc") }
    var provider by remember { mutableStateOf(c.prefs.lncurlProvider ?: Lncurl.DEFAULT) }
    val invalid = "Invalid NWC connection string"
    // Name is optional: default to the URI's lud16, else its first relay host.
    val derivedName = remember(conn) { runCatching { NwcUri.parse(conn) }.getOrNull()?.let { it.lud16 ?: it.relays.firstOrNull()?.substringAfter("://")?.substringBefore('/') } ?: "Wallet" }
    val back = { if (step != null && start == null) { step = null; error = null; scanning = false } else nav.popBackStack() }
    androidx.activity.compose.BackHandler(step != null && start == null) { back() }
    fun submit(create: suspend () -> RemoteWallet) {
        busy = true; error = null
        scope.launch {
            runCatching { create() }.onSuccess { created ->
                // Back where we came from (Home's wallet list or Remote wallets) while the button still spins: the list
                // already holds the new wallet (cache) and plays its entrance. Busy stays on: this screen is leaving.
                c.remoteWallets.upsert(created)
                c.flow.newWalletId = created.id
                c.scope.launch { runCatching { c.session.refreshMe() } }
                if (fromHome) c.flow.revealWallets = true
                if (!nav.popBackStack()) nav.goHome()
            }.onFailure { error = it.message; busy = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(stringResource(when (step) { "nwc" -> R.string.rw_import_nwc; "lncurl" -> R.string.rw_create_disposable; else -> R.string.rw_add_title }), { back() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (step) {
                null -> {
                    MutedText(stringResource(R.string.rw_add_subtitle))
                    WalletMark(lncurl = false, size = 96.dp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp))
                    val ctx = LocalContext.current
                    AddWalletChoices(
                        onNwc = { step = "nwc"; scanning = true },
                        onLncurl = { provider = c.prefs.lncurlProvider ?: Lncurl.DEFAULT; step = "lncurl" },
                        // Its sign-in opens over whatever is showing; this screen steps back out of the way.
                        onPlugin = { signIn(c, ctx, it.manifest); if (!nav.popBackStack()) nav.goHome() },
                    )
                }
                "nwc" -> {
                    if (scanning) QrCamera({ error = it; scanning = false }) { raw ->
                        if (!scanning) return@QrCamera
                        scanning = false; conn = raw.trim()
                        error = if (runCatching { NwcUri.parse(conn) }.isFailure) invalid else null
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FieldCaption(stringResource(R.string.rw_connection))
                        LwField(conn, { conn = it.trim(); error = null }, Modifier.fillMaxWidth().testTag("wallet-nwc"), enabled = !busy, placeholder = { Txt(stringResource(R.string.rw_connection_hint), color = Lw.Text3) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), maxLines = 3,
                            trailingIcon = { Box(Modifier.size(48.dp).clickable(enabled = !busy) { scanning = !scanning; error = null }.testTag("wallet-scan"), contentAlignment = Alignment.Center) { LwIcon(if (scanning) L.drawable.lucide_ic_x else L.drawable.lucide_ic_scan_qr_code, size = 20.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.shared_nav_scan)) } }, label = stringResource(R.string.rw_connection))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FieldCaption(stringResource(R.string.rw_name_optional))
                        LwField(name, { name = it.take(64) }, Modifier.fillMaxWidth().testTag("wallet-name"), enabled = !busy, placeholder = { Txt(derivedName, color = Lw.Text3) }, singleLine = true, label = stringResource(R.string.rw_name_optional))
                    }
                    SettingsGroup { SettingsSwitchRow(stringResource(R.string.rw_make_primary), primary, { primaryTouched = true; primary = it }, enabled = !busy) }
                }
                "lncurl" -> {
                    MutedText(stringResource(R.string.rw_lncurl_body))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FieldCaption(stringResource(R.string.rw_name))
                        LwField(name, { name = it.take(64) }, Modifier.fillMaxWidth().autoFocus().testTag("wallet-name"), enabled = !busy, singleLine = true, label = stringResource(R.string.rw_name))
                    }
                    SettingsGroup { SettingsSwitchRow(stringResource(R.string.rw_make_primary), primary, { primaryTouched = true; primary = it }, enabled = !busy) }
                }
            }
            ErrorText(error)
        }
        when (step) {
            "nwc" -> LwButton(stringResource(R.string.rw_connect), {
                if (runCatching { NwcUri.parse(conn) }.isFailure) error = invalid
                else if (fromHome) {
                    // From Home: back at once, the card sets itself up in the list.
                    val n = name.ifBlank { derivedName }; val uri = conn; val p = primary
                    addWalletOptimistic(c, appContext, n, lncurl = false, primary = p) { d -> c.remoteWallets.withFreeName(n) { c.session.api.value.createNwcWallet(it, uri, "SEND_RECEIVE", d) } }
                    c.flow.revealWallets = true
                    nav.popBackStack()
                }
                else submit { c.remoteWallets.withFreeName(name.ifBlank { derivedName }) { c.session.api.value.createNwcWallet(it, conn, "SEND_RECEIVE", primary) } }
            }, Modifier.fillMaxWidth().padding(16.dp).testTag("wallet-connect"), BtnVariant.Primary, enabled = !busy && conn.isNotBlank(), loading = busy, size = BtnSize.Lg)
            "lncurl" -> LwButton(stringResource(R.string.rw_create), {
                val n = name.ifBlank { null }; val pr = provider; val p = primary
                if (fromHome) {
                    addWalletOptimistic(c, appContext, n ?: Lncurl.host(pr), lncurl = true, primary = p) { c.remoteWallets.createLncurl(pr, n, it) }
                    c.flow.revealWallets = true
                    nav.popBackStack()
                } else submit { c.remoteWallets.createLncurl(pr, n, p) }
            },
                Modifier.fillMaxWidth().padding(16.dp).testTag("create-lncurl"), BtnVariant.Primary, enabled = !busy, loading = busy, icon = L.drawable.lucide_ic_zap, size = BtnSize.Lg)
        }
    }
}

/** The two ways to add a wallet: import an NWC connection, or a disposable LNCurl one (when the instance runs LNCurl). */
@Composable
internal fun AddWalletChoices(onNwc: () -> Unit, onLncurl: () -> Unit, onPlugin: (io.lawallet.wallet.core.plugin.InstalledPlugin) -> Unit = {}) {
    val c = LocalContainer.current
    val settings by c.session.settings.collectAsState()
    var provider by remember { mutableStateOf(c.prefs.lncurlProvider ?: Lncurl.DEFAULT) }
    val plugins = addablePluginWallets()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        LwButton(stringResource(R.string.rw_import_nwc), onNwc, Modifier.fillMaxWidth().testTag("add-nwc"), BtnVariant.Primary, size = BtnSize.Lg, leading = { WalletMark(lncurl = false, size = 24.dp) })
        if (settings?.lncurlEnabled == true) Column {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LwButton(stringResource(R.string.rw_create_disposable), onLncurl, Modifier.weight(1f).testTag("add-lncurl"), BtnVariant.Glass, size = BtnSize.Lg, leading = { WalletMark(lncurl = true, size = 22.dp) })
                LncurlProviderMenu(provider) { provider = it; c.prefs.lncurlProvider = it }
            }
            MutedText(stringResource(R.string.rw_lncurl_via, Lncurl.host(provider)), Modifier.padding(start = 6.dp, top = 6.dp))
        }
        // An enabled wallet plugin (Settings → Plugins) is one more kind of wallet: picking it signs in to it.
        plugins.forEach { p ->
            LwButton(stringResource(R.string.plugins_create_wallet, p.manifest.name), { onPlugin(p) }, Modifier.fillMaxWidth().testTag("add-plugin-${p.id}"),
                BtnVariant.Glass, size = BtnSize.Lg, leading = { PluginIcon(p.id, url = p.candidate.iconUrl, size = 24.dp) })
        }
    }
}

/** The chevron beside "Create disposable LNCurl": pick lncurl.lol, Masize or a custom provider. */
@Composable
private fun LncurlProviderMenu(selected: String, onPick: (String) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val tone = LocalTone.current
    val label = stringResource(R.string.rw_lncurl_provider)
    val options = Lncurl.PRESETS + listOfNotNull((Lncurl.host(selected) to selected).takeIf { Lncurl.PRESETS.none { p -> p.second == selected } })
    Box {
        Box(
            Modifier.size(56.dp).glass(LwShape.Pill, GlassLevel.Strong).clip(LwShape.Pill).clickable(role = Role.Button) { open = true }.semantics { contentDescription = label }.testTag("lncurl-provider"),
            contentAlignment = Alignment.Center,
        ) { LwIcon(L.drawable.lucide_ic_chevron_down, size = 20.dp) }
        androidx.compose.material3.DropdownMenu(open, { open = false }, containerColor = Glass.Dialog, shape = LwShape.Control) {
            options.forEach { (name, url) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Column {
                            Txt(name, size = 15.sp, weight = if (url == selected) FontWeight.SemiBold else FontWeight.Normal)
                            Txt(Lncurl.host(url), size = 12.sp, color = Lw.Text3)
                        }
                    },
                    onClick = { open = false; onPick(url) },
                    trailingIcon = { if (url == selected) LwIcon(L.drawable.lucide_ic_check, size = 18.dp, tint = tone.light) },
                    modifier = Modifier.testTag("lncurl-provider-${Lncurl.host(url)}"),
                )
            }
            androidx.compose.material3.DropdownMenuItem(
                text = { Txt(stringResource(R.string.rw_lncurl_add_custom), size = 15.sp) },
                onClick = { open = false; adding = true },
                leadingIcon = { LwIcon(L.drawable.lucide_ic_plus, size = 18.dp, tint = Lw.Text2) },
                modifier = Modifier.testTag("lncurl-provider-custom"),
            )
        }
    }
    val invalid = stringResource(R.string.rw_lncurl_invalid)
    if (adding) TextPrompt(stringResource(R.string.rw_lncurl_add_custom), "", { adding = false }, saveLabel = stringResource(R.string.rw_lncurl_use), placeholder = "lncurl.example.com", maxLength = 200) { typed ->
        val origin = Lncurl.normalize(typed)
        if (origin == null) context.toast(invalid) else { adding = false; onPick(origin) }
    }
}

/** A receive protocol as a small round icon: lit when supported, dimmed when not; a tap says which and why. */
@Composable
private fun ProtocolBadge(@DrawableRes icon: Int, name: String, supported: Boolean, reason: String?) {
    val context = LocalContext.current
    val status = stringResource(if (supported) R.string.shared_protocol_supported else R.string.shared_protocol_notSupported)
    IconDisc(
        icon,
        Modifier.clip(LwShape.Pill)
            .clickable(role = Role.Button) { context.toast(listOfNotNull("$name · $status", reason?.takeIf { !supported }).joinToString("\n")) }
            .semantics { contentDescription = "$name: $status" },
        size = 28.dp, tint = if (supported) Lw.Success else Lw.Text3,
    )
}

/** Top-right status button: green "Live" with a pause icon, or muted "Paused" with a play icon; a tap flips it. */
@Composable
private fun StatusToggle(live: Boolean, busy: Boolean, onClick: () -> Unit) {
    val tint = if (live) Lw.Success else Lw.Text2
    Row(
        Modifier.height(40.dp).clip(LwShape.Pill).background(tint.copy(alpha = 0.14f)).border(1.dp, tint.copy(alpha = 0.35f), LwShape.Pill)
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick).padding(start = 12.dp, end = 16.dp).testTag("wallet-status-toggle"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) Spinner(18.dp, tint) else LwIcon(if (live) L.drawable.lucide_ic_pause else L.drawable.lucide_ic_play, size = 18.dp, tint = tint)
        Spacer(Modifier.width(8.dp))
        Txt(stringResource(if (live) R.string.remoteWallets_live else R.string.remoteWallets_paused), size = 15.sp, weight = FontWeight.SemiBold, color = tint)
    }
}

@Composable
fun RemoteWalletDetailScreen(id: String) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wallet by remember { mutableStateOf<RemoteWallet?>(null) }
    var notFound by remember { mutableStateOf(false) }
    var balance by remember { mutableStateOf(c.remoteWallets.balances[id]) }
    var connection by remember { mutableStateOf<String?>(null) }
    var showConn by remember { mutableStateOf(false) }
    val sensitiveGate = rememberSensitiveGate()
    var toggling by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<ReceiveAction?>(null) }
    var notifications by remember { mutableStateOf<List<WalletNotification>>(emptyList()) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf<HeldWallet?>(null) }
    var editingPlan by remember { mutableStateOf(false) }
    var addingHook by remember { mutableStateOf(false) }
    var custodySheet by remember { mutableStateOf(false) }
    val copied = stringResource(R.string.common_copied)
    val planSaved = stringResource(R.string.remoteWallets_forwarding_planSaved)
    suspend fun load() {
        val api = c.session.api.value
        runCatching { api.remoteWallet(id) }.onSuccess { wallet = it }.onFailure { notFound = true; return }
        runCatching { c.remoteWallets.balance(id) }.onSuccess { balance = it } // a failure keeps the cached figure
        connection = runCatching { api.remoteWalletConnectionString(id) }.getOrNull()
        action = runCatching { api.receiveAction(id) }.getOrNull()
        notifications = runCatching { api.remoteWalletNotifications(id) }.getOrDefault(emptyList())
    }
    LaunchedEffect(id) { load() }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(wallet?.name ?: stringResource(R.string.remoteWallets_detail_title), { nav.popBackStack() },
            titleAction = if (wallet == null) null else ({ GlassIconButton(L.drawable.lucide_ic_pencil, { renaming = true }, Modifier.testTag("wallet-rename"), size = 36.dp, contentDescription = stringResource(R.string.rw_rename)) }),
        ) {
            // Status as a toggle: says what it is (Live / Paused), the icon says what a tap does (pause / play).
            val w = wallet
            if (w != null && (w.isActive || w.status == "DISABLED")) StatusToggle(w.isActive, toggling) {
                toggling = true
                scope.launch {
                    runCatching { c.session.api.value.updateRemoteWallet(id, status = if (w.isActive) "DISABLED" else "ACTIVE") }.onFailure { context.toastError(it) }
                    c.remoteWallets.fetch(); load(); runCatching { c.session.refreshMe() }
                    toggling = false
                }
            }
        }
        val w = wallet
        if (w == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { if (notFound) MutedText(stringResource(R.string.remoteWallets_detail_notFound)) else Spinner() }; return@Column }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Box(Modifier.fillMaxWidth().card()) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    MonoLabel(stringResource(R.string.remote_wallet_balance))
                    AmountDisplay(balance?.let { Currencies.formatSats(it) } ?: "—", "sats", size = 36.sp, unitSize = 14.sp, figureTag = "wallet-balance")
                    val dead = !w.isActive && w.status != "DISABLED" // e.g. DEAD: nothing to toggle
                    if (w.isDefault || dead) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (w.isDefault) Pill(stringResource(R.string.remoteWallets_list_primary), LocalTone.current.light)
                            if (dead) Pill(w.status, Lw.Danger)
                        }
                    }
                }
                // What kind of wallet it is (LNCurl or NWC), as its mark in the corner.
                val lncurl = w.isLncurl
                Box(
                    Modifier.align(Alignment.TopStart).padding(14.dp).size(34.dp).clip(CircleShape).background(walletAccent(w).copy(alpha = 0.16f))
                        .semantics { contentDescription = if (lncurl) "LNCurl" else "NWC" }.testTag("wallet-kind"),
                    contentAlignment = Alignment.Center,
                ) { WalletMark(lncurl, 16.dp) }
                // Where its credentials are kept, opposite its kind; a tap explains it.
                Box(Modifier.align(Alignment.TopEnd).padding(14.dp)) { CustodyBadges(w.custody, w.name) { custodySheet = true } }
                if (custodySheet) CustodySheet(w) { custodySheet = false }
                w.receiveCapabilities?.let { caps ->
                    Row(Modifier.align(Alignment.BottomEnd).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ProtocolBadge(L.drawable.lucide_ic_badge_check, "LUD-21 (verify)", w.isActive, null)
                        ProtocolBadge(L.drawable.lucide_ic_zap, "NIP-57 (zaps)", caps.nip57, caps.reason)
                    }
                }
            }
            if (!w.isDefault && w.isActive) SettingsGroup {
                SettingsRow(stringResource(R.string.remoteWallets_list_setPrimary), { scope.launch { runCatching { c.remoteWallets.setPrimary(id) }.onFailure { context.toastError(it) }; load() } }, icon = L.drawable.lucide_ic_check)
            }
            connection?.let { cs ->
                if (showConn) SecureWindow()
                SettingsGroup(stringResource(R.string.remote_wallet_connection)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Txt(if (showConn) cs else cs.take(36) + "••••••••••••", size = 11.sp, mono = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LwButton(stringResource(R.string.remote_wallet_reveal), { if (showConn) showConn = false else sensitiveGate { showConn = true } }, Modifier.weight(1f), BtnVariant.Glass, size = BtnSize.Sm, icon = L.drawable.lucide_ic_eye)
                            LwButton(stringResource(R.string.common_copy), { sensitiveGate { context.copyToClipboard(cs, copied, sensitive = true) } }, Modifier.weight(1f), BtnVariant.Glass, size = BtnSize.Sm, icon = R.drawable.ic_copy)
                        }
                    }
                }
            }
            remember(connection) { connection?.let { cs -> runCatching { NwcUri.parse(cs).relays }.getOrNull() } }?.takeIf { it.isNotEmpty() }?.let { relays ->
                // Labels in one row, scrolling sideways; a tap copies the relay.
                Column {
                    MonoLabel(stringResource(R.string.bunker_relays), Modifier.padding(start = 6.dp, bottom = 10.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("wallet-relays"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        relays.forEach { r ->
                            Row(Modifier.glass(LwShape.Pill, GlassLevel.Thin).clickable { context.copyToClipboard(r, copied) }.padding(start = 10.dp, end = 12.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                LwIcon(L.drawable.lucide_ic_radio_tower, size = 14.dp, tint = Lw.Text2)
                                Spacer(Modifier.width(6.dp))
                                Txt(r.removePrefix("wss://").removePrefix("ws://").trimEnd('/'), size = 13.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
            action?.let { a ->
                SettingsGroup(stringResource(R.string.remoteWallets_forwarding_title)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MutedText(stringResource(R.string.remoteWallets_forwarding_subtitle), size = 12.sp)
                        if (!a.eligible) MutedText(a.reason ?: stringResource(R.string.remoteWallets_forwarding_unavailable), size = 12.sp)
                        val rev = a.revision
                        if (rev == null) Txt(stringResource(R.string.remoteWallets_forwarding_noPlan), weight = FontWeight.Medium)
                        else {
                            Row { Txt(stringResource(R.string.remoteWallets_forwarding_pendingBalance), Modifier.weight(1f), color = Lw.Text2, size = 13.sp); Txt(stringResource(R.string.common_sats, Currencies.formatSats(a.pendingAmountMsats / 1000)), size = 13.sp) }
                            Row { Txt(stringResource(R.string.remoteWallets_forwarding_entryFee), Modifier.weight(1f), color = Lw.Text2, size = 13.sp); Txt("${rev.feeBps / 100.0}% + ${rev.baseFeeSats.toLong()} sats", size = 13.sp) }
                            rev.destinations.forEach { d -> Row { Txt(d.address, Modifier.weight(1f), size = 13.sp, maxLines = 1); Txt("${d.allocationBps / 100.0}%", size = 13.sp, color = Lw.Text2) } }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Txt(stringResource(if (a.enabled) R.string.remoteWallets_live else R.string.remoteWallets_paused), Modifier.weight(1f))
                                Switch(a.enabled, { on -> scope.launch { runCatching { c.session.api.value.toggleReceiveAction(id, on) }.onFailure { context.toastError(it) }; load() } }, colors = lwSwitchColors())
                            }
                        }
                        if (a.eligible) LwButton(stringResource(if (rev == null) R.string.remoteWallets_forwarding_configure else R.string.remoteWallets_forwarding_editPlan), { editingPlan = true }, Modifier.fillMaxWidth(), BtnVariant.Glass, size = BtnSize.Md)
                    }
                }
            }
            SettingsGroup(stringResource(R.string.notifications_title)) {
                if (notifications.isEmpty()) MutedText(stringResource(R.string.notifications_empty), Modifier.padding(16.dp), size = 13.sp)
                notifications.forEachIndexed { i, n ->
                    if (i > 0) GroupDivider()
                    SettingsSwitchRow(n.name.ifBlank { n.channel }, n.enabled, { on -> scope.launch { runCatching { c.session.api.value.setNotificationEnabled(id, n.id, on) }.onFailure { context.toastError(it) }; load() } }, value = n.channel)
                }
                GroupDivider()
                SettingsRow(stringResource(R.string.notifications_add_webhook), { addingHook = true }, icon = L.drawable.lucide_ic_plus)
            }
            SettingsGroup { SettingsRow(stringResource(R.string.rw_delete), { deleting = true }, labelColor = Lw.Danger, icon = L.drawable.lucide_ic_trash_2) }
        }
    }
    if (renaming) TextPrompt(stringResource(R.string.rw_rename), wallet?.name ?: "", onDismiss = { renaming = false }) { v ->
        renaming = false; scope.launch { runCatching { c.remoteWallets.withFreeName(v) { n -> c.session.api.value.updateRemoteWallet(id, name = n) } }.onFailure { context.toastError(it) }; load() }
    }
    fun delete(accepting: HeldWallet? = null) {
        deleting = false
        held = null
        scope.launch {
            runCatching { c.session.api.value.deleteRemoteWallet(id, permanent = wallet?.isActive != true, accepting) }
                .onSuccess { c.remoteWallets.fetch(); runCatching { c.session.refreshMe() }; nav.popBackStack() }
                .onFailure { e -> held = wallet?.let { (e as? ApiException)?.heldWallet(it) }; if (held == null) context.toastError(e) }
        }
    }
    if (deleting) ConfirmDialog(
        stringResource(R.string.rw_delete_confirm), stringResource(R.string.rw_delete), onDismiss = { deleting = false }, destructive = true, onConfirm = { delete() },
    )
    held?.let { HeldDialog(stringResource(R.string.rw_held_title), stringResource(R.string.rw_held_body), listOf(it), { held = null }, { delete(it) }) }
    if (editingPlan) ForwardPlanDialog(action, onDismiss = { editingPlan = false }) { fee, base, dests ->
        editingPlan = false
        scope.launch { runCatching { c.session.api.value.saveReceiveAction(id, fee, base, dests) }.onSuccess { context.toast(planSaved) }.onFailure { context.toastError(it) }; load() }
    }
    if (addingHook) WebhookDialog(onDismiss = { addingHook = false }) { name, action2, url ->
        addingHook = false
        scope.launch { runCatching { c.session.api.value.createWebhookNotification(id, name, action2, url) }.onFailure { context.toastError(it) }; load() }
    }
}

@Composable
private fun ForwardPlanDialog(current: ReceiveAction?, onDismiss: () -> Unit, onSave: (Int, Long, List<ForwardDestination>) -> Unit) {
    var fee by remember { mutableStateOf((current?.revision?.feeBps ?: 0).toString()) }
    var base by remember { mutableStateOf((current?.revision?.baseFeeSats?.toLong() ?: 0).toString()) }
    val rows = remember { mutableStateListOf<Pair<String, String>>().apply { addAll(current?.revision?.destinations?.map { it.address to (it.allocationBps / 100.0).toString() } ?: listOf("" to "100")) } }
    val total = rows.sumOf { it.second.toDoubleOrNull() ?: 0.0 }
    LwAlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.remoteWallets_forwarding_configTitle)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MutedText(stringResource(R.string.remoteWallets_forwarding_configBody), size = 12.sp)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FieldCaption(stringResource(R.string.rw_forward_fee_bps))
                        LwField(fee, { fee = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = stringResource(R.string.rw_forward_fee_bps))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FieldCaption(stringResource(R.string.rw_forward_base))
                        LwField(base, { base = it.filter(Char::isDigit).take(9) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = stringResource(R.string.rw_forward_base))
                    }
                }
                rows.forEachIndexed { i, (addr, pct) ->
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FieldCaption(stringResource(R.string.rw_forward_address))
                            LwField(addr, { rows[i] = it.trim() to pct }, Modifier.fillMaxWidth(), singleLine = true, label = stringResource(R.string.rw_forward_address))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FieldCaption(stringResource(R.string.rw_forward_split))
                            LwField(pct, { rows[i] = addr to it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = stringResource(R.string.rw_forward_split))
                        }
                        if (rows.size > 1) Box(Modifier.padding(bottom = 4.dp).size(48.dp).clickable { rows.removeAt(i) }, contentAlignment = Alignment.Center) { LwIcon(L.drawable.lucide_ic_x, size = 16.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.remoteWallets_forwarding_removeDestination)) }
                    }
                }
                if (rows.size < 20) LwButton(stringResource(R.string.remoteWallets_forwarding_addDestination), { rows.add("" to "0") }, variant = BtnVariant.Text, size = BtnSize.Sm)
                if (kotlin.math.abs(total - 100) > 0.001) ErrorText("Σ ${"%.2f".format(total)}% ≠ 100%")
            }
        },
        confirmButton = {
            ModalAction(stringResource(R.string.remoteWallets_forwarding_saveAndEnable), {
                onSave(fee.toIntOrNull() ?: 0, base.toLongOrNull() ?: 0, rows.map { ForwardDestination(it.first, ((it.second.toDoubleOrNull() ?: 0.0) * 100).toInt()) })
            }, enabled = kotlin.math.abs(total - 100) < 0.001 && rows.all { it.first.contains('@') })
        },
    )
}

@Composable
private fun WebhookDialog(onDismiss: () -> Unit, onSave: (String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") } // everything after the fixed https://
    var action by remember { mutableStateOf("RECEIVED") }
    val valid = host.contains('.') && host.none(Char::isWhitespace)
    val save = { if (valid) onSave(name.trim().ifBlank { "Webhook" }, action, "https://$host") }
    LwAlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.notifications_add_webhook)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldCaption(stringResource(R.string.notification_name))
                    LwField(
                        name, { name = it.take(64) }, Modifier.fillMaxWidth().autoFocus().testTag("webhook-name"),
                        placeholder = { Txt("Webhook", color = Lw.Text3) }, singleLine = true,
                        leadingIcon = { LwIcon(L.drawable.lucide_ic_tag, size = 18.dp, tint = Lw.Text3) },
                        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Next), label = stringResource(R.string.notification_name),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldCaption(stringResource(R.string.webhook_url_short))
                    LwField(
                        host, { host = it.trim().removePrefix("https://").removePrefix("http://").take(512) }, Modifier.fillMaxWidth().testTag("webhook-url"),
                        placeholder = { Txt("example.com/hook", color = Lw.Text3) }, singleLine = true,
                        leadingIcon = { LwIcon(L.drawable.lucide_ic_link, size = 18.dp, tint = Lw.Text3) },
                        prefix = { Txt("https://", color = Lw.Text2) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }), label = stringResource(R.string.webhook_url_short),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldCaption(stringResource(R.string.webhook_trigger))
                    TabSwitch(listOf(stringResource(R.string.webhook_on_received), stringResource(R.string.webhook_on_forwarded)), if (action == "RECEIVED") 0 else 1) {
                        action = if (it == 0) "RECEIVED" else "FORWARDED"
                    }
                }
            }
        },
        confirmButton = { ModalAction(stringResource(R.string.notifications_add_webhook), save, Modifier.testTag("webhook-save"), enabled = valid) },
    )
}
