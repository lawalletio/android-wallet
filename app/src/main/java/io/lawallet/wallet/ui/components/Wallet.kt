package io.lawallet.wallet.ui.components

import io.lawallet.wallet.ui.screens.SERVICES
import io.lawallet.wallet.ui.screens.convertTitle
import io.lawallet.wallet.ui.screens.convertLine
import io.lawallet.wallet.ui.screens.across
import io.lawallet.wallet.ui.screens.RailMark
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.disabled
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.annotation.DrawableRes
import io.lawallet.wallet.ui.LocalContainer
import io.lawallet.wallet.app.AddressProfile
import io.lawallet.wallet.app.refreshAddressProfile
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import io.lawallet.wallet.app.Diagnostics
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import coil3.compose.AsyncImage
import io.lawallet.wallet.core.ln.splitPaymentDescription
import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import io.lawallet.wallet.app.paymentKey
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.layout.layout
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.pluralStringResource
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.lawallet.wallet.R
import io.lawallet.wallet.app.Tx
import io.lawallet.wallet.core.fx.Currencies
import io.lawallet.wallet.core.fx.Keypad
import io.lawallet.wallet.core.fx.KeypadMode
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.Tone
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.litFill
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.frosted
import io.lawallet.wallet.ui.theme.glass
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import java.util.Date
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.MutableState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.applyCanvas
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.layout.onSizeChanged
import com.composables.icons.lucide.R as L

/** Floating frosted pill (real backdrop blur over the scrolling screen): Receive · the scan button · Send. */
@Composable
fun NavTabBar(onReceive: () -> Unit, onSend: () -> Unit, onScan: () -> Unit, haze: HazeState?, modifier: Modifier = Modifier, canReceive: Boolean = true, canSend: Boolean = true, accent: (() -> Color?)? = null) {
    val tone = LocalTone.current
    // The scan button stands taller than the bar and is centred on it: the padding leaves it room above and below.
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 12.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().height(NavBarHeight)
                .shadow(16.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .frosted(haze, CircleShape)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionItem(L.drawable.lucide_ic_arrow_down_right, stringResource(R.string.home_receive), "nav-receive", canReceive, onReceive, Modifier.weight(1f))
            Spacer(Modifier.width(79.dp)) // the scan button sits here, over 4dp of each neighbour
            ActionItem(L.drawable.lucide_ic_arrow_up_right, stringResource(R.string.home_send), "nav-send", canSend, onSend, Modifier.weight(1f))
        }
        // The page tone lit from above, or [accent] (Home's, read at draw time so a swipe recolours it without recomposing).
        Box(
            Modifier.size(87.dp).litFill(rim = 1.5.dp) { accent?.invoke() ?: tone.base }.clickable(onClick = onScan).testTag("nav-scan"),
            contentAlignment = Alignment.Center,
        ) { LwIcon(L.drawable.lucide_ic_scan_qr_code, size = 36.dp, contentDescription = stringResource(R.string.shared_nav_scan)) }
    }
}

/** Icon over its label in a lit capsule of its own (a button, not text on glass). Dimmed (not hidden) when unavailable. */
@Composable
private fun ActionItem(icon: Int, label: String, tag: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val tint = if (enabled) Lw.Neutral100 else Lw.Text3.copy(alpha = 0.3f)
    Column(
        modifier.fillMaxHeight().clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = if (enabled) 0.14f else 0.05f), Color.White.copy(alpha = if (enabled) 0.06f else 0.02f))))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = if (enabled) 0.22f else 0.08f), Color.Transparent)), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        LwIcon(icon, size = 20.dp, tint = tint)
        Spacer(Modifier.height(4.dp))
        Txt(label, size = 12.sp, weight = FontWeight.Medium, color = tint, maxLines = 1)
    }
}

/** The bar's height; the scan button rises 7.5dp past it above and below. */
val NavBarHeight = 72.dp

/** amount-display.tsx — semibold value ([size], tagged [figureTag]) + muted unit, sat on the figure's baseline. */
@Composable
fun AmountDisplay(value: String, unit: String, modifier: Modifier = Modifier, size: TextUnit = 48.sp, unitSize: TextUnit = 18.sp, figureTag: String = "amount-value") {
    val gap = (size.value / 6).dp // 8dp at 48sp: the unit's lift to the baseline, and the space before it
    Row(modifier, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.Center) {
        Txt(value, size = size, weight = FontWeight.SemiBold, letterSpacing = (-0.03).em, maxLines = 1, modifier = Modifier.testTag(figureTag))
        Spacer(Modifier.width(gap))
        Txt(unit, Modifier.padding(bottom = gap), size = unitSize, color = Lw.Text3)
    }
}

/** Keypad string → grouped display (1234 → 1,234; fiat keeps its 2 decimals). */
fun keypadDisplay(raw: String, code: String): String {
    if (code == "SAT") return Currencies.formatSats(raw.toLongOrNull() ?: 0)
    val int = raw.substringBefore('.')
    val dec = raw.substringAfter('.', "")
    val grouped = Currencies.formatSats(int.toLongOrNull() ?: 0)
    val sep = java.text.DecimalFormatSymbols.getInstance().decimalSeparator
    return if (raw.contains('.')) "$grouped$sep$dec" else grouped
}

