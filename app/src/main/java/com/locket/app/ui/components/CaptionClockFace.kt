package com.locket.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.locket.app.model.CaptionClockTime

/** Static clock face shared by the Compose caption and the bitmap widget. */
internal class CaptionClockFace(private val time: CaptionClockTime) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = LinearGradient(0f, 1f, 0f, 23f,
        0xFFF5F5F5.toInt(), 0xFF8C8C8C.toInt(), Shader.TileMode.CLAMP)
    private val dial = LinearGradient(0f, 3f, 0f, 21f,
        0xFFFFFFFF.toInt(), 0xFFE0E0E0.toInt(), Shader.TileMode.CLAMP)

    fun draw(canvas: Canvas, left: Float, top: Float, side: Float) {
        if (side <= 0f) return
        val saved = canvas.save()
        canvas.translate(left, top)
        canvas.scale(side / 24f, side / 24f)
        paint.style = Paint.Style.FILL
        paint.shader = rim
        canvas.drawCircle(12f, 12f, 11.5f, paint)
        paint.shader = null
        paint.color = 0xFF969696.toInt()
        canvas.drawCircle(12f, 12f, 9.9f, paint)
        paint.shader = dial
        canvas.drawCircle(12f, 12f, 9.3f, paint)
        paint.shader = null
        paint.color = 0xFFB0B0B0.toInt()
        paint.strokeWidth = 0.65f
        paint.strokeCap = Paint.Cap.ROUND
        val ticks = canvas.save()
        repeat(12) { index ->
            canvas.drawLine(12f, 3.8f, 12f, if (index % 3 == 0) 5.1f else 4.6f, paint)
            canvas.rotate(30f, 12f, 12f)
        }
        canvas.restoreToCount(ticks)
        paint.color = 0xFF555555.toInt()
        hand(canvas, time.hourDegrees, 5.1f, 1.75f)
        hand(canvas, time.minuteDegrees, 7.5f, 1.15f)
        canvas.drawCircle(12f, 12f, 0.85f, paint)
        canvas.restoreToCount(saved)
    }

    private fun hand(canvas: Canvas, angle: Float, length: Float, stroke: Float) {
        val saved = canvas.save()
        canvas.rotate(angle, 12f, 12f)
        paint.strokeWidth = stroke
        canvas.drawLine(12f, 12f, 12f, 12f - length, paint)
        canvas.restoreToCount(saved)
    }
}

/** Small, demand-driven cache for the static analog dial at its actual display size.
 *  A 12-hour dial has identical artwork for AM and PM; the label stays unchanged.
 *  Never recycle evicted bitmaps while a visible caption might still reference them.
 */
internal object CaptionClockArtwork {
    private data class Key(val minuteOfDial: Int, val pixels: Int)
    private val cache = object : LruCache<Key, Bitmap>(256 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    @Synchronized
    fun get(time: CaptionClockTime, pixels: Int): Bitmap {
        val side = pixels.coerceIn(1, 192)
        val key = Key((time.hour % 12) * 60 + time.minute, side)
        cache.get(key)?.let { return it }
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        CaptionClockFace(time).draw(Canvas(bitmap), 0f, 0f, side.toFloat())
        cache.put(key, bitmap)
        return bitmap
    }
}
