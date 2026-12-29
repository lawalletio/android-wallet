package io.lawallet.wallet.ui.screens

import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.ui.theme.LwType
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.card
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.core.fx.Asset
import io.lawallet.wallet.app.FlowStore
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.Lw
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.lawallet.wallet.app.TokenState
import io.lawallet.wallet.app.TokenWallet
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.core.token.TokenTx
import io.lawallet.wallet.core.token.Usdt
import io.lawallet.wallet.core.token.toSats
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.Callout
import io.lawallet.wallet.ui.components.LwBottomSheet
import io.lawallet.wallet.ui.components.LwButton
import com.composables.icons.lucide.R as L

/*
 * Home's USDT page: the primary USDT wallet's balance (in USD, or the user's other currencies), its transfers in the
 * activity sheet, and the deck of USDT wallets a swipe down reveals, each with its fee balance as transfers left.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UsdtPage(current: Boolean, anchors: HomePages) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val hidden by c.prefs.hideBalance.collectAsState()
    val sensitiveGate = rememberSensitiveGate()
    val wallets by c.tokens.wallets.collectAsState()
    val states by c.tokenWallets.states.collectAsState()
    val primary = wallets.firstOrNull { it.isPrimary }
    val ps = primary?.let { states[it.id] }
    // The app-wide currency, as on the other pages (USDT is dollars, shown converted like any balance).
    val code = currencies.selected.takeIf { it in currencies.active } ?: "SAT"

    val reveal = remember { HomeReveal() }
    var heroExtra by remember { mutableFloatStateOf(0f) }
    reveal.bottomReserve = with(density) { 158.dp.toPx() }
    reveal.minTravel = with(density) { 48.dp.toPx() }
    val open by remember { derivedStateOf { reveal.open } }
    BackHandler(open && current) { scope.launch { reveal.settleTo(0f) } }
    var revealSaved by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val reopen = revealSaved || c.flow.revealUsdt
        c.flow.revealUsdt = false
        if (reopen) reveal.reopen(animate = !revealSaved)
        snapshotFlow { reveal.progress >= 1f }.collect { revealSaved = it }
    }
    var deleting by remember { mutableStateOf<TokenWallet?>(null) }
    /** The send flow from [from] to [to], at the amount step. */
    fun sendBetween(from: TokenWallet, to: TokenWallet) {
        c.flow.usdtSend = FlowStore.UsdtSend(from.id, to.address)
        nav.navigate(R0.USDT_SEND_AMOUNT)
    }
    var topUp by remember { mutableStateOf<TokenWallet?>(null) }
    var gas by remember { mutableStateOf<TokenWallet?>(null) }
    val sheet = rememberActivitySheet(enabled = true)
    SideEffect { anchors.reveal[USDT] = reveal; anchors.sheet[USDT] = sheet }
    BackHandler(current && sheet.progress > 0f) { scope.launch { sheet.collapse() } }
    reveal.sheetProgress = { sheet.progress }
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { reveal.rootTop = it.positionInRoot().y; reveal.rootH = it.size.height.toFloat() }
            .nestedScroll(reveal.connection).testTag("home-usdt"),
    ) {
        ActivitySheetLayout(
            sheet,
            header = {
                StatusHeader(
                    reveal, primary?.let { p -> { GasBadge(p, ps, { gas = p }, enabled = current && !open) } },
                    ticker = { TickerBadge(Asset.USDT, code, currencies.active, rates, current && !open) },
                )
            },
            // The poll card is taller than the other pages' rows: only this page docks below it, the others keep their line.
            floor = anchors.floorFor(USDT), onNeed = { anchors.need[USDT] = it - heroExtra },
            top = {
                Box(
                    Modifier.fillMaxWidth()
                        .measureRoot { reveal.balanceTop = it.top; reveal.balanceH = it.height }
                        .graphicsLayer { translationY = reveal.progress * reveal.range }
                        .padding(start = 16.dp, end = 16.dp, top = BALANCE_TOP),
                ) {
                    Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 22.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val primaryLabel by remember { derivedStateOf { reveal.progress > 0.5f } }
                        BalanceLabel(
                            primaryLabel, Modifier.pinned(anchors, USDT),
                            replace = primary?.takeIf { !primaryLabel }?.let { p -> {
                                UsdtWalletPill(
                                    p, onOpen = { scope.launch { reveal.settleTo(1f) } }, onHold = { nav.navigate(R0.usdtWallet(p.id)) { launchSingleTop = true } },
                                    Modifier.graphicsLayer { alpha = 1f - (reveal.progress * 2f).coerceIn(0f, 1f) },
                                    enabled = current,
                                )
                            } },
                        )
                        Box(
                            Modifier.fillMaxWidth().pinnedSlot(anchors, USDT)
                                // Tap hides/shows (shared with the other pages); hold opens the primary wallet, or Add without one.
                                .then(if (!current) Modifier else Modifier.combinedClickable(
                                    indication = null, interactionSource = null,
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        nav.navigate(primary?.let { R0.usdtWallet(it.id) } ?: R0.USDT_ADD) { launchSingleTop = true }
                                    },
                                ) { if (hidden) sensitiveGate { c.prefs.setHideBalance(false) } else c.prefs.setHideBalance(true) })
                                .padding(top = 16.dp, bottom = 2.dp).heightIn(min = 76.dp)
                                .graphicsLayer { rollIn(USDT) }.testTag("usdt-balance"),
                            contentAlignment = Alignment.Center,
                        ) {
                            FigureStrut()
                            val text = if (hidden) "•••••" else usdtFigure(ps?.usdt ?: 0, code, rates)
                            Odometer(text, Modifier, LwType.Balance.fontSize, LwType.Balance.letterSpacing, Lw.Text, fromZero = false)
                        }
                        if (currencies.active.size >= 2) CurrencyToggle(
                            currencies.active, code, { cc -> c.prefs.setCurrencies(currencies.copy(selected = cc, localEdit = true)) }, Modifier.padding(top = 12.dp).pinnedGlide(anchors, USDT, anchors.toggleY),
                            onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); nav.navigate(R0.CURRENCIES) { launchSingleTop = true } },
                            enabled = current,
                        )
                        DotsSlot(anchors, USDT)
                        HomeSwap(anchors, USDT, current)
                    }
                }
            },
            below = {
                val canBuyGas = convertAvailable()
                when {
                    wallets.isEmpty() -> UsdtCta(Modifier.revealAside(reveal)) { heroExtra = it }
                    primary?.backedUp == false -> Callout(
                        L.drawable.lucide_ic_shield_alert, stringResource(R.string.usdt_backup_warning), Lw.Warning, { nav.navigate(R0.usdtBackup(primary.id)) },
                        Modifier.revealAside(reveal).padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("usdt-backup-nudge"),
                    )
                    primary != null && ps?.transfersLeft == 0 -> Callout(
                        L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_transfers_none, primary.network.native), Lw.Warning, { if (canBuyGas) nav.navigate(R0.usdtGas(primary.id)) else topUp = primary },
                        Modifier.revealAside(reveal).padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("usdt-fuel-nudge"),
                    )
                }
                if (wallets.isNotEmpty()) SideEffect { heroExtra = 0f }
            },
            sheetContent = {
                Box(Modifier.graphicsLayer {
                    translationY = reveal.progress * (reveal.range + 160.dp.toPx())
                    alpha = (1f - reveal.progress * 1.6f).coerceIn(0f, 1f)
                }) {
                    val txs = ps?.txs.orEmpty()
                    // A swap on its way into an empty wallet still shows.
                    if (primary == null || (txs.isEmpty() && pendingConverts(Rail.Kind.USDT, primary.id).isEmpty())) AssetActivity(sheet, stringResource(if (primary != null) R.string.usdt_activity_empty else R.string.usdt_activity), Modifier.pinned(anchors, USDT))
                    else UsdtActivity(sheet, primary, txs, Modifier.pinned(anchors, USDT))
                }
            },
        )
        RevealDeck(
            reveal, wallets.sortedBy { it.isPrimary }, { it.id }, Modifier.testTag("usdt-wallets"),
            header = { DeckTitle(reveal, stringResource(R.string.usdt_wallets), null, { nav.navigate(R0.USDT_ADD) }, "usdt-wallets-add") },
            empty = { DeckEmpty(R.drawable.ic_usdt_mark, stringResource(R.string.usdt_empty)) },
            footer = { if (wallets.size > 1) WalletsTotal(usdtFigure(wallets.sumOf { states[it.id]?.usdt ?: 0L }, code, rates), Currencies.unitLabel(code), hidden, reveal) },
        ) { w ->
            UsdtRevealCard(
                w, states[w.id], code, rates, hidden,
                onOpen = { nav.navigate(R0.usdtWallet(w.id)) },
                onSetPrimary = { c.tokens.setPrimary(w.id) },
                onTopUp = { topUp = w },
                onBackup = { nav.navigate(R0.usdtBackup(w.id)) },
                onDelete = { deleting = w },
                // Another wallet on the primary's network: move USDT between the two through the send flow, set up.
                current = primary?.takeIf { it.id != w.id && it.network == w.network },
                onReceiveFrom = { primary?.let { p -> sendBetween(p, w) } },
                onWithdrawTo = { primary?.let { p -> sendBetween(w, p) } },
                // The fee coin too, so one wallet can fuel the other.
                onGasFrom = { primary?.let { p -> nav.navigate(R0.usdtWithdraw(p.id, w.address)) } },
                onGasTo = { primary?.let { p -> nav.navigate(R0.usdtWithdraw(w.id, p.address)) } },
            )
        }
    }
    deleting?.let { w -> RemoveUsdtDialog(w, { deleting = null }) { deleting = null; c.tokens.remove(w.id) } }
    topUp?.let { w -> TopUpSheet(w, states[w.id]) { topUp = null } }
    gas?.let { w -> GasSheet(w, states[w.id], code, rates, onTopUp = { gas = null; topUp = w }) { gas = null } }
}