/** amount-keypad.tsx — 3×4 grid, 12dp gaps, rounded-2xl bg-card/90, 30sp keys; fills the height. */
@Composable
fun AmountKeypad(value: String, onChange: (String) -> Unit, mode: KeypadMode, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val keys = if (mode.integerOnly) listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", null, "0", Keypad.BACKSPACE)
    else listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "00", "0", Keypad.BACKSPACE)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        keys.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key ->
                    Box(
                        Modifier.weight(1f).fillMaxHeight().heightIn(min = 58.dp)
                            .then(if (key != null) Modifier.glass(LwShape.Panel, GlassLevel.Thin).clickable(enabled = enabled) { onChange(Keypad.press(value, key, mode)) }.testTag("key-$key") else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (key) {
                            null -> {}
                            Keypad.BACKSPACE -> LwIcon(L.drawable.lucide_ic_delete, size = 26.dp, contentDescription = stringResource(R.string.shared_keypad_deleteLast))
                            else -> Txt(key, size = 28.sp, weight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

/** currency-toggle.tsx — pill group; one glass indicator springs between the measured segments. */
/** [onLongPress], when given: holding any segment (e.g. Home's, to open currency settings). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CurrencyToggle(codes: List<String>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null, enabled: Boolean = true) {
    if (codes.size < 2) return
    // Segment x/width in px, relative to the Row; labels vary in width ("SAT" vs "USD" vs "EUR").
    val bounds = remember { mutableStateMapOf<String, Pair<Float, Float>>() }
    val x = remember { Animatable(0f) }
    val w = remember { Animatable(0f) }
    val target = bounds[selected]
    LaunchedEffect(target) {
        val (tx, tw) = target ?: return@LaunchedEffect
        if (w.value == 0f) { x.snapTo(tx); w.snapTo(tw); return@LaunchedEffect } // first layout: no slide-in from 0
        val bounce = spring<Float>(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium)
        launch { x.animateTo(tx, bounce) }
        w.animateTo(tw, bounce)
    }
    // One press source for every segment: holding any of them "charges" the whole switcher toward [onLongPress].
    val press = remember { MutableInteractionSource() }
    val hold = if (onLongPress != null) holdProgress(press) else NoHold
    Box(modifier.graphicsLayer { val p = hold(); scaleX = 1f - 0.08f * p; scaleY = scaleX; alpha = 1f - 0.25f * p }.glass(CircleShape, GlassLevel.Thin).padding(4.dp)) {
        Box(
            Modifier.matchParentSize().layout { m, c ->
                val p = m.measure(Constraints.fixed(w.value.roundToInt().coerceAtLeast(0), c.maxHeight))
                layout(c.maxWidth, c.maxHeight) { p.place(x.value.roundToInt(), 0) }
            }.clip(CircleShape).background(Color.White.copy(alpha = 0.16f)).border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.2f), Color.Transparent)), CircleShape),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            codes.forEach { code ->
                val on = animateFloatAsState(if (code == selected) 1f else 0.6f, tween(Motion.Control, easing = Motion.Ui), label = "currency-fg") // white down to Text2's 60%, read in the layer
                Box(
                    Modifier.onPlaced { bounds[code] = it.positionInParent().x to it.size.width.toFloat() }
                        // Disabled = no pointer input at all, so taps fall through (Home's off-page copy lies over the front one).
                        .clip(CircleShape).then(if (enabled) Modifier.combinedClickable(interactionSource = press, indication = ripple(), onLongClick = onLongPress) { onSelect(code) } else Modifier).padding(horizontal = 12.dp, vertical = 6.dp).testTag("currency-$code"),
                ) { Txt(code, Modifier.graphicsLayer { alpha = on.value }, size = 12.sp, weight = FontWeight.SemiBold) }
            }
        }
    }
}

/** "Just now", "7m ago", "1h ago"; past two hours the time itself (the rows sit under their day's heading). */
@Composable
fun relativeTime(ms: Long): String {
    val diff = System.currentTimeMillis() - ms
    val minutes = (diff / 60_000.0).roundToInt()
    return when {
        diff < 0 || minutes < 1 -> stringResource(R.string.shared_tx_justNow)
        minutes < 60 -> stringResource(R.string.shared_tx_minutesAgo, minutes)
        minutes <= 120 -> stringResource(R.string.shared_tx_hoursAgo, (minutes / 60.0).roundToInt())
        else -> android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(Date(ms)) // 12/24h as the phone has it
    }
}

/** transaction-row.tsx */
@Composable
fun TransactionRow(tx: Tx, onClick: () -> Unit) {
    val c = LocalContainer.current
    val color = txColor(tx.incoming)
    val icon = if (tx.incoming) L.drawable.lucide_ic_arrow_down_right else L.drawable.lucide_ic_arrow_up_right
    // Lightning Address sends are remembered at pay time; everything else only has the invoice description.
    val destinations by c.prefs.paymentDestinations.collectAsState()
    val dest = if (tx.incoming) null else destinations[tx.paymentHash]
    // A cash-out to a bank account: the account's bank and holder, the pesos it got.
    val swaps by c.swaps.swaps.collectAsState()
    val swap = if (tx.incoming) null else remember(swaps, tx.paymentHash) { c.swaps.byHash(tx.paymentHash) }
    // Either side of a swap between the user's own wallets: the other side, what it gave or took, and through whom.
    val converts by c.convert.orders.collectAsState()
    val convert = remember(converts, tx.paymentHash) { c.convert.byTx(tx.paymentHash) }
    val (label, describedComment) = splitPaymentDescription(tx.description)
    val comment = if (dest != null) dest.comment else describedComment
    // Money in is green (disc, sign, amount); money out stays white. Inset + rounded like a group row.
    Row(
        Modifier.freshEntrance(tx).fillMaxWidth().padding(horizontal = 8.dp).clip(LwShape.Control)
            .clickable(onClick = onClick).padding(8.dp).heightIn(min = 44.dp).testTag("tx-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (swap != null) BankAvatar(c.swaps.recipientFor(swap.destination)?.account?.icon, badge = true)
        else if (convert != null) RailMark(convert.across(tx.incoming), 40)
        else if (dest != null) BadgedAvatar(c.avatars.of(dest.address), icon, color)
        else IconDisc(icon, tint = color)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (swap != null) {
                Txt(swap.holderName ?: stringResource(R.string.swap_bankAccount), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                Txt(stringResource(R.string.swap_rowSubtitle, Currencies.formatSats(Math.round(swap.amountArs)), providerName(swap.provider)), size = 13.sp, color = Lw.Text2, maxLines = 1)
            } else if (convert != null) {
                Txt(convertTitle(convert, tx.incoming), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                ProviderLine(convert.quote.provider, convertLine(convert, tx.incoming))
            } else Txt(dest?.name ?: dest?.address ?: label.ifEmpty { null } ?: stringResource(if (tx.incoming) R.string.shared_tx_received else R.string.shared_tx_sent), size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
            if (comment != null && swap == null && convert == null) Txt("“$comment”", size = 13.sp, color = Lw.Text2, maxLines = 1)
            Txt(if (tx.state == "pending") stringResource(R.string.shared_receipt_pending) else if (tx.state == "failed") stringResource(R.string.shared_receipt_failed) else relativeTime(tx.settledAt ?: tx.createdAt), size = 13.sp, color = Lw.Text3)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Txt((if (tx.incoming) "+" else "−") + Currencies.formatSats(tx.amountSats), size = 18.sp, weight = FontWeight.SemiBold, color = color)
            Spacer(Modifier.width(4.dp))
            Txt("sats", Modifier.padding(bottom = 2.dp), size = 12.sp, color = Lw.Neutral400)
        }
    }
}

fun providerName(id: String) = when (id) {
    "bullbitcoin" -> "Bull Bitcoin"; "wapu" -> "Wapu"
    "fixedfloat" -> "FixedFloat"; "nearintents" -> "NEAR Intents"; "sideshift" -> "SideShift"; "changelly" -> "Changelly"
    "exolix" -> "Exolix"; "bitcoinvn" -> "BitcoinVN"; "satora" -> "Satora"; "cow" -> "CoW Swap"; "payai" -> "PayAI"; "dexter" -> "Dexter"
    else -> id
}

/**
 * An order still moving, pinned above the activity until it lands: a cash-out or a swap. [stopped]: it waits on
 * somebody, so nothing sweeps and its line is a warning.
 */
@Composable
fun PendingCard(title: String, line: String, gets: String, pays: String, onClick: () -> Unit, modifier: Modifier = Modifier, stopped: Boolean = false, provider: String? = null, leading: @Composable () -> Unit) {
    val tone = LocalTone.current
    val sweep = if (stopped) null else rememberInfiniteTransition(label = "pending").animateFloat(-0.3f, 1.3f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "sweep")
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).glass(LwShape.Control, GlassLevel.Regular, tint = tone.base.copy(alpha = 0.06f))
            .clickable(onClick = onClick).then(modifier),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            leading()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(title, size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
                val color = if (stopped) Lw.Warning else Lw.Text3
                if (provider != null) ProviderLine(provider, line, 12.sp, color) else Txt(line, size = 12.sp, color = color, maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.End) {
                Txt(gets, size = 14.sp, weight = FontWeight.SemiBold)
                Txt("−$pays", size = 12.sp, color = Lw.Text3)
            }
        }
        // A light sweeping along the bottom edge: still on its way.
        Box(Modifier.fillMaxWidth().height(2.dp).drawBehind {
            val x = (sweep?.value ?: return@drawBehind) * size.width
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, tone.base, Color.Transparent), startX = x - size.width * 0.25f, endX = x + size.width * 0.25f))
        })
    }
}

/** A provider's mark: the swap services' on their own colour, Bull Bitcoin's bull on glass, Wapu's white squares on its black tile with a pink edge. */
@Composable
fun ProviderLogo(id: String, size: Dp = 40.dp, modifier: Modifier = Modifier) = Box(
    modifier.size(size).then(
        if (id in SERVICES) Modifier.clip(CircleShape).border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
        else if (id == "wapu") Modifier.clip(CircleShape).background(Color.Black).border(1.dp, WAPU_PINK.copy(alpha = 0.6f), CircleShape)
        else Modifier.glass(CircleShape, GlassLevel.Strong),
    ),
    contentAlignment = Alignment.Center,
) {
    when (id) {
        "bullbitcoin" -> Image(painterResource(R.drawable.ic_bullbitcoin), providerName(id), Modifier.size(size * 0.66f))
        "wapu" -> Image(painterResource(R.drawable.ic_wapu), providerName(id), Modifier.size(size * 0.72f))
        in SERVICES -> Image(painterResource(SERVICES.getValue(id).logo), providerName(id), Modifier.fillMaxSize())
        else -> Txt(providerName(id).take(1), size = (size.value * 0.42f).sp, weight = FontWeight.Bold)
    }
}

/** A line that ends in who carried it out, after their mark. */
@Composable
fun ProviderLine(id: String, text: String, size: TextUnit = 13.sp, color: Color = Lw.Text2) = Row(verticalAlignment = Alignment.CenterVertically) {
    ProviderLogo(id, 14.dp)
    Spacer(Modifier.width(5.dp))
    Txt(text, size = size, color = color, maxLines = 1)
}

private val WAPU_PINK = Color(0xFFFA027D)

/** A bank's logo (from the CBU/alias lookup), else a bank glyph; [badge] marks a cash-out in a list. */
@Composable
fun BankAvatar(icon: String?, size: Dp = 40.dp, badge: Boolean = false) = Box {
    Box(Modifier.size(size).glass(CircleShape, GlassLevel.Strong), contentAlignment = Alignment.Center) {
        val glyph = painterResource(L.drawable.lucide_ic_landmark)
        if (icon != null) AsyncImage(icon, null, Modifier.size(size).clip(CircleShape).background(Color.White).padding(size / 8), error = glyph, contentScale = ContentScale.Fit)
        else LwIcon(L.drawable.lucide_ic_landmark, size = size * 0.45f, tint = Lw.Text2)
    }
    if (badge) Box(Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp).size(18.dp).border(2.dp, Lw.Night, CircleShape).padding(2.dp).clip(CircleShape).background(Tone.Bank.light), contentAlignment = Alignment.Center) {
        LwIcon(L.drawable.lucide_ic_arrow_left_right, size = 10.dp, tint = Lw.Night)
    }
}

/** A round picture with a small coloured [badge] icon on its bottom-right edge (a payment's direction, an alias's forward). */
@Composable
fun BadgedAvatar(url: String, @DrawableRes badge: Int, color: Color, size: Dp = 40.dp) = Box {
    AsyncImage(url, null, Modifier.size(size).glass(CircleShape, GlassLevel.Strong).clip(CircleShape), contentScale = ContentScale.Crop)
    Box(Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp).size(18.dp).border(2.dp, Lw.Night, CircleShape).padding(2.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        LwIcon(badge, size = 10.dp, tint = Lw.Night)
    }
}

/** A payment's direction colour: green for money in (always with its `+`), white for money out. */
private fun txColor(incoming: Boolean) = if (incoming) Lw.Success else Lw.Text

/**
 * A run of same-titled payments (e.g. hosting fees) as one row: summed amount, count badge, and a
 * chevron that unfolds the individual rows in a soft glass well.
 */
@Composable
fun TransactionGroup(txs: List<Tx>, onOpen: (Tx) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val first = txs.first()
    val color = txColor(first.incoming)
    val icon = if (first.incoming) L.drawable.lucide_ic_arrow_down_right else L.drawable.lucide_ic_arrow_up_right
    val label = splitPaymentDescription(first.description).first.ifEmpty { stringResource(if (first.incoming) R.string.shared_tx_received else R.string.shared_tx_sent) }
    val turn by animateFloatAsState(if (open) 180f else 0f, spring(stiffness = Spring.StiffnessMediumLow), label = "chevron")
    val well = animateFloatAsState(if (open) 0.05f else 0f, tween(Motion.Fast), label = "well") // read at draw time
    val shape = LwShape.Control
    Column(Modifier.freshEntrance(first).fillMaxWidth().padding(horizontal = 8.dp).clip(shape).drawBehind { drawRect(Color.White, alpha = well.value) }) {
        Row(
            Modifier.fillMaxWidth().clip(shape)
                .clickable(onClickLabel = stringResource(if (open) R.string.activity_group_collapse else R.string.activity_group_expand)) { open = !open }
                .padding(8.dp).testTag("tx-group"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                IconDisc(icon, tint = color)
                // Count badge: says "several of these" before the user reads a word.
                Box(Modifier.align(Alignment.BottomEnd).offset(5.dp, 4.dp).border(2.dp, Lw.Night, CircleShape).padding(2.dp).clip(CircleShape).background(color).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                    Txt("${txs.size}", size = 11.sp, weight = FontWeight.Bold, color = Lw.Night)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(label, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                Txt(pluralStringResource(R.plurals.activity_group_count, txs.size, txs.size) + " · " + relativeTime(first.settledAt ?: first.createdAt), size = 13.sp, color = Lw.Text3, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Txt((if (first.incoming) "+" else "−") + Currencies.formatSats(txs.sumOf { it.amountSats }), size = 18.sp, weight = FontWeight.SemiBold, color = color)
                Spacer(Modifier.width(4.dp))
                Txt("sats", Modifier.padding(bottom = 2.dp), size = 12.sp, color = Lw.Neutral400)
            }
            Spacer(Modifier.width(6.dp))
            LwIcon(L.drawable.lucide_ic_chevron_down, Modifier.graphicsLayer { rotationZ = turn }, size = 18.dp, tint = Lw.Text2)
        }
        AnimatedVisibility(open, enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(Motion.Fast)), exit = shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(tween(Motion.Control))) {
            Column(Modifier.padding(bottom = 4.dp)) {
                Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
                txs.forEach { tx -> TransactionRow(tx) { onOpen(tx) } }
            }
        }
    }
}

/** One pixel per module (size 0): drawn scaled with [FilterQuality.None]. A 720px render cost ~4 MB and a 518k-pixel loop on the main thread per open. */
fun qrBitmap(data: String, ec: ErrorCorrectionLevel = ErrorCorrectionLevel.M): Bitmap {
    val m = QRCodeWriter().encode(data, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ec, EncodeHintType.MARGIN to 0))
    val w = m.width
    val px = IntArray(w * w) { if (m[it % w, it / w]) 0xFF0A0A0A.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888)
}

/** qr-display.tsx — 240dp QR on a white rounded-2xl tile, caption, Copy / Share. [sensitive]: see [copyToClipboard]. */
@Composable
fun QrDisplay(data: String, caption: String?, copyValue: String = data, modifier: Modifier = Modifier, sensitive: Boolean = false) {
    val context = LocalContext.current
    // Encoded off the main thread (ZXing scores 8 masks over ~400 chars of BOLT11): in composition it stalled the
    // first frames of the screen's enter transition. The white tile holds its size until it's ready.
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, data) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { qrBitmap(data).asImageBitmap() }
    }
    val copied = stringResource(R.string.common_copied)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.glass(LwShape.Card, GlassLevel.Regular).padding(8.dp)) {
            Box(Modifier.clip(RoundedCornerShape(22.dp)).background(Color.White).padding(16.dp).clickable { context.copyToClipboard(copyValue, copied, sensitive) }) {
                bmp?.let { Image(it, null, Modifier.size(232.dp).testTag("qr"), filterQuality = FilterQuality.None) } ?: Spacer(Modifier.size(232.dp))
            }
        }
        if (caption != null) {
            Spacer(Modifier.height(16.dp))
            Txt(caption, size = 14.sp, color = Lw.Text2, align = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LwButton(stringResource(R.string.common_copy), { context.copyToClipboard(copyValue, copied, sensitive) }, Modifier.weight(1f), BtnVariant.Glass, icon = R.drawable.ic_copy)
            LwButton(stringResource(R.string.common_share), { context.shareText(copyValue) }, Modifier.weight(1f), BtnVariant.Glass, icon = L.drawable.lucide_ic_share_2)
        }
    }
}

