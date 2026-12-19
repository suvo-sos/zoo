package com.zoo.island

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The island's spring engine, carried over from Zoo Claw (ported
 * from the HTML rAF loop). Width and height share ONE spring spec
 * per direction (different specs read as the pill "snaking" open):
 * opening ω 11.5 ζ 1.0, closing ω 12.5 ζ 1.0 — critically damped,
 * no overshoot. Position and velocity carry over when a target
 * flips mid-flight, so a reversal never restarts an easing curve.
 *
 * A third spring — the page spring — moves between the expanded
 * pages arranged horizontally (Gateway | Chat | History, Chat
 * centered; spring coordinate -1/0/+1), blending their heights so
 * retraction from any page goes straight to the pill.
 *
 * Integration is in fixed 1/240s substeps, capped at 1/30s per
 * frame, so motion is identical at 60Hz and 120Hz and never goes
 * unstable after a dropped frame.
 */
private class Spring {
    var x = 0f
    var v = 0f
}

private data class SpringSpec(val omega: Float, val zeta: Float)

private val OPEN_W = SpringSpec(11.5f, 1.0f)
private val OPEN_H = SpringSpec(11.5f, 1.0f)
private val CLOSE_W = SpringSpec(12.5f, 1.0f)
private val CLOSE_H = SpringSpec(12.5f, 1.0f)
private val OPEN_V = SpringSpec(13f, 1.0f)
private val CLOSE_V = SpringSpec(12.5f, 1.0f)

private fun integrate(s: Spring, target: Float, h: Float, spec: SpringSpec) {
    s.v += (-spec.omega * spec.omega * (s.x - target) - 2f * spec.zeta * spec.omega * s.v) * h
    s.x += s.v * h
}

private fun clamp01(n: Float) = if (n < 0f) 0f else if (n > 1f) 1f else n

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

/**
 * Every animated value the island draws is a pure function of the
 * springs, computed once per frame, so shape and content can
 * never drift apart.
 */
@Stable
class IslandMotion {
    /** Pill width in dp. */
    var width by mutableFloatStateOf(190f)
    /** Pill height in dp. */
    var height by mutableFloatStateOf(32f)
    /** Corner radius in dp, following the height spring. */
    var radius by mutableFloatStateOf(16f)

    /** Compact face: fades out over the first 12% of travel. */
    var compactAlpha by mutableFloatStateOf(1f)
    var compactScale by mutableFloatStateOf(1f)

    /** Chat page (page 0) blooms in between 14% and 44% of travel. */
    var faceAlpha by mutableFloatStateOf(0f)
    var faceScale by mutableFloatStateOf(1f)
    var faceShift by mutableFloatStateOf(0f)

    /** History page (page 1) rises in behind the page spring. */
    var historyAlpha by mutableFloatStateOf(0f)
    var historyScale by mutableFloatStateOf(0.96f)
    var historyShift by mutableFloatStateOf(10f)

    /** Gateway page (page 2) rises in behind the page spring. */
    var gatewayAlpha by mutableFloatStateOf(0f)
    var gatewayScale by mutableFloatStateOf(0.96f)
    var gatewayShift by mutableFloatStateOf(10f)

    /** Page dots on the Chat/History/Gateway pages only. */
    var dotsAlpha by mutableFloatStateOf(0f)
    var dotNearChat by mutableFloatStateOf(1f)
    var dotNearHistory by mutableFloatStateOf(0f)
    var dotNearGateway by mutableFloatStateOf(0f)
}

