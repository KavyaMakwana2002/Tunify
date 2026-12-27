package app.aether.ui.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aether.core.designsystem.component.drawLightCross
import app.aether.core.designsystem.glass.LocalReduceMotion
import app.aether.core.designsystem.theme.FluidPoint
import app.aether.core.designsystem.theme.FluidSpring
import app.aether.core.designsystem.theme.FluidValue
import app.aether.core.designsystem.theme.Serif
import app.aether.core.lyrics.LyricsLine
import app.aether.core.lyrics.WordTiming
import app.aether.ui.lyrics.line.LyricClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/*
 * Constellations (merged with word-by-word Zoom): each line forms a constellation on a deep night
 * sky. As each word is sung its star (Tunify's cross of light) blooms below it while the word zooms
 * forward cleanly and the 3D camera pans, zooms, and tilts toward it; an animated hairline draws
 * itself from the last star to the new one, and completed words smoothly zoom back out beside
 * their settled stars. Driven by LyricClock and high-damping FluidSprings without bounce or jerk.
 */

private class ZoomEntry(
    val line: LyricsLine,
    val units: List<WordTiming.Unit>,
    val start: Long,
    val end: Long,
    val seqOffset: Int,
)

private class ZoomWord(
    val layout: TextLayoutResult,
    val reading: TextLayoutResult?,
    val center: Offset,
    val starCenter: Offset,
    val start: Long,
    val over: Long,
    val maxScale: Float,
    val tiltX: Float,
    val tiltY: Float,
    val roll: Float,
)

private class ZoomFigure(
    val words: List<ZoomWord>,
    val start: Long,
    val end: Long,
)

private class Dust(val x: Float, val y: Float, val r: Float, val a: Float, val phase: Float)

private class ZoomSprites(val cross: ImageBitmap, val glow: ImageBitmap)

private val ZoomWordStyle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.W600, fontSize = 29.sp, lineHeight = 35.sp)
private val ZoomReadingStyle = TextStyle(fontFamily = Serif, fontStyle = FontStyle.Italic, fontWeight = FontWeight.W500, fontSize = 11.5.sp, lineHeight = 14.sp)

private val ZoomCamPosSpring = FluidSpring(0.64f, 0.96f)
private val ZoomCamZoomSpring = FluidSpring(0.56f, 0.96f)
private val ZoomCamAngleSpring = FluidSpring(0.70f, 0.96f)
private val WordInSpring = FluidSpring(0.36f, 0.94f)
private val WordOutSpring = FluidSpring(0.46f, 1f)
private val StarBloomSpring = FluidSpring(0.38f, 0.94f)
private val LineDrawSpring = FluidSpring(0.44f, 1f)
private val LineEnterSpring = FluidSpring(0.28f, 1f)
private val LineLeaveSpring = FluidSpring(0.44f, 1f)

private fun FluidSpring.zoomProgress(ms: Double): Float = if (ms <= 0.0) 0f else (1f + solve(-1f, 0f, (ms / 1000.0).toFloat()).first)

private fun makeZoomSprites(density: Density): ZoomSprites {
    fun paint(px: Int, block: DrawScope.() -> Unit): ImageBitmap {
        val image = ImageBitmap(px, px)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), Size(px.toFloat(), px.toFloat()), block)
        return image
    }
    val cross = paint(176) {
        drawLightCross(intensity = 1f, centre = center, extent = size.minDimension, color = Color.White, additive = true)
    }
    val glow = paint(128) {
        drawCircle(
            Brush.radialGradient(
                0f to Color.White,
                0.35f to Color.White.copy(alpha = 0.36f),
                1f to Color.Transparent,
                center = center,
                radius = size.minDimension / 2f,
            ),
            radius = size.minDimension / 2f,
        )
    }
    return ZoomSprites(cross, glow)
}