/** Slide to confirm: white knob in a dark capsule that leaves the page tone behind it, shimmering label that fades as you drag, springs back unless taken to the end. */
@Composable
fun SwipeButton(label: String, onConfirm: () -> Unit, loading: Boolean, done: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val offset = remember { Animatable(0f) }
    var trackPx by remember { mutableStateOf(1f) }
    val density = LocalDensity.current
    val inset = with(density) { 4.dp.toPx() }
    val thumbPx = with(density) { 64.dp.toPx() }
    val tone = LocalTone.current
    val max = (trackPx - thumbPx - inset * 2).coerceAtLeast(1f)
    val progress = { offset.value / max } // read at draw time: a drag repaints the trail and the label without recomposing the button
    // Knob stays at the end through the hand-off to "Paying…" (so "Swipe to pay" never flashes back); it returns only if the payment fails.
    LaunchedEffect(loading, done) { if (!loading && !done && offset.value > 0f) offset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)) }
    BoxWithConstraints(
        modifier.fillMaxWidth().height(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))
            .glass(CircleShape, GlassLevel.Thin, tint = if (done) Lw.Success.copy(alpha = 0.25f) else null).testTag("swipe")
            // TalkBack can't drag the knob: to it this is a button, and its double tap is the swipe (the payment lock still asks).
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (enabled && !loading && !done) onClick { onConfirm(); true } else disabled()
            },
    ) {
        trackPx = constraints.maxWidth.toFloat()
        // The tone trails the knob: fades in with progress, darker at the bottom with a lit top edge so it reads as recessed.
        if (!done) Box(Modifier.matchParentSize().drawBehind {
            val fill = (if (loading) 1f else progress()).coerceIn(0f, 1f)
            if (fill <= 0f) return@drawBehind
            val w = (if (loading) max else offset.value) + thumbPx + inset * 2
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Brush.verticalGradient(listOf(tone.base.copy(alpha = 0.35f), tone.base.copy(alpha = 0.75f))), size = Size(w, size.height), cornerRadius = r, alpha = fill)
            drawRoundRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent), endY = size.height * 0.4f), size = Size(w, size.height), cornerRadius = r, alpha = fill)
            drawRoundRect(Brush.horizontalGradient(listOf(Color.Transparent, tone.light.copy(alpha = 0.6f)), startX = w - thumbPx * 2, endX = w), size = Size(w, size.height), cornerRadius = r, alpha = fill)
        })
        // Symmetric padding keeps the label centred on the full track while clearing the knob.
        Crossfade(if (done) 2 else if (loading) 1 else 0, Modifier.fillMaxSize().padding(horizontal = 68.dp), label = "swipe-label") { state ->
          Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (state) {
                1 -> Txt(stringResource(R.string.send_preview_paying), size = 20.sp, weight = FontWeight.Medium)
                2 -> LwIcon(L.drawable.lucide_ic_check, tint = Lw.Success)
                // Label is drawn white, then masked by a grey gradient with a bright band sweeping through the glyphs.
                else -> {
                    // The band's clock lives with the label, so nothing ticks while paying or once done.
                    val shine = rememberInfiniteTransition(label = "shine").animateFloat(-0.5f, 1.5f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "x")
                    Txt(
                        label,
                        Modifier.graphicsLayer { alpha = (1f - progress() * 1.8f).coerceIn(0f, 1f); compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                val x = size.width * shine.value
                                val dim = if (enabled) Lw.Text2 else Lw.Text3
                                drawRect(Brush.horizontalGradient(listOf(dim, if (enabled) Color.White else dim, dim), x - size.width * 0.25f, x + size.width * 0.25f), blendMode = BlendMode.SrcIn)
                            },
                        size = 20.sp, weight = FontWeight.Medium,
                    )
                }
            }
          }
        }
        // While paying, the knob stays parked at the end and spins there.
        if (!done) Box(
            Modifier.offset { IntOffset(((if (loading) max else offset.value) + inset).roundToInt(), inset.roundToInt()) }.size(64.dp)
                .shadow(6.dp, CircleShape).clip(CircleShape).background(Brush.verticalGradient(listOf(Color.White, Lw.Neutral100)))
                .pointerInput(enabled, max, loading) {
                    if (!enabled || loading) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (offset.value >= max * 0.9f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    offset.animateTo(max); onConfirm()
                                } else offset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow))
                            }
                        },
                    ) { _, d -> scope.launch { offset.snapTo((offset.value + d).coerceIn(0f, max)) } }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (loading) Spinner(24.dp, Lw.Neutral700)
            else LwIcon(L.drawable.lucide_ic_chevron_right, size = 28.dp, tint = if (enabled) Lw.Neutral700 else Lw.Neutral400)
        }
    }
}

