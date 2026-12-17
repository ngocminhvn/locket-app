package com.locket.app.feature.caption

import android.graphics.Canvas
import android.graphics.Bitmap
import android.util.LruCache
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import com.locket.app.core.model.Moment
import com.locket.app.core.model.CaptionWeatherSymbol

/**
 * Small static weather artwork shared by Compose and the bitmap widget.
 * Geometry and shaders are created once per renderer, never inside draw().
 * No frame callbacks, bitmap allocation, animation, or network work.
 */
internal class CaptionWeatherFace(private val symbol: CaptionWeatherSymbol) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val sunFill = gradient(0xFFFFF29A.toInt(), 0xFFFFB92F.toInt(), 3f, 28f)
    private val cloudFill = gradient(0xFFFFFFFF.toInt(), 0xFFD0DCE9.toInt(), 5f, 29f)
    private val stormFill = gradient(0xFFE7EDF8.toInt(), 0xFF9BAFC9.toInt(), 5f, 29f)
    private val moonFill = gradient(0xFFFFFBE5.toInt(), 0xFFB4C7F0.toInt(), 2f, 29f)

    // All artwork uses a 32x32 logical view box with room for antialiased edges.
    private val cloud = Path().apply {
        moveTo(8f, 26f)
        cubicTo(0f, 26f, 0f, 15f, 8f, 14f)
        cubicTo(9f, 5f, 22f, 4f, 25f, 14f)
        cubicTo(33f, 14f, 34f, 26f, 25f, 26f)
        close()
    }
    private val crescent = Path().apply {
        moveTo(20f, 3f)
        cubicTo(8f, 1f, 2f, 12f, 7f, 22f)
        cubicTo(12f, 32f, 26f, 31f, 29f, 20f)
        cubicTo(16f, 24f, 11f, 11f, 20f, 3f)
        close()
    }
    private val bolt = Path().apply {
        moveTo(16f, 17f); lineTo(10f, 25f); lineTo(16f, 25f)
        lineTo(14f, 31f); lineTo(24f, 21f); lineTo(18f, 21f)
        lineTo(20f, 17f); close()
    }
    private val breeze = Path().apply {
        moveTo(3f, 9f); lineTo(20f, 9f)
        cubicTo(26f, 9f, 26f, 2f, 20f, 3f)
        moveTo(2f, 16f); lineTo(26f, 16f)
        cubicTo(33f, 16f, 33f, 24f, 27f, 24f)
        moveTo(6f, 23f); lineTo(17f, 23f)
        cubicTo(23f, 23f, 23f, 30f, 17f, 29f)
    }
    private val spiral = Path().apply {
        moveTo(4f, 15f)
        cubicTo(5f, 3f, 21f, 0f, 27f, 9f)
        cubicTo(35f, 22f, 17f, 31f, 9f, 23f)
        cubicTo(2f, 16f, 12f, 7f, 19f, 12f)
        cubicTo(25f, 17f, 17f, 23f, 13f, 18f)
    }

    fun draw(canvas: Canvas, left: Float, top: Float, side: Float) {
        if (side <= 0f) return
        val saved = canvas.save()
        canvas.translate(left, top)
        canvas.scale(side / 32f, side / 32f)
        when (symbol) {
            CaptionWeatherSymbol.SUN -> sun(canvas, 16f, 16f, 1f)
            CaptionWeatherSymbol.CLOUD -> cloud(canvas, 0f, 0f, 1f)
            CaptionWeatherSymbol.PARTLY_CLOUDY -> {
                sun(canvas, 23f, 10f, .64f); cloud(canvas, 0f, 6f, .88f)
            }
            CaptionWeatherSymbol.MOON -> {
                moon(canvas, 0f, 0f, 1f)
                star(canvas, 27f, 6f, 2.5f)
            }
            CaptionWeatherSymbol.CLOUD_MOON -> {
                moon(canvas, 9f, -1f, .75f); cloud(canvas, 0f, 7f, .88f)
            }
            CaptionWeatherSymbol.RAIN, CaptionWeatherSymbol.DRIZZLE, CaptionWeatherSymbol.HEAVY_RAIN,
            CaptionWeatherSymbol.SUN_RAIN -> {
                if (symbol == CaptionWeatherSymbol.SUN_RAIN) sun(canvas, 24f, 8f, .55f)
                cloud(canvas, 1f, -4f, .94f, symbol == CaptionWeatherSymbol.HEAVY_RAIN)
                val count = if (symbol == CaptionWeatherSymbol.DRIZZLE) 2 else 3
                val length = if (symbol == CaptionWeatherSymbol.DRIZZLE) 3f else 6f
                for (i in 0 until count) rain(canvas, 10f + i * 7f, 23f, length)
            }
            CaptionWeatherSymbol.THUNDER, CaptionWeatherSymbol.THUNDER_RAIN -> {
                cloud(canvas, 0f, -4f, 1f, true)
                if (symbol == CaptionWeatherSymbol.THUNDER_RAIN) {
                    rain(canvas, 6f, 23f, 5f); rain(canvas, 29f, 23f, 5f)
                }
                solid(0xFFFFD54F.toInt()); canvas.drawPath(bolt, paint)
            }
            CaptionWeatherSymbol.SNOW, CaptionWeatherSymbol.SUN_SNOW -> {
                if (symbol == CaptionWeatherSymbol.SUN_SNOW) sun(canvas, 24f, 8f, .55f)
                cloud(canvas, 0f, -4f, 1f)
                snow(canvas, 8f, 27f, 3f); snow(canvas, 16f, 25f, 3f); snow(canvas, 24f, 27f, 3f)
            }
            CaptionWeatherSymbol.SLEET, CaptionWeatherSymbol.HAIL -> {
                cloud(canvas, 0f, -4f, 1f)
                if (symbol == CaptionWeatherSymbol.SLEET) {
                    rain(canvas, 10f, 23f, 6f); snow(canvas, 18f, 27f, 3f); rain(canvas, 27f, 23f, 6f)
                } else {
                    solid(0xFFD9F2FF.toInt())
                    canvas.drawCircle(8f, 26f, 2f, paint); canvas.drawCircle(16f, 29f, 2f, paint)
                    canvas.drawCircle(24f, 26f, 2f, paint)
                }
            }
            CaptionWeatherSymbol.WIND -> wind(canvas)
            CaptionWeatherSymbol.WIND_SNOW -> {
                val s = canvas.save(); canvas.scale(.75f, .75f); wind(canvas); canvas.restoreToCount(s)
                snow(canvas, 25f, 25f, 5f)
            }
            CaptionWeatherSymbol.FOG, CaptionWeatherSymbol.SUN_HAZE -> {
                if (symbol == CaptionWeatherSymbol.SUN_HAZE) sun(canvas, 16f, 12f, .72f)
                else cloud(canvas, 2f, -5f, .88f)
                stroke(0xFFE0E9F0.toInt(), 2.5f)
                canvas.drawLine(4f, 23f, 28f, 23f, paint)
                canvas.drawLine(8f, 29f, 24f, 29f, paint)
            }
            CaptionWeatherSymbol.SUNRISE, CaptionWeatherSymbol.SUNSET -> horizon(canvas)
            CaptionWeatherSymbol.COLD -> {
                stroke(0xFFDFF5FF.toInt(), 3f)
                canvas.drawLine(9f, 5f, 9f, 23f, paint)
                solid(0xFF8FD8FF.toInt()); canvas.drawCircle(9f, 25f, 5f, paint)
                snow(canvas, 23f, 11f, 6f)
            }
            CaptionWeatherSymbol.STORM -> {
                stroke(0xFFE4EBF8.toInt(), 3.1f); canvas.drawPath(spiral, paint)
            }
        }
        canvas.restoreToCount(saved)
    }

    private fun gradient(start: Int, end: Int, top: Float, bottom: Float) =
        LinearGradient(0f, top, 0f, bottom, start, end, Shader.TileMode.CLAMP)

    private fun solid(color: Int) {
        paint.shader = null; paint.style = Paint.Style.FILL; paint.color = color
    }

    private fun stroke(color: Int, width: Float) {
        solid(color); paint.style = Paint.Style.STROKE; paint.strokeWidth = width
    }

    private fun fill(shader: Shader) {
        solid(0xFFFFFFFF.toInt()); paint.shader = shader
    }

    private fun sun(canvas: Canvas, x: Float, y: Float, scale: Float) {
        val s = canvas.save()
        canvas.translate(x, y); canvas.scale(scale, scale)
        stroke(0xFFFFD660.toInt(), 2.3f)
        val rays = canvas.save()
        repeat(8) {
            canvas.drawLine(0f, -14f, 0f, -11f, paint)
            canvas.rotate(45f)
        }
        canvas.restoreToCount(rays)
        canvas.translate(-16f, -16f)
        fill(sunFill); canvas.drawCircle(16f, 16f, 8.8f, paint)
        canvas.restoreToCount(s)
    }

    private fun cloud(canvas: Canvas, x: Float, y: Float, scale: Float, dark: Boolean = false) {
        val s = canvas.save()
        canvas.translate(x, y); canvas.scale(scale, scale)
        fill(if (dark) stormFill else cloudFill); canvas.drawPath(cloud, paint)
        canvas.restoreToCount(s)
    }

    private fun moon(canvas: Canvas, x: Float, y: Float, scale: Float) {
        val s = canvas.save()
        canvas.translate(x, y); canvas.scale(scale, scale)
        fill(moonFill); canvas.drawPath(crescent, paint)
        canvas.restoreToCount(s)
    }

    private fun star(canvas: Canvas, x: Float, y: Float, r: Float) {
        stroke(0xFFFFE9A3.toInt(), 1.5f)
        canvas.drawLine(x - r, y, x + r, y, paint)
        canvas.drawLine(x, y - r, x, y + r, paint)
    }

    private fun rain(canvas: Canvas, x: Float, y: Float, length: Float) {
        stroke(0xFFA9DEFF.toInt(), 2.5f)
        canvas.drawLine(x, y, x - length * .45f, y + length, paint)
    }

    private fun snow(canvas: Canvas, x: Float, y: Float, r: Float) {
        stroke(0xFFE5F8FF.toInt(), 1.5f)
        val s = canvas.save()
        canvas.translate(x, y)
        repeat(3) {
            canvas.drawLine(0f, -r, 0f, r, paint)
            canvas.rotate(60f)
        }
        canvas.restoreToCount(s)
    }

    private fun wind(canvas: Canvas) {
        stroke(0xFFE3EFF7.toInt(), 2.8f); canvas.drawPath(breeze, paint)
    }

    private fun horizon(canvas: Canvas) {
        val s = canvas.save()
        canvas.clipRect(0f, 0f, 32f, 21f)
        sun(canvas, 16f, 19f, .9f)
        canvas.restoreToCount(s)
        stroke(0xFFFFE1BC.toInt(), 2.2f)
        canvas.drawLine(3f, 23f, 29f, 23f, paint)
        canvas.drawLine(8f, 29f, 24f, 29f, paint)
        stroke(0xFFFFFFFF.toInt(), 1.8f)
        val up = symbol == CaptionWeatherSymbol.SUNRISE
        val tip = if (up) 14f else 19f
        val end = if (up) 19f else 14f
        canvas.drawLine(12f, end, 16f, tip, paint)
        canvas.drawLine(16f, tip, 20f, end, paint)
    }
}

/** Rasterize each static icon once at its actual pixel size; reuse across Moment pages.
 *  Eviction releases only the cache reference, since a visible Image may still use it.
 */
internal object CaptionWeatherArtwork {
    private data class Key(val symbol: CaptionWeatherSymbol, val pixels: Int)
    private val cache = object : LruCache<Key, Bitmap>(512 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    @Synchronized
    fun get(symbol: CaptionWeatherSymbol, pixels: Int): Bitmap {
        val side = pixels.coerceIn(1, 192)
        val key = Key(symbol, side)
        cache.get(key)?.let { return it }
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        CaptionWeatherFace(symbol).draw(Canvas(bitmap), 0f, 0f, side.toFloat())
        cache.put(key, bitmap)
        return bitmap
    }
}
