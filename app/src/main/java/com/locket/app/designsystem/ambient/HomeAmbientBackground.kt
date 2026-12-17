package com.locket.app.designsystem.ambient

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

// Only drawing and graphics layers read the moving values. Other UI receives a
// settled palette through LocalMainAmbient.
internal class HomeChromeMotion {
    var palette by mutableStateOf<(() -> AmbientPalette)?>(null)
    var progress by mutableStateOf<(() -> Float)?>(null)
    var feedFraction by mutableStateOf<(() -> Float)?>(null)
}

internal fun Modifier.ambientBackground(palette: () -> AmbientPalette): Modifier = drawWithCache {
    val brush = palette().brush()
    onDrawBehind { drawRect(brush) }
}

// The main pager owns the gradient. Side tabs only consume its already-computed colors.
internal val LocalMainAmbient = androidx.compose.runtime.compositionLocalOf<AmbientPalette?> { null }

// One palette for both moving layers. Navigation owns progress; the existing
// avatar tint loader supplies the target without a second route animation.
@Stable
internal class ChatRouteColors(
    private val source: () -> AmbientPalette,
    private val progress: () -> Float
) {
    var target by mutableStateOf<Color?>(null)

    fun palette(start: AmbientPalette = source()): AmbientPalette {
        val fraction = progress().coerceIn(0f, 1f)
        if (fraction <= 0f) return start
        val end = target ?: start.middle
        if (fraction >= 1f) return AmbientPalette(end, end, end)
        return AmbientPalette(
            lerp(start.top, end, fraction),
            lerp(start.middle, end, fraction),
            lerp(start.bottom, end, fraction)
        )
    }
}

internal val LocalChatRouteColors = compositionLocalOf<ChatRouteColors?> { null }

internal fun Modifier.chatRouteBackground(colors: ChatRouteColors): Modifier =
    ambientBackground { colors.palette() }

@Composable
internal fun AmbientBackground(url: String?, mode: AmbientMode) {
    val target = rememberAmbientPaletteTarget(url, mode)
    val palette = rememberAnimatedAmbientPalette(target, mode)
    Box(Modifier.fillMaxSize().ambientBackground { palette.value })
}
