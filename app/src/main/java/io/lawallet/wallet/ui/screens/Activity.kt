package io.lawallet.wallet.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.lawallet.wallet.ui.components.SectionHeader
import kotlinx.coroutines.launch
import io.lawallet.wallet.core.ln.splitPaymentDescription
import io.lawallet.wallet.core.ln.DestinationParser
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.runtime.Stable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R
import io.lawallet.wallet.app.Tx
import io.lawallet.wallet.app.paymentKey
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.nwc.NwcException
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.ui.LocalNav
import io.lawallet.wallet.ui.awaitSettled
import io.lawallet.wallet.ui.R0
import io.lawallet.wallet.ui.components.LoadingBox
import io.lawallet.wallet.ui.components.MutedText
import io.lawallet.wallet.ui.components.PaymentReceipt
import androidx.compose.foundation.layout.PaddingValues
import io.lawallet.wallet.ui.components.RecipientChip
import io.lawallet.wallet.ui.components.ScreenHeader
import io.lawallet.wallet.ui.components.Spinner
import io.lawallet.wallet.ui.components.TransactionRow
import io.lawallet.wallet.ui.components.TransactionGroup
import io.lawallet.wallet.ui.components.Txt
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.Motion
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

/** Older pages load as the list nears its end (25 per page); [enabled] gates it (e.g. Home's docked sheet). */
@Stable
internal class ActivityPaging { var loading by mutableStateOf(false); var hasMore by mutableStateOf(true); var error by mutableStateOf(false) }

@Composable
internal fun rememberActivityPaging(list: LazyListState, firstPage: Boolean, enabled: () -> Boolean = { true }): ActivityPaging {
    val c = LocalContainer.current
    val recent by c.wallet.recent.collectAsState()
    val p = remember { ActivityPaging() }
    if (firstPage) LaunchedEffect(Unit) { p.loading = true; runCatching { c.wallet.page(null) }.onSuccess { p.hasMore = it.size >= 25 }.onFailure { p.error = true }; p.loading = false }
    val atEnd by remember { derivedStateOf { enabled() && (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 3 } ?: false) } }
    LaunchedEffect(atEnd) {
        if (atEnd && p.hasMore && !p.loading && recent.isNotEmpty()) {
            p.loading = true
            runCatching { c.wallet.page(recent.minOf { it.createdAt } / 1000 - 1) }.onSuccess { p.hasMore = it.size >= 25 }
            p.loading = false
        }
    }
    return p
}

@Composable
internal fun rememberDayLabels() = DayLabels(stringResource(R.string.activity_today), stringResource(R.string.activity_yesterday))

/** One LazyColumn item of the activity list; the flat list lets the timeline scrubber map months to item indices. */
internal sealed interface ActivityRow {
    data class Month(val startMs: Long) : ActivityRow
    data class Day(val day: Pair<Long, Int>) : ActivityRow
    data class Run(val txs: List<Tx>) : ActivityRow
}

/** Day groups (and, with [months], a header whenever the month changes), then runs of transactions; [alone] never joins a run. */
internal fun activityRows(items: List<Tx>, months: Boolean, alone: (Tx) -> Boolean = { false }): List<ActivityRow> = buildList {
    var month = -1L
    items.groupBy { dayLabel(it.createdAt) }.forEach { (day, txs) ->
        val m = monthStart(day.first)
        if (months && m != month) { month = m; add(ActivityRow.Month(m)) }
        add(ActivityRow.Day(day))
        groupRuns(txs, alone).forEach { add(ActivityRow.Run(it)) }
    }
}

/**
 * One LazyColumn key per row. A row is its payment's direction plus [paymentKey] (the identity [mergeActivity]
 * dedupes on), so a payment between two addresses on one wallet keeps its sent and received rows apart; anything
 * still equal gets a suffix, since a repeated key crashes the list on its first frame.
 */
internal fun activityKeys(rows: List<ActivityRow>): List<Any> {
    val seen = HashSet<Any>()
    return rows.map { row ->
        val base: Any = when (row) {
            is ActivityRow.Month -> "month-" + row.startMs
            is ActivityRow.Day -> row.day.first
            is ActivityRow.Run -> row.txs.first().let { (if (row.txs.size > 1) "group-" else "tx-") + it.type + ":" + paymentKey(it) }
        }
        var key = base
        var n = 1
        while (!seen.add(key)) key = "$base#${n++}"
        key
    }
}

