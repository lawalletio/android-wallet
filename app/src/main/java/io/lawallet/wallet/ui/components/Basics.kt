package io.lawallet.wallet.ui.components

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.em
import io.lawallet.wallet.ui.theme.Geist
import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.verticalScroll

import io.lawallet.wallet.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.fillMaxSize

import io.lawallet.wallet.ui.LocalNav

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import kotlin.math.cos
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.foundation.Image
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.card
import io.lawallet.wallet.ui.theme.litFill
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import io.lawallet.wallet.ui.theme.Glass
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import androidx.compose.foundation.layout.heightIn
import com.composables.icons.lucide.R as L

/** Lucide icon by drawable id, e.g. `LwIcon(L.drawable.lucide_ic_house)`. */
@Composable
fun LwIcon(@DrawableRes id: Int, modifier: Modifier = Modifier, size: Dp = 20.dp, tint: Color = Lw.Text, contentDescription: String? = null) =
    Icon(painterResource(id), contentDescription, modifier.size(size), tint = tint)

/** A remote wallet's full-colour mark, LNCurl or NWC (the NWC art has a margin, so it draws a bit larger than [size]). */
@Composable
fun WalletMark(lncurl: Boolean, size: Dp, modifier: Modifier = Modifier) =
    Image(painterResource(if (lncurl) io.lawallet.wallet.R.drawable.ic_lncurl else io.lawallet.wallet.R.drawable.ic_nwc), null, modifier.size(if (lncurl) size else size * 1.3f))

/**
 * The app's text: Geist with tabular figures, at [size] and [weight]. [style] is one of [LwType]'s named looks (a
 * headline, the balance); [mono] is Geist Mono, for addresses, hashes and keys.
 */
@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = TextUnit.Unspecified,
    weight: FontWeight? = null,
    color: Color = Lw.Text,
    align: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    mono: Boolean = false,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    decoration: TextDecoration? = null,
    style: TextStyle = if (mono) LwType.Mono else LwType.Body,
) = Text(
    text, modifier, color = color, fontSize = size, fontWeight = weight, textAlign = align, maxLines = maxLines,
    overflow = TextOverflow.Ellipsis, letterSpacing = letterSpacing, lineHeight = lineHeight, textDecoration = decoration,
    style = style,
)

/**
 * The brand's eyebrow over a section or group: `// LABEL` in Geist Mono, uppercase, in the page tone's light step.
 * Drawn uppercase only: the node still reads as [text], for screen readers and tests.
 */
@Composable
fun MonoLabel(text: String, modifier: Modifier = Modifier, color: Color = LocalTone.current.light) = Text(
    buildAnnotatedString {
        withStyle(SpanStyle(color = color.copy(alpha = 0.45f))) { append("// ") }
        append(text.uppercase())
    },
    modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, style = LwType.Label,
)

/** A list section's header ("Today"): small, uppercase and quiet. Drawn uppercase only, like [MonoLabel]. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) = Text(
    text.uppercase(), modifier.clearAndSetSemantics { this.text = AnnotatedString(text) }, color = Lw.Neutral400, maxLines = 1, overflow = TextOverflow.Ellipsis,
    style = LwType.Body.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.05.em),
)

/** Primary is the page tone, lit from above; Glass is the quiet second action; Danger destroys something. */
enum class BtnVariant { Primary, Glass, Outline, Text, Danger }

/** The three button heights, each with its label, icon and side padding. A screen's main action is [Lg]. */
enum class BtnSize(val height: Dp, val text: TextUnit, val icon: Dp, val pad: Dp) {
    Lg(56.dp, 19.sp, 21.dp, 27.dp), Md(46.dp, 16.sp, 17.dp, 22.dp), Sm(34.dp, 13.sp, 14.dp, 16.dp)
}

/** A button's side padding: [pad] at its own width, giving way (down to 12dp) before the label is cut in a narrow slot. */
private fun Modifier.sidePadding(pad: Dp) = layout { measurable, constraints ->
    val p = measurable.measure(constraints.offset(horizontal = -2 * 12.dp.roundToPx()))
    val w = constraints.constrainWidth(p.width + 2 * pad.roundToPx())
    layout(w, p.height) { p.place((w - p.width) / 2, 0) }
}

