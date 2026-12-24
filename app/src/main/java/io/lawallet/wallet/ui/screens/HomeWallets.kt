package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.core.convert.Rail
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.components.BtnSize
import io.lawallet.wallet.ui.components.BtnVariant
import io.lawallet.wallet.ui.components.LwButton
import io.lawallet.wallet.ui.components.MonoLabel
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.TextPrompt
import io.lawallet.wallet.ui.components.LwBottomSheet
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import io.lawallet.wallet.ui.rememberSettled
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ExperimentalMaterial3Api
import io.lawallet.wallet.ui.theme.Glass
import androidx.compose.runtime.remember
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import io.lawallet.wallet.app.FlowStore
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Column
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.animation.core.tween
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.core.api.Custody
import io.lawallet.wallet.core.api.RemoteWallet
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Rates
import io.lawallet.wallet.ui.components.LwIcon
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.Spinner
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import com.composables.icons.lucide.R as L

/*
 * Home's wallet reveal. Swiping down slides the balance block to the bottom of the screen, 1:1 with the
 * finger, and the remote wallets fan out in the space it leaves. Releases spring to the end the gesture
 * aimed at; a swipe up or back closes it. A translucent copy of the balance travels into the primary
 * wallet's card on the way, scrubbed by the same progress.
 */
@Stable
internal class HomeReveal {
    /** 0 = closed, 1 = balance at the bottom and wallets showing (springs overshoot a touch). */
    var progress by mutableFloatStateOf(0f)
        private set

    // Root-space geometry, measured by Home.
    var rootTop by mutableFloatStateOf(0f)
    var rootH by mutableFloatStateOf(0f)
    var bottomReserve by mutableFloatStateOf(0f) // the floating tab bar
    var headerBottom by mutableFloatStateOf(0f)
    var balanceTop by mutableFloatStateOf(0f)
    var balanceH by mutableFloatStateOf(0f)
    /** The wallet pill at rest, and the selected card where the open list lands it: [WalletPillMorph]'s two ends. */
    var pill by mutableStateOf(Rect.Zero)
    var card by mutableStateOf(Rect.Zero)
    /** The pill's mark and name at rest (root space), and the selected card's, relative to the card: they morph across. */
    var pillMark by mutableStateOf(Rect.Zero)
    var pillName by mutableStateOf(Rect.Zero)
    var cardMark by mutableStateOf(Rect.Zero)
    var cardName by mutableStateOf(Rect.Zero)
    /** A pill shows above: the selected card (nearest the balance) comes in as the pill's shape lands, not on its own. */
    var hero by mutableStateOf(false)
    /** A wallet whose long-press menu should open (the pill's long press asks its card). */
    var menuFor by mutableStateOf<String?>(null)

    /** Where the balance block's top lands when open. */
    /** Height the wallet list wants (measured even while closed, so the first drag already knows where it lands). */
    var listH by mutableFloatStateOf(0f)
    var minTravel by mutableFloatStateOf(0f)
    /** Px at the balance block's top that fade out as the list opens: the list may cover them. */
    var tuckTop by mutableFloatStateOf(0f)
    /** Lowest the list may reach (the balance's visible top): the balance then sits just above the tab bar. */
    val maxLanding get() = rootTop + rootH - bottomReserve - balanceH + tuckTop
    /** The balance tucks right under the list: more wallets, further down (never past [maxLanding]). */
    val landing get() = (headerBottom + listH).coerceAtMost(maxLanding).coerceAtLeast(balanceTop + tuckTop + minTravel)
    /** Px the balance travels: the finger moves it 1:1. */
    val range get() = (landing - tuckTop - balanceTop).coerceAtLeast(0f)
    val open get() = progress > 0f

    private var settling: Job? = null

    /** Moves by a finger delta (positive = down = opening); returns the part of [dy] used. */
    private fun dragBy(dy: Float): Float {
        val r = range
        if (r <= 0f) return 0f
        settling?.cancel()
        val old = progress
        progress = (old + dy / r).coerceIn(0f, 1f)
        return (progress - old) * r
    }

    /** Jumps straight to [target] (restoring a state, nothing to animate). */
    fun snapTo(target: Float) { settling?.cancel(); progress = target }

    /** A [reopen] is coming: the deck lays out at once instead of waiting for Home to settle. */
    var reopening by mutableStateOf(false)
        private set

    /** Opens the list again on the way back to Home: placed at once, or [animate]d (a wallet just added). */
    suspend fun reopen(animate: Boolean) {
        reopening = true
        // The layout and the deck have measured: the reveal never opens over an empty list or short of its landing.
        snapshotFlow { range > 0f && listH > 0f }.first { it }
        if (animate) settleTo(1f) else snapTo(1f)
    }

    suspend fun settleTo(target: Float, velocity: Float = 0f) = coroutineScope {
        settling = coroutineContext[Job]
        val r = range.takeIf { it > 0f } ?: 1f
        // A soft bounce landing open; closing settles without one so nothing peeks above the fold.
        val spec = spring<Float>(if (target == 1f) 0.78f else Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)
        animate(progress, target, velocity / r, spec) { v, _ -> progress = v.coerceIn(0f, 1.04f) }
    }

    private suspend fun fling(v: Float): Velocity? {
        if (progress <= 0f || progress >= 1f) return null
        settleTo(when { v > FLING -> 1f; v < -FLING -> 0f; progress > 0.5f -> 1f; else -> 0f }, v)
        return Velocity(0f, v)
    }

    /** The activity sheet's progress (0 = docked), so one swipe never runs through Home's middle state. */
    var sheetProgress: () -> Float = { 0f }

    /** Who the current swipe moves; decided on its first delta, cleared when it is released. */
    private enum class Owner { Reveal, Other }
    private var owner: Owner? = null

    /**
     * Home has three rests: wallets (reveal open), the middle (balance + docked activity) and the
     * activity sheet raised. A swipe moves one layer and stops at the middle: closing the wallets never
     * carries on into lifting the activity, and lowering the activity never carries on into the wallets.
     * From the middle, the first direction picks the layer (down = wallets, up = activity).
     */
    /** A finger is down on the wallet list: it scrolls first, and only its leftover moves the reveal. */
    var inList = false

    private fun ownerFor(dy: Float) = owner ?: when {
        progress > 0f -> Owner.Reveal
        sheetProgress() > 0f -> Owner.Other
        dy > 0f -> Owner.Reveal
        else -> Owner.Other
    }.also { owner = it }