/** Day-grouped transaction rows plus the paging footer; used by Home's activity sheet. */
internal fun LazyListScope.activityList(rows: List<ActivityRow>, items: List<Tx>, labels: DayLabels, paging: ActivityPaging, filtering: Boolean = false, onOpen: (Tx) -> Unit) {
    val keys = activityKeys(rows)
    rows.forEachIndexed { i, row ->
        when (row) {
            // A rule between months (none above the first); the month's name shows in the scroll/scrubber overlays.
            is ActivityRow.Month -> item(keys[i]) {
                if (i > 0) HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp), thickness = 1.dp, color = Lw.Rim)
            }
            is ActivityRow.Day -> item(keys[i]) { SectionHeader(labels.of(row.day), Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp)) }
            is ActivityRow.Run -> {
                val run = row.txs
                val first = run.first()
                if (run.size == 1) item(keys[i]) { TransactionRow(first) { onOpen(first) } }
                else item(keys[i]) { TransactionGroup(run, onOpen) }
            }
        }
    }
    item("footer") {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            when {
                paging.loading -> Spinner()
                items.isEmpty() && paging.error -> MutedText(stringResource(R.string.activity_loadFailed), align = TextAlign.Center)
                // A search with no results says so itself ("No matching activity"), not "No activity yet".
                items.isEmpty() -> if (!filtering) MutedText(stringResource(R.string.activity_empty), align = TextAlign.Center)
                !paging.hasMore -> Txt(stringResource(R.string.activity_end), size = 12.sp, color = Lw.Text3, align = TextAlign.Center)
            }
        }
    }
}

/**
 * Consecutive settled payments with the same direction and description (e.g. a stream of
 * "LNCurl hosting fee") collapse into one run; everything else stays a run of one.
 */
internal fun groupRuns(txs: List<Tx>, alone: (Tx) -> Boolean = { false }): List<List<Tx>> {
    fun key(tx: Tx) = tx.description?.takeIf { it.isNotBlank() && tx.state != "pending" && tx.state != "failed" && !alone(tx) }?.let { tx.incoming to it }
    val out = mutableListOf<MutableList<Tx>>()
    for (tx in txs) {
        val prev = out.lastOrNull()?.last()
        if (prev != null && key(tx) != null && key(prev) == key(tx)) out.last() += tx else out += mutableListOf(tx)
    }
    return out
}

internal data class DayLabels(val today: String, val yesterday: String) {
    fun of(day: Pair<Long, Int>): String = when (day.second) {
        0 -> today
        1 -> yesterday
        in 2..6 -> java.text.SimpleDateFormat("EEEE d", java.util.Locale.getDefault()).format(Date(day.first)).replaceFirstChar { it.uppercase() } // "Tuesday 5"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(day.first))
    }
}

/** (startOfDayMs, daysAgo) */
private fun dayLabel(ms: Long): Pair<Long, Int> {
    val cal = Calendar.getInstance().apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    return cal.timeInMillis to ((today.timeInMillis - cal.timeInMillis) / 86_400_000L).toInt()
}

private fun monthStart(ms: Long): Long = Calendar.getInstance().apply { timeInMillis = ms; set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis

private fun yearOf(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR)

/** Localized month label from a skeleton ("MMMMyyyy" → "November 2026", "MMM" → "Nov"). */
private fun monthLabel(ms: Long, skeleton: String): String {
    val locale = java.util.Locale.getDefault()
    return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(ms)).replaceFirstChar { it.uppercase() }
}

/** Top-left month pill: shows while a finger drags the list, fades out a second after release (even as a fling coasts on). */
@Composable
internal fun ScrollMonthLabel(list: LazyListState, rows: List<ActivityRow>, modifier: Modifier) {
    val months = remember(rows) { rows.mapIndexedNotNull { i, r -> (r as? ActivityRow.Month)?.let { i to it.startMs } } }
    if (months.isEmpty()) return
    val dragged by list.interactionSource.collectIsDraggedAsState()
    // Lingers a second after release, then fades.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(dragged) { if (dragged) shown = true else { delay(1000); shown = false } }
    val alpha = animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) Motion.Control else 450), label = "month") // read in the layer
    val faded by remember { derivedStateOf { alpha.value == 0f } }
    if (!shown && faded) return
    val current = months.lastOrNull { it.first <= list.firstVisibleItemIndex }?.second ?: months.first().second
    Txt(
        monthLabel(current, "MMMMyyyy"),
        modifier.graphicsLayer { this.alpha = alpha.value }.clip(CircleShape).background(Lw.Neutral900).border(1.dp, Lw.Rim, CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp).testTag("activity-month"),
        size = 14.sp, weight = FontWeight.SemiBold,
    )
}

