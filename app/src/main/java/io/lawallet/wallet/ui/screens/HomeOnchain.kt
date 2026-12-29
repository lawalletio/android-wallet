package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.ui.components.SectionHeader
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.components.Callout
import io.lawallet.wallet.ui.components.IconDisc
import io.lawallet.wallet.ui.components.Pill
import io.lawallet.wallet.ui.components.TextPrompt
import io.lawallet.wallet.ui.components.DialogTitle
import io.lawallet.wallet.ui.components.LwBottomSheet
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.core.fx.Asset
import io.lawallet.wallet.app.OnchainWallet
import io.lawallet.wallet.app.OnchainTx
import io.lawallet.wallet.core.btc.Chain
import io.lawallet.wallet.core.btc.Faucet
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.app.Diagnostics
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.components.toast
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.CurrencyToggle
import io.lawallet.wallet.ui.components.LwAlertDialog
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.ModalAction
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.components.holdProgress
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.composables.icons.lucide.R as L

/*
 * Home's Onchain page: the Lightning page's layout for the onchain wallets kept on this device. Balance,
 * activity, and the wallet deck a swipe down reveals (tap a card to make it primary, hold it for its menu).
 */

/** "Native SegWit", "Watch-only · Taproot", or the backup warning: what a wallet is, in one line. */
@Composable
internal fun onchainSubtitle(w: OnchainWallet, chain: Boolean = true): String {
    val kind = when {
        !w.backedUp -> return stringResource(R.string.onchain_notBackedUp)
        w.multisig -> w.quorum?.let { (m, n) -> stringResource(R.string.onchain_multisig_label, m, n) } ?: stringResource(R.string.onchain_kind_multisig)
        w.watchOnly -> stringResource(R.string.onchain_watchOnly) + " · " + (w.script?.label ?: stringResource(R.string.onchain_address))
        else -> w.script?.label.orEmpty()
    }
    return if (chain && w.chain.test) chainName(w.chain) + " · " + kind else kind
}

/** "Signet": says a wallet's coins are test coins, wherever it shows. */
@Composable
internal fun SignetBadge(chain: Chain, modifier: Modifier = Modifier) = Box(modifier.testTag("signet-badge")) { Pill(chainName(chain), chainTone(chain).light) }

/** The wallet's tile: the ₿ for keys held here, an eye for watch-only, a mask for silent payments (either). */
@Composable
internal fun OnchainMark(w: OnchainWallet, size: Int, sel: Float = 1f) = OnchainMark(w, size) { sel }

