package com.guudam.chat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

enum class Tone(val label: String) { SYSTEM("Like the phone"), LIGHT("Light"), DARK("Dark"), BLACK("Black") }
enum class Bubble(val label: String) { PETAL("Petal"), ROUND("Round"), SOFT("Soft"), SQUARE("Square") }
enum class Wall(val label: String) { PLAIN("Plain"), KOLAM("Kolam"), WAVES("Waves"), STARS("Stars") }
enum class Face(val label: String, val family: FontFamily) {
    SANS("Sans", FontFamily.SansSerif), SERIF("Serif", FontFamily.Serif), MONO("Mono", FontFamily.Monospace)
}

/** Everything about the app's appearance that a person can change. */
@Immutable
data class Look(
    val tone: Tone = Tone.SYSTEM, val hue: Int = 85, val bubble: Bubble = Bubble.PETAL, val wall: Wall = Wall.KOLAM,
    val face: Face = Face.SANS, val size: Int = 16, val compact: Boolean = false,
) {
    fun encode() = listOf(tone.name, hue, bubble.name, wall.name, face.name, size, compact).joinToString(",")

    companion object {
        val sizes = 13..24
        fun decode(text: String?): Look = runCatching {
            val p = text!!.split(",")
            Look(Tone.valueOf(p[0]), p[1].toInt().mod(360), Bubble.valueOf(p[2]), Wall.valueOf(p[3]), Face.valueOf(p[4]), p[5].toInt().coerceIn(sizes), p[6].toBoolean())
        }.getOrDefault(Look())
    }
}

/** A colour by lightness, strength and hue, as the eye sees them (OKLCH). */
fun oklch(l: Double, c: Double, hue: Int): Color {
    val a = c * cos(Math.toRadians(hue.toDouble())); val b = c * sin(Math.toRadians(hue.toDouble()))
    val x = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
    val y = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
    val z = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
    fun out(v: Double) = (if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055).coerceIn(0.0, 1.0).toFloat()
    return Color(out(4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z), out(-1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z), out(-0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z))
}

/** All colours follow from one hue. The quiet ones lean the other way, as a garden does around a flower. */
@Immutable
class Palette(hue: Int, val dark: Boolean, black: Boolean) {
    private val quiet = (hue + 115) % 360
    val ground = if (black) Color.Black else if (dark) oklch(0.20, 0.025, quiet) else oklch(0.975, 0.008, quiet)
    val panel = if (dark) oklch(if (black) 0.18 else 0.25, 0.028, quiet) else oklch(0.94, 0.016, quiet)
    val raised = if (dark) oklch(if (black) 0.24 else 0.31, 0.03, quiet) else oklch(0.90, 0.022, quiet)
    val line = if (dark) oklch(0.40, 0.03, quiet) else oklch(0.82, 0.025, quiet)
    val text = if (dark) oklch(0.95, 0.01, quiet) else oklch(0.24, 0.03, quiet)
    val dim = if (dark) oklch(0.76, 0.025, quiet) else oklch(0.46, 0.035, quiet)
    val accent = if (dark) oklch(0.84, 0.14, hue) else oklch(0.50, 0.115, hue)
    val onAccent = if (dark) oklch(0.22, 0.04, hue) else Color.White
    val mine = if (dark) oklch(0.40, 0.075, hue) else oklch(0.88, 0.085, hue)
    val alarm = if (dark) oklch(0.78, 0.13, 25) else oklch(0.50, 0.17, 27)
}

val LocalLook = staticCompositionLocalOf { Look() }
val LocalPalette = staticCompositionLocalOf { Palette(85, dark = true, black = false) }
val palette @Composable get() = LocalPalette.current
val look @Composable get() = LocalLook.current

@Composable
fun isDark(tone: Tone) = when (tone) { Tone.SYSTEM -> isSystemInDarkTheme(); Tone.LIGHT -> false; else -> true }

@Composable
fun GuudamTheme(look: Look, hue: Int = look.hue, content: @Composable () -> Unit) {
    val dark = isDark(look.tone)
    val p = remember(look.tone, hue, dark) { Palette(hue, dark, look.tone == Tone.BLACK) }
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = p.onAccent, primaryContainer = p.mine, onPrimaryContainer = p.text,
        secondary = p.accent, onSecondary = p.onAccent, secondaryContainer = p.raised, onSecondaryContainer = p.text,
        background = p.ground, onBackground = p.text, surface = p.ground, onSurface = p.text,
        surfaceVariant = p.panel, onSurfaceVariant = p.dim, surfaceContainer = p.panel, surfaceContainerLow = p.panel,
        surfaceContainerHigh = p.panel, surfaceContainerHighest = p.raised, outline = p.dim, outlineVariant = p.line, error = p.alarm,
        onError = if (dark) Color.Black else Color.White,
    )
    val family = look.face.family
    fun style(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight)
    val type = Typography(
        headlineMedium = style(30, 36, FontWeight.SemiBold), headlineSmall = style(24, 30, FontWeight.SemiBold),
        titleLarge = style(21, 27, FontWeight.SemiBold), titleMedium = style(17, 23, FontWeight.Medium), titleSmall = style(14, 20, FontWeight.Medium),
        bodyLarge = style(16, 23), bodyMedium = style(15, 21), bodySmall = style(13, 18),
        labelLarge = style(15, 20, FontWeight.Medium), labelMedium = style(13, 17, FontWeight.Medium), labelSmall = style(12, 16),
    )
    CompositionLocalProvider(LocalLook provides look, LocalPalette provides p) { MaterialTheme(scheme, typography = type, content = content) }
}

/** The corner towards whoever wrote it is the sharp one, if `last` in a row of theirs. */
fun Bubble.shape(mine: Boolean, last: Boolean): Shape {
    val tip = if (last) 3.dp else null
    val r = when (this) { Bubble.PETAL -> 20.dp; Bubble.ROUND -> 22.dp; Bubble.SOFT -> 12.dp; Bubble.SQUARE -> 3.dp }
    if (this == Bubble.PETAL) return if (mine) RoundedCornerShape(r, 6.dp, tip ?: r, r) else RoundedCornerShape(6.dp, r, r, tip ?: r)
    if (this != Bubble.SOFT) return RoundedCornerShape(r)
    return if (mine) RoundedCornerShape(r, r, tip ?: r, r) else RoundedCornerShape(r, r, r, tip ?: r)
}