/**
 * Google Photos–style fast-scroll timeline on the right edge: fades in while the list scrolls, out after
 * 1.5 s idle. Month ticks (year labels at each new year, month labels too when few enough) sit at their
 * item's proportional position; dragging the thumb jumps the list.
 */
@Composable
internal fun TimelineScrubber(list: LazyListState, rows: List<ActivityRow>, modifier: Modifier) {
    val months = remember(rows) { rows.mapIndexedNotNull { i, r -> (r as? ActivityRow.Month)?.let { i to it.startMs } } }
    if (months.size < 2) return
    val total = rows.size + 1 // + paging footer
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    var visible by remember { mutableStateOf(false) }
    val active = list.isScrollInProgress || dragging
    LaunchedEffect(active) { if (active) visible = true else { delay(1500); visible = false } }
    val alpha = animateFloatAsState(if (visible) 1f else 0f, label = "scrubber") // read in the layer
    val faded by remember { derivedStateOf { alpha.value == 0f } }
    if (!visible && faded) return
    val density = LocalDensity.current
    val thumbH = 40.dp
    val fracOf = { index: Int -> index.toFloat() / (total - 1) }
    val frac = if (dragging) dragFrac else (fracOf(list.firstVisibleItemIndex)).coerceIn(0f, 1f)
    val current = (if (dragging) (dragFrac * (total - 1)).roundToInt() else list.firstVisibleItemIndex)
        .let { idx -> months.lastOrNull { it.first <= idx } ?: months.first() }.second
    val year = yearOf(System.currentTimeMillis())
    BoxWithConstraints(modifier.fillMaxHeight().padding(vertical = 8.dp).graphicsLayer { this.alpha = alpha.value }) {
        val trackH = maxHeight - thumbH
        val yOf = { f: Float -> trackH * f + thumbH / 2 }
        // Labels: a year at each new year; months too when they fit. Skip any that would collide with the previous one.
        val labels = remember(months, trackH) {
            var lastY = -100.dp
            months.mapIndexedNotNull { i, (idx, ms) ->
                val prev = months.getOrNull(i - 1)?.second
                val newYear = prev == null || yearOf(prev) != yearOf(ms)
                val text = when {
                    newYear && (yearOf(ms) != year || prev != null) -> yearOf(ms).toString()
                    months.size <= 12 || prev == null -> monthLabel(ms, "MMM")
                    else -> null
                } ?: return@mapIndexedNotNull null
                val y = yOf(fracOf(idx))
                if (y - lastY < 22.dp) null else { lastY = y; y to text }
            }
        }
        Canvas(Modifier.align(Alignment.TopEnd).padding(end = 6.dp).width(2.dp).fillMaxHeight()) {
            drawRect(Lw.Rim, size = Size(size.width, size.height))
            months.forEach { (idx, _) -> drawRect(Lw.Text2, Offset(-6.dp.toPx(), yOf(fracOf(idx)).toPx()), Size(6.dp.toPx(), 1.5.dp.toPx())) }
        }
        if (dragging) labels.forEach { (y, text) ->
            Txt(text, Modifier.align(Alignment.TopEnd).offset(y = y - 9.dp).padding(end = 18.dp).clip(CircleShape).background(Lw.Neutral900).border(1.dp, Lw.Rim, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp),
                size = 11.sp, weight = FontWeight.Medium, color = Lw.Text3)
        }
        // Thumb + its drag target (a strip along the edge, so taps on rows still go to the list).
        Box(
            Modifier.align(Alignment.TopEnd).width(32.dp).fillMaxHeight().testTag("activity-scrubber").pointerInput(total) {
                val thumbPx = with(density) { thumbH.toPx() }
                fun jump(y: Float) {
                    dragFrac = ((y - thumbPx / 2) / (size.height - thumbPx)).coerceIn(0f, 1f)
                    scope.launch { list.scrollToItem((dragFrac * (total - 1)).roundToInt()) }
                }
                detectVerticalDragGestures(
                    onDragStart = { dragging = true; jump(it.y) },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, _ -> change.consume(); jump(change.position.y) }
            },
        ) {
            Box(Modifier.align(Alignment.TopEnd).offset(y = trackH * frac).padding(end = 2.dp).size(10.dp, thumbH).clip(CircleShape).background(Lw.Text))
        }
        if (dragging) {
            Txt(monthLabel(current, "MMMyyyy"), Modifier.align(Alignment.TopEnd).offset(y = trackH * frac + thumbH / 2 - 16.dp).padding(end = 44.dp)
                .clip(CircleShape).background(Lw.Neutral900).border(1.dp, Lw.Rim, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
                size = 14.sp, weight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun ActivityDetailScreen(hash: String) {
    val c = LocalContainer.current
    // A cash-out's payment opens the order: rate, recipient, bank transfer, receipt.
    val swap = remember(hash) { c.swaps.byHash(hash) }
    if (swap != null) { CashOutOrderScreen(swap.id); return }
    // A swap's, either way: its steps, its transactions, its provider.
    val convert = remember(hash) { c.convert.byTx(hash) }
    if (convert != null) { ConvertOrderScreen(convert.id); return }
    val nav = LocalNav.current
    val context = LocalContext.current
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var tx by remember { mutableStateOf(c.flow.activityDetail?.takeIf { it.paymentHash == hash } ?: c.wallet.findTx(hash)) }
    var code by remember { mutableStateOf(currencies.selected) }
    val destinations by c.prefs.paymentDestinations.collectAsState()
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    val wallet by c.wallet.client.collectAsState()
    var failed by remember { mutableStateOf<Int?>(null) }
    // Tapping the recipient starts a fresh send to the same address.
    fun payAgain(address: String) {
        opening = true
        scope.launch {
            val next = runCatching { startSend(c, DestinationParser.parse(address)) }.getOrDefault(R0.SEND)
            opening = false
            nav.navigate(next)
        }
    }
    LaunchedEffect(hash, wallet) {
        failed = null
        nav.awaitSettled() // the answer repaints the receipt: not mid-slide
        // The app may have just started: its wallet restarts this when it connects.
        val w = wallet ?: run { delay(10_000); failed = R.string.activity_loadFailed; return@LaunchedEffect }
        // Refreshes the row's state. A payment between two addresses on one wallet has both sides under this hash:
        // a lookup that answers with the other side never turns the tapped "received" into "sent" (or back).
        val looked = runCatching { Tx.from(w.lookupInvoice(hash)) }.getOrElse { e ->
            ensureActive()
            // Only the wallet can say there's no such payment; no answer says nothing about it.
            failed = if ((e as? NwcException)?.code == "NOT_FOUND") R.string.activity_detail_notFound else R.string.activity_loadFailed
            return@LaunchedEffect
        }
        val shown = tx
        if (shown == null) tx = looked
        else if (looked.type == shown.type) tx = looked.copy(description = looked.description ?: shown.description)
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(null, { nav.popBackStack() }, close = true)
        val t = tx
        val error = failed
        if (t == null && error != null) MutedText(stringResource(error), Modifier.fillMaxWidth().padding(24.dp), align = TextAlign.Center)
        else if (t == null) LoadingBox(Modifier.weight(1f))
        else {
            val title = stringResource(when { t.state == "pending" -> R.string.activity_detail_pending; t.state == "failed" -> R.string.activity_detail_failed; t.incoming -> R.string.activity_detail_received; else -> R.string.activity_detail_sent })
            val dest = if (t.incoming) null else destinations[t.paymentHash]
            val (label, describedComment) = splitPaymentDescription(t.description)
            // Sends from before destinations were saved only carry the address in the description.
            val recipient = dest?.address ?: label.takeIf { !t.incoming && DestinationParser.isLightningAddress(it) }
            val toLabel = stringResource(R.string.activity_detail_to)
            val rows = buildList {
                if (!t.incoming) (recipient ?: label.ifEmpty { null })?.let { add(toLabel to it) }
                if (t.feesPaidSats > 0 || !t.incoming) add(stringResource(R.string.activity_detail_networkFee) to stringResource(R.string.common_sats, Currencies.formatSats(t.feesPaidSats)))
                (if (t.incoming) describedComment ?: label.ifEmpty { null } else dest?.comment ?: describedComment)?.let { add(stringResource(R.string.activity_detail_note) to it) }
                add(stringResource(R.string.activity_detail_time) to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t.settledAt ?: t.createdAt)))
            }
            PaymentReceipt(title, t.state, t.amountSats, rows,
                listOf(stringResource(R.string.shared_receipt_text_paymentHash) to t.paymentHash.ifEmpty { null }, stringResource(R.string.shared_receipt_text_preimage) to t.preimage),
                PaddingValues(16.dp), onDone = { nav.popBackStack() }, // same as the close button: back to where it was opened
                valueNodes = if (recipient == null) emptyMap() else mapOf(toLabel to { RecipientChip(recipient, opening) { payAgain(recipient) } }))
        }
    }
}