    /** On Home's root. */
    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y == 0f || ownerFor(available.y) != Owner.Reveal || inList) return Offset.Zero
            // While the swipe is ours, up-drags close the wallets and the rest is swallowed: the sheet never lifts.
            if (available.y < 0f) { dragBy(available.y); return Offset(0f, available.y) }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
            if (available.y > 0f && source == NestedScrollSource.UserInput && ownerFor(available.y) == Owner.Reveal) Offset(0f, dragBy(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity {
            val mine = owner == Owner.Reveal
            owner = null
            return if (mine) fling(available.y) ?: Velocity.Zero else Velocity.Zero
        }
    }

    /** On the wallet list: it scrolls first, whatever it leaves over moves the reveal. */
    val listConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
            if (source == NestedScrollSource.UserInput) Offset(0f, dragBy(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity) = fling(available.y) ?: Velocity.Zero
    }

    companion object {
        private const val FLING = 900f // px/s
    }
}

private fun LayoutCoordinates.rootRect() = positionInRoot().let { Rect(it, Offset(it.x + size.width, it.y + size.height)) }
internal fun smooth(a: Float, b: Float, x: Float) = ((x - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** The wallet list, filling the space between the header and the landed balance. */
@Composable
internal fun WalletsReveal(
    reveal: HomeReveal,
    wallets: List<RemoteWallet>?,
    balances: Map<String, Long?>,
    code: String,
    rates: Rates?,
    hidden: Boolean,
    onOpen: (RemoteWallet) -> Unit,
    onSetPrimary: (RemoteWallet) -> Unit,
    /** "nwc", "lncurl" or "plugin:<id>", picked in the add sheet. */
    onAdd: (String) -> Unit,
    onManage: () -> Unit,
    /** Set while picking where to sweep this wallet's funds: the list turns into a destination picker. */
    sweepFrom: String? = null,
    onSweep: (RemoteWallet) -> Unit = {},
    onSweepTo: (RemoteWallet) -> Unit = {},
    onSweepCancel: () -> Unit = {},
    onRename: (RemoteWallet, String) -> Unit = { _, _ -> },
    onTransfer: (RemoteWallet) -> Unit = {},
    /** Sends from a wallet into the one in use (the selected card); null hides the action. */
    onWithdraw: ((RemoteWallet) -> Unit)? = null,
    canWithdraw: (RemoteWallet) -> Boolean = { true },
    onDelete: (RemoteWallet, Long?) -> Unit = { _, _ -> },
    /** Just added: its card plays the entrance once the list is open. */
    newWalletId: String? = null,
    /** Being added from here: a setting-up card until LaWallet answers, then the wallet under the same key. */
    pending: FlowStore.PendingWallet? = null,
    /** Bottom-left under the list, across from the total. */
    footerStart: (@Composable () -> Unit)? = null,
    /** The address is locked to its wallet: only that wallet shows. */
    locked: Boolean = false,
    /** Locks or unlocks it (the selected card's lock button); null hides the button. */
    onLock: (() -> Unit)? = null,
    /** Being deleted: folded out of the list before they leave it, the rest closing over them. */
    leaving: Set<String> = emptySet(),
    /** A transfer just made between two of these wallets: what each card's figure gains (+) or loses (−). */
    deltas: Map<String, Long> = emptyMap(),
) {
    val created = pending?.created
    // One card from setting up to settled: the placeholder, then the created wallet (even the frame before Home's list
    // has it), always under the name picked here, so a list refresh can't bring back the server's old name meanwhile.
    val placeholder = pending?.let {
        if (created == null) RemoteWallet(it.key, it.name, status = PENDING, isDefault = it.selected, provider = if (it.lncurl) "lncurl" else null)
        else created.copy(name = it.name).takeIf { wallets?.none { w -> w.id == created.id } == true }
    }
    val all = wallets?.let { ws ->
        val named = if (created == null) ws else ws.map { if (it.id == created.id) it.copy(name = pending.name) else it }
        if (placeholder == null) named else named.map { if (placeholder.isDefault) it.copy(isDefault = false) else it } + placeholder
    }
    // When each wallet was last the selected one (kept on this device): the rest sit most recent nearest the primary.
    val c = io.lawallet.wallet.ui.LocalContainer.current
    val usedAt = remember { androidx.compose.runtime.mutableStateMapOf<String, Long>().apply { putAll(c.prefs.cached(PRIMARY_AT, primaryAtSer).orEmpty()) } }
    val primaryId = all?.find { it.isDefault && it.isActive }?.id
    LaunchedEffect(primaryId) {
        if (primaryId == null) return@LaunchedEffect
        usedAt[primaryId] = System.currentTimeMillis()
        c.prefs.setCached(PRIMARY_AT, primaryAtSer, usedAt.toMap())
    }
    // Primary last (right above the balance), then the ones being set up or working, then the most recently primary.
    val sorted = all?.sortedWith(compareBy<RemoteWallet> { it.isDefault }.thenBy { it.isActive || it.status == PENDING }.thenBy { usedAt[it.id] ?: 0L })

    val keyOf = { w: RemoteWallet -> if (created != null && w.id == created.id) pending.key else w.id }
    // Locked: just its wallet shows; the rest fold away (and back), so none can be tapped into its place by accident.
    val folds = locked && sorted.orEmpty().any { it.isDefault }
    val folded = { w: RemoteWallet -> (folds && !w.isDefault) || w.id in leaving }
    var adding by remember { mutableStateOf(false) }
    if (adding) AddWalletSheet({ adding = false }, onAdd)
    RevealDeck(
        reveal, sorted, keyOf, Modifier.testTag("home-wallets"), hidden = folded,
        header = {
            AnimatedContent(
                sweepFrom != null,
                transitionSpec = {
                    (fadeIn(tween(Motion.Fast, 60)) + slideInVertically(Motion.touch()) { -it / 2 })
                        .togetherWith(fadeOut(tween(Motion.Control)) + slideOutVertically(tween(Motion.Fast)) { it / 3 })
                },
                label = "sweepBanner",
            ) { picking ->
                if (picking) SweepPickBanner(onSweepCancel)
                else Column {
                    DeckTitle(reveal, stringResource(R.string.settings_remoteWallets), onManage, { adding = true }, addEnabled = placeholder == null)
                    // Where the other wallets would be: how to get them back.
                    AnimatedVisibility(locked, enter = fadeIn(tween(Motion.Fast)) + expandVertically(), exit = fadeOut(tween(Motion.Control)) + shrinkVertically()) {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp).testTag("home-wallets-locked"), verticalAlignment = Alignment.CenterVertically) {
                            LwIcon(L.drawable.lucide_ic_lock, size = 14.dp, tint = Lw.Text2)
                            Spacer(Modifier.width(8.dp))
                            Txt(stringResource(R.string.rw_locked_note), size = 13.sp, color = Lw.Text2)
                        }
                    }
                }
            }
        },
        empty = { DeckEmpty(L.drawable.lucide_ic_wallet, stringResource(R.string.remoteWallets_list_emptyTitle)) },
        footer = {
            val many = sorted.orEmpty().count { !folded(it) } > 1
            // Lock / Unlock wallet: first thing bottom-left, opposite the total.
            val canLock = onLock != null && sorted.orEmpty().any { it.isDefault && it.isActive }
            if (many || footerStart != null || canLock) WalletsTotal(sorted.orEmpty().filter { it.isActive }.sumOf { balances[it.id] ?: 0L }, code, rates, hidden, reveal, many) {
                if (canLock) LockWalletButton(locked) { onLock?.invoke() }
                if (canLock && footerStart != null) Spacer(Modifier.width(8.dp))
                footerStart?.invoke()
            }
        },
    ) { w ->
        val adding = pending != null && keyOf(w) == pending.key
        NewWalletEntrance(w.id == newWalletId || adding, LwShape.Panel, start = { snapshotFlow { reveal.progress >= 0.97f }.first { it }; delay(60) }, ready = w.status != PENDING) {
            WalletRevealCard(
                w, if (w.isActive) balances[w.id] else null, w.status == PENDING || (w.isActive && !balances.containsKey(w.id)),
                code, rates, hidden, reveal, { onOpen(w) }, { onSetPrimary(w) },
                sweepFrom, { onSweep(w) }, { onSweepTo(w) }, { name -> onRename(w, name) }, { onTransfer(w) }, { onDelete(w, if (w.isActive) balances[w.id] else null) },
                onWithdraw = onWithdraw?.takeIf { canWithdraw(w) }?.let { f -> { f(w) } },
                delta = deltas[w.id],
            )
        }
    }
}

