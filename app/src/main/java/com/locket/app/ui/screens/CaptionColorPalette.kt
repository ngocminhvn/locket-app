package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import java.util.Locale

/** Bounded quantizer on the exact cropped upload preview, never on the UI thread.
 * This approximates the reference Lab clustering; its private scoring constants
 * are not known. Every emitted color comes from an actual sampled pixel bin.
 */
internal fun extractCaptionColors(bitmap: Bitmap): List<String> {
    if (bitmap.isRecycled || bitmap.width < 1 || bitmap.height < 1) return emptyList()
    return try {
        val side = minOf(bitmap.width, bitmap.height)
        val left = (bitmap.width - side) / 2
        val top = (bitmap.height - side) / 2
        val bins = linkedMapOf<Int, IntArray>()
        for (y in 0 until 32) for (x in 0 until 32) {
            val pixel = bitmap.getPixel(left + ((x + 0.5) * side / 32).toInt().coerceAtMost(side - 1),
                top + ((y + 0.5) * side / 32).toInt().coerceAtMost(side - 1))
            if (Color.alpha(pixel) < 128) continue
            val red = Color.red(pixel)
            val green = Color.green(pixel)
            val blue = Color.blue(pixel)
            val key = ((red shr 4) shl 8) or ((green shr 4) shl 4) or (blue shr 4)
            val bin = bins.getOrPut(key) { IntArray(4) }
            bin[0]++; bin[1] += red; bin[2] += green; bin[3] += blue
        }
        val result = mutableListOf<Int>()
        val labs = mutableListOf<DoubleArray>()
        for (bin in bins.values.sortedByDescending { it[0] }) {
            val color = Color.rgb(bin[1] / bin[0], bin[2] / bin[0], bin[3] / bin[0])
            val lab = DoubleArray(3)
            ColorUtils.colorToLAB(color, lab)
            if (labs.any { ColorUtils.distanceEuclidean(it, lab) < 12.0 }) continue
            result.add(color); labs.add(lab)
            if (result.size == 5) break
        }
        result.map { String.format(Locale.ROOT, "#%06X", it and 0xFFFFFF) }
    } catch (_: IllegalArgumentException) { emptyList() }
      catch (_: IllegalStateException) { emptyList() }
}