/**
 * A pill button. Pressed, it shrinks to 96% and dims; disabled, it fades; [loading], a spinner takes the icon's place.
 * [tint] recolours the label and icon: a quiet destructive link is [BtnVariant.Text] in [Lw.Danger].
 */
@Composable
fun LwButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: BtnVariant = BtnVariant.Primary,
    enabled: Boolean = true,
    loading: Boolean = false,
    size: BtnSize = BtnSize.Md,
    @DrawableRes icon: Int? = null,
    leading: (@Composable () -> Unit)? = null,
    tint: Color? = null,
) {
    val tone = LocalTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.96f else 1f, tween(Motion.Press), label = "press") // read in the layer: no recomposition per frame
    val dim = { if (pressed) 0.18f else 0f }
    val fg = tint ?: when (variant) { BtnVariant.Primary, BtnVariant.Danger -> Lw.Text; BtnVariant.Glass -> Lw.Neutral100; else -> tone.light }
    val surface = when (variant) {
        BtnVariant.Primary -> Modifier.litFill(dim = dim) { tone.base }
        BtnVariant.Danger -> Modifier.litFill(dim = dim) { Lw.DangerStrong }
        BtnVariant.Glass -> Modifier.glass(LwShape.Pill, if (pressed) GlassLevel.Regular else GlassLevel.Strong)
        BtnVariant.Outline -> Modifier.clip(LwShape.Pill).background(if (pressed) tone.base.copy(alpha = 0.3f) else Color.Transparent).border(1.5.dp, tone.base.copy(alpha = 0.75f), LwShape.Pill)
        BtnVariant.Text -> Modifier.clip(LwShape.Pill).background(if (pressed) Color.White.copy(alpha = 0.14f) else Color.Transparent)
    }
    Box(
        modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value; alpha = if (!enabled) 0.36f else if (loading) 0.62f else 1f }
            .height(size.height)
            .then(surface)
            .clickable(interaction, null, enabled = enabled && !loading, role = Role.Button, onClick = onClick)
            .sidePadding(size.pad),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            val gap = if (text.isEmpty()) 0.dp else 8.dp // no label (a folded button): the spinner or icon alone, centred
            if (loading) { CircularProgressIndicator(Modifier.size(size.icon), color = fg, strokeWidth = 2.5.dp, trackColor = Color.White.copy(alpha = 0.28f)); Spacer(Modifier.width(gap)) }
            else if (leading != null) { leading(); Spacer(Modifier.width(gap)) }
            else if (icon != null) { LwIcon(icon, size = size.icon, tint = fg); Spacer(Modifier.width(gap)) }
            Txt(text, size = size.text, weight = FontWeight.SemiBold, color = fg, maxLines = 1)
        }
    }
}

/** An icon on a disc of its own colour at 14% (white on glass by default): list rows, statuses, notices. */
@Composable
fun IconDisc(@DrawableRes icon: Int, modifier: Modifier = Modifier, size: Dp = 40.dp, tint: Color = Lw.Text, shape: Shape = LwShape.Pill) =
    Box(modifier.size(size).clip(shape).background(tint.copy(alpha = if (tint == Lw.Text) 0.08f else 0.14f)), contentAlignment = Alignment.Center) {
        LwIcon(icon, size = size / 2, tint = tint)
    }

/** A progress bar in the page tone: [progress] 0..1 (read at draw time), or a travelling segment while it is unknown. */
@Composable
fun LwProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val tone = LocalTone.current
    val travel = if (progress != null) null else rememberInfiniteTransition(label = "progress").animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = Motion.InOut)), label = "x")
    Spacer(
        modifier.semantics { progressBarRangeInfo = if (progress != null) ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f) else ProgressBarRangeInfo.Indeterminate }
            .height(8.dp).clip(LwShape.Pill).background(Color.White.copy(alpha = 0.08f)).drawWithCache {
            val fill = Brush.horizontalGradient(listOf(tone.dark, tone.base, tone.light))
            val r = CornerRadius(size.height / 2)
            onDrawBehind {
                if (progress != null) drawRoundRect(fill, size = Size(size.width * progress().coerceIn(0f, 1f), size.height), cornerRadius = r)
                else {
                    val seg = size.width * 0.38f
                    drawRoundRect(fill, Offset(seg * (-1.1f + 3.85f * (travel?.value ?: 0f)), 0f), Size(seg, size.height), r)
                }
            }
        },
    )
}

