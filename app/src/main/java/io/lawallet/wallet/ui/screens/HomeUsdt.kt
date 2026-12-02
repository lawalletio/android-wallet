package io.lawallet.wallet.ui.screens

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import io.lawallet.wallet.ui.theme.GlassLevel
import androidx.compose.foundation.clickable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import io.lawallet.wallet.core.api.ApiException
import io.lawallet.wallet.core.api.PollState
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.rememberSettled
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.lerp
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
import kotlinx.coroutines.flow.first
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
    // USDT is dollars: USD first, then the user's own currencies. Kept on this page, not the app-wide pick.
    val codes = remember(currencies.active) { (listOf("USD") + currencies.active).distinct() }
    var code by rememberSaveable { mutableStateOf("USD") }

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
        if (reopen) {
            snapshotFlow { reveal.range }.first { it > 0f }
            if (revealSaved) reveal.snapTo(1f) else reveal.settleTo(1f)
        }
        snapshotFlow { reveal.progress >= 1f }.collect { revealSaved = it }
    }
    var deleting by remember { mutableStateOf<TokenWallet?>(null) }
    var topUp by remember { mutableStateOf<TokenWallet?>(null) }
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
            header = { Spacer(Modifier.fillMaxWidth().height(HEADER_H).measureRoot { reveal.headerBottom = it.bottom }) },
            // The poll card is taller than the other pages' rows: only this page docks below it, the others keep their line.
            floor = anchors.floorFor(USDT), onNeed = { anchors.need[USDT] = it - heroExtra },
            top = {
                Box(
                    Modifier.fillMaxWidth()
                        .measureRoot { reveal.balanceTop = it.top; reveal.balanceH = it.height }
                        .graphicsLayer { translationY = reveal.progress * reveal.range }
                        .padding(start = 16.dp, end = 16.dp, top = 20.dp),
                ) {
                    Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 22.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val primaryLabel by remember { derivedStateOf { reveal.progress > 0.5f } }
                        BalanceLabel(primaryLabel, Modifier.pinned(anchors, USDT))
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
                            Odometer(text, Modifier, 56.sp, (-1.5).sp, Lw.Foreground, fromZero = false)
                        }
                        CurrencyToggle(codes, code, { code = it }, Modifier.padding(top = 12.dp), enabled = current)
                        DotsSlot(anchors, USDT)
                    }
                }
            },
            below = {
                when {
                    wallets.isEmpty() -> UsdtCta(Modifier.revealAside(reveal), current) { heroExtra = it }
                    primary?.backedUp == false -> Callout(
                        L.drawable.lucide_ic_shield_alert, stringResource(R.string.usdt_backup_warning), Lw.Orange, { nav.navigate(R0.usdtBackup(primary.id)) },
                        Modifier.revealAside(reveal).padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("usdt-backup-nudge"),
                    )
                    primary != null && ps?.transfersLeft == 0 -> Callout(
                        L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_transfers_none, primary.network.native), Lw.Orange, { topUp = primary },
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
                    if (primary == null || txs.isEmpty()) AssetActivity(sheet, stringResource(if (primary != null) R.string.usdt_activity_empty else R.string.usdt_activity), Modifier.pinned(anchors, USDT))
                    else UsdtActivity(sheet, primary, txs, Modifier.pinned(anchors, USDT))
                }
            },
        )
        RevealDeck(
            reveal, wallets.sortedBy { it.isPrimary }, { it.id }, Modifier.testTag("usdt-wallets"),
            header = { DeckTitle(reveal, stringResource(R.string.usdt_wallets), null, { nav.navigate(R0.USDT_ADD) }, "usdt-wallets-add") },
            empty = { DeckEmpty(R.drawable.ic_usdt_mark, stringResource(R.string.usdt_empty)) },
        ) { w ->
            UsdtRevealCard(
                w, states[w.id], code, rates, hidden,
                onOpen = { nav.navigate(R0.usdtWallet(w.id)) },
                onSetPrimary = { c.tokens.setPrimary(w.id) },
                onTopUp = { topUp = w },
                onBackup = { nav.navigate(R0.usdtBackup(w.id)) },
                onDelete = { deleting = w },
            )
        }
    }
    deleting?.let { w -> RemoveUsdtDialog(w, { deleting = null }) { deleting = null; c.tokens.remove(w.id) } }
    topUp?.let { w -> TopUpSheet(w, states[w.id]) { topUp = null } }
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
) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val sel by animateFloatAsState(if (w.isPrimary) 1f else 0f, spring(0.85f, Spring.StiffnessMediumLow), label = "selected")
    val shape = RoundedCornerShape(24.dp)
    Box {
        Row(
            Modifier.fillMaxWidth()
                .graphicsLayer { alpha = 0.7f + 0.3f * sel }
                .glass(shape, if (sel > 0.5f) GlassLevel.Regular else GlassLevel.Thin, tint = Lw.Tether.copy(alpha = 0.09f * sel))
                .border(1.dp, lerp(Color.White.copy(alpha = 0.05f), Lw.Tether.copy(alpha = 0.55f), sel), shape)
                .combinedClickable(
                    onClick = { if (w.isPrimary) onOpen() else { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSetPrimary() } },
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                )
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .semantics { selected = w.isPrimary }
                .testTag("usdt-wallet-${w.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UsdtMark(w.network, 44, sel)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1, color = lerp(Lw.MutedFg, Lw.Foreground, sel))
                Spacer(Modifier.height(4.dp))
                FuelLine(w, s)
            }
            Spacer(Modifier.width(12.dp))
            val figure = lerp(Lw.MutedFg, Lw.Foreground, sel)
            when {
                s == null -> Txt("—", size = CARD_FIGURE, color = Lw.MutedFg)
                hidden -> Txt("•••••", size = CARD_FIGURE, weight = FontWeight.SemiBold, color = figure)
                else -> Odometer(usdtFigure(s.usdt, code, rates), Modifier, CARD_FIGURE, 0.sp, figure, fromZero = false, lineHeight = 24.sp)
            }
        }
        if (menu) UsdtActionsSheet(w, { menu = false }, onOpen, onTopUp, onBackup, onDelete)
    }
}

