package com.locket.app.feature.caption

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import com.locket.app.core.model.CaptionSymbol

internal const val CaptionVisualScale = 0.95f
internal const val RegularCaptionArgb = 0xAD333333

internal data class CaptionGlyph(val vector: ImageVector, val tint: Color)

internal fun captionGlyph(symbol: CaptionSymbol, foreground: Color, iconColor: Color): CaptionGlyph? {
    val vector = when (symbol) {
        CaptionSymbol.LOCATION -> Icons.Default.LocationOn
        CaptionSymbol.CLOCK -> return null
        CaptionSymbol.FLAME -> Icons.Default.LocalFireDepartment
        CaptionSymbol.SUN -> Icons.Default.WbSunny
        CaptionSymbol.MOON -> Icons.Default.NightsStay
        CaptionSymbol.PARTLY_CLOUDY -> Icons.Default.WbCloudy
        CaptionSymbol.SNOW -> Icons.Default.AcUnit
        CaptionSymbol.RAIN -> Icons.Default.Grain
        CaptionSymbol.THUNDER -> Icons.Default.Thunderstorm
        CaptionSymbol.CLOUD -> Icons.Default.Cloud
        CaptionSymbol.WIND -> Icons.Default.Air
        CaptionSymbol.FOG -> Icons.Default.Cloud
        CaptionSymbol.SLEET -> Icons.Default.Grain
    }
    val tint = when (symbol) {
        CaptionSymbol.LOCATION -> foreground
        CaptionSymbol.SUN -> Color(0xFFFFC107)
        else -> iconColor
    }
    return CaptionGlyph(vector, tint)
}

internal val musicFallbackGlyph = CaptionGlyph(Icons.Default.MusicNote, Color(0xFF1ED760))

// The filled Material glyphs above are flat, single-tint paths. Draw the same
// paths on the widget's software canvas without starting a Compose hierarchy.
internal fun CaptionGlyph.draw(canvas: Canvas, left: Float, top: Float, side: Float) {
    val save = canvas.save()
    canvas.translate(left, top)
    canvas.scale(side / vector.viewportWidth, side / vector.viewportHeight)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint.toArgb() }
    for (node in vector.root) {
        if (node !is VectorPath || node.fill == null) continue
        val path = node.pathData.toPath()
        path.fillType = node.pathFillType
        canvas.drawPath(path.asAndroidPath(), paint)
    }
    canvas.restoreToCount(save)
}