private const val PRIMARY_AT = "rw-primary-at"
private val primaryAtSer = kotlinx.serialization.builtins.MapSerializer(String.serializer(), Long.serializer())

/**
 * The deck both Home pages reveal (remote wallets on Lightning, onchain wallets on Onchain): [items] come
 * sorted with the primary last, right above the balance, and fan out of it as the reveal opens.
 */
@Composable
internal fun <T> RevealDeck(
    reveal: HomeReveal,
    items: List<T>?,
    key: (T) -> Any,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    empty: @Composable () -> Unit,
    footer: @Composable () -> Unit = {},
    /** Cards folded out of the list (shrinking and fading, the rest closing over them) without leaving it. */
    hidden: (T) -> Boolean = { false },
    card: @Composable (T) -> Unit,
) {
    val top = reveal.headerBottom - reveal.rootTop
    val bottom = reveal.maxLanding - reveal.rootTop
    if (bottom - top <= 0f) return
    // Closed, the deck is measured but never drawn: its cards (and every card's odometers) wait until Home has drawn
    // and settled, so they don't hold up its first frame. They're in well before a drag can open it. Coming back to
    // Home with the list open, it's needed now: the reopen waits for it.
    if (!rememberSettled() && !reveal.reopening) return
    Column(
        modifier.fillMaxWidth()
            .layout { m, c ->
                // Wraps its content up to the room above the tab bar; only placed (drawn, touchable) while open.
                val p = m.measure(c.copy(minHeight = 0, maxHeight = (bottom - top).toInt().coerceAtLeast(0)))
                reveal.listH = p.height.toFloat()
                layout(p.width, p.height) { if (reveal.open) p.place(0, top.toInt()) }
            }
            .graphicsLayer { alpha = smooth(0.05f, 0.35f, reveal.progress) },
    ) {
        header()
        when {
            items == null -> LoadingBox(Modifier.padding(top = 32.dp))
            items.isEmpty() -> empty()
            else -> {
                Column(Modifier.weight(1f, fill = false)) {
                // Laid out from the bottom (reverseLayout), so the primary stays right above the balance even when
                // the room changes (switching address moves the balance); item 0 is the primary.
                val listState = rememberLazyListState()
                // A new primary: stay at the bottom instead of following the old primary's key up the list (that
                // scroll, then the snap back, made the cards jump); the cards then slide to their new places.
                val primaryKey = key(items.last())
                val shownPrimary = remember { arrayOf(primaryKey) }
                if (shownPrimary[0] != primaryKey) { shownPrimary[0] = primaryKey; listState.requestScrollToItem(0) }
                // Back to the primary on a new list, a new primary (switching address re-picks it) and every close.
                LaunchedEffect(listState, items.size, key(items.last())) {
                    listState.scrollToItem(0)
                    snapshotFlow { reveal.open }.collect { if (!it) listState.scrollToItem(0) }
                }
                // Fades the bottom edge only while cards run past it; at the primary the bottom is just padding.
                val fade by animateFloatAsState(if (listState.canScrollBackward) 1f else 0f, tween(Motion.Fast), label = "deck-fade")
                LazyColumn(
                    // Shrinks (and scrolls) before it pushes the total out of the room.
                    Modifier.weight(1f, fill = false).fillMaxWidth().nestedScroll(reveal.listConnection).pointerInput(reveal) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            reveal.inList = true
                            try { do { val e = awaitPointerEvent(PointerEventPass.Initial) } while (e.changes.any { it.pressed }) }
                            finally { reveal.inList = false }
                        }
                    }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                        drawContent()
                        if (fade > 0f) drawRect(
                            Brush.verticalGradient(0f to Color.Black, 1f to Color.Black.copy(alpha = 1f - fade), startY = size.height - 36.dp.toPx(), endY = size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    },
                    state = listState,
                    reverseLayout = true,
                    // Bottom room so a bounce or the cards' scale never clips sharply at the edge.
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                ) {
                    itemsIndexed(items.asReversed(), key = { _, w -> key(w) }) { d, w ->
                        Box(
                            Modifier.animateItem(placementSpec = spring(0.8f, Spring.StiffnessMediumLow))
                                // The selected card's place in the open list (before its own layer): the pill lands there.
                                .then(if (d == 0) Modifier.onGloballyPositioned { reveal.card = it.rootRect() } else Modifier)
                                .graphicsLayer {
                                // The deck rides down on top of the balance: shifted up by the travel the balance has
                                // left, so the primary sits right above the moving figure from its first frame and
                                // the cards slide out from under the header. At rest (open) the shift is zero.
                                // d: distance from the primary (nearest the balance), which leads
                                // Under a pill, the selected card fades in only as the pill's shape lands on it.
                                val hero = d == 0 && reveal.hero
                                val t = if (hero) smooth(MORPH_LAND, MORPH_DONE, reveal.progress)
                                    // Under a pill, the rest follow its growth instead of racing it.
                                    else deckEntrance(d, if (reveal.hero) smooth(0.2f, 1f, reveal.progress) else reveal.progress)
                                alpha = t
                                translationY = -(1f - reveal.progress) * reveal.range - (1f - t) * 12.dp.toPx() * d
                                val s = if (hero) 1f else 0.92f + 0.08f * t
                                scaleX = s; scaleY = s
                                transformOrigin = TransformOrigin(0.5f, 1f) // grow from the bottom edge: it stays on the balance
                            },
                        ) {
                            // The gap lives in the card's slot (not the list's spacing), so a folded card takes its gap with it.
                            androidx.compose.animation.AnimatedVisibility(
                                !hidden(w),
                                enter = fadeIn(tween(260, 80)) + expandVertically(spring(0.9f, Spring.StiffnessMediumLow), expandFrom = Alignment.Top),
                                exit = fadeOut(tween(160)) + shrinkVertically(spring(0.9f, Spring.StiffnessMediumLow), shrinkTowards = Alignment.Top),
                            ) { Box(if (d > 0) Modifier.padding(bottom = 10.dp) else Modifier) { card(w) } }
                        }
                    }
                }
                footer()
                }
            }
        }
    }
}