/** Hold menu, the same sheet as the other decks'. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsdtActionsSheet(w: TokenWallet, onDismiss: () -> Unit, onDetails: () -> Unit, onTopUp: () -> Unit, onBackup: () -> Unit, onDelete: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun then(action: () -> Unit) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); action() } }
    LwBottomSheet(onDismiss, "usdt-wallet-menu", state) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            UsdtMark(w.network, 52)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Txt("${w.network.label} · ${w.network.standard}", size = 13.sp, color = if (!w.backedUp) Lw.Orange else Lw.MutedFg, maxLines = 1)
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(Color.White.copy(alpha = 0.08f)))
        SheetAction(L.drawable.lucide_ic_info, stringResource(R.string.sweep_menu_details), Lw.Foreground, "usdt-menu-details") { then(onDetails) }
        SheetAction(L.drawable.lucide_ic_fuel, stringResource(R.string.usdt_topUp, w.network.native), Lw.Foreground, "usdt-menu-topup") { then(onTopUp) }
        if (!w.keyOnly) SheetAction(L.drawable.lucide_ic_key_round, stringResource(if (w.backedUp) R.string.onchain_showPhrase else R.string.onchain_backupNow), Lw.Tether, "usdt-menu-backup") { then(onBackup) }
        SheetAction(L.drawable.lucide_ic_trash_2, stringResource(R.string.onchain_remove), Lw.Red, "usdt-menu-remove", Lw.Red) { then(onDelete) }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

/** The primary wallet's transfers, newest first (pending ones on top, as the chain returns them). */
@Composable
private fun UsdtActivity(sheet: ActivitySheet, w: TokenWallet, txs: List<TokenTx>, pin: Modifier) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).then(pin).size(36.dp, 4.dp).graphicsLayer { alpha = 0.16f + 0.24f * sheet.progress }.background(Color.White, CircleShape))
        SheetTitle(sheet, pin)
        Box(Modifier.weight(1f).sheetTailFade(sheet)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("usdt-activity"), contentPadding = PaddingValues(bottom = 260.dp)) {
                items(txs.size, key = { txs[it].txid }) { i -> TokenTxRow(txs[i]) { nav.navigate(R0.usdtTx(w.id, txs[i].txid)) } }
            }
        }
    }
}

internal const val USDT_POLL = "usdt-tech"

/**
 * What USDT will be. While the instance runs the USDT poll it is a hero card: before voting it asks which network
 * users want; after, it shows their ranking with a way to change it (or that it's recorded, for a one-time poll).
 * Otherwise it offers to create or import a wallet. [onExtra]: how much taller than that row it is, in px.
 */