/** [OnchainMark] with [sel] read when drawing: a card changing state repaints its tile without recomposing. */
@Composable
private fun OnchainMark(w: OnchainWallet, size: Int, sel: () -> Float) {
    val own = chainTone(w.chain).base
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.32f).dp)).drawBehind {
            val s = sel().coerceIn(0f, 1f)
            val accent = lerp(Lw.Neutral400, own, s)
            drawRect(Brush.linearGradient(listOf(accent.copy(alpha = 0.18f + 0.18f * s), accent.copy(alpha = 0.06f + 0.04f * s))))
        },
        contentAlignment = Alignment.Center,
    ) {
        val icon = when { w.silent -> L.drawable.lucide_ic_venetian_mask; w.multisig -> L.drawable.lucide_ic_users; w.watchOnly -> L.drawable.lucide_ic_eye; w.p2mr -> L.drawable.lucide_ic_atom; else -> L.drawable.lucide_ic_bitcoin }
        // Its chain's colour even stepped back, only dimmer: a test wallet never reads as bitcoin, nor bitcoin as grey.
        LwIcon(icon, Modifier.graphicsLayer { alpha = 0.5f + 0.5f * sel().coerceIn(0f, 1f) }, size = (size * 0.5f).dp, tint = own)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OnchainPage(current: Boolean, anchors: HomePages) {
    val c = LocalContainer.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val wallets by c.onchain.wallets.collectAsState()
    val hidden by c.prefs.hideBalance.collectAsState()
    val sensitiveGate = rememberSensitiveGate()
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    val code = currencies.selected.takeIf { it in currencies.active } ?: "SAT"
    val primary = wallets.firstOrNull { it.isPrimary }
    val states by c.onchainWallets.states.collectAsState()
    val balances = remember(wallets, states) { wallets.associate { it.id to states[it.id]?.balance?.total } }
    val shown = primary?.let { balances[it.id] } ?: 0L
    val press = remember { MutableInteractionSource() }
    val hold = holdProgress(press)

    // Same reveal as Lightning: swipe down and the deck fans out of the balance.
    val reveal = remember { HomeReveal() }
    reveal.bottomReserve = with(density) { 158.dp.toPx() }
    reveal.minTravel = with(density) { 48.dp.toPx() }
    val open by remember { derivedStateOf { reveal.open } }
    BackHandler(open && current) { scope.launch { reveal.settleTo(0f) } }
    var revealSaved by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val reopen = revealSaved || c.flow.revealOnchain
        c.flow.revealOnchain = false
        if (reopen) reveal.reopen(animate = !revealSaved)
        snapshotFlow { reveal.progress >= 1f }.collect { revealSaved = it }
    }
    var deleting by remember { mutableStateOf<OnchainWallet?>(null) }
    // Network status: the fee market on the primary's chain, read again every minute while this page is in front.
    val markets by c.onchainWallets.markets.collectAsState()
    val market = primary?.let { markets[it.chain] }
    var marketSheet by remember { mutableStateOf(false) }
    LaunchedEffect(current, primary?.chain) {
        val chain = primary?.chain ?: return@LaunchedEffect
        if (!current) return@LaunchedEffect
        nav.awaitSettled()
        while (true) {
            try { c.onchainWallets.refreshMarket(chain) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
            delay(60_000)
        }
    }

    // Liftable like Lightning's, so a swipe from the raised Lightning activity lands on this one.
    val sheet = rememberActivitySheet(enabled = true)
    SideEffect { anchors.reveal[ONCHAIN] = reveal; anchors.sheet[ONCHAIN] = sheet }
    BackHandler(current && sheet.progress > 0f) { scope.launch { sheet.collapse() } }
    reveal.sheetProgress = { sheet.progress }
    Box(
        Modifier.fillMaxSize().onGloballyPositioned { reveal.rootTop = it.positionInRoot().y; reveal.rootH = it.size.height.toFloat() }
            .nestedScroll(reveal.connection).testTag("home-onchain"),
    ) {
        ActivitySheetLayout(
            sheet,
            header = {
                StatusHeader(
                    reveal, market?.let { m -> { FeeMarketBadge(m, code, rates, current && !open) { marketSheet = true } } },
                    // Test coins have no price: its badge holds that corner instead.
                    ticker = if (primary?.chain?.test == true) null else { { TickerBadge(Asset.BTC, code, currencies.active, rates, current && !open) } },
                )
            },
            floor = anchors.floorFor(ONCHAIN), onNeed = { anchors.need[ONCHAIN] = it },
            top = {
                Box(
                    Modifier.fillMaxWidth()
                        .measureRoot { reveal.balanceTop = it.top; reveal.balanceH = it.height }
                        .graphicsLayer { translationY = reveal.progress * reveal.range }
                        .padding(start = 16.dp, end = 16.dp, top = BALANCE_TOP),
                ) {
                    if (primary?.chain?.test == true) SignetBadge(primary.chain, 
                        Modifier.align(Alignment.TopEnd).padding(top = 26.dp).graphicsLayer { alpha = 1f - (reveal.progress * 2f).coerceIn(0f, 1f) },
                    )
                    Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 22.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val primaryLabel by remember { derivedStateOf { reveal.progress > 0.5f } }
                        BalanceLabel(
                            primaryLabel, Modifier.pinned(anchors, ONCHAIN),
                            replace = primary?.takeIf { !primaryLabel }?.let { p -> {
                                OnchainWalletPill(
                                    p, onOpen = { scope.launch { reveal.settleTo(1f) } }, onHold = { nav.navigate(R0.onchainWallet(p.id)) { launchSingleTop = true } },
                                    Modifier.graphicsLayer { alpha = 1f - (reveal.progress * 2f).coerceIn(0f, 1f) },
                                    enabled = current,
                                )
                            } },
                        )
                        val showLabel = stringResource(if (hidden) R.string.home_showBalance else R.string.home_hideBalance)
                        Box(
                            Modifier.fillMaxWidth().pinnedSlot(anchors, ONCHAIN)
                                // Tap hides/shows (shared with Lightning); hold opens the primary wallet, or Add without one.
                                // Only on the page in front (the other's pinned copy lies over it).
                                .then(if (!current) Modifier else Modifier.combinedClickable(
                                    interactionSource = press, indication = null,
                                    onClickLabel = showLabel,
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        nav.navigate(primary?.let { R0.onchainWallet(it.id) } ?: R0.ONCHAIN_ADD) { launchSingleTop = true }
                                    },
                                ) { if (hidden) sensitiveGate { c.prefs.setHideBalance(false) } else c.prefs.setHideBalance(true) })
                                .padding(top = 16.dp, bottom = 2.dp).heightIn(min = 76.dp).testTag("onchain-balance-toggle")
                                .graphicsLayer { rollIn(ONCHAIN); val p = hold(); scaleX = 1f - 0.06f * p; scaleY = scaleX; alpha *= 1f - 0.3f * p },
                            contentAlignment = Alignment.Center,
                        ) {
                            FigureStrut()
                            AnimatedContent(
                                code,
                                transitionSpec = {
                                    val dir = if (currencies.active.indexOf(targetState) >= currencies.active.indexOf(initialState)) 1 else -1
                                    val ease = tween<IntOffset>(190, easing = FastOutSlowInEasing)
                                    (slideInHorizontally(ease) { dir * it / 3 } + fadeIn(tween(140, delayMillis = 40)))
                                        .togetherWith(slideOutHorizontally(ease) { -dir * it / 3 } + fadeOut(tween(90)))
                                        .using(SizeTransform(clip = false))
                                },
                                contentAlignment = Alignment.Center,
                                label = "currency",
                            ) { cc ->
                                BalanceFigure(shown, cc, rates, hidden, null, fromZero = false)
                            }
                        }
                        if (currencies.active.size >= 2) CurrencyToggle(
                            currencies.active, code, { cc -> c.prefs.setCurrencies(currencies.copy(selected = cc, localEdit = true)) }, Modifier.padding(top = 12.dp).pinnedGlide(anchors, ONCHAIN, anchors.toggleY),
                            onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); nav.navigate(R0.CURRENCIES) { launchSingleTop = true } },
                            enabled = current,
                        )
                        DotsSlot(anchors, ONCHAIN)
                        HomeSwap(anchors, ONCHAIN, current)
                    }
                }
            },
            below = {
                when {
                    wallets.isEmpty() -> OnchainCta(Modifier.revealAside(reveal), { nav.navigate(R0.ONCHAIN_CREATE) }, { nav.navigate(R0.ONCHAIN_IMPORT) })
                    primary?.backedUp == false -> Callout(
                        L.drawable.lucide_ic_shield_alert, stringResource(R.string.onchain_backup_nudge), Lw.Warning, { nav.navigate(R0.onchainBackup(primary.id)) },
                        Modifier.revealAside(reveal).padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag("onchain-backup-nudge"),
                    )
                }
                // A SHRINCSnet wallet that has never received anything: test coins, one tap away.
                val state = primary?.let { states[it.id] }
                if (primary?.chain == Chain.SHRINCSNET && primary.address != null && state?.balance?.total == 0L && state.txs.isEmpty()) {
                    FaucetButton(primary, Modifier.revealAside(reveal).padding(start = 16.dp, end = 16.dp, top = 12.dp))
                }
            },
            sheetContent = {
                Box(Modifier.graphicsLayer {
                    translationY = reveal.progress * (reveal.range + 160.dp.toPx())
                    alpha = (1f - reveal.progress * 1.6f).coerceIn(0f, 1f)
                }) {
                    val txs = primary?.let { states[it.id]?.txs }.orEmpty()
                    if (primary == null || (txs.isEmpty() && pendingConverts(Rail.Kind.ONCHAIN, primary.id).isEmpty())) AssetActivity(sheet, stringResource(if (wallets.isNotEmpty()) R.string.onchain_activity_empty else R.string.onchain_activity_noWallet), Modifier.pinned(anchors, ONCHAIN))
                    else OnchainActivity(sheet, primary, txs, Modifier.pinned(anchors, ONCHAIN), current)
                }
            },
        )
        RevealDeck(
            reveal, wallets.sortedBy { it.isPrimary }, { it.id }, Modifier.testTag("onchain-wallets"),
            header = { DeckTitle(reveal, stringResource(R.string.onchain_wallets), null, { nav.navigate(R0.ONCHAIN_ADD) }, "onchain-wallets-add") },
            empty = { DeckEmpty(L.drawable.lucide_ic_bitcoin, stringResource(R.string.onchain_empty_title)) },
            // Signet coins are worthless: the total (and its fiat) counts mainnet wallets only.
            footer = { if (wallets.size > 1) WalletsTotal(wallets.filter { it.chain == Chain.MAINNET }.sumOf { balances[it.id] ?: 0L }, code, rates, hidden, reveal) },
        ) { w ->
            OnchainRevealCard(
                w, balances[w.id], code, rates, hidden, reveal,
                onOpen = { nav.navigate(R0.onchainWallet(w.id)) },
                onSetPrimary = { c.onchain.setPrimary(w.id) },
                onRename = { name -> c.onchain.update(w.id) { it.copy(name = name) } },
                onBackup = { nav.navigate(R0.onchainBackup(w.id)) },
                onDelete = { deleting = w },
            )
        }
    }
    deleting?.let { w -> RemoveOnchainDialog(w, { deleting = null }) { deleting = null; c.onchain.remove(w.id) } }
    if (marketSheet) market?.let { FeeMarketSheet(it, code, rates) { marketSheet = false } }
}

