@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.aether.ui.lyrics

import app.aether.ui.player.isVideo
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aether.core.designsystem.component.DragState
import app.aether.core.designsystem.component.GlassPill
import app.aether.core.designsystem.component.Grabber
import app.aether.core.designsystem.component.GridDots
import app.aether.core.designsystem.component.LightCross
import app.aether.core.designsystem.component.Txt
import app.aether.core.designsystem.theme.Ink
import app.aether.core.designsystem.theme.LocalDarkMode
import app.aether.core.designsystem.theme.Space
import app.aether.core.designsystem.theme.Type
import app.aether.core.model.Track
import app.aether.ui.common.Load
import app.aether.ui.common.LocalContainer
import app.aether.ui.lyrics.line.ContinuousLine
import app.aether.ui.lyrics.line.LineScript
import app.aether.ui.player.rememberLyrics
import app.aether.ui.player.splitTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The song's words, as the lyrics view finds them ([wordsFor]), asked again when the consent changes. */
@Composable
private fun rememberWords(track: Track): Words {
    val container = LocalContainer.current
    val consent by container.settings.timedLyrics.collectAsStateWithLifecycle()
    val service = rememberLyrics(track, fetch = !track.isVideo)
    val result by produceState<Words>(Words.Waiting, track.id, consent, service) {
        value = wordsFor(container, track, (service as? Load.Ready)?.value, ownPending = service is Load.Loading)
    }
    return result
}

/**
 * Lyrics stage. Constellations blends word-by-word kinetic focus (zooming each sung word cleanly
 * with 3D camera panning and tilting) with a night sky of twinkling dust, blooming light-cross
 * stars, and glowing connecting hairlines. Nothing here can be touched: it plays, and pulls down
 * (or the grabber) to go. Or, as the listener chooses in Settings, the song is shown as [Verse] or
 * written by hand as [ContinuousLine].
 */