/**
 * How far the deck card [d] places from the primary has come in (0 → 1) at reveal [progress]: the nearer cards lead.
 * The lag is capped so every window ends by progress 1. Uncapped, cards past the 6th never reached 1, and stayed
 * shifted up (12dp × d), shrunk and dimmed in the open list, the gaps growing up the list.
 */
internal fun deckEntrance(d: Int, progress: Float): Float {
    val lag = (d * 0.06f).coerceAtMost(0.3f)
    return smooth(0.12f + lag, 0.7f + lag, progress)
}

/** The deck's title row: what the list is (tap to manage, when [onManage]) and an Add button. */
@Composable
internal fun DeckTitle(reveal: HomeReveal, title: String, onManage: (() -> Unit)?, onAdd: (() -> Unit)?, addTag: String = "home-wallets-add", addEnabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).graphicsLayer {
            // Under a pill, the row waits until the pill has grown down past it (it would sit right under it).
            val p = if (reveal.hero) smooth(0.45f, 0.8f, reveal.progress) else reveal.progress
            translationY = (1f - smooth(0f, 0.6f, p)) * -16.dp.toPx()
            if (reveal.hero) alpha = p
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).clip(CircleShape).then(if (onManage != null) Modifier.clickable(onClick = onManage) else Modifier).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(title, size = 14.sp, weight = FontWeight.Medium, color = Lw.Neutral400)
            if (onManage != null) LwIcon(L.drawable.lucide_ic_chevron_right, size = 16.dp, tint = Lw.Neutral400)
        }
        if (onAdd != null) LwButton(stringResource(R.string.rw_add), onAdd, Modifier.testTag(addTag), BtnVariant.Glass, enabled = addEnabled, size = BtnSize.Sm, icon = L.drawable.lucide_ic_plus)
    }
}

@Composable
internal fun DeckEmpty(icon: Int, text: String) = Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(64.dp).glass(CircleShape), contentAlignment = Alignment.Center) { LwIcon(icon, size = 28.dp, tint = Lw.Text2) }
    Spacer(Modifier.height(12.dp))
    MutedText(text)
}

/** A remote wallet's colour: LNCurl green, else NWC purple. */
internal fun walletAccent(w: RemoteWallet) = if (w.isLncurl) Lw.LncurlGreen else Lw.NwcPurple

/**
 * A wallet's mark on a gradient tile of its colour, lit from muted by [selected] (0..1). [modifier] sits inside the
 * tile's clip, so a click there ripples in its rounded shape.
 */
@Composable
internal fun WalletTile(w: RemoteWallet, size: Dp, selected: Float = 1f, modifier: Modifier = Modifier) = WalletTile(w, size, modifier) { selected }

/** [WalletTile] with [selected] read when drawing: a card changing state repaints its tile without recomposing. */
@Composable
private fun WalletTile(w: RemoteWallet, size: Dp, modifier: Modifier, selected: () -> Float) {
    val own = walletAccent(w)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size / 3.2f)).then(modifier).drawBehind {
            val s = selected().coerceIn(0f, 1f)
            val accent = lerp(Lw.Neutral400, own, s)
            drawRect(Brush.linearGradient(listOf(accent.copy(alpha = 0.18f + 0.18f * s), accent.copy(alpha = 0.06f + 0.04f * s))))
        },
        contentAlignment = Alignment.Center,
    ) { DeckMark(w, size * 0.45f, Modifier.graphicsLayer { alpha = 0.6f + 0.4f * selected().coerceIn(0f, 1f) }) }
}

/**
 * A deck card's surface: glass at rest; lit (the wallet in use, a sweep's targets), [tone] washes it from the top left
 * and rings it. [lit] (0..1) and [ring] (the ring's strength) are read when drawing, so a card changing state repaints
 * without recomposing.
 */
internal fun Modifier.deckCard(tone: Tone, ring: () -> Float = { 0.55f }, lit: () -> Float) =
    glass(LwShape.Panel, GlassLevel.Thin).drawWithCache {
        val d = (size.width + size.height) / 4f
        val wash = Brush.linearGradient(
            0f to tone.base.copy(alpha = 0.30f), 0.45f to tone.base.copy(alpha = 0.10f), 1f to tone.base.copy(alpha = 0.03f),
            start = Offset(size.width / 2 - d, size.height / 2 - d), end = Offset(size.width / 2 + d, size.height / 2 + d),
        )
        val w = 1.dp.toPx()
        val corner = CornerRadius(24.dp.toPx() - w / 2)
        val stroke = Stroke(w)
        onDrawBehind {
            val s = lit().coerceIn(0f, 1f)
            if (s > 0f) {
                drawRect(wash, alpha = s)
                drawRoundRect(tone.base, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), corner, style = stroke, alpha = (ring() * s).coerceIn(0f, 1f))
            }
        }
    }

/** A deck card's name and figure: the sub-text's grey at rest, white as [lit] (0..1, read in the layer) comes up. */
internal fun Modifier.deckText(lit: () -> Float) = graphicsLayer {
    alpha = 0.64f + 0.36f * lit().coerceIn(0f, 1f)
    compositingStrategy = CompositingStrategy.ModulateAlpha // glyphs don't overlap: no offscreen buffer
}

/** Bottom right of the list: every active wallet's balance summed, rolling like the cards as figures arrive. */
@Composable
internal fun WalletsTotal(sats: Long, code: String, rates: Rates?, hidden: Boolean, reveal: HomeReveal, total: Boolean = true, start: (@Composable () -> Unit)? = null) =
    WalletsTotal(Currencies.formatBalance(sats, code, rates), Currencies.unitLabel(code), hidden, reveal, total, start)

