package io.lawallet.wallet.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.R

/*
 * The LaWallet brand (DESIGN.md at the repo root, from github.com/lawalletio/branding) as Compose tokens. Dark only:
 * everything sits on Night, and a screen's colour comes from its [Tone], never from here.
 */

/** Neutral colours and states. Text never goes under [Text3]; state colours always come with an icon, sign or word. */
object Lw {
    val Night = Color(0xFF0A0A0A)
    val Text = Color.White
    /** Sentences. */
    val Text2 = Color(0x99FFFFFF)
    /** Captions: the floor. */
    val Text3 = Color(0x80FFFFFF)
    val Neutral900 = Color(0xFF171717)
    val Neutral800 = Color(0xFF262626)
    val Neutral700 = Color(0xFF404040)
    val Neutral400 = Color(0xFFA3A3A3)
    val Neutral100 = Color(0xFFF5F5F5)
    /** Money in, valid. */
    val Success = Color(0xFF4ADE80)
    /** Error text and icons. */
    val Danger = Color(0xFFF87171)
    /** Destructive fills only. */
    val DangerStrong = Color(0xFFEF4444)
    val Warning = Color(0xFFFBBF24)
    /** A control's 1dp edge; cards use the softer [RimSoft]. */
    val Rim = Color(0x24FFFFFF)
    val RimSoft = Color(0x17FFFFFF)
    /** A remote wallet's own colour (its mark and tile), never a page's light. */
    val NwcPurple = Color(0xFF937AFF)
    val LncurlGreen = Color(0xFF9BE88A)
}

/**
 * A page's colour: one per screen, chosen by its subject. [base] fills, [light] is for text, icons and focus lines,
 * [dark] for pressed and deep fills. The rest is how it lights [ToneBackdrop]: a dome above, a pool low on one side.
 */
@Immutable
class Tone(
    val base: Color,
    val light: Color,
    val dark: Color = lerp(base, Color.Black, 0.3f),
    internal val pool: Color = light,
    internal val dome: Float = 0.32f,
    internal val poolAlpha: Float = 0.12f,
    internal val poolOnRight: Boolean = true,
) {
    companion object {
        /** The default: Lightning, and anything about LaWallet itself. */
        val Lightning = Tone(Color(0xFF4C8DFF), Color(0xFF82AFFF), Color(0xFF3660AC), Color(0xFF38BDF8))
        val Bitcoin = Tone(Color(0xFFF7931A), Color(0xFFFFB547), Color(0xFFA66415), Color(0xFFFFB547), 0.34f, 0.14f, poolOnRight = false)
        val Tether = Tone(Color(0xFF009393), Color(0xFF4CB3B3), Color(0xFF036464), Color(0xFF50AF95), 0.42f, 0.14f)
        /** Banks and pesos: a topic, not a network (the brand gives it no dark step, so it is derived). */
        val Bank = Tone(Color(0xFF94A3B8), Color(0xFFCBD5E1), dome = 0.22f, poolAlpha = 0.06f)
        // Test networks, not brand tones: a test wallet must never read as real bitcoin.
        val Signet = Tone(Color(0xFFA78BFA), Color(0xFFC4B5FD))
        val Shrincs = Tone(Color(0xFF2DD4BF), Color(0xFF5EEAD4))
    }
}

/** The tone of the screen (or page, or dialog) being composed. AppNav sets it per route. */
val LocalTone = staticCompositionLocalOf { Tone.Lightning }

/** The community's name and images from `GET /api/settings`. Its colours no longer style the app: tones do. */
@Immutable
data class Brand(val name: String? = null, val logotype: String? = null, val isotype: String? = null)