/**
 * The end of a payment's review, as Settings → Payments has it: swipe to pay, or Cancel and a button that pays.
 * [size]: the middle one where the button carries the amount, so it is never cut.
 */
@Composable
fun PayBar(
    swipeLabel: String, payLabel: String, onPay: () -> Unit, onCancel: () -> Unit, enabled: Boolean, paying: Boolean, done: Boolean,
    modifier: Modifier = Modifier, size: BtnSize = BtnSize.Md, tag: String = "cashout-pay",
) {
    val swipe by LocalContainer.current.prefs.slideToPay.collectAsState()
    if (swipe) SwipeButton(swipeLabel, onPay, loading = paying, done = done, modifier = modifier.padding(16.dp), enabled = enabled)
    else Row(modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LwButton(stringResource(R.string.common_cancel), onCancel, Modifier.testTag("pay-cancel"), BtnVariant.Glass, enabled = !paying && !done, size = size)
        LwButton(payLabel, onPay, Modifier.weight(1f).testTag(tag), BtnVariant.Primary, enabled = enabled && !done, loading = paying, size = size)
    }
}

/** Milliseconds until [deadline] (epoch), told every second; null without one. */
@Composable
fun rememberTimeLeft(deadline: Long?): Long? {
    val now by produceState(System.currentTimeMillis(), deadline) { while (deadline != null) { delay(1000); value = System.currentTimeMillis() } }
    return deadline?.minus(now)
}

