package com.locket.app.integration.widget

import android.content.Context
import android.graphics.Bitmap
import com.locket.app.R

/** Edge-to-edge gradient ring. The outer path clips its own corners,
 * and the inner cutout uses the same radius minus the border thickness.
 * Shared with the appearance preview; no second, inset outline over the photo.
 */
internal object WidgetFrameRenderer {
    const val RENDER_VERSION = 5
    const val ADAPTIVE = 21
    const val CUSTOM = 24
    val names = listOf("Không có", "Hồng", "Cam", "Vàng", "Xanh lá", "Xanh ngọc",
        "Xanh dương", "Tím", "Tím pastel", "Kem", "Mint", "Xanh băng",
        "Pastel", "Rainbow", "Neon", "Luxury Gold", "Glass", "Film", "Love",
        "Sparkle", "Daisy", "Adaptive", "Wallpaper", "Day & Night", "Custom", "Seasonal", "Minimal")
    val swatches = intArrayOf(0xFFFF9DB9.toInt(), 0xFFFF477A.toInt(), 0xFFFFD052.toInt(),
        0xFF59D05F.toInt(), 0xFF1CB8B5.toInt(), 0xFF52C9FF.toInt(),
        0xFF4161FF.toInt(), 0xFF922AFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF202020.toInt())

    data class Settings(val start: Int, val end: Int, val thickness: Int, val dark: Boolean,
        val accentStart: Int, val accentEnd: Int, val season: Int)

    fun settings(context: Context): Settings {
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val dark = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val accents = if (android.os.Build.VERSION.SDK_INT >= 31)
            context.getColor(android.R.color.system_accent1_200) to context.getColor(android.R.color.system_accent1_600)
        else swatches[2] to swatches[1]
        val month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1
        val season = when (month) { 12 -> 1; 1, 2 -> 2; in 3..5 -> 3; in 6..8 -> 4; else -> 5 }
        return Settings(prefs.getInt("frame_start", swatches[0]), prefs.getInt("frame_end", swatches[6]),
            prefs.getInt("frame_thickness", 3).coerceIn(1, 5), dark, accents.first, accents.second, season)
    }

