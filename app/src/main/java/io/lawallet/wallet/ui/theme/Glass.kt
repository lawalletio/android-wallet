package io.lawallet.wallet.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

/*
 * The brand's surfaces. A [card] is the opaque container; [glass] is for controls, tiles and inner panels that let the
 * page's light through; [litFill] is the primary fill (the tone lit from above); [frosted] floats over moving content.
 * Nothing has a coloured glow, and only floating things (bar, toast, dialog) cast a shadow.
 */

enum class GlassLevel { Thin, Regular, Strong }

private fun white(alpha: Float) = Color.White.copy(alpha = alpha)

/** Translucent white over the page's light; the edge is brighter on top, like a lit bevel. */
object Glass {
    // Precomputed: glass() runs on every panel in every recomposition.
    private val fills = arrayOf(white(0.04f), white(0.06f), white(0.12f))
    private val edges = arrayOf(
        Brush.verticalGradient(listOf(white(0.10f), white(0.05f))),
        Brush.verticalGradient(listOf(white(0.16f), white(0.08f))),
        Brush.verticalGradient(listOf(white(0.24f), white(0.08f))),
    )
    fun fill(level: GlassLevel) = fills[level.ordinal]
    fun edge(level: GlassLevel) = edges[level.ordinal]
    /** Opaque surface for menus and sheets, which sit in their own window (no backdrop to show through). */
    val Dialog = Color(0xFF161617)
}

/** In-flow glass: a translucent fill and a lit edge. No blur (the light behind is already soft). */
fun Modifier.glass(shape: Shape = LwShape.Panel, level: GlassLevel = GlassLevel.Regular, tint: Color? = null): Modifier =
    clip(shape)
        .background(Glass.fill(level), shape)
        .then(if (tint != null) Modifier.background(tint, shape) else Modifier)
        .border(1.dp, Glass.edge(level), shape)

/** A CSS `linear-gradient(135deg, …)`: a true diagonal through the centre, whatever the box's proportions. */
private fun css135(size: Size, vararg stops: Pair<Float, Color>): Brush {
    val d = (size.width + size.height) / 4f
    return Brush.linearGradient(*stops, start = Offset(size.width / 2 - d, size.height / 2 - d), end = Offset(size.width / 2 + d, size.height / 2 + d))
}

private val CardRim = Brush.linearGradient(0f to white(0.19f), 0.3f to white(0.09f), 1f to white(0.09f))
private val DialogRim = Brush.verticalGradient(listOf(white(0.18f), white(0.08f)))

/** The brand's card: a dark gradient lit from its top-left corner, with a soft rim. */
fun Modifier.card(shape: Shape = LwShape.Card): Modifier =
    clip(shape).drawWithCache {
        val fill = css135(size, 0f to Color(0xFF222224), 0.38f to Color(0xFF141415), 1f to Color(0xFF070707))
        onDrawBehind { drawRect(fill) }
    }.border(1.dp, CardRim, shape)

/** A dialog's surface: the card, a step lighter (it floats). */
fun Modifier.dialogSurface(shape: Shape = LwShape.Card): Modifier =
    clip(shape).drawWithCache {
        val fill = css135(size, 0f to Color(0xFF262628), 0.45f to Color(0xFF141415), 1f to Color(0xFF070707))
        onDrawBehind { drawRect(fill) }
    }.border(1.dp, DialogRim, shape)

private val TopLight = Brush.verticalGradient(0f to white(0.28f), 0.5f to Color.Transparent)
private val LitRim = Brush.verticalGradient(0f to white(0.45f), 0.4f to white(0.14f), 1f to white(0.10f))

/**
 * The primary fill: [color] lit from above (14% lighter on top, 38% darker at the bottom, a white light over the
 * upper half) inside a light rim. [color] is read at draw time, so a tone that follows a swipe repaints without
 * recomposing; [dim] (0..1) darkens it, for a press.
 */
fun Modifier.litFill(shape: Shape = LwShape.Pill, rim: Dp = 1.dp, dim: () -> Float = { 0f }, color: () -> Color): Modifier =
    clip(shape).drawWithCache {
        var last = Color.Unspecified
        var fill: Brush? = null
        onDrawBehind {
            val c = color()
            if (c != last) {
                last = c
                fill = Brush.verticalGradient(0f to lerp(c, Color.White, 0.14f), 0.5f to c, 1f to lerp(c, Color.Black, 0.38f))
            }
            fill?.let { drawRect(it) }
            drawRect(TopLight)
            val d = dim()
            if (d > 0f) drawRect(Color.Black, alpha = d)
        }
    }.border(rim, LitRim, shape)

private val FrostedStyle = HazeStyle(
    backgroundColor = Lw.Night,
    tint = HazeTint(Color(0xFF1E1E1E).copy(alpha = 0.72f)),
    blurRadius = 26.dp,
    noiseFactor = 0.07f,
    fallbackTint = HazeTint(Color(0xFF1A1A1A)),
)

/**
 * Whether this phone gets live backdrop blur (tab bar, notices, Home's address panel, the scanner). Each blur source
 * re-records its whole screen into a layer and each panel blurs it every frame: Sentry had 55–76% slow frames on Home
 * (20–60% on every other screen) on moto g52 / Redmi Note 14 class GPUs, 2–7% on flagships. Only phones that declare a
 * media performance class (S or later) get it; the rest get [frosted]'s dense tint, which reads the same at a glance.
 */