/**
 * No wallets yet: the two ways in. Compact, so it fits above the activity line Lightning docks at (both pages
 * share that line, so a taller card would push Lightning's activity down too).
 */
/** Claims [Faucet.SATS] test sats for [w] from SHRINCSnet's faucet (a proof of work first, a few seconds). */
@Composable
private fun FaucetButton(w: OnchainWallet, modifier: Modifier) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(w.id) { mutableStateOf(false) }
    // Claimed: hidden until the payment shows up (then the wallet has activity and this never shows again).
    var claimed by remember(w.id) { mutableStateOf(false) }
    if (claimed) return
    val failed = stringResource(R.string.onchain_faucet_failed)
    LwButton(
        stringResource(R.string.onchain_faucet), {
            busy = true
            scope.launch {
                try {
                    Faucet.claim(c.http, w.address!!)
                    claimed = true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e !is java.io.IOException) Diagnostics.nonFatal(e)
                    context.toast(if (e is Faucet.Refused) "$failed ${e.message}" else failed)
                } finally {
                    busy = false
                }
            }
        },
        modifier.fillMaxWidth().testTag("onchain-faucet"), BtnVariant.Glass, loading = busy, size = BtnSize.Md, icon = L.drawable.lucide_ic_droplet,
    )
}

@Composable
private fun OnchainCta(modifier: Modifier, onCreate: () -> Unit, onImport: () -> Unit) {
    Column(
        modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).fillMaxWidth()
            .card().padding(12.dp).testTag("onchain-cta"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            LwIcon(L.drawable.lucide_ic_bitcoin, size = 18.dp, tint = LocalTone.current.light)
            Spacer(Modifier.width(8.dp))
            Txt(stringResource(R.string.onchain_cta_title), size = 14.sp, weight = FontWeight.SemiBold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LwButton(stringResource(R.string.onchain_create), onCreate, Modifier.weight(1f).testTag("onchain-cta-create"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_plus)
            LwButton(stringResource(R.string.onchain_import), onImport, Modifier.weight(1f).testTag("onchain-cta-import"), BtnVariant.Glass, size = BtnSize.Md, icon = L.drawable.lucide_ic_import)
        }
    }
}

/** The docked activity panel for a page without activity yet (Onchain, USDT): Lightning's twin, with [empty] in it. */
@Composable
internal fun AssetActivity(sheet: ActivitySheet, empty: String, pin: Modifier) {
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).then(pin).size(36.dp, 4.dp).graphicsLayer { alpha = 0.16f + 0.24f * sheet.progress }.background(Color.White, CircleShape))
        SheetTitle(sheet, pin)
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().glass(LwShape.Panel, GlassLevel.Thin).padding(vertical = 28.dp, horizontal = 16.dp), contentAlignment = Alignment.Center) {
            MutedText(empty, align = TextAlign.Center)
        }
    }
}