    fun setCustom(context: Context, start: Int, end: Int, thickness: Int) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
            .putInt("frame_start", start).putInt("frame_end", end)
            .putInt("frame_thickness", thickness.coerceIn(1, 5)).apply()
        LocketXWidgetUpdater.updateAll(context)
    }

    private val colors = arrayOf(
        0xFF9DB9 to 0xFF477A, 0xFFD78F to 0xFF801E,
        0xFFF9B0 to 0xF5E724, 0xBAFFAD to 0x59D05F,
        0x8EFFE4 to 0x1CB8B5, 0x52C9FF to 0x4161FF,
        0xCE9EFF to 0x922AFF, 0xECD7FF to 0xC9A3F4,
        0xFFFDE7 to 0xFFEAB0, 0xE6FFE9 to 0xA8E4BC,
        0xD9F6FF to 0x9DDBFF
    )
    private fun opaque(rgb: Int) = rgb or 0xFF000000.toInt()

    // Sample a fixed grid of the actual center-cropped photo, not the full image.
    private fun adaptive(photo: Bitmap?): IntArray {
        if (photo == null || photo.isRecycled) return intArrayOf(opaque(0xD9F6FF), opaque(0x9DDBFF))
        val side = minOf(photo.width, photo.height)
        val x0 = (photo.width - side) / 2
        val y0 = (photo.height - side) / 2
        val bins = IntArray(12)
        val hue = FloatArray(3)
        for (y in 0..7) for (x in 0..7) {
            android.graphics.Color.colorToHSV(photo.getPixel(x0 + x * (side - 1) / 7, y0 + y * (side - 1) / 7), hue)
            if (hue[1] > .15f && hue[2] > .18f) bins[(hue[0] / 30f).toInt().coerceIn(0, 11)]++
        }
        val index = bins.indices.maxByOrNull { bins[it] } ?: 0
        if (bins[index] == 0) return intArrayOf(opaque(0xEEEEEE), opaque(0x999999))
        val h = index * 30f + 15f
        return intArrayOf(android.graphics.Color.HSVToColor(floatArrayOf(h, .22f, 1f)),
            android.graphics.Color.HSVToColor(floatArrayOf(h, .62f, .87f)))
    }

    fun render(frame: Int, sidePx: Float, cornerRadiusPx: Float, settings: Settings, photo: Bitmap? = null): Bitmap {
        val size = sidePx.toInt().coerceIn(1, 512)
        val side = size.toFloat()
        val radius = (cornerRadiusPx * side / sidePx.coerceAtLeast(1f)).coerceIn(0f, side / 2f)
        val thickness = side * 0.78f * when (frame) {
            17 -> .044f
            16, 14 -> .035f
            26 -> .009f
            CUSTOM -> settings.thickness / 108f
            else -> 3f / 108f
        }
        fun rgb(vararg values: Int) = values.map(::opaque).toIntArray()
        val gradient = when (frame) {
            in 1..11 -> colors[frame - 1].let { rgb(it.first, it.second) }
            12 -> rgb(0xFFD0E5, 0xC6B2FF)
            13 -> rgb(0xFF7697, 0xFFE67B, 0x76DDC9, 0x9C83FF)
            14 -> rgb(0xC8FFF3, 0x00CFA8, 0x55FFD8)
            15 -> rgb(0xFFF1C7, 0xB28229, 0xFFE59E, 0xC0953F)
            16 -> intArrayOf(0xE6FFFFFF.toInt(), 0x33FFFFFF, 0x99FFFFFF.toInt())
            17 -> rgb(0x181818, 0x303030)
            18 -> rgb(0xFFD4E1, 0xFF8DB3)
            19 -> rgb(0xD4DEFA, 0xF8E2AC)
            20 -> rgb(0xFFF6E2, 0xE9DDBF)
            ADAPTIVE -> adaptive(photo)
            22 -> intArrayOf(settings.accentStart, settings.accentEnd)
            23 -> if (settings.dark) rgb(0x4F6189, 0x25263B) else rgb(0xFFF2C7, 0xF8B96D)
            CUSTOM -> intArrayOf(settings.start, settings.end)
            25 -> when (settings.season) {
                1 -> rgb(0xC52A38, 0x287A52)
                2 -> rgb(0xFFCF63, 0xCC2635)
                3 -> rgb(0xFFBDD2, 0xA8E7B4)
                4 -> rgb(0xFFE9A5, 0x68D9E6)
                else -> rgb(0xF8C078, 0xAF633E)
            }
            else -> rgb(0xEEEEEE, 0xEEEEEE)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        fun ring(inset: Float) = android.graphics.Path().apply {
            fillType = android.graphics.Path.FillType.EVEN_ODD
            addRoundRect(0f, 0f, side, side, radius, radius, android.graphics.Path.Direction.CW)
            val innerRadius = (radius - inset).coerceAtLeast(0f)
            addRoundRect(inset, inset, side - inset, side - inset,
                innerRadius, innerRadius, android.graphics.Path.Direction.CW)
        }
        paint.shader = android.graphics.LinearGradient(0f, 0f, side, side, gradient, null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPath(ring(thickness), paint)
        paint.shader = null
        // Clip decorative motifs to the actual photo shape; keep the bottom footer clear.
        val clip = android.graphics.Path().apply {
            addRoundRect(0f, 0f, side, side, radius, radius, android.graphics.Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clip)
        fun mark(x: Float, y: Float, kind: Int, r: Float) {
            val cx = x * side
            val cy = y * side
            val d = r * side
            val path = android.graphics.Path()
            when (kind) {
                18 -> {
                    paint.color = opaque(0xFF9DB9)
                    path.moveTo(cx, cy + d)
                    path.cubicTo(cx - 2*d, cy - .3f*d, cx - d, cy - 1.7f*d, cx, cy - .6f*d)
                    path.cubicTo(cx + d, cy - 1.7f*d, cx + 2*d, cy - .3f*d, cx, cy + d)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                19 -> {
                    paint.shader = android.graphics.RadialGradient(cx, cy, d * 1.9f,
                        0xECFFE6FC.toInt(), 0x00DD8CFF, android.graphics.Shader.TileMode.CLAMP)
                    canvas.drawCircle(cx, cy, d * 1.9f, paint)
                    paint.shader = null
                    paint.color = opaque(0xFFF6FF)
                    path.moveTo(cx, cy-d)
                    path.quadTo(cx+.2f*d, cy-.2f*d, cx+d, cy)
                    path.quadTo(cx+.2f*d, cy+.2f*d, cx, cy+d)
                    path.quadTo(cx-.2f*d, cy+.2f*d, cx-d, cy)
                    path.quadTo(cx-.2f*d, cy-.2f*d, cx, cy-d)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                20 -> {
                    paint.color = opaque(0xFFFFFF)
                    repeat(5) { i ->
                        val a = i * 2.0 * Math.PI / 5.0
                        canvas.drawCircle(cx + (kotlin.math.cos(a)*d*.55).toFloat(),
                            cy + (kotlin.math.sin(a)*d*.55).toFloat(), d*.46f, paint)
                    }
                    paint.color = opaque(0xF6C94A)
                    canvas.drawCircle(cx, cy, d*.38f, paint)
                }
            }
        }
        when (frame) {
            14, 16 -> {
                paint.color = if (frame == 14) 0xBFFFFFFF.toInt() else 0xAAFFFFFF.toInt()
                canvas.drawPath(ring(thickness * .22f), paint)
            }
            17 -> {
                paint.color = opaque(0xDDD8CA)
                for (i in 2..8) {
                    val at = side * i / 10f
                    val s = side*.018f
                    canvas.drawRoundRect(at-s, side*.013f, at+s, side*.031f, s*.25f, s*.25f, paint)
                    canvas.drawRoundRect(at-s, side*.969f, at+s, side*.987f, s*.25f, s*.25f, paint)
                }
            }
            19 -> {
                mark(.14f, .09f, 19, .038f)
                mark(.36f, .035f, 19, .021f)
                mark(.69f, .09f, 19, .046f)
                mark(.88f, .055f, 19, .023f)
                mark(.95f, .31f, 19, .031f)
                mark(.045f, .39f, 19, .028f)
            }
            18, 20 -> {
                mark(.12f,.12f,frame,.046f); mark(.88f,.12f,frame,.046f)
                if (frame != 18) { mark(.045f,.43f,frame,.027f); mark(.955f,.43f,frame,.027f) }
                if (frame == 20) mark(.50f,.035f,frame,.031f)
            }
            25 -> if (settings.season == 1) {
                mark(.12f,.12f,19,.04f); mark(.88f,.12f,19,.04f)
            } else if (settings.season in 2..3) {
                mark(.12f,.12f,20,.04f); mark(.88f,.12f,20,.04f)
            }
        }
        canvas.restore()
        return bitmap
    }
}
