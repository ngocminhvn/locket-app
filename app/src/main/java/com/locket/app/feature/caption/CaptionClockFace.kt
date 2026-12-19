package com.locket.app.feature.caption

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.graphics.Paint

/** Static clock face shared by the Compose caption and the bitmap widget. */
internal class CaptionClockFace(private val time: CaptionClockTime) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, left: Float, top: Float, side: Float) {
        if (side <= 0f) return
        val saved = canvas.save()
        canvas.translate(left, top)
        canvas.scale(side / 24f, side / 24f)
        paint.style = Paint.Style.FILL
        paint.color = 0xFFD9D9D9.toInt()
        canvas.drawCircle(12f, 12f, 12f, paint)
        paint.color = 0xFF353535.toInt()
        paint.strokeCap = Paint.Cap.ROUND
        hand(canvas, time.hourDegrees, 5f, 2.4f)
        hand(canvas, time.minuteDegrees, 6.6f, 2.4f)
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