@Composable
fun rememberIslandMotion(
    target: Float,
    pageTarget: Float,
    expandedWidthDp: Float,
    compactWidthDp: Float = 190f,
    compactHeightDp: Float = 32f,
    expandedHeightDp: Float = 208f,
    historyHeightDp: Float = 340f,
    gatewayHeightDp: Float = 340f,
    compactRadiusDp: Float = 16f,
    expandedRadiusDp: Float = 32f,
    reducedMotion: Boolean = false,
    onSettledClosed: () -> Unit = {},
): IslandMotion {
    val motion = remember { IslandMotion() }
    val sw = remember { Spring() }
    val sh = remember { Spring() }
    val sc = remember { Spring() }

    // Geometry sizes are effect keys too: without them, a size
    // change made while the springs are settled (effect loop has
    // broken out) never re-renders, so Width/Height/Overall/Radius
    // adjustments would appear to do nothing until the next expand.
    // Springs are remembered outside the effect, so restarting
    // the loop keeps their positions/velocities intact.
    LaunchedEffect(
        target, pageTarget, reducedMotion,
        expandedWidthDp, compactWidthDp, compactHeightDp, expandedHeightDp,
        historyHeightDp, gatewayHeightDp, compactRadiusDp, expandedRadiusDp,
    ) {
        var lastTime = 0L
        while (true) {
            if (reducedMotion) {
                sw.x = target; sw.v = 0f
                sh.x = target; sh.v = 0f
                sc.x = if (target == 0f) 0f else pageTarget; sc.v = 0f
                render(
                    motion, sw, sh, sc,
                    compactWidthDp, compactHeightDp, expandedWidthDp,
                    expandedHeightDp, historyHeightDp, gatewayHeightDp,
                    compactRadiusDp, expandedRadiusDp,
                )
                if (target == 0f) onSettledClosed()
                break
            }
            val now = withFrameNanos { it }
            val dt = if (lastTime == 0L) {
                1f / 120f
            } else {
                ((now - lastTime) / 1_000_000_000f).coerceAtMost(1f / 30f)
            }
            lastTime = now

            val specs = if (target == 1f) {
                Pair(OPEN_W, OPEN_H)
            } else {
                Pair(CLOSE_W, CLOSE_H)
            }
            val pageSpec = if (pageTarget != 0f) OPEN_V else CLOSE_V

            val steps = ceil(dt / (1f / 240f)).toInt().coerceAtLeast(1)
            val h = dt / steps
            repeat(steps) {
                integrate(sw, target, h, specs.first)
                integrate(sh, target, h, specs.second)
                integrate(sc, pageTarget, h, pageSpec)
            }
            // Hard clamp: the size springs only ever target 0/1, so
            // pin them to that range — no integration overshoot can
            // reach the render or clip against the tight overlay
            // window while opening.
            if (sw.x < 0f) { sw.x = 0f; if (sw.v < 0f) sw.v = 0f }
            if (sw.x > 1f) { sw.x = 1f; if (sw.v > 0f) sw.v = 0f }
            if (sh.x < 0f) { sh.x = 0f; if (sh.v < 0f) sh.v = 0f }
            if (sh.x > 1f) { sh.x = 1f; if (sh.v > 0f) sh.v = 0f }

            render(
                motion, sw, sh, sc,
                compactWidthDp, compactHeightDp, expandedWidthDp,
                expandedHeightDp, historyHeightDp, gatewayHeightDp,
                compactRadiusDp, expandedRadiusDp,
            )

            val settled =
                abs(sw.x - target) < 0.001f && abs(sw.v) < 0.01f &&
                    abs(sh.x - target) < 0.001f && abs(sh.v) < 0.01f &&
                    abs(sc.x - pageTarget) < 0.001f && abs(sc.v) < 0.01f

            if (settled) {
                sw.x = target; sw.v = 0f
                sh.x = target; sh.v = 0f
                // Retracting from any page resets the page spring
                // while invisible, so the next open starts on Chat.
                sc.x = if (target == 0f) 0f else pageTarget
                sc.v = 0f
                render(
                    motion, sw, sh, sc,
                    compactWidthDp, compactHeightDp, expandedWidthDp,
                    expandedHeightDp, historyHeightDp, gatewayHeightDp,
                    compactRadiusDp, expandedRadiusDp,
                )
                // The overlay window shrinks at this exact moment
                // (see ZooIsland.onClosedSettled) instead of on a
                // timer — a late discrete relayout read as a shake
                // once per close.
                if (target == 0f) onSettledClosed()
                break
            }
        }
    }

    return motion
}

private fun render(
    motion: IslandMotion,
    sw: Spring,
    sh: Spring,
    sc: Spring,
    compactWidthDp: Float,
    compactHeightDp: Float,
    expandedWidthDp: Float,
    expandedHeightDp: Float,
    historyHeightDp: Float,
    gatewayHeightDp: Float,
    compactRadiusDp: Float,
    expandedRadiusDp: Float,
) {
    val xh = sh.x
    val xc = sc.x

    // Never dip below compact size on spring undershoot, and never
    // exceed the tallest page: the overlay window is tight around
    // the target size, so any overshoot clipped the pill.
    motion.width = lerp(compactWidthDp, expandedWidthDp, sw.x)
        .coerceIn(compactWidthDp, maxOf(compactWidthDp, expandedWidthDp))
    val chatH = lerp(compactHeightDp, expandedHeightDp, xh)
    val historyH = lerp(compactHeightDp, historyHeightDp, xh)
    val gatewayH = lerp(compactHeightDp, gatewayHeightDp, xh)
    // Horizontal pager layout (owner): Gateway | Chat | History,
    // Chat in the center. The page spring coordinate s is the
    // centered page: Gateway -1, Chat 0, History +1. Heights blend
    // from Chat toward whichever neighbour is showing, so
    // retraction from any page goes straight to the pill.
    val s = xc
    val blendedHeight = if (s >= 0f) {
        lerp(chatH, historyH, clamp01(s))
    } else {
        lerp(chatH, gatewayH, clamp01(-s))
    }
    val tallestPageDp = maxOf(expandedHeightDp, maxOf(historyHeightDp, gatewayHeightDp))
    motion.height = blendedHeight
        .coerceIn(compactHeightDp, maxOf(compactHeightDp, tallestPageDp))
    motion.radius = lerp(compactRadiusDp, expandedRadiusDp, xh)

    val compactO = clamp01(1f - xh / 0.12f)
    motion.compactAlpha = compactO
    // Position-locked morph (owner request from Zoo): no scale
    // pulse on the compact or Chat face — only size springs, the
    // page spring, and alpha crossfades animate.
    motion.compactScale = 1f

    val faceP = clamp01((xh - 0.14f) / 0.3f)

    // Horizontal sliding pages: each face sits at its base slot
    // (Gateway -1, Chat 0, History +1) shifted by (base - s) *
    // island width, so neighbouring pages slide in from the sides
    // while Chat stays centered at rest. A face fades out only
    // once a full page-width away (fully off-island, clipped).
    fun pageAlpha(base: Float): Float =
        faceP * clamp01((1f - abs(base - s)) * 1.6f)

    motion.faceAlpha = pageAlpha(0f)
    motion.faceScale = 1f
    motion.faceShift = (0f - s) * expandedWidthDp

    motion.historyAlpha = pageAlpha(1f)
    motion.historyScale = 1f
    motion.historyShift = (1f - s) * expandedWidthDp

    motion.gatewayAlpha = pageAlpha(-1f)
    motion.gatewayScale = 1f
    motion.gatewayShift = (-1f - s) * expandedWidthDp

    motion.dotsAlpha = faceP
    motion.dotNearChat = clamp01(1f - abs(s - 0f))
    motion.dotNearHistory = clamp01(1f - abs(s - 1f))
    motion.dotNearGateway = clamp01(1f - abs(s - (-1f)))
}