/** [micro] USDT in [code]: exact in USD, through the BTC rate in any other currency. */
internal fun usdtFigure(micro: Long, code: String, rates: Rates?): String =
    if (code == "USD") java.text.NumberFormat.getNumberInstance().apply { minimumFractionDigits = 2; maximumFractionDigits = 2; roundingMode = java.math.RoundingMode.DOWN }
        .format(java.math.BigDecimal.valueOf(micro, Usdt.DECIMALS))
    else Usdt.toSats(micro, rates)?.let { Currencies.formatBalance(it, code, rates) } ?: "—"

/** A USDT wallet in the deck: the primary lit, the rest stepped back. Tap = make primary (or open it), hold = menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UsdtRevealCard(
    w: TokenWallet, s: TokenState?, code: String, rates: Rates?, hidden: Boolean,
    onOpen: () -> Unit, onSetPrimary: () -> Unit, onTopUp: () -> Unit, onBackup: () -> Unit, onDelete: () -> Unit,
    current: TokenWallet? = null, onReceiveFrom: () -> Unit = {}, onWithdrawTo: () -> Unit = {},
    onGasFrom: () -> Unit = {}, onGasTo: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Read when drawing (the surface, the mark's and the texts' layers): the card changing state never recomposes per frame.
    val sel = animateFloatAsState(if (w.isPrimary) 1f else 0f, Motion.touch(), label = "selected")
    val tone = LocalTone.current
    Box {
        Row(
            Modifier.fillMaxWidth()
                .deckCard(tone) { sel.value }
                .combinedClickable(
                    onClick = { if (w.isPrimary) onOpen() else { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSetPrimary() } },
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                )
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .semantics { selected = w.isPrimary }
                .testTag("usdt-wallet-${w.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The deck is all USDT already: the avatar tells the wallets apart by network.
            Image(painterResource(w.network.mark), null, Modifier.size(44.dp).graphicsLayer { alpha = 0.55f + 0.45f * sel.value.coerceIn(0f, 1f) })
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, Modifier.deckText { sel.value }, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.height(4.dp))
                FuelLine(w, s)
            }
            Spacer(Modifier.width(12.dp))
            val figure = Modifier.deckText { sel.value }
            when {
                s == null -> Txt("—", size = CARD_FIGURE, color = Lw.Neutral400)
                hidden -> Txt("•••••", figure, size = CARD_FIGURE, weight = FontWeight.SemiBold)
                else -> Odometer(usdtFigure(s.usdt, code, rates), figure, CARD_FIGURE, 0.sp, Lw.Text, fromZero = false, lineHeight = 24.sp)
            }
        }
        if (menu) UsdtActionsSheet(w, { menu = false }, onOpen, onTopUp, onBackup, onDelete, current, onReceiveFrom, onWithdrawTo, onGasFrom, onGasTo)
    }
}

/** Hold menu, the same sheet as the other decks'. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsdtActionsSheet(
    w: TokenWallet, onDismiss: () -> Unit, onDetails: () -> Unit, onTopUp: () -> Unit, onBackup: () -> Unit, onDelete: () -> Unit,
    /** The wallet in use, when it's another on the same network: USDT can move between the two. */
    current: TokenWallet? = null, onReceiveFrom: () -> Unit = {}, onWithdrawTo: () -> Unit = {},
    onGasFrom: () -> Unit = {}, onGasTo: () -> Unit = {},
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tone = LocalTone.current
    fun then(action: () -> Unit) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); action() } }
    LwBottomSheet(onDismiss, "usdt-wallet-menu", state) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            UsdtMark(w.network, 52)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Txt("${w.network.label} · ${w.network.standard}", size = 13.sp, color = if (!w.backedUp) Lw.Warning else Lw.Text3, maxLines = 1)
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(Lw.RimSoft))
        SheetAction(L.drawable.lucide_ic_info, stringResource(R.string.sweep_menu_details), Lw.Text, "usdt-menu-details") { then(onDetails) }
        if (current != null) {
            SheetAction(L.drawable.lucide_ic_arrow_down_right, stringResource(R.string.usdt_menu_receiveFrom, current.name), Lw.Text, "usdt-menu-receive-from") { then(onReceiveFrom) }
            SheetAction(L.drawable.lucide_ic_arrow_up_right, stringResource(R.string.usdt_menu_withdrawTo, current.name), Lw.Text, "usdt-menu-withdraw-to") { then(onWithdrawTo) }
            SheetAction(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_menu_gasFrom, w.network.native, current.name), Lw.Text, "usdt-menu-gas-from") { then(onGasFrom) }
            SheetAction(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_menu_gasTo, w.network.native, current.name), Lw.Text, "usdt-menu-gas-to") { then(onGasTo) }
        }
        if (convertAvailable()) {
            val nav = LocalNav.current
            SheetAction(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_title), Lw.Text, "usdt-menu-swap") { then { nav.navigate(R0.convert(Rail.usdt(w.network).key, w.id)) } }
        }
        SheetAction(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_topUp, w.network.native), Lw.Text, "usdt-menu-topup") { then(onTopUp) }
        if (!w.keyOnly) SheetAction(L.drawable.lucide_ic_key_round, stringResource(if (w.backedUp) R.string.onchain_showPhrase else R.string.onchain_backupNow), tone.light, "usdt-menu-backup") { then(onBackup) }
        SheetAction(L.drawable.lucide_ic_trash_2, stringResource(R.string.onchain_remove), Lw.Danger, "usdt-menu-remove", Lw.Danger) { then(onDelete) }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