/** "[text] m:ss", amber in its last minute, then [expired]. */
@Composable
fun Countdown(leftMs: Long, @StringRes text: Int, @StringRes expired: Int, tag: String) =
    if (leftMs <= 0) Txt(stringResource(expired), size = 13.sp, color = Lw.Danger)
    else Txt(stringResource(text, "%d:%02d".format(leftMs / 60_000, leftMs / 1000 % 60)), size = 13.sp, color = if (leftMs < 60_000) Lw.Warning else Lw.Text3, modifier = Modifier.testTag(tag))

/** payment-receipt.tsx */
@Composable
fun PaymentReceiptCard(
    title: String,
    status: String,
    amountSats: Long,
    currency: String,
    currencies: List<String>,
    rates: Map<String, Double>?,
    onCurrency: (String) -> Unit,
    rows: List<Pair<String, String>>,
    proofs: List<Pair<String, String?>>,
    /** Replaces a row's plain value, keyed by its label — e.g. a tappable recipient. */
    valueNodes: Map<String, @Composable () -> Unit> = emptyMap(),
    shot: ReceiptShot = rememberReceiptShot(),
) {
    val tone = LocalTone.current
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.common_copied)
    CompositionLocalProvider(LocalReceiptShot provides shot) {
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().captureInto(shot.card).card()
                .drawBehind { drawRect(Brush.horizontalGradient(listOf(Color.Transparent, tone.light, Color.Transparent)), size = size.copy(height = 1.5.dp.toPx())) },
        ) {
            Column(Modifier.fillMaxWidth().heightIn(min = 300.dp).padding(start = 20.dp, end = 20.dp, top = 36.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                StatusMark(status, 64.dp)
                Txt(title, style = LwType.Title, align = TextAlign.Center)
                Row(verticalAlignment = Alignment.Bottom) {
                    Txt(Currencies.format(amountSats, currency, rates), size = 52.sp, weight = FontWeight.SemiBold, letterSpacing = (-0.03).em, modifier = Modifier.testTag("receipt-amount"))
                    Spacer(Modifier.width(8.dp))
                    Txt(Currencies.unitLabel(currency), Modifier.padding(bottom = 8.dp), size = 18.sp, weight = FontWeight.SemiBold, color = Lw.Text3)
                }
                if (currency != "SAT") Txt(stringResource(R.string.common_sats, Currencies.formatSats(amountSats)), size = 15.sp, color = Lw.Text2)
                Box(Modifier.hideInShot()) { CurrencyToggle(currencies, currency, onCurrency) }
            }
            if (rows.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().glass(LwShape.Control, GlassLevel.Thin).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    rows.forEach { (k, v) -> KeyValueRow(k, v, maxLines = 3, content = valueNodes[k]) }
                }
            }
        }
        if (proofs.isNotEmpty()) {
            val open = shot.proofOpen
            Spacer(Modifier.height(16.dp))
            LwButton(
                stringResource(if (open) R.string.shared_receipt_hideProof else R.string.shared_receipt_displayProof), { shot.proofOpen = !open },
                Modifier.fillMaxWidth().testTag("proof-toggle"), BtnVariant.Text, icon = if (open) L.drawable.lucide_ic_eye_off else L.drawable.lucide_ic_eye,
            )
            // Opening: the page keeps scrolling to the panel's bottom as it grows, following the expansion.
            val follow = remember { BringIntoViewRequester() }
            val scope = rememberCoroutineScope()
            AnimatedVisibility(open, enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(), exit = shrinkVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(), modifier = Modifier.bringIntoViewRequester(follow).onSizeChanged { if (shot.proofOpen) scope.launch { follow.bringIntoView() } }) {
                Column(Modifier.padding(top = 8.dp).fillMaxWidth().captureInto(shot.proof).card(LwShape.Panel).padding(16.dp)) {
                    Txt(stringResource(R.string.shared_receipt_proofTitle), size = 15.sp, weight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    MutedText(stringResource(R.string.shared_receipt_proofHint), Modifier.hideInShot())
                    proofs.forEach { (label, value) ->
                        Spacer(Modifier.height(16.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt(label, Modifier.weight(1f), size = 12.sp, weight = FontWeight.Medium, color = Lw.Text2)
                            if (value != null) Box(Modifier.hideInShot().minimumInteractiveComponentSize().clip(CircleShape).clickable { context.copyToClipboard(value, copiedMsg) }, contentAlignment = Alignment.Center) {
                                LwIcon(R.drawable.ic_copy, size = 16.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.common_copy))
                            }
                        }
                        Txt(value ?: stringResource(R.string.shared_receipt_notProvided), Modifier.testTag("proof-$label"), size = 11.sp, mono = true, color = if (value == null) Lw.Text3 else Lw.Text)
                    }
                }
            }
        }
    }
    }
}