val LiveBlur = android.os.Build.VERSION.SDK_INT >= 31 && android.os.Build.VERSION.MEDIA_PERFORMANCE_CLASS >= android.os.Build.VERSION_CODES.S

/** Haze source for overlays that float over scrolling content (tab bar, notices); null without [LiveBlur]. */
val LocalHaze = staticCompositionLocalOf<HazeState?> { null }

/** A floating panel's glass: a heavier blur under a denser tint, so what's behind melts into colour, not detail. */
val PanelStyle = HazeStyle(
    backgroundColor = Lw.Night,
    tint = HazeTint(Color(0xFF161616).copy(alpha = 0.78f)),
    blurRadius = 48.dp,
    noiseFactor = 0.1f,
    fallbackTint = HazeTint(Color(0xFF1A1A1A)),
)

/** Real backdrop-blur glass for floating overlays; an opaque fill where blur is unavailable, so nothing behind shows through as detail. */
fun Modifier.frosted(state: HazeState?, shape: Shape, style: HazeStyle = FrostedStyle): Modifier =
    clip(shape)
        .then(
            if (state != null) Modifier.hazeEffect(state, style) { inputScale = HazeInputScale.Fixed(0.4f) } else Modifier.background(Color(0xFF1A1A1A)),
        )
        .border(1.dp, Glass.edge(GlassLevel.Thin), shape)

/** The tones a route can take, in the order [BackdropState] keeps their weights. */
private val BackdropTones = arrayOf(Tone.Bitcoin, Tone.Lightning, Tone.Tether, Tone.Bank)

/** A backdrop that only ever shows [tone]. */
fun only(tone: Tone): (Tone) -> Float = { if (it === tone) 1f else 0f }

/**
 * Which tones light the backdrop, and how much: the current route's, cross-fading from the last one's. A route gives
 * either one tone ([only]) or a weight per tone that it reads from a pager, so the light follows the swipe.
 */
@Stable
class BackdropState(initial: (Tone) -> Float = only(Tone.Lightning)) {
    private var from = FloatArray(BackdropTones.size)
    private var to by mutableStateOf(initial)
    private val fade = Animatable(1f)

    /** [tone]'s share of the light right now. Read at draw time. */
    fun weight(tone: Tone): Float {
        val p = fade.value
        val now = to(tone)
        return if (p >= 1f) now else from[BackdropTones.indexOf(tone)] * (1f - p) + now * p
    }

    suspend fun show(next: (Tone) -> Float) {
        val now = FloatArray(BackdropTones.size) { weight(BackdropTones[it]) }
        fade.snapTo(0f) // can wait for the fade it replaces; the old picture stays until it returns
        from = now; to = next // with the snap, before the next frame: no frame sees half of the change
        fade.animateTo(1f, tween(Motion.Base))
    }
}

/**
 * The page's light over Night: a dome of its tone above the balance and a lighter pool low on one side. The tone
 * arrives as light, never as a filled background.
 *
 * Each tone is rendered once per size into a quarter-resolution bitmap and blitted (bilinear) with its [weight]:
 * two full-screen radial gradients are smooth enough that the downscale is invisible, and a blit is far cheaper than
 * re-shading every pixel on each frame (fill-rate bound on low-end GPUs). [weight] is read at draw time.
 */
@Composable
fun ToneBackdrop(modifier: Modifier = Modifier, weight: (Tone) -> Float) {
    Spacer(
        modifier.fillMaxSize().drawWithCache {
            val layers = arrayOfNulls<ImageBitmap>(BackdropTones.size)
            val w = (size.width * 0.25f).toInt().coerceAtLeast(1)
            val h = (size.height * 0.25f).toInt().coerceAtLeast(1)
            val dst = IntSize(size.width.toInt(), size.height.toInt())
            onDrawBehind {
                BackdropTones.forEachIndexed { i, tone ->
                    val a = weight(tone)
                    if (a > 0.004f) {
                        val layer = layers[i] ?: ImageBitmap(w, h).also { bmp ->
                            CanvasDrawScope().draw(this, layoutDirection, Canvas(bmp), Size(w.toFloat(), h.toFloat())) { light(tone) }
                            layers[i] = bmp
                        }
                        drawImage(layer, dstSize = dst, alpha = a.coerceAtMost(1f), filterQuality = FilterQuality.Low)
                    }
                }
            }
        },
    )
}

private fun DrawScope.light(tone: Tone) {
    fun glow(c: Color, a: Float, x: Float, y: Float, r: Float) =
        drawRect(Brush.radialGradient(0f to c.copy(alpha = a), 0.55f to c.copy(alpha = a * 0.35f), 1f to Color.Transparent, center = Offset(x, y), radius = r))
    val w = size.width
    glow(tone.base, tone.dome, w * 0.5f, size.height * 0.2f, w * 1.05f)
    glow(tone.pool, tone.poolAlpha, if (tone.poolOnRight) w else 0f, size.height * 0.66f, w * 0.85f)
}