/** [WalletsTotal] for a figure already formatted (USDT sums micro-USDT, not sats). */
@Composable
internal fun WalletsTotal(figure: String, unit: String, hidden: Boolean, reveal: HomeReveal, total: Boolean = true, start: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp)
            .graphicsLayer {
                alpha = smooth(0.5f, 1f, reveal.progress)
                translationY = -(1f - reveal.progress) * reveal.range // moves with the deck
            }.testTag("home-wallets-total"),
        verticalAlignment = Alignment.Bottom,
    ) {
        // The total keeps its width; the left gets what's left, on this one line (its labels ellipsize rather than wrap).
        if (start != null) Row(Modifier.weight(1f), verticalAlignment = Alignment.Bottom) { start() } else Spacer(Modifier.weight(1f))
        if (!total) return@Row
        Txt(stringResource(R.string.send_preview_total), Modifier.padding(end = 8.dp, bottom = 2.dp), size = 13.sp, weight = FontWeight.Medium, color = Lw.Neutral400)
        if (hidden) Txt("•••••", size = CARD_FIGURE, weight = FontWeight.SemiBold)
        else Odometer(figure, Modifier, CARD_FIGURE, 0.sp, Lw.Text, fromZero = false, lineHeight = 24.sp)
        Txt(unit, Modifier.padding(start = 4.dp, bottom = 2.dp), size = 13.sp, color = Lw.Neutral400)
    }
}

/**
 * The primary reads as selected (the page tone's ring and wash, full colour). The rest sit back, their mark and
 * figures greyed; tapping one makes it primary, and the two cards cross-fade their states. Long press opens details.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WalletRevealCard(
    w: RemoteWallet, balance: Long?, loading: Boolean, code: String, rates: Rates?, hidden: Boolean,
    reveal: HomeReveal, onOpen: () -> Unit, onSetPrimary: () -> Unit,
    sweepFrom: String?, onSweep: () -> Unit, onSweepTo: () -> Unit, onRename: (String) -> Unit, onTransfer: () -> Unit, onDelete: () -> Unit,
    /** A transfer's change to this figure, shown beside it (green in, white out) while the figure rolls. */
    delta: Long? = null,
    onWithdraw: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var custodySheet by remember { mutableStateOf(false) }
    if (custodySheet) CustodySheet(w) { custodySheet = false }
    LaunchedEffect(reveal.menuFor) { if (reveal.menuFor == w.id) { reveal.menuFor = null; menu = true } }
    val picking = sweepFrom != null
    val isSource = w.id == sweepFrom
    val tone = LocalTone.current
    val haptics = LocalHapticFeedback.current
    val lncurl = w.isLncurl
    val active = w.isActive
    // While picking a sweep destination, every eligible target lights up and the source steps back.
    val target = picking && !isSource && w.isActive
    // Read when drawing (the surface, the tile, the texts' layers): a card changing state never recomposes per frame.
    val sel = animateFloatAsState(if (if (picking) target else w.isDefault) 1f else 0f, Motion.touch(), label = "selected")
    val pulse = if (target) rememberInfiniteTransition(label = "pick").animateFloat(0.35f, 0.85f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "ring") else null
    val settingUp = w.status == PENDING
    // A sweep's source and a wallet that isn't working fade a little; what they are is said in their second line.
    val rest by animateFloatAsState(if (isSource) 0.8f else if (active || settingUp) 1f else 0.8f, tween(400), label = "rest")
    Box {
    // Where the mark and name sit inside the card (relative, so the card's own reveal motion doesn't skew them).
    val parts = remember { arrayOfNulls<LayoutCoordinates>(3) } // card, mark, name
    val measureParts = {
        val (row, mark, name) = parts
        if (w.isDefault && row != null && row.isAttached) {
            if (mark != null && mark.isAttached) reveal.cardMark = Rect(row.localPositionOf(mark, Offset.Zero), mark.size.toSize())
            if (name != null && name.isAttached) reveal.cardName = Rect(row.localPositionOf(name, Offset.Zero), name.size.toSize())
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .onGloballyPositioned { parts[0] = it; measureParts() }
            .graphicsLayer { alpha = (rest + (1f - rest) * sel.value).coerceAtMost(1f) }
            .deckCard(tone, ring = { pulse?.value ?: 0.55f }) { sel.value }
            .combinedClickable(
                enabled = !settingUp,
                onClick = {
                    when {
                        picking -> if (target) { haptics.performHapticFeedback(HapticFeedbackType.Confirm); onSweepTo() }
                        w.isDefault || !active -> onOpen()
                        else -> { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSetPrimary() }
                    }
                },
                // Hold for the wallet's menu.
                onLongClick = if (picking) null else ({ haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true }),
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .semantics { selected = w.isDefault }
            .testTag("home-wallet-${w.name}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The wallet's kind (its mark) and its custody icons both explain where its credentials are kept. Not while
        // picking a sweep destination: then the tap is the card's. Holding still opens the wallet's menu.
        val custodyLabel = stringResource(w.custody.title)
        WalletTile(
            w, 44.dp,
            Modifier.onGloballyPositioned { parts[1] = it; measureParts() }
                .combinedClickable(
                    enabled = !picking, onClickLabel = custodyLabel,
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                ) { custodySheet = true }
                .testTag("home-wallet-mark-${w.name}"),
        ) { sel.value }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Crossfade(w.name, Modifier.onGloballyPositioned { parts[2] = it; measureParts() }, label = "name") { Txt(it, Modifier.deckText { sel.value }, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1) }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
            Crossfade(
                when {
                    settingUp -> stringResource(R.string.rw_setting_up)
                    isSource -> stringResource(R.string.sweep_from)
                    w.status == "DEAD" -> stringResource(R.string.rw_dead)
                    w.status == "DISABLED" -> stringResource(R.string.remoteWallets_paused)
                    w.isPlugin -> stringResource(R.string.plugins_wallet_kind)
                    else -> if (lncurl) "LNCurl" else "NWC"
                },
                label = "kind",
            ) { Txt(it, size = 12.sp, weight = FontWeight.Medium, color = if (w.status == "DEAD") Lw.Danger else Lw.Neutral400) }
            // Where its credentials are kept, right after its kind.
            Row(
                // Just the icons are the target, so a tap beside them is still the card's.
                Modifier.padding(start = 6.dp).clickable(enabled = !picking, onClickLabel = custodyLabel) { custodySheet = true },
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) { CustodyIcons(w.custody, w.name, 12.dp, Lw.Neutral400) }
            }
        }
        Spacer(Modifier.width(12.dp))
        // Kept through the exit, so the amount fades out as it was.
        var lastDelta by remember { mutableStateOf(0L) }
        if (delta != null) lastDelta = delta
        AnimatedVisibility(
            delta != null && !hidden,
            enter = fadeIn(tween(Motion.Fast)) + androidx.compose.animation.slideInHorizontally(spring(0.8f, Spring.StiffnessMediumLow)) { it / 2 },
            exit = fadeOut(tween(400)) + slideOutVertically(tween(400)) { if (lastDelta < 0) it else -it },
        ) {
            Txt(
                (if (lastDelta < 0) "−" else "+") + Currencies.formatBalance(kotlin.math.abs(lastDelta), code, rates),
                Modifier.padding(end = 8.dp).testTag("home-wallet-delta-${w.name}"),
                size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1, color = if (lastDelta < 0) Lw.Text else Lw.Success,
            )
        }
        AnimatedContent(loading, contentAlignment = Alignment.CenterEnd, transitionSpec = { fadeIn(tween(Motion.Base)).togetherWith(fadeOut(tween(Motion.Fast))) }, label = "figure") { loading ->
            when {
                loading -> Spinner(16.dp, Lw.Neutral400)
                balance != null -> {
                    val m = Modifier
                        .testTag("home-wallet-balance-${w.name}").deckText { sel.value }
                    // Live updates roll digit by digit, like the main balance.
                    if (hidden) Txt("•••••", m, size = CARD_FIGURE, weight = FontWeight.SemiBold)
                    else Odometer(Currencies.formatBalance(balance, code, rates), m, CARD_FIGURE, 0.sp, Lw.Text, fromZero = false, lineHeight = 24.sp)
                }
                else -> Txt("—", size = CARD_FIGURE, color = Lw.Neutral400)
            }
        }
    }
    if (menu) WalletActionsSheet(
        w, if (hidden || balance == null) null else Currencies.formatBalance(balance, code, rates) + " " + Currencies.unitLabel(code),
        // A plugin wallet lives in its plugin: LaWallet can't sweep or rename it.
        canSweep = active && !w.isPlugin && (balance ?: 0L) > 0L,
        onDismiss = { menu = false }, onDetails = onOpen, onSweep = onSweep, onCustody = { custodySheet = true },
        onRename = if (w.isPlugin) null else ({ renaming = true }),
        // Paid from the primary, so the primary can't be its own destination.
        onTransfer = if (active && !w.isDefault) onTransfer else null,
        // The other way: from this wallet into the one in use.
        onWithdraw = if (active && !w.isDefault) onWithdraw else null,
        onDelete = onDelete,
    )
    if (renaming) TextPrompt(stringResource(R.string.rw_rename), w.name, onDismiss = { renaming = false }) { v ->
        renaming = false
        v.trim().takeIf { it.isNotEmpty() && it != w.name }?.let(onRename)
    }
    }
}

