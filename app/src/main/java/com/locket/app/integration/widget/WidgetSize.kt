package com.locket.app.integration.widget

import kotlin.math.sqrt

internal data class WidgetSize(val width: Int, val height: Int) {
    val side = minOf(width, height).coerceIn(110, 600)
    val scale = (side / 188f).coerceIn(0.7f, 1f)
}

internal fun widgetSizes(host: List<WidgetSize>, fallback: WidgetSize): List<WidgetSize> {
    val sorted = host.filter { it.width > 0 && it.height > 0 }
        .distinct().sortedWith(compareBy({ it.side }, { it.width }, { it.height }))
    if (sorted.isEmpty()) return listOf(fallback)
    if (sorted.size <= 3) return sorted
    return listOf(sorted.first(), sorted[sorted.size / 2], sorted.last())
}

// Bound all ARGB_8888 variants together. Rectangles with the same short side share artwork.
internal fun widgetPixelCap(screenWidth: Int, screenHeight: Int, variants: Int): Int {
    val area = screenWidth.toDouble() * screenHeight
    return sqrt(area * 0.75 / variants.coerceAtLeast(1)).toInt().coerceIn(1, 896)
}
