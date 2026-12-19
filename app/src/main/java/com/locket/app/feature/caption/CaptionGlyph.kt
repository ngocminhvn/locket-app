package com.locket.app.feature.caption

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.dp
import com.locket.app.core.model.CaptionSymbol

internal const val CaptionVisualScale = 0.95f
internal const val RegularCaptionArgb = 0xAD333333

internal data class CaptionGlyph(val vector: ImageVector, val tint: Color)

// One path for Compose and the widget canvas, including the transparent center.
internal val CaptionLocationPin: ImageVector by lazy {
    ImageVector.Builder("CaptionLocationPin", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
            moveTo(12f, 1.5f)
            curveTo(7.1f, 1.5f, 3.2f, 5.4f, 3.2f, 10.3f)
            curveTo(3.2f, 15.1f, 8.5f, 20.3f, 11.4f, 22.3f)
            curveTo(11.8f, 22.6f, 12.2f, 22.6f, 12.6f, 22.3f)
            curveTo(15.5f, 20.3f, 20.8f, 15.1f, 20.8f, 10.3f)
            curveTo(20.8f, 5.4f, 16.9f, 1.5f, 12f, 1.5f)
            close()
            moveTo(12f, 6.9f)
            curveTo(16.5f, 6.9f, 16.5f, 13.7f, 12f, 13.7f)
            curveTo(7.5f, 13.7f, 7.5f, 6.9f, 12f, 6.9f)
            close()
        }
    }.build()
}

internal fun captionGlyph(symbol: CaptionSymbol, foreground: Color, iconColor: Color): CaptionGlyph? {
    val vector = when (symbol) {
        CaptionSymbol.LOCATION -> CaptionLocationPin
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
        CaptionSymbol.LOCATION -> foreground.copy(alpha = foreground.alpha * 0.88f)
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
