package app.aether.core.designsystem.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sign

/**
 * Provides the active theme polarity (true = Dark mode, false = Light paper mode) so every
 * composable subtree — including lazy lists and retained screens — recomposes cleanly on toggle.
 */
val LocalDarkMode = compositionLocalOf { true }

/**
 * Black is the room; white is precious (and inverted when Light mode is chosen). Most type is
 * grey, and only what matters most is full ink. Artwork brings the only colour.
 */
object Ink {
    var dark by mutableStateOf(true)

    private val DarkBlack = Color(0xFF000000)
    private val LightBlack = Color(0xFFF6F6F7)

    private val DarkWhite = Color(0xFFFFFFFF)
    private val LightWhite = Color(0xFF111113)

    private val DarkGrey = Color(0xFF9A9A9A)
    private val LightGrey = Color(0xFF55555E)

    private val DarkDim = Color(0xFF828282)
    private val LightDim = Color(0xFF72727B)

    private val DarkFaint = Color(0xFF3A3A3A)
    private val LightFaint = Color(0xFFD6D6DE)

    private val DarkCharcoal = Color(0xFF0D0D0D)
    private val LightCharcoal = Color(0xFFFFFFFF)

    private val DarkCoal = Color(0xFF161616)
    private val LightCoal = Color(0xFFEAEAEE)

    private val DarkHairline = Color(0x1AFFFFFF)
    private val LightHairline = Color(0x18000000)

    private val DarkEdge = Color(0x33FFFFFF)
    private val LightEdge = Color(0x28000000)

    private val DarkGlassTint = Color(0x52000000)
    private val LightGlassTint = Color(0x8CFFFFFF)

    val Black: Color get() = if (dark) DarkBlack else LightBlack
    val White: Color get() = if (dark) DarkWhite else LightWhite

    /** Secondary type: artists, details. */
    val Grey: Color get() = if (dark) DarkGrey else LightGrey

    /** Tertiary type: timestamps, counts, straplines. */
    val Dim: Color get() = if (dark) DarkDim else LightDim

    /** Faint: placeholders, disabled. */
    val Faint: Color get() = if (dark) DarkFaint else LightFaint

    /** Raised surfaces: a sheet, a skeleton. */
    val Charcoal: Color get() = if (dark) DarkCharcoal else LightCharcoal
    val Coal: Color get() = if (dark) DarkCoal else LightCoal

    /** Hairlines and edges. */
    val Hairline: Color get() = if (dark) DarkHairline else LightHairline
    val Edge: Color get() = if (dark) DarkEdge else LightEdge

    /** Glass tint over what it floats on. */
    val GlassTint: Color get() = if (dark) DarkGlassTint else LightGlassTint

    /** The one colour Tunify owns: the red of the dial's hand, and nothing else. */
    val Signal = Color(0xFFFF3B30)
}

/** Spacing on a 4 dp grid. */
object Space {
    val xxs = 4.dp
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
    val xxxl = 72.dp

    /** The one distance between the screen's edge and anything on it. Everywhere. */
    val edge = 20.dp
    val gutter = edge
}

/** Motion: slow in, gentle out; springs that settle without a bounce you'd notice. */
object Motion {
    val Editorial = CubicBezierEasing(0.22f, 0.61f, 0.36f, 1f)
    val Glide = CubicBezierEasing(0.33f, 0f, 0.1f, 1f)
    val Sink = CubicBezierEasing(0.55f, 0f, 0.75f, 0.35f)

    const val Short = 220
    const val Medium = 420
    const val Long = 760

    /** Glass under a finger: soft, quick to answer, settles in under half a second. */
    fun <T> liquid() = spring<T>(dampingRatio = 0.62f, stiffness = 420f)
    fun <T> settle() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

    /*
     * Fluid motion as Apple describes it ("Designing Fluid Interfaces", WWDC18). A spring is named by
     * its response (the seconds one undamped swing would take) and its damping (the fraction of
     * critical: 1 settles without a bounce, less overshoots). Compose's spring is the same
     * closed-form oscillator, so this only converts: stiffness = (2 pi / response)^2, mass 1. It
     * keeps its velocity when interrupted, and runs the same at 60, 90 and 120 Hz.
     */
    fun <T> fluid(response: Float, damping: Float, threshold: T? = null) =
        spring(dampingRatio = damping, stiffness = (2f * PI.toFloat() / response).let { it * it }, visibilityThreshold = threshold)

    /** Quick, with a cushion: a selection landing, a key coming back. */
    fun <T> snappy(threshold: T? = null) = fluid(0.38f, 0.82f, threshold)

    /** The default: pages, sheets, anything that travels. No bounce. */
    fun <T> fluid(threshold: T? = null) = fluid(0.5f, 1f, threshold)

    /** Alive: the Dynamic Island's give. */
    fun <T> bouncy(threshold: T? = null) = fluid(0.52f, 0.72f, threshold)

    /**
     * Where a flick would carry something if it were let go and slowed as iOS slows a scroll: from
     * [position], at [velocity] (per second), losing [rate] of its speed each millisecond. The
     * resting place nearest to this is where it should land.
     */
    fun project(position: Float, velocity: Float, rate: Float = 0.99f): Float = position + velocity / 1000f * rate / (1f - rate)

    /**
     * Resistance past an edge, as iOS gives it: the further past, the less each extra pixel moves it
     * ([overshoot] dragged past, along a [dimension], with Apple's coefficient [c]).
     */
    fun rubberBand(overshoot: Float, dimension: Float, c: Float = 0.55f): Float {
        val x = abs(overshoot)
        return sign(overshoot) * (x * dimension * c) / (dimension + c * x)
    }
}
