package io.lawallet.wallet.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.foundation.Image
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.lawallet.wallet.ui.theme.Inter
import io.lawallet.wallet.ui.theme.LocalBrand
import io.lawallet.wallet.ui.theme.Glass
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.heightIn
import com.composables.icons.lucide.R as L

/** Lucide icon by drawable id, e.g. `LwIcon(L.drawable.lucide_ic_house)`. */
@Composable
fun LwIcon(@DrawableRes id: Int, modifier: Modifier = Modifier, size: Dp = 20.dp, tint: Color = Lw.Foreground, contentDescription: String? = null) =
    Icon(painterResource(id), contentDescription, modifier.size(size), tint = tint)

/** A remote wallet's full-colour mark, LNCurl or NWC (the NWC art has a margin, so it draws a bit larger than [size]). */
@Composable
fun WalletMark(lncurl: Boolean, size: Dp, modifier: Modifier = Modifier) =
    Image(painterResource(if (lncurl) io.lawallet.wallet.R.drawable.ic_lncurl else io.lawallet.wallet.R.drawable.ic_nwc), null, modifier.size(if (lncurl) size else size * 1.3f))

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 14.sp,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Lw.Foreground,
    align: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    mono: Boolean = false,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    decoration: TextDecoration? = null,
) = Text(
    text, modifier, color = color, fontSize = size, fontWeight = weight, textAlign = align, maxLines = maxLines,
    overflow = TextOverflow.Ellipsis, letterSpacing = letterSpacing, lineHeight = lineHeight, textDecoration = decoration,
    style = if (mono) MonoStyle else InterStyle,
)

private val InterStyle = TextStyle(fontFamily = Inter, fontFeatureSettings = "tnum")
private val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace)

enum class BtnVariant { Default, Theme, Secondary, Destructive, Outline, Ghost }

/**
 * Buttons: Theme is the brand gradient lit from above with a soft brand glow underneath;
 * Secondary/Outline are glass; Default keeps the web's neutral metal gradient.
 */
@Composable
fun LwButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: BtnVariant = BtnVariant.Default,
    enabled: Boolean = true,
    loading: Boolean = false,
    height: Dp = 48.dp,
    @DrawableRes icon: Int? = null,
    shape: Shape? = null,
    leading: (@Composable () -> Unit)? = null,
    textSize: TextUnit = 15.sp,
) {
    val brand = LocalBrand.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.97f else 1f, label = "press") // read in the layer: no recomposition per frame
    val s = shape ?: RoundedCornerShape(if (brand.radius == 0.dp) 0.dp else (brand.radius + 4.dp).coerceAtMost(height / 2))
    val active = enabled && !loading
    val fg = when (variant) { BtnVariant.Default -> Lw.Background; BtnVariant.Destructive -> Lw.DestructiveFg; else -> Lw.Foreground }
    val surface = when (variant) {
        BtnVariant.Theme -> Modifier
            .shadow(if (enabled) 18.dp else 0.dp, s, ambientColor = brand.t400, spotColor = brand.t400)
            .clip(s)
            .background(Brush.verticalGradient(listOf(brand.t400, brand.t300, brand.t200)), s)
            .drawBehind { drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.22f), 0.5f to Color.Transparent)) }
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), brand.t300.copy(alpha = 0.6f))), s)
        BtnVariant.Default -> Modifier.clip(s)
            .background(Brush.verticalGradient(listOf(Lw.Neutral100, Lw.Neutral400)), s)
            .border(1.dp, Color.White.copy(alpha = 0.5f), s)
        BtnVariant.Secondary -> Modifier.glass(s, if (pressed) GlassLevel.Strong else GlassLevel.Regular)
        BtnVariant.Outline -> Modifier.clip(s).border(1.dp, Glass.edge(GlassLevel.Strong), s)
        BtnVariant.Destructive -> Modifier.glass(s, GlassLevel.Regular, tint = Lw.Red.copy(alpha = 0.22f))
        BtnVariant.Ghost -> Modifier.clip(s)
    }
    Box(
        modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .then(surface)
            .clickable(interaction, null, enabled = active, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = fg, strokeWidth = 2.dp)
        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (leading != null) { leading(); Spacer(Modifier.width(10.dp)) }
            else if (icon != null) { LwIcon(icon, size = 18.dp, tint = fg); Spacer(Modifier.width(8.dp)) }
            Txt(text, size = textSize, weight = FontWeight.SemiBold, color = fg, maxLines = 1)
        }
    }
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
            Txt(title, Modifier.padding(start = 4.dp).weight(1f, fill = false), size = 28.sp, weight = FontWeight.SemiBold, letterSpacing = (-0.4).sp)
            titleAction?.let { Spacer(Modifier.width(8.dp)); it() } // beside the title (rename)
        }
    }
}