private fun DrawScope.stampGlow(glow: ImageBitmap, at: Offset, extent: Float, alpha: Float, stretch: Float = 1f) {
    if (alpha <= 0.004f || extent <= 0.5f) return
    val sx = extent * stretch / glow.width
    val sy = extent / glow.height
    withTransform({
        translate(at.x - extent * stretch / 2f, at.y - extent / 2f)
        scale(sx, sy, pivot = Offset.Zero)
    }) {
        drawImage(glow, alpha = alpha.coerceAtMost(1f), blendMode = BlendMode.Plus)
    }
}

private fun prepareEntries(lines: List<LyricsLine>): List<ZoomEntry> {
    val out = ArrayList<ZoomEntry>(lines.size)
    var seq = 0
    lines.forEachIndexed { i, line ->
        if (line.text.isBlank()) return@forEachIndexed
        val next = lines.drop(i + 1).firstOrNull()?.startMs
        val units = WordTiming.units(line, next)
        if (units.isEmpty()) return@forEachIndexed
        val end = WordTiming.end(line, next)
        out += ZoomEntry(line, units, line.startMs, end, seq)
        seq += units.size
    }
    return out
}

private fun buildZoomFigure(
    entry: ZoomEntry,
    w: Float,
    h: Float,
    japanese: Boolean?,
    latinFirst: Boolean,
    measurer: TextMeasurer,
    density: Density,
): ZoomFigure {
    val safeW = max(w, 1f)
    val safeH = max(h, 1f)
    val maxRowW = safeW * 0.72f
    val hGap = with(density) { 26.dp.toPx() }
    val vGap = with(density) { 46.dp.toPx() }
    val subGap = with(density) { 4.dp.toPx() }

    val measured = entry.units.map { unit ->
        val readingText = japanese?.let { Romaniser.romanise(unit.text, it) }
        val mainText = if (latinFirst && readingText != null) readingText else unit.text
        val layout = measurer.measure(mainText, ZoomWordStyle, density = density)
        val sub = if (!latinFirst && readingText != null && readingText != unit.text) {
            measurer.measure(readingText, ZoomReadingStyle, density = density)
        } else null
        Triple(unit, layout, sub)
    }

    // Count greedy rows first, then distribute widths evenly so rows look balanced (no lonely orphan word).
    var minRows = 1
    var runW = 0f
    measured.forEach { (_, layout, _) ->
        val ww = layout.size.width.toFloat()
        if (runW > 0f && runW + hGap + ww > maxRowW) {
            minRows++
            runW = ww
        } else {
            runW = if (runW == 0f) ww else runW + hGap + ww
        }
    }

    val rows = ArrayList<MutableList<Int>>(minRows)
    val totalWordsW = measured.sumOf { it.second.size.width }.toFloat()
    val avgTargetW = (totalWordsW + hGap * (measured.size - minRows).coerceAtLeast(0)) / minRows
    var curRow = mutableListOf<Int>()
    var curW = 0f
    for (idx in measured.indices) {
        val ww = measured[idx].second.size.width.toFloat()
        val nextW = if (curRow.isEmpty()) ww else curW + hGap + ww
        val rowsRemainingAfterThis = minRows - (rows.size + 1)
        val wordsRemainingAfterThis = measured.lastIndex - idx
        val fitsMore = curRow.isNotEmpty() && nextW > maxRowW
        val balancedBreak = curRow.isNotEmpty() &&
            rows.size + 1 < minRows &&
            wordsRemainingAfterThis >= rowsRemainingAfterThis &&
            curW >= avgTargetW * 0.85f &&
            nextW - avgTargetW > avgTargetW - curW
        if (fitsMore || balancedBreak) {
            rows += curRow
            curRow = mutableListOf(idx)
            curW = ww
        } else {
            curRow += idx
            curW = nextW
        }
    }
    if (curRow.isNotEmpty()) rows += curRow

    val rowMetrics = rows.map { idxs ->
        val width = idxs.sumOf { measured[it].second.size.width } + hGap * (idxs.size - 1).coerceAtLeast(0)
        val height = idxs.maxOf { i ->
            val mainH = measured[i].second.size.height.toFloat()
            val subH = measured[i].third?.let { subGap + it.size.height } ?: 0f
            mainH + subH
        }
        width to height
    }
    val totalH = rowMetrics.sumOf { it.second.toDouble() }.toFloat() + vGap * (rows.size - 1).coerceAtLeast(0)
    var rowTop = -totalH / 2f - with(density) { 8.dp.toPx() }

    val placed = ArrayList<ZoomWord>(measured.size)
    rows.forEachIndexed { r, idxs ->
        val (rowW, rowH) = rowMetrics[r]
        val cy = rowTop + rowH / 2f
        var cursorX = -rowW / 2f
        idxs.forEach { idx ->
            val (unit, layout, sub) = measured[idx]
            val ww = layout.size.width.toFloat()
            val center = Offset(cursorX + ww / 2f, cy)
            val over = if (idx + 1 < measured.size) measured[idx + 1].first.startMs else max(unit.startMs + 1L, entry.end)
            val maxScale = if (ww > 1f) ((safeW * 0.72f) / ww).coerceIn(1.06f, 1.38f) else 1.38f
            val nx = (center.x / max(safeW * 0.35f, 1f)).coerceIn(-1f, 1f)
            val ny = (center.y / max(safeH * 0.18f, 1f)).coerceIn(-1f, 1f)
            val seq = entry.seqOffset + idx
            val mainH = layout.size.height.toFloat()
            val totalWordH = mainH + (sub?.let { subGap + it.size.height } ?: 0f)
            val starDrop = (totalWordH / 2f) * maxScale + with(density) { 10.dp.toPx() } + sin(seq * 1.55f) * with(density) { 5.dp.toPx() }
            val starCenter = Offset(center.x + cos(seq * 1.25f) * with(density) { 4.dp.toPx() }, center.y + starDrop)
            val tiltY = (-nx * 6.5f + sin(seq * 1.45f) * 5.2f).coerceIn(-10.5f, 10.5f)
            val tiltX = (ny * 4.8f + cos(seq * 1.15f) * 4.0f).coerceIn(-8.0f, 8.0f)
            val roll = (sin(seq * 0.95f) * 4.8f - nx * 2.0f).coerceIn(-6.0f, 6.0f)
            placed += ZoomWord(layout, sub, center, starCenter, unit.startMs, over, maxScale, tiltX, tiltY, roll)
            cursorX += ww + hGap
        }
        rowTop += rowH + vGap
    }
    return ZoomFigure(placed, entry.start, entry.end)
}

