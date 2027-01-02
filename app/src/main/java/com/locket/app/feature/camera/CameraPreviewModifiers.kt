package com.locket.app.feature.camera

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp
import com.locket.app.designsystem.theme.LocketXYellow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.IntSize

// Read layout and keyboard changes in the layer, without recomposing the camera.
@Composable
internal fun Modifier.fitReviewAboveIme(ime: WindowInsets, rootSize: () -> IntSize): Modifier {
    val top = remember { mutableFloatStateOf(0f) }
    return onPlaced { top.floatValue = it.positionInParent().y }.graphicsLayer {
        val scale = reviewScale(rootSize().height, ime.getBottom(this), top.floatValue,
            size.height, 48.dp.toPx())
        transformOrigin = TransformOrigin(0.5f, 0f)
        scaleX = scale
        scaleY = scale
    }
}

internal fun reviewScale(height: Int, ime: Int, top: Float, frame: Float, toolbar: Float): Float {
    if (ime <= 0 || height <= 0 || frame <= 0f) return 1f
    val available = (height - ime - top - toolbar).coerceAtLeast(1f)
    return (available / frame).coerceAtMost(1f)
}

/** Cached rounded-square perimeter; progress reads state in the draw phase only. */
internal fun Modifier.recordingPreviewProgress(progress: () -> Float): Modifier = drawWithCache {
    val strokeWidth = 4.dp.toPx()
    if (size.minDimension <= strokeWidth) return@drawWithCache onDrawBehind { }
    val inset = strokeWidth / 2f
    val left = inset
    val top = inset
    val right = size.width - inset
    val bottom = size.height - inset
    val radius = (48.dp.toPx() - inset).coerceAtLeast(0f)
        .coerceAtMost(minOf(right - left, bottom - top).coerceAtLeast(0f) / 2f)
    val centerX = size.width / 2f
    val perimeter = Path().apply {
        moveTo(centerX, top)
        lineTo(right - radius, top)
        arcTo(Rect(right - 2 * radius, top, right, top + 2 * radius), -90f, 90f, false)
        lineTo(right, bottom - radius)
        arcTo(Rect(right - 2 * radius, bottom - 2 * radius, right, bottom), 0f, 90f, false)
        lineTo(left + radius, bottom)
        arcTo(Rect(left, bottom - 2 * radius, left + 2 * radius, bottom), 90f, 90f, false)
        lineTo(left, top + radius)
        arcTo(Rect(left, top, left + 2 * radius, top + 2 * radius), 180f, 90f, false)
        lineTo(centerX, top)
        close()
    }
    val measure = PathMeasure().apply { setPath(perimeter, false) }
    val segment = Path()
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
    onDrawBehind {
        val fraction = progress().coerceIn(0f, 1f)
        if (fraction >= 1f) {
            drawPath(perimeter, color = LocketXYellow, style = stroke)
        } else if (fraction > 0f) {
            segment.reset()
            if (measure.getSegment(0f, measure.length * fraction, segment, true)) {
                drawPath(segment, color = LocketXYellow, style = stroke)
            }
        }
    }
}
