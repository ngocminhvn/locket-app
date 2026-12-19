package com.locket.app.core.model

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.text.Normalizer

/** One visual fallback for Compose and RemoteViews. No I/O or synthetic URL. */
internal object AvatarFallback {
    private val wordPattern = Regex("[\\p{L}\\p{M}\\u200C\\u200D]+")
    private val graphemePattern = Regex("\\X")
    private val letterPattern = Regex("\\p{L}")

    // Count user-visible Unicode grapheme clusters, not UTF-16 code units.
    // Uppercase initials without changing the original name, script or marks.
    fun initials(name: String): String {
        val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
        val words = wordPattern.findAll(normalized)
            .map { word -> graphemePattern.findAll(word.value)
                .map { it.value }.filter { letterPattern.containsMatchIn(it) }
                .take(2).toList() }
            .filter { it.isNotEmpty() }.take(2).toList()
        return when {
            words.size >= 2 -> words.joinToString("") { it.first().uppercase(java.util.Locale.ROOT) }
            words.size == 1 -> words.first().take(2).joinToString("") { it.uppercase(java.util.Locale.ROOT) }
            else -> "?"
        }
    }

    private val typeface by lazy { Typeface.create("sans-serif-rounded", Typeface.BOLD) }
    private val appTypeface by lazy { Typeface.create("sans-serif", Typeface.BOLD) }

    class Drawing(private val letters: String, private val widget: Boolean = false, font: Typeface? = null) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = if (widget) AvatarFallback.typeface else (font ?: AvatarFallback.appTypeface)
            textAlign = Paint.Align.CENTER
        }
        private var configuredFace = 0f
        private var baselineOffset = 0f

        fun draw(canvas: Canvas, side: Float, backgroundColor: Int? = null, drawRing: Boolean = false) {
            val center = side / 2f
            // The outer stroke and gap each occupy 1/28 of the diameter.
            val face = if (drawRing) side * 6f / 7f else side
            if (face != configuredFace) {
                configuredFace = face
                paint.textSize = face * if (widget) 0.32f else 0.38f
                val width = paint.measureText(letters)
                if (width > face * 0.65f) paint.textSize *= face * 0.65f / width
                val metrics = paint.fontMetrics
                baselineOffset = -(metrics.ascent + metrics.descent) / 2f
            }
            val background = backgroundColor ?: Color.rgb(56, 55, 55) // LocketXAvatarBg
            if (drawRing) {
                paint.color = background
                canvas.drawCircle(center, center, center, paint)
                paint.color = Color.rgb(36, 36, 36)
                canvas.drawCircle(center, center, center - side / 28f, paint)
            }
            paint.color = background
            canvas.drawCircle(center, center, face / 2f, paint)
            paint.color = when {
                backgroundColor == null || background == Color.TRANSPARENT -> Color.rgb(160, 160, 160)
                else -> initialsColor(background)
            }
            canvas.drawText(letters, center, center + baselineOffset, paint)
        }
    }

    // Keep initials readable against the changing ambient tint without tinting real photos.
    private fun initialsColor(background: Int): Int {
        val light = Color.luminance(background) < 0.18f
        val target = if (light) 255 else 0
        val contrast = if (light) 0.60f else 0.75f
        fun channel(value: Int) = (value + (target - value) * contrast).toInt()
        return Color.rgb(channel(Color.red(background)), channel(Color.green(background)), channel(Color.blue(background)))
    }

    fun bitmap(name: String, size: Int = 192, widget: Boolean = false): Bitmap {
        val side = size.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        Drawing(initials(name), widget).draw(Canvas(bitmap), side.toFloat())
        return bitmap
    }
}