@Composable
internal fun StatusMark(status: String, size: Dp = 40.dp) {
    val (icon, tint) = when (status) {
        "pending" -> L.drawable.lucide_ic_clock to Lw.Text
        "failed" -> L.drawable.lucide_ic_x to Lw.Danger
        else -> L.drawable.lucide_ic_check to Lw.Success
    }
    IconDisc(icon, size = size, tint = tint)
}

/** Proof toggle plus the drawn card and proof panel, kept so the receipt can be shared as an image. */
class ReceiptShot internal constructor(val card: GraphicsLayer, val proof: GraphicsLayer, open: MutableState<Boolean>) {
    var proofOpen by open
    /** While true, [hideInShot] controls skip drawing, so the layers re-record without them. Read only at draw time. */
    internal var exporting by mutableStateOf(false)

    /** The card (and the proof panel when open) on the app background — the screen without its controls. */
    suspend fun image(background: Color, pad: Int, gap: Int): Bitmap {
        val parts = try {
            exporting = true
            // ponytail: controls vanish for one redraw (~2 frames) while the layers re-record; an offscreen copy would avoid it.
            repeat(2) { withFrameNanos { } }
            listOfNotNull(card, proof.takeIf { proofOpen }).map { it.toImageBitmap().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false) }
        } finally {
            exporting = false
        }
        val w = parts.maxOf { it.width } + pad * 2
        val h = parts.sumOf { it.height } + gap * (parts.size - 1) + pad * 2
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).applyCanvas {
            drawColor(background.toArgb())
            var y = pad.toFloat()
            parts.forEach { drawBitmap(it, pad.toFloat(), y, null); y += it.height + gap }
        }
    }
}