/**
 * The primary wallet's transfers, newest first (pending ones on top, as the chain returns them). ARS cash-outs paid
 * from it are pinned on top until the pesos land, their transfer hidden meanwhile; once done, the transfer opens its order.
 */
@Composable
private fun UsdtActivity(sheet: ActivitySheet, w: TokenWallet, txs: List<TokenTx>, pin: Modifier) {
    val nav = LocalNav.current
    val c = io.lawallet.wallet.ui.LocalContainer.current
    val swaps by c.swaps.swaps.collectAsState()
    val payins by c.swaps.payins.collectAsState()
    val pinned = remember(swaps, payins, w.id) { swaps.filter { it.usdt && it.status == "PENDING" && payins[it.id]?.walletId == w.id } }
    // Swaps to or from it too: their transfer out hides until they land.
    val converts = pendingConverts(Rail.Kind.USDT, w.id)
    val hidden = remember(pinned, payins, converts) { (pinned.mapNotNull { payins[it.id]?.txid } + converts.mapNotNull { it.payin }).toSet() }
    val shown = remember(txs, hidden) { txs.filter { it.txid !in hidden } }
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).then(pin).size(36.dp, 4.dp).graphicsLayer { alpha = 0.16f + 0.24f * sheet.progress }.background(Color.White, CircleShape))
        SheetTitle(sheet, pin)
        Box(Modifier.weight(1f).sheetTailFade(sheet)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("usdt-activity"), contentPadding = PaddingValues(bottom = 260.dp)) {
                items(pinned.size, key = { "s:" + pinned[it].id }) { i -> PendingSwapCard(pinned[i]) { nav.navigate(R0.cashOutOrder(pinned[i].id)) } }
                items(converts.size, key = { "c:" + converts[it].id }) { i -> PendingConvertCard(converts[i]) { nav.navigate(R0.convertOrder(converts[i].id)) } }
                items(shown.size, key = { shown[it].txid }) { i ->
                    val t = shown[i]
                    TokenTxRow(t, w.network) { nav.navigate(c.swaps.byHash(t.txid)?.takeIf { !t.incoming }?.let { R0.cashOutOrder(it.id) } ?: c.convert.byPayin(t.txid)?.let { R0.convertOrder(it.id) } ?: R0.usdtTx(w.id, t.txid)) }
                }
            }
        }
    }
}

/** No wallet yet: create or import one. [onExtra]: how much taller than the compact row it is, in px. */
@Composable
private fun UsdtCta(modifier: Modifier, onExtra: (Float) -> Unit) {
    val nav = LocalNav.current
    val density = LocalDensity.current
    Column(
        modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth()
            .onSizeChanged { onExtra((it.height - with(density) { ROW_H.toPx() }).coerceAtLeast(0f)) }
            .card().padding(12.dp).testTag("usdt-cta"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_usdt), null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Txt(stringResource(R.string.usdt_cta_title), size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LwButton(stringResource(R.string.onchain_create), { nav.navigate(R0.USDT_CREATE) }, Modifier.weight(1f).testTag("usdt-cta-create"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
            LwButton(stringResource(R.string.onchain_import), { nav.navigate(R0.USDT_IMPORT) }, Modifier.weight(1f).testTag("usdt-cta-import"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_import)
        }
    }
}

/** The compact teaser row's height (4dp top + 10dp padding twice + the 22dp icon): what the other pages dock under. */
private val ROW_H = 46.dp