@Composable
fun LyricsStage(track: Track, pane: DragState, following: androidx.compose.runtime.MutableState<Boolean> = remember { androidx.compose.runtime.mutableStateOf(true) }) {
    val container = LocalContainer.current
    val dark = LocalDarkMode.current
    val words = rememberWords(track)
    val playback by container.playback.state.collectAsStateWithLifecycle()
    val style by container.settings.lyricsStyle.collectAsStateWithLifecycle()
    val romanise by container.settings.romanise.collectAsStateWithLifecycle()
    val latinFirst by container.settings.latinFirst.collectAsStateWithLifecycle()
    val asLine = style == 1
    val asVerse = style == 2
    val positionNow = remember(container) { { container.playback.positionNow() } }
    // Each line in Latin letters, worked out on the phone, off the main thread; null where a line needs none.
    val timedLines = (words as? Words.Timed)?.lines
    // Started afresh with each song, so a new song's lines never wear the last one's letters, even for a frame.
    val glossState = remember(timedLines) { androidx.compose.runtime.mutableStateOf<List<String?>>(emptyList()) }
    LaunchedEffect(timedLines) {
        glossState.value = timedLines?.let { lines -> withContext(Dispatchers.Default) { Romaniser.lines(lines) } }.orEmpty()
    }
    val glosses = glossState.value
    val readable = glosses.any { it != null }
    val shownGlosses = if (romanise && readable) glosses else emptyList()
    val nightStage = !dark && ((words is Words.Timed && !asVerse) || (words is Words.Instrumental && asLine))
    Box(Modifier.fillMaxSize().background(if (nightStage) Color.Black else Ink.Black)) {
        when (words) {
            Words.Waiting -> GridDots(Modifier.align(Alignment.Center))
            is Words.Timed -> when {
                asLine -> {
                    // The hand writes Latin letters: in another script, it writes the words as they're read.
                    val lines = remember(words.lines, shownGlosses) {
                        if (shownGlosses.isEmpty()) words.lines
                        else words.lines.mapIndexed { i, l -> shownGlosses.getOrNull(i)?.let { g -> l.copy(text = g, words = emptyList(), background = null) } ?: l }
                    }
                    val script = remember(lines, track.durationMs) { LineScript.synced(lines, track.durationMs) }
                    ContinuousLine(positionNow, script, track.id.toString(), playback.isPlaying, "Lyrics of ${track.title}, written as one line")
                }
                asVerse -> {
                    Verse(
                        words.lines,
                        shownGlosses,
                        positionNow,
                        playback.isPlaying,
                        onSeek = { container.playback.seekTo(it) },
                        onFollowing = { following.value = it },
                        latinFirst = latinFirst,
                        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility).padding(top = 44.dp),
                    )
                    // The page goes into the black under the song's name and above its credit, as a page under glass.
                    Box(Modifier.fillMaxWidth().height(170.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(0.45f to Ink.Black, 1f to Color.Transparent)))
                    Box(Modifier.fillMaxWidth().height(150.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(0f to Color.Transparent, 0.6f to Ink.Black)))
                }
                else -> ZoomLyrics(words.lines, if (shownGlosses.isEmpty()) null else Romaniser.japanese(words.lines.map { it.text }), latinFirst, positionNow, playback.isPlaying, Modifier.fillMaxSize())
            }
            is Words.Untimed -> {
                // Words with no times are a page read by hand: it scrolls before the pane goes.
                androidx.compose.runtime.SideEffect { following.value = false }
                Untimed(words.lines, Modifier.fillMaxSize())
            }
            Words.Instrumental -> if (asLine) {
                // A song without words is drawn too: one composition across it.
                val script = remember(track.durationMs) { LineScript.instrumental(track.durationMs) }
                ContinuousLine(positionNow, script, track.id.toString(), playback.isPlaying, "Instrumental. This song has no words.")
            } else {
                Quiet("Instrumental", "No words: just listen.", Modifier.align(Alignment.Center))
            }
            is Words.Silent -> Quiet(words.title, words.body, Modifier.align(Alignment.Center))
        }
        val handleInsets = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.mandatorySystemGestures).only(WindowInsetsSides.Top)
        Column(Modifier.align(Alignment.TopCenter).windowInsetsPadding(handleInsets).padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Grabber(pane, touchHeight = 22.dp, barColor = if (nightStage) Color.White.copy(alpha = 0.34f) else Ink.White.copy(alpha = 0.34f))
            Spacer(Modifier.height(8.dp))
            // The song's own name, as Now Playing sets it: what qualifies it was only ever cut off here.
            Txt(remember(track.title) { splitTitle(track.title).first }, Type.Label, color = if (nightStage) Color(0xFF9A9AA0) else Ink.Grey, upper = true, maxLines = 1, modifier = Modifier.padding(horizontal = 96.dp))
        }
        // Words in another script can be read in Latin letters as well: the key says so, and is lit when they are.
        if (readable) {
            GlassPill(
                "Latin",
                onClick = { container.settings.setRomanise(!romanise) },
                lit = romanise,
                small = true,
                modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility).padding(top = 12.dp, end = Space.edge),
            )
        }
        val credit = when (words) {
            is Words.Timed -> "Words: ${words.credit}" + when {
                words.estimated -> "  ·  timed by Tunify"
                words.lines.any { it.words.isNotEmpty() } -> "  ·  word by word"
                else -> ""
            }
            is Words.Untimed -> "Words: ${words.credit}"
            Words.Instrumental -> if (asLine) "Instrumental" else null
            else -> null
        }
        if (credit != null) {
            Txt(credit, Type.Label, color = if (nightStage) Color(0xFF6E6E74) else Ink.Dim, upper = true, modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility).padding(bottom = 18.dp))
        }
    }
}

@Composable
private fun Quiet(title: String, body: String, modifier: Modifier) {
    @Suppress("UNUSED_VARIABLE")
    val dark = LocalDarkMode.current
    Column(modifier.padding(horizontal = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LightCross(size = 56.dp, intensity = 0.7f)
        Spacer(Modifier.height(18.dp))
        Txt(title, Type.Display, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Txt(body, Type.Body, color = Ink.Grey, align = TextAlign.Center)
    }
}

/** Words without times (the song's length unknown): as they are, centred, to be read. */
@Composable
private fun Untimed(lines: List<String>, modifier: Modifier) {
    @Suppress("UNUSED_VARIABLE")
    val dark = LocalDarkMode.current
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        lines.forEach { Txt(it, Type.Title.copy(fontSize = 21.sp, lineHeight = 30.sp), color = Ink.White.copy(alpha = 0.85f), align = TextAlign.Center) }
    }
}