@Composable
fun rememberReceiptShot(): ReceiptShot {
    val card = rememberGraphicsLayer()
    val proof = rememberGraphicsLayer()
    val open = rememberSaveable { mutableStateOf(false) }
    return remember(card, proof, open) { ReceiptShot(card, proof, open) }
}

internal val LocalReceiptShot = staticCompositionLocalOf<ReceiptShot?> { null }

/** Drawn on screen, left out of the shared receipt image (copy/send buttons, currency switcher, hints). */
@Composable
fun Modifier.hideInShot(): Modifier {
    val shot = LocalReceiptShot.current ?: return this
    return drawWithContent { if (!shot.exporting) drawContent() }
}

private fun Modifier.captureInto(layer: GraphicsLayer) = drawWithContent {
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/** A whole receipt screen body: the scrolling [PaymentReceiptCard], then Share text / Share image, then Done. */
@Composable
fun ColumnScope.PaymentReceipt(
    title: String,
    status: String,
    amountSats: Long,
    rows: List<Pair<String, String>>,
    proofs: List<Pair<String, String?>>,
    padding: PaddingValues,
    onDone: () -> Unit,
    valueNodes: Map<String, @Composable () -> Unit> = emptyMap(),
) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currencies by c.prefs.currencies.collectAsState()
    val rates by c.rates.rates.collectAsState()
    var code by remember { mutableStateOf(currencies.selected) }
    val shot = rememberReceiptShot()
    val receiptTitle = stringResource(R.string.shared_receipt_text_title)
    val amountLabel = stringResource(R.string.shared_receipt_text_amount)
    val failed = stringResource(R.string.shared_receipt_shareFailed)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(padding)) {
        PaymentReceiptCard(title, status, amountSats, code, currencies.active, rates, { code = it }, rows, proofs, valueNodes, shot)
    }
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Lw.Night.copy(alpha = 0.85f)))).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LwButton(stringResource(R.string.receipt_share_text), {
                context.shareText(buildString {
                    append(receiptTitle).append('\n').append(title).append('\n')
                    append("$amountLabel: ${Currencies.formatSats(amountSats)} sats")
                    if (code != "SAT") append(" (${Currencies.format(amountSats, code, rates)} ${Currencies.unitLabel(code)})")
                    rows.forEach { (k, v) -> append("\n$k: $v") }
                    if (shot.proofOpen) proofs.forEach { (k, v) -> if (v != null) append("\n$k: $v") }
                })
            }, Modifier.weight(1f).testTag("share-text"), BtnVariant.Glass, icon = L.drawable.lucide_ic_share_2)
            LwButton(stringResource(R.string.receipt_share_image), {
                scope.launch {
                    try {
                        context.shareImage(shot.image(Lw.Night, with(density) { 16.dp.roundToPx() }, with(density) { 8.dp.roundToPx() }))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e !is IOException) Diagnostics.nonFatal(e)
                        context.toast(failed)
                    }
                }
            }, Modifier.weight(1f).testTag("share-image"), BtnVariant.Glass, icon = L.drawable.lucide_ic_image)
        }
        LwButton(stringResource(R.string.common_done), onDone, Modifier.fillMaxWidth().testTag("done"), size = BtnSize.Lg)
    }
}