/** A glass panel grouping related rows; optional sentence-case caption above. */
@Composable
fun SettingsGroup(title: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) Txt(title, Modifier.padding(start = 6.dp, bottom = 8.dp), size = 13.sp, weight = FontWeight.Medium, color = Lw.MutedFg)
        Column(Modifier.fillMaxWidth().glass()) { content() }
    }
}

/** Between a group's rows; [inset] lines it up with the rows' text (60dp clears a [SettingsRow] icon). */
@Composable
fun GroupDivider(inset: Dp = 60.dp) = HorizontalDivider(Modifier.padding(start = inset), color = Color.White.copy(alpha = 0.06f))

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
) = SettingsRow(label, if (enabled) ({ onCheckedChange(!checked) }) else null, modifier, icon, value, subtitle = subtitle) {
    androidx.compose.material3.Switch(checked, onCheckedChange, switchModifier, enabled = enabled, colors = lwSwitchColors())
}

/** The app's switch colours: brand track when on. */
@Composable
fun lwSwitchColors() = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = io.lawallet.wallet.ui.theme.LocalBrand.current.t400, checkedThumbColor = Lw.Foreground, uncheckedTrackColor = Color.White.copy(alpha = 0.08f), uncheckedThumbColor = Lw.MutedFg, uncheckedBorderColor = Color.White.copy(alpha = 0.16f))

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
    labelColor: Color = Lw.Foreground,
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
            Box(Modifier.size(32.dp).glass(RoundedCornerShape(10.dp), GlassLevel.Strong), contentAlignment = Alignment.Center) {
                LwIcon(icon, size = 17.dp, tint = if (labelColor == Lw.Foreground) Lw.Foreground else labelColor)
            }
            Spacer(Modifier.width(14.dp))
        } else if (leading != null) { leading(); Spacer(Modifier.width(14.dp)) }
        if (subtitle == null) Txt(label, Modifier.weight(1f), size = 16.sp, weight = FontWeight.Medium, color = labelColor, maxLines = 1)
        else Column(Modifier.weight(1f)) {
            Txt(label, size = 16.sp, weight = FontWeight.Medium, color = labelColor, maxLines = 1)
            Txt(subtitle, size = 12.sp, color = Lw.MutedFg)
        }
        if (value != null) { Txt(value, Modifier.padding(start = 8.dp), size = 14.sp, color = Lw.MutedFg, maxLines = 1); Spacer(Modifier.width(6.dp)) }
        if (trailing != null) trailing()
        else if (onClick != null) LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.MutedFg)
    }
}

/** A muted key, its value right-aligned in what's left (or [content] there instead, e.g. a tappable recipient). */
@Composable
fun KeyValueRow(key: String, value: String, maxLines: Int = 2, content: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Txt(key, size = 14.sp, color = Lw.MutedFg)
        if (content != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { content() }
        else Txt(value, Modifier.weight(1f), size = 14.sp, align = TextAlign.End, maxLines = maxLines)
    }
}