@Composable
internal fun ZoomLyrics(
    lines: List<LyricsLine>,
    japanese: Boolean?,
    latinFirst: Boolean,
    positionNow: () -> Long,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val reduce = LocalReduceMotion.current
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val density = LocalDensity.current
        val entries = remember(lines) { prepareEntries(lines) }
        val figures = remember(entries, w, h, japanese, latinFirst, density) { HashMap<Int, ZoomFigure>(entries.size) }
        val dust = remember(w, h) {
            val rnd = Random(2026)
            List(150) { Dust(rnd.nextFloat() * w, rnd.nextFloat() * h, 0.6f + rnd.nextFloat() * 1.2f, 0.08f + rnd.nextFloat() * 0.32f, rnd.nextFloat() * 6.28f) }
        }
        val sprites = remember(density) { makeZoomSprites(density) }
        val latestPosition by rememberUpdatedState(positionNow)
        val isPlaying by rememberUpdatedState(playing)
        val lyricClock = remember(entries) { LyricClock() }
        var clock by remember(entries) { mutableDoubleStateOf(positionNow().toDouble()) }
        val camPos = remember(entries) { FluidPoint(Offset.Zero, ZoomCamPosSpring) }
        val camZoom = remember(entries) { FluidValue(1f, ZoomCamZoomSpring, unit = 1f / 400f) }
        val tiltX = remember(entries) { FluidValue(0f, ZoomCamAngleSpring, unit = 1f / 40f) }
        val tiltY = remember(entries) { FluidValue(0f, ZoomCamAngleSpring, unit = 1f / 40f) }
        val roll = remember(entries) { FluidValue(0f, ZoomCamAngleSpring, unit = 1f / 40f) }
        var frame by remember { mutableLongStateOf(0L) }
        var seconds by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(entries, w, h, japanese, latinFirst, reduce) {
            if (entries.isEmpty()) return@LaunchedEffect
            var preparedFor = -2
            var last = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                val playingNow = isPlaying
                val tMs = lyricClock.update(now, latestPosition(), playingNow)
                val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                last = now
                if (playingNow) seconds += dt
                val current = entries.indexOfLast { it.start <= tMs }.coerceAtLeast(0)
                if (current != preparedFor) {
                    preparedFor = current
                    val from = (current - 1).coerceAtLeast(0)
                    val to = min(current + 2, entries.lastIndex)
                    for (fi in from..to) {
                        if (!figures.containsKey(fi)) {
                            figures[fi] = buildZoomFigure(entries[fi], w, h, japanese, latinFirst, measurer, density)
                        }
                    }
                }
                val fig = figures[current]
                val wordIdx = fig?.words?.indexOfLast { it.start <= tMs }?.coerceAtLeast(0) ?: 0
                val word = fig?.words?.getOrNull(wordIdx)
                val singingNow = fig != null && word != null && tMs >= fig.start && tMs < word.over && tMs < fig.end
                val targetPos = if (singingNow && word != null) {
                    Offset(word.center.x, (word.center.y * 3f + word.starCenter.y) / 4f) * 0.78f
                } else Offset.Zero
                val wordBloom = if (singingNow && word != null) WordInSpring.zoomProgress(tMs - word.start) else 0f
                val targetZoom = if (singingNow) 1.12f + 0.12f * wordBloom else 0.96f
                val zoomEngage = ((camZoom.value - 0.96f) / 0.24f).coerceIn(0.35f, 1f)
                val targetTiltX = if (singingNow && word != null) word.tiltX * zoomEngage else 0f
                val targetTiltY = if (singingNow && word != null) word.tiltY * zoomEngage else 0f
                val targetRoll = if (singingNow && word != null) word.roll * zoomEngage else 0f

                val snapNow = reduce || lyricClock.jumped
                if (snapNow) {
                    camPos.snap(targetPos)
                    if (reduce) {
                        camZoom.snap(1f); tiltX.snap(0f); tiltY.snap(0f); roll.snap(0f)
                    } else {
                        camZoom.snap(if (singingNow) 1.22f else 0.96f)
                        tiltX.snap(if (singingNow && word != null) word.tiltX else 0f)
                        tiltY.snap(if (singingNow && word != null) word.tiltY else 0f)
                        roll.snap(if (singingNow && word != null) word.roll else 0f)
                    }
                } else {
                    camPos.retarget(targetPos); camPos.step(dt)
                    camZoom.retarget(targetZoom); camZoom.step(dt)
                    tiltX.retarget(targetTiltX); tiltX.step(dt)
                    tiltY.retarget(targetTiltY); tiltY.step(dt)
                    roll.retarget(targetRoll); roll.step(dt)
                }
                clock = tMs
                frame++
                val posRest = hypot(camPos.velocity.x, camPos.velocity.y) < 0.8f && hypot(camPos.value.x - targetPos.x, camPos.value.y - targetPos.y) < 0.5f
                val allRest = reduce || (posRest && camZoom.resting && tiltX.resting && tiltY.resting && roll.resting)
                if (!playingNow && allRest) delay(64L)
            }
        }

        // Distant background stars fill the frame edge-to-edge without clipping during 3D tilts.
        Canvas(Modifier.fillMaxSize()) {
            @Suppress("UNUSED_EXPRESSION")
            frame
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            val cam = camPos.value
            dust.forEach { d ->
                val px = ((d.x - cam.x * 0.25f) % size.width + size.width) % size.width
                val py = ((d.y - cam.y * 0.25f) % size.height + size.height) % size.height
                val twinkle = if (reduce) 0.75f else 0.62f + 0.38f * sin(seconds * 0.9f + d.phase)
                drawCircle(Color.White.copy(alpha = d.a * twinkle), radius = d.r, center = Offset(px, py))
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    @Suppress("UNUSED_EXPRESSION")
                    frame
                    cameraDistance = 10f
                    transformOrigin = TransformOrigin(0.5f, 0.48f)
                    rotationX = tiltX.value
                    rotationY = tiltY.value
                    rotationZ = roll.value
                },
        ) {
            @Suppress("UNUSED_EXPRESSION")
            frame
            if (entries.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
            val t = clock
            val current = entries.indexOfLast { it.start <= t }
            if (current < 0) return@Canvas
            val focus = Offset(size.width / 2f, size.height * 0.48f)
            val cam = camPos.value
            val k = camZoom.value
            val recededShift = 24.dp.toPx()

            scale(k, k, pivot = focus) {
                // Previous line smoothly zooms out & fades away while stepping back into depth.
                val prevIdx = current - 1
                if (prevIdx >= 0) {
                    val prev = figures[prevIdx]
                    if (prev != null) {
                        val gone = LineLeaveSpring.zoomProgress(t - entries[current].start)
                        val prevAlpha = (1f - gone).coerceIn(0f, 1f)
                        if (prevAlpha > 0.01f) {
                            val prevScale = 1f - 0.18f * gone
                            val prevOrigin = focus - cam + Offset(0f, -recededShift * gone)
                            scale(prevScale, prevScale, pivot = focus) {
                                drawZoomFigure(prev, t, prevAlpha, prevOrigin, reduce, sprites)
                            }
                        }
                    }
                }
                val cur = figures[current]
                if (cur != null) {
                    val enter = LineEnterSpring.zoomProgress(t - cur.start)
                    val curScale = 0.92f + 0.08f * enter
                    val origin = focus - cam
                    scale(curScale, curScale, pivot = focus) {
                        drawZoomFigure(cur, t, enter.coerceIn(0f, 1f), origin, reduce, sprites)
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawZoomFigure(
    fig: ZoomFigure,
    t: Double,
    lineAlpha: Float,
    origin: Offset,
    reduce: Boolean,
    sprites: ZoomSprites,
) {
    val subGap = 4.dp.toPx()
    val restScale = 0.78f
    val upcomingScale = 0.80f

    // Constellation hairlines drawing star-to-star as each sung word arrives.
    val shownStars = fig.words.count { it.start <= t }
    val glowWidth = 6.dp.toPx()
    val lineWidth = 1.1.dp.toPx()
    for (j in 1 until shownStars) {
        val a = origin + fig.words[j - 1].starCenter
        val b = origin + fig.words[j].starCenter
        val reach = if (reduce) 1f else LineDrawSpring.zoomProgress(t - fig.words[j].start)
        val end = a + (b - a) * reach
        drawLine(Color.White.copy(alpha = 0.08f * lineAlpha), a, end, strokeWidth = glowWidth, cap = StrokeCap.Round)
        drawLine(Color.White.copy(alpha = 0.52f * lineAlpha), a, end, strokeWidth = lineWidth, cap = StrokeCap.Round)
    }

    // Word stars anchored beneath each word (hint specks ahead, blooming light crosses when sung, settled stars after).
    fig.words.forEach { w ->
        val starAt = origin + w.starCenter
        val singing = t >= w.start && t < w.over
        when {
            t < w.start -> {
                stampGlow(sprites.cross, starAt, 10.dp.toPx(), 0.16f * lineAlpha)
            }
            singing -> {
                val since = t - w.start
                val p = WordInSpring.zoomProgress(since)
                val bloom = StarBloomSpring.zoomProgress(since)
                if (!reduce) {
                    stampGlow(sprites.glow, starAt, 165.dp.toPx(), 0.085f * p * lineAlpha)
                }
                val crossExtent = if (reduce) 22.dp.toPx() else 42.dp.toPx() * (1.42f - 0.42f * bloom)
                stampGlow(sprites.cross, starAt, crossExtent, 1f * lineAlpha)
            }
            else -> {
                val held = (w.over - w.start).toDouble()
                val bloomAtOver = StarBloomSpring.zoomProgress(held)
                val crossAtOver = if (reduce) 22.dp.toPx() else 42.dp.toPx() * (1.42f - 0.42f * bloomAtOver)
                val out = WordOutSpring.zoomProgress(t - w.over)
                val crossExtent = crossAtOver + (17.dp.toPx() - crossAtOver) * out
                val crossAlpha = (1f + (0.68f - 1f) * out) * lineAlpha
                stampGlow(sprites.cross, starAt, crossExtent, crossAlpha)
            }
        }
    }

    // Zooming words: active word glides smoothly up with glow halo, then zooms smoothly back out.
    fig.words.forEach { w ->
        val at = origin + w.center
        val singing = t >= w.start && t < w.over
        val targetMax = if (reduce) 1.08f else w.maxScale
        val wordScale: Float
        val wordAlpha: Float
        val glowAlpha: Float
        val lift: Float
        when {
            t < w.start -> {
                wordScale = if (reduce) 1f else upcomingScale
                wordAlpha = 0.24f * lineAlpha
                glowAlpha = 0f
                lift = 0f
            }
            singing -> {
                val p = WordInSpring.zoomProgress(t - w.start)
                val base = if (reduce) 1f else upcomingScale
                wordScale = base + (targetMax - base) * p
                wordAlpha = (0.24f + 0.76f * p) * lineAlpha
                glowAlpha = if (reduce) 0f else 0.28f * p * lineAlpha
                lift = if (reduce) 0f else (1f - p) * 4.dp.toPx()
            }
            else -> {
                // Smoothly zooms out from the exact scale & brightness it reached when finishing.
                val held = (w.over - w.start).toDouble()
                val peak = WordInSpring.zoomProgress(held)
                val base = if (reduce) 1f else upcomingScale
                val scaleAtOver = base + (targetMax - base) * peak
                val alphaAtOver = 0.24f + 0.76f * peak
                val liftAtOver = if (reduce) 0f else (1f - peak) * 4.dp.toPx()
                val out = WordOutSpring.zoomProgress(t - w.over)
                val endScale = if (reduce) 1f else restScale
                wordScale = scaleAtOver + (endScale - scaleAtOver) * out
                wordAlpha = (alphaAtOver + (0.34f - alphaAtOver) * out) * lineAlpha
                glowAlpha = if (reduce) 0f else 0.28f * peak * (1f - out) * lineAlpha
                lift = liftAtOver * (1f - out)
            }
        }
        if (wordAlpha <= 0.005f) return@forEach
        val mainH = w.layout.size.height.toFloat()
        val mainW = w.layout.size.width.toFloat()
        val totalH = mainH + (w.reading?.let { subGap + it.size.height } ?: 0f)
        val shifted = at + Offset(0f, lift)
        scale(wordScale, wordScale, pivot = shifted) {
            if (!reduce && glowAlpha > 0.004f) {
                stampGlow(
                    sprites.glow,
                    shifted,
                    mainH * 2.5f,
                    glowAlpha,
                    stretch = (mainW / max(mainH, 1f) * 0.7f).coerceAtLeast(1.1f),
                )
            }
            val mainTopLeft = shifted + Offset(-mainW / 2f, -totalH / 2f)
            drawText(w.layout, color = Color.White, topLeft = mainTopLeft, alpha = wordAlpha)
            w.reading?.let { sub ->
                drawText(
                    sub,
                    color = Color(0xFF9A9AA0),
                    topLeft = shifted + Offset(-sub.size.width / 2f, -totalH / 2f + mainH + subGap),
                    alpha = wordAlpha * 0.85f,
                )
            }
        }
    }
}