/** A round glass icon button (44dp), used for back/close and header actions. */
@Composable
fun GlassIconButton(@DrawableRes icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp, contentDescription: String? = null) {
    // Visual size may be 40-44dp; the touch target is always at least 48dp.
    Box(modifier.minimumInteractiveComponentSize().size(size).glass(CircleShape).clickable(onClick = onClick, role = Role.Button), contentAlignment = Alignment.Center) {
        LwIcon(icon, size = 20.dp, contentDescription = contentDescription)
    }
}

/** Flow header: round glass back/close button, centered title. */
@Composable
fun ScreenHeader(title: String?, onBack: (() -> Unit)?, close: Boolean = false) {
    Box(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp)) {
        if (onBack != null) GlassIconButton(
            if (close) L.drawable.lucide_ic_x else L.drawable.lucide_ic_chevron_left, onBack,
            Modifier.align(Alignment.CenterStart).testTag("header-back"), size = 40.dp,
            contentDescription = stringResource(if (close) R.string.common_close else R.string.common_back),
        )
        if (title != null) Txt(title, Modifier.align(Alignment.Center), size = 17.sp, weight = FontWeight.SemiBold)
    }
}

/** Settings pages: same round glass back button as flows, large left-aligned title below. */
@Composable
fun SettingsHeader(title: String, onBack: () -> Unit, titleAction: (@Composable () -> Unit)? = null, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(L.drawable.lucide_ic_chevron_left, onBack, Modifier.testTag("header-back"), size = 40.dp, contentDescription = stringResource(R.string.common_back))
            Spacer(Modifier.weight(1f))
            action?.invoke() // top right
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(title, Modifier.padding(start = 4.dp).weight(1f, fill = false), style = LwType.Headline)
            titleAction?.let { Spacer(Modifier.width(8.dp)); it() } // beside the title (rename)
        }
    }
}

/** A card grouping related rows; optional `// LABEL` above. */
@Composable
fun SettingsGroup(title: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) MonoLabel(title, Modifier.padding(start = 6.dp, bottom = 10.dp))
        Column(Modifier.fillMaxWidth().card()) { content() }
    }
}

/** Between a group's rows; [inset] lines it up with the rows' text (60dp clears a [SettingsRow] icon). */
@Composable
fun GroupDivider(inset: Dp = 60.dp) = HorizontalDivider(Modifier.padding(start = inset), color = Color.White.copy(alpha = 0.08f))

/**
 * A settings row that is a switch: tapping anywhere on it toggles (only when [enabled], like the switch itself).
 * [switchModifier] reaches the switch (test tags that sit on it).
 */
@Composable
fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    enabled: Boolean = true,
    switchModifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
) = SettingsRow(label, if (enabled) ({ onCheckedChange(!checked) }) else null, modifier, icon, value, subtitle = subtitle, leading = leading) {
    Spacer(Modifier.width(12.dp)) // a long subtitle stops short of the switch
    androidx.compose.material3.Switch(checked, onCheckedChange, switchModifier, enabled = enabled, colors = lwSwitchColors())
}

/** The app's switch colours: the page tone when on, a white thumb either way. */
@Composable
fun lwSwitchColors() = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = LocalTone.current.base, checkedThumbColor = Lw.Text, checkedBorderColor = Color.Transparent, uncheckedTrackColor = Color.White.copy(alpha = 0.12f), uncheckedThumbColor = Lw.Text, uncheckedBorderColor = Color.White.copy(alpha = 0.12f))

/**
 * A group row: [icon] in a glass tile (or any [leading] content), the label with an optional muted [subtitle] under
 * it, a muted [value], then [trailing] (a chevron by default when the row is tappable).
 */