/** Locks the address to the primary wallet (or unlocks it): a text button under the list, the icon showing what a tap does. */
@Composable
private fun LockWalletButton(locked: Boolean, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier.height(32.dp).clip(CircleShape)
            .clickable { haptics.performHapticFeedback(HapticFeedbackType.Confirm); onClick() }
            .padding(horizontal = 8.dp).testTag("home-wallet-lock"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Crossfade(locked, label = "lock") { l ->
            LwIcon(if (l) L.drawable.lucide_ic_lock_open else L.drawable.lucide_ic_lock, size = 14.dp, tint = Lw.Text.copy(alpha = 0.7f))
        }
        Spacer(Modifier.width(6.dp))
        Txt(stringResource(if (locked) R.string.rw_unlock else R.string.rw_lock), size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1)
    }
}

private val Custody.title get() = when (this) {
    Custody.LOCAL -> R.string.custody_local
    Custody.BACKEND -> R.string.custody_backend
    Custody.BOTH -> R.string.custody_both
}
private val Custody.body get() = when (this) {
    Custody.LOCAL -> R.string.custody_local_body
    Custody.BACKEND -> R.string.custody_backend_body
    Custody.BOTH -> R.string.custody_both_body
}

/** Where a wallet's credentials are kept: a cloud when the LaWallet instance holds them, a phone when this phone does. */
@Composable
private fun CustodyIcons(custody: Custody, name: String, size: Dp, tint: Color) {
    val label = stringResource(custody.title)
    if (custody != Custody.LOCAL) LwIcon(L.drawable.lucide_ic_cloud, Modifier.testTag("home-wallet-custody-cloud-$name"), size = size, tint = tint, contentDescription = label)
    if (custody != Custody.BACKEND) LwIcon(L.drawable.lucide_ic_smartphone, Modifier.testTag("home-wallet-custody-phone-$name"), size = size, tint = tint, contentDescription = label)
}

/** The custody icons as round badges, top right of a sheet's header; [onClick] explains them, null only shows. */
@Composable
internal fun CustodyBadges(custody: Custody, name: String, onClick: (() -> Unit)? = null) {
    val label = stringResource(custody.title)
    Row(
        Modifier.height(32.dp).glass(CircleShape)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = label, onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp).testTag("custody-badges-$name"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) { CustodyIcons(custody, name, 14.dp, Lw.Text) }
}

/** What a wallet's custody means: where its credentials are kept (this phone, the LaWallet instance) and what follows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustodySheet(w: RemoteWallet, onDismiss: () -> Unit) {
    val c = io.lawallet.wallet.ui.LocalContainer.current
    val custody = w.custody
    LwBottomSheet(onDismiss, "home-wallet-custody-sheet") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).glass(LwShape.Tile), contentAlignment = Alignment.Center) {
                    DeckMark(w, 20.dp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Txt(stringResource(R.string.custody_sheet_kicker, w.name), size = 13.sp, color = Lw.Text3, maxLines = 1)
                    Txt(stringResource(custody.title), size = 17.sp, weight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(12.dp))
                CustodyBadges(custody, w.name)
            }
            MutedText(stringResource(custody.body))
            Spacer(Modifier.height(2.dp))
            MonoLabel(stringResource(R.string.custody_where))
            CustodyPlace(L.drawable.lucide_ic_smartphone, stringResource(R.string.custody_place_phone), held = custody != Custody.BACKEND, "custody-phone")
            CustodyPlace(L.drawable.lucide_ic_cloud, stringResource(R.string.custody_place_instance, c.session.instanceHost), held = custody != Custody.LOCAL, "custody-instance")
        }
    }
}

@Composable
private fun CustodyPlace(icon: Int, label: String, held: Boolean, tag: String) =
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        LwIcon(icon, size = 18.dp, tint = Lw.Text2)
        Spacer(Modifier.width(12.dp))
        Txt(label, Modifier.weight(1f), size = 15.sp, maxLines = 1)
        LwIcon(if (held) L.drawable.lucide_ic_check else L.drawable.lucide_ic_x, size = 16.dp, tint = if (held) Lw.Success else Lw.Text3)
        Spacer(Modifier.width(6.dp))
        Txt(stringResource(if (held) R.string.custody_held else R.string.custody_not_held), size = 13.sp, color = if (held) Lw.Text else Lw.Text3)
    }

internal val CARD_FIGURE = 18.sp
/** A wallet card still being set up by LaWallet (see [FlowStore.PendingWallet]). */
internal const val PENDING = "PENDING"

/**
 * The wallet in use, as a small pill in the balance label's place: its mark and name. Tap opens the wallet list; hold opens
 * the wallet's menu. As the list opens it hands over to [WalletPillMorph] and the selected card. [enabled]: only on the
 * page in front; the pinned pills of both pages lie stacked, and the other's takes no taps.
 */