/**
 * Lightning's card, in its chain's tone (Bitcoin orange, or a test chain's own): the primary lit, the rest stepped back.
 * Tap = make primary (or open it), hold = menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OnchainRevealCard(
    w: OnchainWallet, balance: Long?, code: String, rates: Rates?, hidden: Boolean, reveal: HomeReveal,
    onOpen: () -> Unit, onSetPrimary: () -> Unit, onRename: (String) -> Unit, onBackup: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Read when drawing (the surface, the tile, the texts' layers): the card changing state never recomposes per frame.
    val sel = animateFloatAsState(if (w.isPrimary) 1f else 0f, Motion.touch(), label = "selected")
    Box {
        Row(
            Modifier.fillMaxWidth()
                .deckCard(chainTone(w.chain)) { sel.value }
                .combinedClickable(
                    onClick = { if (w.isPrimary) onOpen() else { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSetPrimary() } },
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                )
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .semantics { selected = w.isPrimary }
                .testTag("onchain-wallet-${w.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OnchainMark(w, 44) { sel.value }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(w.name, Modifier.weight(1f, fill = false).deckText { sel.value }, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    if (w.chain.test) { Spacer(Modifier.width(8.dp)); SignetBadge(w.chain) }
                }
                Spacer(Modifier.height(4.dp))
                Txt(onchainSubtitle(w, chain = false), size = 12.sp, weight = FontWeight.Medium, color = if (!w.backedUp) Lw.Warning else Lw.Neutral400, maxLines = 1)
            }
            Spacer(Modifier.width(12.dp))
            if (balance == null) Txt("—", size = CARD_FIGURE, color = Lw.Neutral400)
            else {
                val m = Modifier.deckText { sel.value }
                if (hidden) Txt("•••••", m, size = CARD_FIGURE, weight = FontWeight.SemiBold)
                else Odometer(Currencies.formatBalance(balance, code, rates), m, CARD_FIGURE, 0.sp, Lw.Text, fromZero = false, lineHeight = 24.sp)
            }
        }
        if (menu) OnchainActionsSheet(w, { menu = false }, onOpen, { renaming = true }, onBackup, onDelete)
        if (renaming) TextPrompt(stringResource(R.string.rw_rename), w.name, onDismiss = { renaming = false }) { v ->
            renaming = false
            v.trim().takeIf { it.isNotEmpty() && it != w.name }?.let(onRename)
        }
    }
}

/** Hold menu, the same sheet as a remote wallet's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnchainActionsSheet(w: OnchainWallet, onDismiss: () -> Unit, onDetails: () -> Unit, onRename: () -> Unit, onBackup: () -> Unit, onDelete: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tone = LocalTone.current
    fun then(action: () -> Unit) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); action() } }
    LwBottomSheet(onDismiss, "onchain-wallet-menu", state) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OnchainMark(w, 52)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Txt(onchainSubtitle(w), size = 13.sp, color = if (!w.backedUp) Lw.Warning else Lw.Text3, maxLines = 1)
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(Lw.RimSoft))
        SheetAction(L.drawable.lucide_ic_info, stringResource(R.string.sweep_menu_details), Lw.Text, "onchain-menu-details") { then(onDetails) }
        SheetAction(L.drawable.lucide_ic_pencil, stringResource(R.string.rw_rename), Lw.Text, "onchain-menu-rename") { then(onRename) }
        if (w.paysSwaps && convertAvailable()) {
            val nav = LocalNav.current
            SheetAction(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_title), Lw.Text, "onchain-menu-swap") { then { nav.navigate(R0.convert(Rail.Onchain.key, w.id)) } }
        }
        if (w.seed && !w.keyOnly) SheetAction(L.drawable.lucide_ic_key_round, stringResource(if (w.backedUp) R.string.onchain_showPhrase else R.string.onchain_backupNow), tone.light, "onchain-menu-backup") { then(onBackup) }
        SheetAction(L.drawable.lucide_ic_trash_2, stringResource(R.string.onchain_remove), Lw.Danger, "onchain-menu-remove", Lw.Danger) { then(onDelete) }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

/** Removing a wallet that holds keys says what's at stake; a watch-only one is easy to bring back. */
@Composable
internal fun RemoveOnchainDialog(w: OnchainWallet, onDismiss: () -> Unit, onConfirm: () -> Unit) = LwAlertDialog(
    onDismissRequest = onDismiss,
    title = { DialogTitle(w.name) },
    text = {
        Txt(
            stringResource(when { w.watchOnly -> R.string.onchain_remove_watch; w.keyOnly -> R.string.onchain_remove_key; !w.backedUp -> R.string.onchain_remove_notBackedUp; else -> R.string.onchain_remove_seed }),
            color = if (!w.watchOnly && !w.backedUp) Lw.Warning else Lw.Text2,
        )
    },
    confirmButton = { ModalAction(stringResource(R.string.onchain_remove), onConfirm, Modifier.testTag("onchain-remove-confirm"), destructive = true) },
)

