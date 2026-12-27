package app.aether.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import app.aether.core.designsystem.art.PrintFilter
import app.aether.core.designsystem.art.SoftArt
import app.aether.core.designsystem.theme.Ink
import app.aether.core.designsystem.theme.LocalDarkMode
import app.aether.core.model.Artwork

/**
 * The frost under a card's glass. The floating glass frosts whatever scrolls beneath it; a card
 * sits on the page with nothing beneath it but the room's ground, so its glass frosts its own picture
 * instead: the cover far out of focus ([SoftArt], blurred once and cached), overscanned so no edge
 * shows, under a soft wash of the room's ground so the words on it read. Without a picture it's the
 * wash alone.
 */
@Composable
fun Frost(artwork: Artwork, modifier: Modifier = Modifier) {
    val dark = LocalDarkMode.current
    val base = Ink.Black
    Box(modifier) {
        if (!artwork.isEmpty) {
            SoftArt(
                artwork,
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.3f
                        scaleY = 1.3f
                        if (!dark) alpha = 0.24f
                    },
                colorFilter = if (dark) PrintFilter else null,
            )
        }
        val top = if (dark) 0.36f else 0.70f
        val bottom = if (dark) 0.6f else 0.86f
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(base.copy(alpha = top), base.copy(alpha = bottom)))))
    }
}
