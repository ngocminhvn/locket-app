package com.locket.app.feature.caption

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color

// Stable positions keep the preview, received captions and cached widget in sync.
internal inline fun forEachCaptionStar(width: Float, height: Float, draw: (Float, Float, Float) -> Unit) {
    repeat(24) { i ->
        val x = width * (0.09f + (i * 37 % 97) / 118f)
        val y = height * (if (i % 2 == 0) 0.14f else 0.86f) + height * ((i * 7 % 11) - 5) * 0.013f
        draw(x, y, height * if (i % 5 == 0) 0.045f else 0.016f)
    }
}

internal fun Modifier.starSignDecoration(enabled: Boolean): Modifier = if (!enabled) this else drawBehind {
    val tint = Color.White.copy(alpha = 0.65f)
    forEachCaptionStar(size.width, size.height) { x, y, radius ->
        drawCircle(tint, radius * 0.55f, Offset(x, y))
        if (radius > size.height * 0.02f) {
            drawLine(tint, Offset(x - radius, y), Offset(x + radius, y), radius * 0.4f)
            drawLine(tint, Offset(x, y - radius), Offset(x, y + radius), radius * 0.4f)
        }
    }
}