/** Frosted payment notice: the direction's disc and word, ±amount (green for money in, white for money out). */
@Composable
fun PaymentNoticePill(type: String, amountSats: Long, haze: HazeState?, modifier: Modifier = Modifier) {
    val received = type == "payment_received"
    val c = txColor(received)
    Row(
        modifier.shadow(16.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black).frosted(haze, CircleShape)
            .padding(start = 6.dp, end = 18.dp, top = 6.dp, bottom = 6.dp).testTag("payment-notice"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDisc(if (received) L.drawable.lucide_ic_arrow_down_right else L.drawable.lucide_ic_arrow_up_right, size = 32.dp, tint = c)
        Spacer(Modifier.width(10.dp))
        Txt(stringResource(if (received) R.string.shared_tx_received else R.string.shared_tx_sent), size = 14.sp, weight = FontWeight.Medium, color = Lw.Text2)
        Spacer(Modifier.width(10.dp))
        Txt((if (received) "+" else "−") + Currencies.formatSats(amountSats), size = 16.sp, weight = FontWeight.SemiBold, color = c)
        Spacer(Modifier.width(4.dp))
        Txt("sats", size = 12.sp, color = Lw.Text3)
    }
}

@Composable
fun AspectCard(url: String?, modifier: Modifier = Modifier) {
    Box(modifier.aspectRatio(1.586f).glass(LwShape.Control)) {
        if (url != null) coil3.compose.AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

// Drawn drop shadow: an elevation shadow() under translucent glass rendered as dark
// square blocks on some GPUs (same issue as the landing isotype tile).
internal val CardShadow: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = {
    val r = 16.dp.toPx()
    val blur = 18.dp.toPx()
    // Clip the card itself out so the shadow doesn't darken through the translucent glass.
    val card = androidx.compose.ui.graphics.Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, r, r))
    }
    clipPath(card, androidx.compose.ui.graphics.ClipOp.Difference) { drawIntoCanvas { canvas ->
        val paint = androidx.compose.ui.graphics.Paint()
        paint.asFrameworkPaint().apply {
            isAntiAlias = true
            color = android.graphics.Color.argb(110, 0, 0, 0)
            maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRoundRect(0f, 6.dp.toPx(), size.width, size.height + 6.dp.toPx(), r, r, paint)
    } }
}

/**
 * A payment that just arrived makes its entrance once: the row opens its own height (so the rows below
 * glide down rather than jump), slides in from the side its money moved (incoming from the left,
 * outgoing from the right) and fades up, then a wash of its direction colour lingers and fades. Older rows: no-op.
 */
@Composable
private fun Modifier.freshEntrance(tx: Tx): Modifier {
    val c = LocalContainer.current
    val key = paymentKey(tx)
    val p = remember(key) { Animatable(if (c.wallet.consumeFresh(key)) 0f else 1f) }
    val settled by remember(p) { derivedStateOf { p.value >= 1f && !p.isRunning } } // only its flip recomposes the row, not each frame of the entrance
    if (settled) return this
    LaunchedEffect(key) { p.animateTo(1f, tween(1800, easing = LinearEasing)) }
    val tint = txColor(tx.incoming)
    val dir = if (tx.incoming) -1f else 1f
    return this
        .layout { m, cs ->
            val pl = m.measure(cs)
            val h = (pl.height * FastOutSlowInEasing.transform((p.value / 0.28f).coerceIn(0f, 1f))).roundToInt()
            layout(pl.width, h) { pl.place(0, 0) }
        }
        .graphicsLayer {
            val t = FastOutSlowInEasing.transform(((p.value - 0.08f) / 0.32f).coerceIn(0f, 1f))
            translationX = (1f - t) * dir * 56.dp.toPx()
            alpha = t
            clip = false
        }
        .drawBehind {
            val g = 1f - ((p.value - 0.4f) / 0.6f).coerceIn(0f, 1f)
            if (g > 0f) {
                val inset = 8.dp.toPx()
                drawRoundRect(tint.copy(alpha = 0.16f * g), Offset(inset, 0f), Size(size.width - 2 * inset, size.height), CornerRadius(16.dp.toPx()))
            }
        }
}

/**
 * The Nostr profile behind a Lightning address: the cached one on the first frame, then fetched again
 * while this is on screen (after [debounceMs], to wait out typing) and cached for every other screen.
 */
@Composable
fun rememberAddressProfile(address: String, debounceMs: Long = 0): AddressProfile? {
    val c = LocalContainer.current
    val profiles = c.avatars.profiles.collectAsState()
    c.avatars.domainTick.collectAsState().value // a domain's favicon landing repaints the fallback face
    LaunchedEffect(address) { delay(debounceMs); c.refreshAddressProfile(address, ttlMs = 0) }
    // Only this address's entry: another address's lookup landing doesn't recompose every chip on screen.
    val key = c.avatars.key(address)
    return remember(key) { derivedStateOf { profiles.value[key] } }.value
}

/** A paid Lightning address: its face and display name (cached, refreshed live), plus the address. Tappable when [onClick] is set. */
@Composable
fun RecipientChip(address: String, loading: Boolean = false, onClick: (() -> Unit)? = null) {
    val c = LocalContainer.current
    val profile = rememberAddressProfile(address)
    val desc = stringResource(R.string.activity_detail_sendAgain, address)
    Row(
        Modifier.glass(LwShape.Pill)
            .then(if (onClick != null) Modifier.clickable(enabled = !loading, onClick = onClick).semantics { contentDescription = desc } else Modifier)
            .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp).testTag("recipient-chip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AsyncImage(profile?.picture ?: c.avatars.of(address), null, Modifier.size(if (profile?.name != null) 32.dp else 24.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f, fill = false)) {
            profile?.name?.let { Txt(it, size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1) }
            Txt(address, size = if (profile?.name != null) 12.sp else 14.sp, color = if (profile?.name != null) Lw.Text2 else Lw.Text, maxLines = 1)
        }
        if (loading) Spinner(size = 14.dp) else if (onClick != null) LwIcon(L.drawable.lucide_ic_arrow_up_right, size = 14.dp, tint = Lw.Text2, modifier = Modifier.hideInShot())
    }
}

private val NoHold: () -> Float = { 0f }
