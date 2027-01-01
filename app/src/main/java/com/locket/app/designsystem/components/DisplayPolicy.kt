package com.locket.app.designsystem.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.Moment

internal fun gridColumns(widthDp: Float): Int = when {
    widthDp < 320f -> 2
    widthDp < 480f -> 3
    widthDp < 600f -> 4
    widthDp < 840f -> 5
    else -> 6
}

internal fun mediaSide(width: Int, height: Int, reserve: Int, cap: Int): Int =
    minOf(width, height - reserve, cap).coerceAtLeast(1)

// Column has measured the header already. Keep enough height for all later fixed
// controls, rather than measuring the square at the full width of a short window.
internal fun Modifier.mediaSquare(reserve: Dp) = layout { measurable, constraints ->
    val side = mediaSide(constraints.maxWidth, constraints.maxHeight, reserve.roundToPx(), 600.dp.roundToPx())
    val child = measurable.measure(Constraints.fixed(side, side))
    layout(side, side) { child.placeRelative(0, 0) }
}

internal fun Moment.mediaDescription(): String {
    val kind = if (videoUrl.isNullOrBlank()) "Ảnh" else "Video"
    val sender = userName.trim().takeIf { it.isNotBlank() }?.let { " của $it" }.orEmpty()
    val label = CaptionOverlays.label(this).trim().take(160)
    return kind + sender + if (label.isEmpty()) "" else ", $label"
}

// Match prefetch and on-screen decode buckets when using a smaller window.
@androidx.compose.runtime.Composable
internal fun mediaDecodeWidth(): Int {
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val dp = minOf(600, config.screenWidthDp, config.screenHeightDp).coerceAtLeast(1)
    return with(androidx.compose.ui.platform.LocalDensity.current) { dp.dp.roundToPx().coerceAtLeast(1) }
}