@Composable
fun SettingsRow(
    label: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    value: String? = null,
    labelColor: Color = Lw.Text,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier.fillMaxWidth().heightIn(min = 60.dp)
            .background(if (pressed) Color.White.copy(alpha = 0.05f) else Color.Transparent)
            .then(if (onClick != null) Modifier.clickable(interaction, null, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.size(32.dp).glass(LwShape.Small, GlassLevel.Strong), contentAlignment = Alignment.Center) {
                LwIcon(icon, size = 17.dp, tint = if (labelColor == Lw.Text) Lw.Text else labelColor)
            }
            Spacer(Modifier.width(14.dp))
        } else if (leading != null) { leading(); Spacer(Modifier.width(14.dp)) }
        if (subtitle == null) Txt(label, Modifier.weight(1f), size = 16.sp, weight = FontWeight.Medium, color = labelColor, maxLines = 1)
        else Column(Modifier.weight(1f)) {
            Txt(label, size = 16.sp, weight = FontWeight.Medium, color = labelColor, maxLines = 1)
            Txt(subtitle, size = 13.sp, color = Lw.Text3)
        }
        if (value != null) { Txt(value, Modifier.padding(start = 8.dp), size = 14.sp, color = Lw.Text2, maxLines = 1); Spacer(Modifier.width(6.dp)) }
        if (trailing != null) trailing()
        else if (onClick != null) LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.Text2)
    }
}

/** A muted key, its value right-aligned in what's left (or [content] there instead, e.g. a tappable recipient). */
@Composable
fun KeyValueRow(key: String, value: String, maxLines: Int = 2, content: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Txt(key, size = 14.sp, color = Lw.Text2)
        if (content != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { content() }
        else Txt(value, Modifier.weight(1f), size = 14.sp, align = TextAlign.End, maxLines = maxLines)
    }
}

/** A [KeyValueRow] value shown as [text] (e.g. shortened) that copies [copy] when tapped. */
@Composable
fun CopyValue(text: String, copy: String, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val copied = stringResource(R.string.common_copied)
    Row(modifier.clip(LwShape.Small).clickable { context.copyToClipboard(copy, copied) }, verticalAlignment = Alignment.CenterVertically) {
        Txt(text, size = 14.sp, align = TextAlign.End)
        Spacer(Modifier.width(6.dp))
        LwIcon(R.drawable.ic_copy, size = 14.dp, tint = Lw.Text2, contentDescription = stringResource(R.string.common_copy))
    }
}

/** The brand's card: the opaque container for a group of things. */
@Composable
fun LwCard(modifier: Modifier = Modifier, shape: Shape = LwShape.Card, content: @Composable () -> Unit) {
    Box(modifier.card(shape)) { content() }
}

/** Community image (logotype/isotype) from settings, falling back to the bundled LaWallet art ([fallback]: `ic_logotype` or `ic_isotype`). */
@Composable
fun BrandImage(url: String?, @DrawableRes fallback: Int, modifier: Modifier = Modifier, contentDescription: String? = null) {
    if (url != null) AsyncImage(model = url, contentDescription = contentDescription, modifier = modifier)
    else Image(painterResource(fallback), contentDescription, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
}

/**
 * 0 → 1 while [source] is pressed, timed to the long-press delay so it peaks just as a hold fires;
 * springs back on release. Drive a "charging" press effect with it (shrink, dim), reading it in `graphicsLayer { }`:
 * it's a lambda so the caller doesn't recompose on every frame of the press.
 */
@Composable
fun holdProgress(source: InteractionSource): () -> Float {
    val pressed by source.collectIsPressedAsState()
    val hold = LocalViewConfiguration.current.longPressTimeoutMillis.toInt()
    val p = animateFloatAsState(if (pressed) 1f else 0f, if (pressed) tween(hold, easing = LinearOutSlowInEasing) else spring(0.5f, Spring.StiffnessMedium), label = "hold")
    return remember(p) { { p.value } }
}

/** Three dots bouncing in a wave: the hero balance's "still loading". */
@Composable
fun LoadingDots(modifier: Modifier = Modifier, dot: Dp = 10.dp, color: Color = Lw.Text) {
    // One clock drives all three; each dot trails the previous by a beat, so the wave rolls left to right.
    val t by rememberInfiniteTransition(label = "dots").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "t",
    )
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(dot * 0.8f), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            Box(
                Modifier.size(dot).graphicsLayer {
                    val lift = 0.5f - 0.5f * cos(2f * PI.toFloat() * (t - i * 0.14f)) // 0..1, smooth both ways
                    translationY = -lift * dot.toPx()
                    alpha = 0.35f + 0.65f * lift
                }.clip(CircleShape).background(color),
            )
        }
    }
}