@Composable
private fun UsdtCta(modifier: Modifier, current: Boolean, onExtra: (Float) -> Unit) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val density = LocalDensity.current
    val ser = PollState.serializer()
    // Re-read on every return to Home, so a fresh answer shows right away.
    var poll by remember { mutableStateOf(c.prefs.cached(pollCacheKey(USDT_POLL), ser)) }
    val settled = rememberSettled()
    LaunchedEffect(current && settled) {
        if (current && settled) runCatching { c.session.api.value.poll(USDT_POLL) }
            .onSuccess { poll = it; c.prefs.setCached(pollCacheKey(USDT_POLL), ser, it) }
            .onFailure { if ((it as? ApiException)?.status == 404) poll = null }
    }
    val p = poll?.takeIf { it.poll.open || it.response != null }
    if (p == null) {
        Column(
            modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth()
                .onSizeChanged { onExtra((it.height - with(density) { ROW_H.toPx() }).coerceAtLeast(0f)) }
                .glass(RoundedCornerShape(24.dp), tint = Lw.Tether.copy(alpha = 0.10f)).padding(12.dp).testTag("usdt-cta"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_usdt), null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Txt(stringResource(R.string.usdt_cta_title), size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LwButton(stringResource(R.string.onchain_create), { nav.navigate(R0.USDT_CREATE) }, Modifier.weight(1f).testTag("usdt-cta-create"), BtnVariant.Secondary, height = 40.dp, icon = L.drawable.lucide_ic_plus)
                LwButton(stringResource(R.string.onchain_import), { nav.navigate(R0.USDT_IMPORT) }, Modifier.weight(1f).testTag("usdt-cta-import"), BtnVariant.Secondary, height = 40.dp, icon = L.drawable.lucide_ic_import)
            }
        }
        return
    }
    val open = { nav.navigate(R0.poll(USDT_POLL)) { launchSingleTop = true } }
    val ranked = p.response?.choices.orEmpty()
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth()
            .onSizeChanged { onExtra((it.height - with(density) { ROW_H.toPx() }).coerceAtLeast(0f)) }
            .glass(shape, GlassLevel.Regular, tint = Lw.Tether.copy(alpha = 0.16f))
            .border(1.dp, Brush.verticalGradient(listOf(Lw.Tether.copy(alpha = 0.55f), Lw.Tether.copy(alpha = 0.08f))), shape)
            .clip(shape).clickable(onClick = open).padding(16.dp).testTag("usdt-poll"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).glass(CircleShape, GlassLevel.Thin, tint = Lw.Tether.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.ic_usdt), null, Modifier.size(26.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(stringResource(if (ranked.isEmpty()) R.string.usdt_poll_title else R.string.usdt_poll_voted_title), size = 17.sp, weight = FontWeight.SemiBold, lineHeight = 21.sp)
                if (ranked.isEmpty()) Txt(stringResource(R.string.usdt_poll_subtitle), size = 13.sp, color = Lw.MutedFg, lineHeight = 17.sp)
            }
        }
        if (ranked.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            // Their ranking, one per line, podium-tinted like the poll screen.
            Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ranked.forEachIndexed { i, choice -> RankLine(i, p.label(choice)) }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            ranked.isEmpty() -> UsdtPollButton(stringResource(R.string.usdt_poll_cta), onClick = open)
            p.locked || !p.poll.open -> Row(verticalAlignment = Alignment.CenterVertically) {
                LwIcon(L.drawable.lucide_ic_circle_check, size = 16.dp, tint = Lw.Tether)
                Spacer(Modifier.width(6.dp))
                Txt(stringResource(R.string.usdt_poll_recorded), size = 13.sp, color = Lw.Tether, weight = FontWeight.Medium)
            }
            else -> UsdtPollButton(stringResource(R.string.usdt_poll_change), icon = L.drawable.lucide_ic_pencil, onClick = open)
        }
    }
}

/** The compact teaser row's height (4dp top + 10dp padding twice + the 22dp icon): what the other pages dock under. */
private val ROW_H = 46.dp

@Composable
private fun RankLine(index: Int, label: String) {
    val tint = rankColor(index)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(tint.copy(alpha = if (index < 3) 0.22f else 0.10f)), contentAlignment = Alignment.Center) {
            Txt("${index + 1}", size = 12.sp, weight = FontWeight.Bold, color = if (index < 3) tint else Lw.Foreground)
        }
        Spacer(Modifier.width(12.dp))
        Txt(label, size = 15.sp, weight = FontWeight.Medium, maxLines = 1)
    }
}

/** Full-width solid Tether action: "Rank now" before voting, "Change preference" (with a pencil) after. */
@Composable
private fun UsdtPollButton(text: String, onClick: () -> Unit, @androidx.annotation.DrawableRes icon: Int? = null) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).clip(CircleShape).background(Lw.Tether).clickable(onClick = onClick).testTag("usdt-poll-action"),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { LwIcon(icon, size = 16.dp, tint = Color.White); Spacer(Modifier.width(8.dp)) }
        Txt(text, size = 15.sp, weight = FontWeight.SemiBold, color = Color.White)
    }
}