/** A [KeyValueRow] value shown as [text] (e.g. shortened) that copies [copy] when tapped. */
@Composable
fun CopyValue(text: String, copy: String, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val copied = stringResource(R.string.common_copied)
    Row(modifier.clip(RoundedCornerShape(8.dp)).clickable { context.copyToClipboard(copy, copied) }, verticalAlignment = Alignment.CenterVertically) {
        Txt(text, size = 14.sp, align = TextAlign.End)
        Spacer(Modifier.width(6.dp))
        LwIcon(R.drawable.ic_copy, size = 14.dp, tint = Lw.MutedFg, contentDescription = stringResource(R.string.common_copy))
    }
}

/** A glass surface. */
@Composable
fun LwCard(modifier: Modifier = Modifier, radius: Dp = 20.dp, level: GlassLevel = GlassLevel.Regular, content: @Composable () -> Unit) {
    Box(modifier.glass(RoundedCornerShape(radius), level)) { content() }
}

/** Community image (logotype/isotype) from settings, falling back to the bundled LaWallet art. */
@Composable
fun BrandImage(url: String?, fallbackAsset: String, modifier: Modifier = Modifier, contentDescription: String? = null) {
    if (url == null && fallbackAsset == "isotype.svg") {
        androidx.compose.foundation.Image(painterResource(io.lawallet.wallet.R.drawable.ic_isotype), contentDescription, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
    } else AsyncImage(model = url ?: "file:///android_asset/brand/$fallbackAsset", contentDescription = contentDescription, modifier = modifier)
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
fun LoadingDots(modifier: Modifier = Modifier, dot: Dp = 10.dp, color: Color = Lw.Foreground) {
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
fun Spinner(size: Dp = 20.dp, color: Color = Lw.Foreground) = CircularProgressIndicator(Modifier.size(size), color = color, strokeWidth = 2.dp)

/** A list still loading: a spinner centred across the width ([modifier] adds padding, weight or full size). */
@Composable
fun LoadingBox(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() }

/** A list with nothing in it: its icon in a glass disc, a title and a muted line under it. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, body: String, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).glass(CircleShape), contentAlignment = Alignment.Center) { LwIcon(icon, size = 32.dp, tint = Lw.MutedFg) }
        Spacer(Modifier.height(16.dp))
        Txt(title, size = 18.sp, weight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        MutedText(body)
    }

/** A tappable nudge under Home's balance: [tint]ed glass, the icon on a tile of its own, one line, a chevron. */
@Composable
fun Callout(@DrawableRes icon: Int, text: String, tint: Color, onClick: () -> Unit, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp), tint = tint.copy(alpha = 0.10f))
        .clickable(onClick = onClick).padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.size(40.dp).glass(RoundedCornerShape(14.dp), GlassLevel.Thin, tint = tint.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
        LwIcon(icon, size = 18.dp, tint = tint)
    }
    Spacer(Modifier.width(12.dp))
    Txt(text, Modifier.weight(1f), size = 15.sp, weight = FontWeight.Medium)
    LwIcon(L.drawable.lucide_ic_chevron_right, size = 18.dp, tint = Lw.MutedFg)
}

@Composable
fun MutedText(text: String, modifier: Modifier = Modifier, align: TextAlign? = null, size: TextUnit = 14.sp) = Txt(text, modifier, size = size, color = Lw.MutedFg, align = align, lineHeight = (size.value * 1.45f).sp)

@Composable
fun ErrorText(text: String?, modifier: Modifier = Modifier) {
    if (!text.isNullOrBlank()) Txt(text, modifier, size = 13.sp, color = Lw.Red, align = TextAlign.Center)
}

fun Context.copyToClipboard(text: String, toast: String? = null) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LaWallet", text))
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
internal fun Pill(text: String, color: androidx.compose.ui.graphics.Color) =
    Txt(text, Modifier.glass(CircleShape, GlassLevel.Thin, tint = color.copy(alpha = 0.14f)).padding(horizontal = 9.dp, vertical = 3.dp), size = 11.sp, weight = FontWeight.SemiBold, color = color)

@Composable
internal fun SettingsPage(title: String, content: @Composable () -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(title, { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) { content() }
    }
}