/** "12 words", "24 words + passphrase". */
@Composable
internal fun phraseSummary(w: OnchainWallet) = pluralStringResource(R.plurals.onchain_word_count, w.words, w.words) + if (w.passphrase) " + passphrase" else ""

/**
 * The primary onchain wallet's activity: pending txs first, each saying what it waits for (a send offers Speed up on
 * its detail), then the confirmed ones by day, in the same rows as Lightning's.
 */
@Composable
private fun OnchainActivity(sheet: ActivitySheet, w: OnchainWallet, txs: List<OnchainTx>, pin: Modifier, current: Boolean) {
    val nav = LocalNav.current
    val c = io.lawallet.wallet.ui.LocalContainer.current
    val labels = rememberDayLabels()
    // Confirming: in the mempool or under six blocks deep (without a tip yet, only the unconfirmed ones).
    val tip by c.onchainWallets.tip(w.chain).collectAsState()
    fun confirming(t: OnchainTx) = t.pending || (tip != null && t.confirmations(tip) < SAFE_CONFIRMATIONS)
    // ARS cash-outs paid onchain (from this wallet, or elsewhere) are pinned on top until the pesos land; their tx hides meanwhile.
    val swaps by c.swaps.swaps.collectAsState()
    val payins by c.swaps.payins.collectAsState()
    val pinned = remember(swaps, payins, w.id) {
        swaps.filter { it.onchain && it.status == "PENDING" && (it.paidAt != null || it.id in payins) && payins[it.id]?.walletId.let { id -> id == null || id == w.id } }
    }
    // Swaps to or from it too.
    val converts = pendingConverts(Rail.Kind.ONCHAIN, w.id)
    val hidden = remember(pinned, payins) { pinned.mapNotNull { payins[it.id]?.txid }.toSet() }
    val pending = remember(txs, tip, hidden, converts) { txs.filter { confirming(it) && it.txid !in hidden && converts.none { o -> o.moved(it.txid) } } }
    val done = remember(txs, tip) { txs.filterNot(::confirming).map { it.toTx() } }
    val rows = remember(done) { activityRows(done, months = true) { true } }
    val paging = remember { ActivityPaging().apply { hasMore = false } }
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        Box(Modifier.align(Alignment.CenterHorizontally).then(pin).size(36.dp, 4.dp).graphicsLayer { alpha = 0.16f + 0.24f * sheet.progress }.background(Color.White, CircleShape))
        SheetTitle(sheet, pin)
        Box(Modifier.weight(1f).sheetTailFade(sheet)) {
            LazyColumn(Modifier.fillMaxSize().testTag("onchain-activity"), contentPadding = PaddingValues(bottom = 260.dp)) {
                items(pinned.size, key = { "s:" + pinned[it].id }) { i -> PendingSwapCard(pinned[i]) { nav.navigate(R0.cashOutOrder(pinned[i].id)) } }
                items(converts.size, key = { "c:" + converts[it].id }) { i -> PendingConvertCard(converts[i]) { nav.navigate(R0.convertOrder(converts[i].id)) } }
                if (pending.isNotEmpty()) {
                    // The day headers' look (the list's other section titles).
                    item("pending-title") { SectionHeader(stringResource(R.string.onchain_confirming), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp)) }
                    items(pending.size, key = { "p:" + pending[it].txid }) { i -> PendingRow(pending[i], pending[i].confirmations(tip), current) { nav.navigate(R0.onchainTx(w.id, pending[i].txid)) } }
                }
                // A cash-out's tx opens its order (where the pesos went); the tx is a tap away from there.
                if (done.isNotEmpty()) activityList(rows, done, labels, paging) { t -> nav.navigate(c.swaps.byHash(t.paymentHash)?.let { R0.cashOutOrder(it.id) } ?: c.convert.byTx(t.paymentHash)?.let { R0.convertOrder(it.id) } ?: R0.onchainTx(w.id, t.paymentHash)) }
            }
        }
    }
}