@Composable
internal fun WalletPill(w: RemoteWallet, reveal: HomeReveal, hidden: () -> Float, onOpen: () -> Unit, onMenu: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    HomeWalletPill(
        w.name, stringResource(R.string.settings_remoteWallets), "home-wallet-pill",
        { m -> PillMark(w, m.measureRoot { if (reveal.progress == 0f) reveal.pillMark = it }) },
        onOpen, onMenu,
        modifier
            .measureRoot { if (reveal.progress == 0f) reveal.pill = it }
            // Once the list starts opening, [WalletPillMorph] draws it (and carries it into the card).
            .graphicsLayer { alpha = if (reveal.progress > 0f) 0f else 1f - hidden().coerceIn(0f, 1f) },
        enabled,
        nameModifier = Modifier.measureRoot { if (reveal.progress == 0f) reveal.pillName = it },
    )

/** Onchain's wallet pill: the primary onchain wallet's name where "Onchain balance" was. Tap opens the list, hold the wallet. */
@Composable
internal fun OnchainWalletPill(w: io.lawallet.wallet.app.OnchainWallet, onOpen: () -> Unit, onHold: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    HomeWalletPill(w.name, stringResource(R.string.onchain_wallets), "onchain-wallet-pill", { OnchainMark(w, 24) }, onOpen, onHold, modifier, enabled)

/** USDT's wallet pill: the primary USDT wallet's name where "USDT balance" was. */
@Composable
internal fun UsdtWalletPill(w: io.lawallet.wallet.app.TokenWallet, onOpen: () -> Unit, onHold: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    HomeWalletPill(w.name, stringResource(R.string.usdt_wallets), "usdt-wallet-pill", { Image(painterResource(w.network.mark), null, Modifier.size(24.dp)) }, onOpen, onHold, modifier, enabled)

/**
 * Home's one wallet pill, shared by all three pages: the wallet in use, its mark and name, in the balance label's place.
 * Tap opens the wallet list; hold opens the wallet. [mark] gets the modifier to measure it by (Lightning's morph).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeWalletPill(
    name: String, openLabel: String, tag: String, mark: @Composable (Modifier) -> Unit, onOpen: () -> Unit, onHold: () -> Unit,
    modifier: Modifier, enabled: Boolean, nameModifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier.requiredHeight(PILL_H).widthIn(max = 240.dp).pillGlass()
            // No pointer modifier at all off-page: even a disabled one takes the hit from the page's pill underneath.
            .then(if (!enabled) Modifier else Modifier.combinedClickable(
                onClickLabel = openLabel,
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onHold() },
                onClick = onOpen,
            ))
            .padding(start = 3.dp, end = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        mark(Modifier)
        Spacer(Modifier.width(8.dp))
        PillName(name, Modifier.weight(1f, fill = false).then(nameModifier))
    }
}

private val PILL_H = 30.dp
private val PILL_R = PILL_H / 2
private val PillShape = RoundedCornerShape(PILL_R)

/** The pill's glass: dimmer than [glass] (it's secondary to the balance), a soft hairline round it. */
private val PillFill = Color.White.copy(alpha = 0.04f)
private val PillEdge = Color.White.copy(alpha = 0.08f)
private fun Modifier.pillGlass() = clip(PillShape).background(PillFill).border(1.dp, PillEdge, PillShape)

@Composable
private fun PillMark(w: RemoteWallet, modifier: Modifier = Modifier) = Box(
    modifier.size(24.dp).clip(CircleShape).background((if (w.isPlugin) Lw.Text else walletAccent(w)).copy(alpha = 0.14f)),
    contentAlignment = Alignment.Center,
) { DeckMark(w, 13.dp, Modifier.alpha(0.8f)) }

@Composable
private fun PillName(name: String, modifier: Modifier = Modifier) =
    Txt(name, modifier, size = PILL_TEXT, weight = FontWeight.Medium, color = Lw.Text2, maxLines = 1)

private val PILL_TEXT = 13.sp

/**
 * The pill becoming the selected card as the list opens (a container transform, scrubbed by the swipe): one glass
 * shape grows from the pill to where the card lands, taking the page tone on the way (the card it lands on is lit),
 * riding down with the list, while the pill's content fades and the card fades in on arrival. Drawn, not laid out:
 * no layout pass per frame.
 */
@Composable
internal fun WalletPillMorph(w: RemoteWallet, reveal: HomeReveal) {
    val from = reveal.pill
    val to = reveal.card
    if (from == Rect.Zero || to == Rect.Zero) return
    val tone = LocalTone.current.base
    val edge = Glass.edge(GlassLevel.Thin)
    val path = remember { Path() } // reused every frame
    // The shape: the pill growing into the card from the first pixel of the swipe, riding down with the list.
    Spacer(Modifier.fillMaxSize().drawBehind {
        val p = reveal.progress.coerceIn(0f, 1f)
        if (p <= 0f || p >= MORPH_DONE) return@drawBehind
        val e = morphAt(p)
        val dy = -(1f - p) * reveal.range // the card's place now: it rests at [to] once open
        val l = from.left + (to.left - from.left) * e
        val t = from.top + (to.top + dy - from.top) * e - reveal.rootTop
        val r = from.right + (to.right - from.right) * e
        val b = from.bottom + (to.bottom + dy - from.bottom) * e - reveal.rootTop
        // The pill's round ends ease into the card's corners.
        val card = 24.dp.toPx()
        val corner = CornerRadius(PILL_R.toPx() + (card - PILL_R.toPx()) * e)
        val a = 1f - smooth(MORPH_LAND, MORPH_DONE, p)
        path.rewind()
        path.addRoundRect(RoundRect(l, t, r, b, corner, corner, corner, corner))
        val stroke = Stroke(1.dp.toPx())
        // The pill's fill is the card's glass already; the tone comes up to the lit card's wash and ring.
        drawPath(path, PillFill, alpha = a)
        drawPath(path, tone, alpha = a * e * 0.12f)
        drawPath(path, tone, alpha = a * e * 0.55f, style = stroke)
        drawPath(path, edge, alpha = a * (0.8f + 0.2f * e), style = stroke) // the pill's hairline, up to the card's edge
    })
    // The pill's mark and name travel and grow into the card's, which takes over as they land.
    val lncurl = w.isLncurl
    MorphPart(reveal, reveal.pillMark, { reveal.cardMark }) { PillMark(w) }
    MorphPart(reveal, reveal.pillName, { reveal.cardName }, uniform = true) { PillName(w.name) }
}

/** The pill's shape timeline: growing into the card as soon as the swipe starts, landing early in it. */
private fun morphAt(p: Float) = FastOutSlowInEasing.transform(smooth(0f, MORPH_LAND, p))
/** The morph reaches the card here; the real card takes over by [MORPH_DONE]. */
private const val MORPH_LAND = 0.55f
private const val MORPH_DONE = 0.65f

/**
 * One piece of the pill ([from], root space) moving onto its counterpart in the card ([to], relative to the card), laid
 * out once at its pill size and moved by its layer. [uniform]: scaled by height only (text keeps its proportions).
 */
@Composable
private fun MorphPart(reveal: HomeReveal, from: Rect, to: () -> Rect, uniform: Boolean = false, content: @Composable () -> Unit) {
    if (from == Rect.Zero) return
    Box(
        Modifier.offset { IntOffset(from.left.toInt(), (from.top - reveal.rootTop).toInt()) }
            .layout { m, c ->
                val pl = m.measure(c.copy(minWidth = from.width.toInt(), maxWidth = from.width.toInt(), minHeight = from.height.toInt(), maxHeight = from.height.toInt()))
                layout(pl.width, pl.height) { pl.place(0, 0) }
            }
            .graphicsLayer {
                val p = reveal.progress.coerceIn(0f, 1f)
                val rel = to()
                if (p <= 0f || rel == Rect.Zero || reveal.card == Rect.Zero) { alpha = 0f; return@graphicsLayer }
                val e = morphAt(p)
                val dest = rel.translate(reveal.card.left, reveal.card.top - (1f - p) * reveal.range)
                transformOrigin = TransformOrigin(0f, 0f)
                val sy = 1f + (dest.height / from.height - 1f) * e
                val sx = if (uniform) sy else 1f + (dest.width / from.width - 1f) * e
                scaleX = sx; scaleY = sy
                translationX = (dest.left - from.left) * e
                translationY = (dest.top - from.top) * e
                alpha = 1f - smooth(MORPH_LAND, MORPH_DONE, p)
            },
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}

/** Measures [this] node at rest in root space (before any reveal translation applied after it). */
internal fun Modifier.measureRoot(onRect: (Rect) -> Unit) = onGloballyPositioned { onRect(it.rootRect()) }

/** Replaces the list title while picking a sweep destination: what to do, and a way out. */
@Composable
private fun SweepPickBanner(onCancel: () -> Unit) {
    val tone = LocalTone.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)
            .glass(LwShape.Control, GlassLevel.Thin, tint = tone.base.copy(alpha = 0.10f))
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).testTag("sweep-pick"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LwIcon(L.drawable.lucide_ic_arrow_left_right, size = 18.dp, tint = tone.light)
        Spacer(Modifier.width(10.dp))
        Txt(stringResource(R.string.sweep_pick), Modifier.weight(1f), size = 14.sp, weight = FontWeight.Medium, lineHeight = 18.sp)
        Spacer(Modifier.width(8.dp))
        LwButton(stringResource(R.string.common_cancel), onCancel, Modifier.testTag("sweep-cancel"), BtnVariant.Glass, size = BtnSize.Sm)
    }
}

/**
 * The long-press menu, as a bottom sheet (Spotify-style): the wallet up top so it's clear what the
 * actions apply to, then one big row per action. The sheet slides away before the action runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WalletActionsSheet(w: RemoteWallet, balance: String?, canSweep: Boolean, onDismiss: () -> Unit, onDetails: () -> Unit, onSweep: () -> Unit, onCustody: () -> Unit, onRename: (() -> Unit)?, onTransfer: (() -> Unit)?, onWithdraw: (() -> Unit)?, onDelete: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tone = LocalTone.current
    val lncurl = w.isLncurl
    fun then(action: () -> Unit) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); action() } }
    LwBottomSheet(onDismiss, "home-wallet-menu", state) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            WalletTile(w, 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Txt(w.name, size = 17.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Txt(listOfNotNull(if (w.isPlugin) stringResource(R.string.plugins_wallet_kind) else if (lncurl) "LNCurl" else "NWC", balance).joinToString(" · "), size = 13.sp, color = Lw.Text3, maxLines = 1)
            }
            Spacer(Modifier.width(12.dp))
            // Opens over the menu, so closing it comes back here.
            CustodyBadges(w.custody, w.name, onCustody)
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(Lw.RimSoft))
        SheetAction(L.drawable.lucide_ic_info, stringResource(R.string.sweep_menu_details), Lw.Text, "home-wallet-menu-details") { then(onDetails) }
        if (onRename != null) SheetAction(L.drawable.lucide_ic_pencil, stringResource(R.string.rw_rename), Lw.Text, "home-wallet-menu-rename") { then(onRename) }
        if (onTransfer != null) SheetAction(L.drawable.lucide_ic_arrow_down_right, stringResource(R.string.transfer_menu), tone.light, "home-wallet-menu-transfer") { then(onTransfer) }
        if (onWithdraw != null) SheetAction(L.drawable.lucide_ic_arrow_up_right, stringResource(R.string.withdraw_to_active_menu), tone.light, "home-wallet-menu-withdraw") { then(onWithdraw) }
        if (canSweep) SheetAction(L.drawable.lucide_ic_arrow_left_right, stringResource(R.string.sweep_menu), tone.light, "home-wallet-menu-sweep") { then(onSweep) }
        // Lightning swaps run on the wallet in use.
        if (w.isDefault && w.isActive && convertAvailable()) {
            val nav = LocalNav.current
            SheetAction(L.drawable.lucide_ic_repeat, stringResource(R.string.convert_title), tone.light, "home-wallet-menu-swap") { then { nav.navigate(R0.convert(Rail.Lightning.key)) } }
        }
        SheetAction(L.drawable.lucide_ic_trash_2, stringResource(R.string.rw_delete), Lw.Danger, "home-wallet-menu-delete", Lw.Danger) { then(onDelete) }
        Spacer(Modifier.height(16.dp).navigationBarsPadding())
    }
}

/** The deck's Add: the same two choices as "Connect a remote wallet", in a sheet; it slides away before the form opens. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddWalletSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun then(step: String) { scope.launch { state.hide() }.invokeOnCompletion { onDismiss(); onPick(step) } }
    LwBottomSheet(onDismiss, "home-wallets-add-sheet", state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(stringResource(R.string.rw_add_title), style = LwType.Title)
            MutedText(stringResource(R.string.rw_add_subtitle))
            Spacer(Modifier.height(4.dp))
            AddWalletChoices(onNwc = { then("nwc") }, onLncurl = { then("lncurl") }, onPlugin = { then("plugin:${it.id}") })
        }
    }
}

@Composable
internal fun SheetAction(icon: Int, label: String, tint: Color, tag: String, labelColor: Color = Lw.Text, onClick: () -> Unit) =
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 16.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LwIcon(icon, size = 22.dp, tint = tint)
        Spacer(Modifier.width(18.dp))
        Txt(label, size = 16.sp, weight = FontWeight.Medium, color = labelColor)
    }