val LocalBrand = staticCompositionLocalOf { Brand() }

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(font: Int, vararg weights: Int) =
    FontFamily(weights.map { Font(font, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

val Geist = variable(R.font.geist, 400, 500, 600, 700, 800)
/** Labels and data (addresses, hashes, keys). */
val GeistMono = variable(R.font.geist_mono, 400, 500, 700)

/** The styles with a look of their own; everything else is [Geist] at a size and weight. Numbers are tabular. */
object LwType {
    val Body = TextStyle(fontFamily = Geist, fontFeatureSettings = "tnum")
    /** One big line. */
    val Display = Body.copy(fontSize = 48.sp, lineHeight = 45.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.04).em)
    /** A screen's title. A title made of sentences ends in a full stop. */
    val Headline = Body.copy(fontSize = 28.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.03).em)
    /** A card's, sheet's or result's title. */
    val Title = Body.copy(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    /** The biggest thing on a screen. */
    val Balance = Body.copy(fontSize = 56.sp, lineHeight = 59.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.03).em)
    val Mono = TextStyle(fontFamily = GeistMono)
    /** Uppercase eyebrows: see `MonoLabel`. */
    val Label = Mono.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.14.em)
}

/** The radius scale. Buttons and chips are [Pill]s. */
object LwShape {
    /** Menu items, small tiles. */
    val Small = RoundedCornerShape(10.dp)
    val Tile = RoundedCornerShape(14.dp)
    /** Fields, alerts, toasts. */
    val Control = RoundedCornerShape(16.dp)
    /** Wallet cards, inner panels. */
    val Panel = RoundedCornerShape(24.dp)
    /** Cards and dialogs. */
    val Card = RoundedCornerShape(28.dp)
    /** The open edge of a bottom sheet. */
    val Sheet = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    val Pill = CircleShape
}

/** Durations (ms), curves and springs. Only opacity and transform animate; distances are short. */
object Motion {
    const val Press = 80
    /** Focus and colour changes on controls. */
    const val Control = 140
    /** Enter fades, toggles, closing overlays. */
    const val Fast = 200
    /** Screens, tone changes, sheets. */
    const val Base = 300
    /** Home's intro, staggered lists. */
    const val Slow = 600
    val Ui = CubicBezierEasing(0.2f, 0.7f, 0.3f, 1f)
    /** Overlays and toasts arriving: a small overshoot. */
    val Pop = CubicBezierEasing(0.3f, 1.3f, 0.5f, 1f)
    val Out = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)
    val In = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    /** A to B on screen, loops. */
    val InOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
    /** Things under the finger: toggles, sheets, the swipe knob. */
    fun <T> touch() = spring<T>(dampingRatio = 0.84f, stiffness = 370f)
    /** Dialogs, from scale 0.86. */
    fun <T> pop() = spring<T>(dampingRatio = 0.72f, stiffness = 520f)
}

@Composable
fun LaWalletTheme(brand: Brand = Brand(), content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = Tone.Lightning.base,
        onPrimary = Lw.Text,
        background = Lw.Night,
        onBackground = Lw.Text,
        surface = Lw.Night,
        onSurface = Lw.Text,
        surfaceVariant = Lw.Neutral900,
        onSurfaceVariant = Lw.Text2,
        surfaceContainer = Lw.Neutral900,
        surfaceContainerHigh = Lw.Neutral800,
        surfaceContainerHighest = Lw.Neutral800,
        outline = Lw.Rim,
        outlineVariant = Lw.RimSoft,
        error = Lw.Danger,
        secondaryContainer = Lw.Neutral800,
        onSecondaryContainer = Lw.Text,
    )
    val base = TextStyle(fontFamily = Geist, color = Lw.Text)
    val typography = MaterialTheme.typography.let { t ->
        t.copy(
            bodyLarge = t.bodyLarge.merge(base), bodyMedium = t.bodyMedium.merge(base), bodySmall = t.bodySmall.merge(base),
            titleLarge = t.titleLarge.merge(base), titleMedium = t.titleMedium.merge(base), titleSmall = t.titleSmall.merge(base),
            labelLarge = t.labelLarge.merge(base), labelMedium = t.labelMedium.merge(base), labelSmall = t.labelSmall.merge(base),
            headlineLarge = t.headlineLarge.merge(base), headlineMedium = t.headlineMedium.merge(base), headlineSmall = t.headlineSmall.merge(base),
            displayLarge = t.displayLarge.merge(base), displayMedium = t.displayMedium.merge(base), displaySmall = t.displaySmall.merge(base),
        )
    }
    CompositionLocalProvider(LocalBrand provides brand) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