/**
 * A tx on its way to six blocks: its six-block strip (confirmed ones solid, the next one being mined pulsing), what it
 * waits for, and the amount. The clock pulses until the first block (only on the page in front: [current]), then settles.
 */
@Composable
private fun PendingRow(tx: OnchainTx, confirmations: Int, current: Boolean, onClick: () -> Unit) {
    val color = if (tx.incoming) Lw.Success else Lw.Text
    val pulse = if (current && confirmations <= 0) rememberInfiniteTransition(label = "pending").animateFloat(0.45f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse") else null
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).clip(LwShape.Control)
            .background(color.copy(alpha = 0.07f)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp).testTag("onchain-pending-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDisc(if (confirmations > 0) L.drawable.lucide_ic_box else L.drawable.lucide_ic_clock, Modifier.graphicsLayer { alpha = pulse?.value ?: 1f }, tint = color)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Txt(stringResource(if (tx.incoming) R.string.onchain_pending_in else R.string.onchain_pending_out), size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
            BlockStrip(confirmations, if (tx.incoming) Lw.Success else LocalTone.current.base, active = current)
            Txt(
                if (confirmations > 0) stringResource(R.string.onchain_confirmations_of, confirmations, SAFE_CONFIRMATIONS) else pendingLine(tx),
                size = 12.sp, color = Lw.Text3, maxLines = 1,
            )
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Txt((if (tx.incoming) "+" else "−") + Currencies.formatSats(tx.amount), size = 14.sp, weight = FontWeight.SemiBold, color = color)
            Spacer(Modifier.width(4.dp))
            Txt("sats", size = 12.sp, color = Lw.Neutral400)
        }
    }
}