@Composable
fun Spinner(size: Dp = 20.dp, color: Color = Lw.Text) = CircularProgressIndicator(Modifier.size(size), color = color, strokeWidth = 2.dp)

/** A list still loading: a spinner centred across the width ([modifier] adds padding, weight or full size). */
@Composable
fun LoadingBox(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() }

/** A list with nothing in it: its icon in a glass disc, what is missing, then the way out. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, body: String, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).glass(CircleShape), contentAlignment = Alignment.Center) { LwIcon(icon, size = 32.dp, tint = Lw.Text2) }
        Spacer(Modifier.height(16.dp))
        Txt(title, size = 18.sp, weight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        MutedText(body, align = TextAlign.Center)
    }

/** A notice (under Home's balance, in a flow): [tint]ed, its icon and a line. With [onClick] it leads somewhere, and shows a chevron. */
@Composable
fun Callout(@DrawableRes icon: Int, text: String, tint: Color, onClick: (() -> Unit)?, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().clip(LwShape.Control).background(tint.copy(alpha = 0.12f)).border(1.dp, tint.copy(alpha = 0.4f), LwShape.Control)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 15.dp, vertical = 13.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    LwIcon(icon, size = 18.dp, tint = tint)
    Spacer(Modifier.width(12.dp))
    Txt(text, Modifier.weight(1f), size = if (onClick != null) 15.sp else 13.sp, weight = FontWeight.Medium)
    if (onClick != null) LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.Text3)
}

@Composable
fun MutedText(text: String, modifier: Modifier = Modifier, align: TextAlign? = null, size: TextUnit = 14.sp) = Txt(text, modifier, size = size, color = Lw.Text2, align = align, lineHeight = (size.value * 1.45f).sp)

@Composable
fun ErrorText(text: String?, modifier: Modifier = Modifier) {
    if (!text.isNullOrBlank()) Txt(text, modifier, size = 13.sp, color = Lw.Danger, align = TextAlign.Center)
}

/** What the clipboard holds, as text; null when it's empty (or Android won't say: only the focused app may read it). */
fun Context.clipboardText(): String? =
    getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()?.ifEmpty { null }

/** [sensitive]: a key, phrase or wallet connection; Android 13+ then hides it in the clipboard preview. */
fun Context.copyToClipboard(text: String, toast: String? = null, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText("LaWallet", text)
    // ClipDescription.EXTRA_IS_SENSITIVE, by value: the constant is API 33, and older versions ignore the extra.
    if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (toast != null) Toast.makeText(this, toast, Toast.LENGTH_SHORT).show()
}

fun Context.shareText(text: String, title: String? = null) {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title))
}

/** Shares [bitmap] as a PNG through the app's FileProvider (cache/shared/, overwritten each time). */
suspend fun Context.shareImage(bitmap: Bitmap, title: String? = null) {
    val uri = withContext(Dispatchers.IO) {
        val file = File(cacheDir, "shared/receipt.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FileProvider.getUriForFile(this@shareImage, "$packageName.files", file)
    }
    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }
    startActivity(Intent.createChooser(send, title))
}

fun Context.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

/**
 * A failed action as a toast: its message, else [fallback]. Nothing for a cancellation (`runCatching` catches it when
 * the screen leaves mid-request, which used to toast "Job was cancelled") or when there's no text at all.
 */
fun Context.toastError(e: Throwable, fallback: String? = null) {
    if (e is kotlinx.coroutines.CancellationException) return
    (e.message?.takeIf { it.isNotBlank() } ?: fallback)?.let(::toast)
}

@Composable
internal fun Pill(text: String, color: Color, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) = Row(
    modifier.clip(LwShape.Pill).background(color.copy(alpha = 0.14f)).border(1.dp, color.copy(alpha = 0.4f), LwShape.Pill).padding(horizontal = 10.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
) {
    if (icon != null) LwIcon(icon, size = 13.dp, tint = color)
    Txt(text, size = 12.sp, weight = FontWeight.SemiBold, color = color, maxLines = 1)
}

@Composable
internal fun SettingsPage(title: String, content: @Composable () -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(title, { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) { content() }
    }
}
