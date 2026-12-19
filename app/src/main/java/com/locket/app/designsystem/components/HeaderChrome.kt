package com.locket.app.designsystem.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.cameraChromeTint
import com.locket.app.designsystem.theme.momentChromeTint

// Shape-changing chrome follows the reference video: fade and 85–100% scale.
// Icon-only swaps use alpha at fixed dimensions instead.
internal const val ChromeMinScale = 0.85f

internal fun chromeScale(progress: Float) = ChromeMinScale + (1f - ChromeMinScale) * progress

internal fun Modifier.locketXIconFadeThrough(progress: () -> Float): Modifier = graphicsLayer {
    alpha = progress().coerceIn(0f, 1f)
}

internal fun Modifier.locketXHeaderTransition(progress: () -> Float): Modifier = graphicsLayer {
    val visible = progress().coerceIn(0f, 1f)
    alpha = visible
    scaleX = chromeScale(visible)
    scaleY = scaleX
}

// Keep resting chrome close to the resolved theme, with a faint neutral rim.
internal val headerChromeRim = Color.White.copy(alpha = 0.045f)

internal fun headerChromeTint(base: Color?): Color =
    ambientOverlayColor(base ?: LocketXBlack, LocketXBlack, lift = 0.075f)

/** Blend the existing camera and feed header surfaces in the draw phase. */
internal fun Modifier.homeHeaderSurface(
    feedFraction: () -> Float,
    ambientColor: () -> Color?,
    drawRim: Boolean = true
): Modifier = clip(CircleShape).drawBehind {
    val fraction = feedFraction().coerceIn(0f, 1f)
    val base = ambientColor()
    val feedTint = momentChromeTint(base, Color.White.copy(alpha = 0.075f), lift = 0.055f)
    drawRect(lerp(com.locket.app.designsystem.theme.cameraChromeTint(base, lift = 0.105f), feedTint, fraction))
    val stroke = 0.8.dp.toPx()
    if (drawRim && fraction < 1f && size.width > stroke && size.height > stroke) {
        val inset = stroke / 2f
        val radius = (minOf(size.width, size.height) / 2f - inset).coerceAtLeast(0f)
        drawRoundRect(
            color = headerChromeRim.copy(alpha = headerChromeRim.alpha * (1f - fraction)),
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(stroke)
        )
    }
}
