package com.locket.app.feature.caption

import android.graphics.Bitmap
import android.graphics.Color
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlin.math.*

private data class PalettePoint(val rgb: Int, val weight: Int, val lab: DoubleArray)
private val linearTable = DoubleArray(256) { v ->
    val x = v / 255.0
    if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
}
private fun linear(v: Int): Double = linearTable[v]
private fun srgb(v: Double): Int = ((if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1.0 / 2.4) - 0.055) * 255).roundToInt().coerceIn(0, 255)
private fun lab(rgb: Int): DoubleArray {
    val r = linear(rgb shr 16 and 255); val g = linear(rgb shr 8 and 255); val b = linear(rgb and 255)
    val l = Math.cbrt(0.4122214708*r + 0.5363325363*g + 0.0514459929*b)
    val m = Math.cbrt(0.2119034982*r + 0.6806995451*g + 0.1073969566*b)
    val s = Math.cbrt(0.0883024619*r + 0.2817188376*g + 0.6299787005*b)
    return doubleArrayOf(0.2104542553*l + 0.7936177850*m - 0.0040720468*s,
        1.9779984951*l - 2.4285922050*m + 0.4505937099*s,
        0.0259040371*l + 0.7827717662*m - 0.8086757660*s)
}
private fun distance(a: DoubleArray, b: DoubleArray): Double =
    (a[0]-b[0]).let { it*it } + (a[1]-b[1]).let { it*it } + (a[2]-b[2]).let { it*it }
private fun luminance(rgb: Int) = 0.299*(rgb shr 16 and 255) + 0.587*(rgb shr 8 and 255) + 0.114*(rgb and 255)
private fun hue(rgb: Int): FloatArray = FloatArray(3).also { Color.colorToHSV(rgb or 0xff000000.toInt(), it) }
private fun hueGroup(h: Float): Int = when { h < 20 || h >= 345 -> 0; h < 50 -> 1; h < 85 -> 2; h < 170 -> 3; h < 280 -> 4; else -> 5 }

/** Reference-inspired Oklab Lloyd clustering, deliberately capped at a 96x96 sample to
 * bound mobile work. No additional bitmap or network I/O, always returns five actual
 * colour representatives when any opaque-enough pixels exist. */
internal suspend fun extractCaptionColors(bitmap: Bitmap): List<String> {
    val coroutine = currentCoroutineContext()
    if (bitmap.isRecycled || bitmap.width < 1 || bitmap.height < 1) return emptyList()
    return try {
        val side = minOf(bitmap.width, bitmap.height)
        val left = (bitmap.width-side)/2; val top = (bitmap.height-side)/2
        val n = minOf(96, side)
        val histogram = linkedMapOf<Int, Int>()
        for (y in 0 until n) {
            coroutine.ensureActive()
            for (x in 0 until n) {
            val pixel = bitmap.getPixel(left + ((x+0.5)*side/n).toInt().coerceAtMost(side-1),
                top + ((y+0.5)*side/n).toInt().coerceAtMost(side-1))
            if (Color.alpha(pixel) < 13) continue
            val rgb = pixel and 0xffffff
            histogram[rgb] = (histogram[rgb] ?: 0) + 1
            }
        }
        if (histogram.isEmpty()) return emptyList()
        val points = histogram.entries.map { PalettePoint(it.key, it.value, lab(it.key)) }
        val k = minOf(24, points.size)
        val seeds = mutableListOf(points.maxBy { it.weight }.lab.copyOf())
        val nearest = DoubleArray(points.size) { Double.MAX_VALUE }
        while (seeds.size < k) {
            coroutine.ensureActive()
            val latest = seeds.last()
            for (i in points.indices) nearest[i] = minOf(nearest[i], distance(points[i].lab, latest))
            val next = points.indices.maxBy { nearest[it] }
            seeds.add(points[next].lab.copyOf())
        }
        val assignments = IntArray(points.size)
        val sums = Array(k) { DoubleArray(4) }
        repeat(10) {
            coroutine.ensureActive()
            sums.forEach { it.fill(0.0) }
            for (i in points.indices) {
                val point = points[i]
                var best = 0; var bestDistance = Double.MAX_VALUE
                for (c in seeds.indices) {
                    val d = distance(point.lab, seeds[c])
                    if (d < bestDistance) { bestDistance = d; best = c }
                }
                assignments[i] = best
                val sum = sums[best]
                sum[0] += point.lab[0]*point.weight; sum[1] += point.lab[1]*point.weight
                sum[2] += point.lab[2]*point.weight; sum[3] += point.weight
            }
            for (c in seeds.indices) if (sums[c][3] > 0) seeds[c] = DoubleArray(3) { sums[c][it]/sums[c][3] }
        }
        val rgbSums = Array(k) { DoubleArray(4) }
        for (i in points.indices) {
            val point = points[i]; val sum = rgbSums[assignments[i]]; val w = point.weight
            sum[0] += linear(point.rgb shr 16 and 255)*w; sum[1] += linear(point.rgb shr 8 and 255)*w
            sum[2] += linear(point.rgb and 255)*w; sum[3] += w
        }
        val candidates = rgbSums.filter { it[3] > 0 }.map { sum ->
            PalettePoint((srgb(sum[0]/sum[3]) shl 16) or (srgb(sum[1]/sum[3]) shl 8) or srgb(sum[2]/sum[3]), sum[3].toInt(), doubleArrayOf())
        }.sortedByDescending { it.weight }.map { it.copy(lab = lab(it.rgb)) }
        val merged = mutableListOf<PalettePoint>()
        for (point in candidates) {
            val i = merged.indexOfFirst { distance(it.lab, point.lab) < 0.03*0.03 }
            if (i < 0) merged.add(point)
            else {
                val old = merged[i]; val w = old.weight + point.weight
                fun mix(shift: Int) = srgb((linear(old.rgb shr shift and 255)*old.weight + linear(point.rgb shr shift and 255)*point.weight)/w)
                val rgb = (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
                merged[i] = PalettePoint(rgb,w,lab(rgb))
            }
        }
        val pool = merged.filter { luminance(it.rgb) >= 60 }.ifEmpty { merged }.toMutableList()
        val picked = mutableListOf<PalettePoint>()
        val total = points.sumOf { it.weight }.toDouble()
        while (pool.isNotEmpty() && picked.size < 5) {
            val next = pool.maxBy { candidate ->
                val diversity = if (picked.isEmpty()) 0.0 else sqrt(picked.minOf { distance(it.lab,candidate.lab) })
                0.2*candidate.weight/total + 0.8*minOf(1.0,diversity/0.5)
            }
            picked.add(next); pool.remove(next)
        }
        val hsv = picked.associate { it.rgb to hue(it.rgb) }
        val result = picked.sortedWith(compareBy<PalettePoint> { hsv.getValue(it.rgb)[1] < 0.08f }
            .thenBy { hueGroup(hsv.getValue(it.rgb)[0]) }.thenBy { luminance(it.rgb) }
            .thenBy { hsv.getValue(it.rgb)[0] }.thenBy { it.rgb }).map { String.format(Locale.ROOT,"#%06X",it.rgb) }.toMutableList()
        while (result.isNotEmpty() && result.size < 5) result.add(result.last())
        result
    } catch (e: CancellationException) { throw e }
      catch (_: IllegalArgumentException) { emptyList() }
      catch (_: IllegalStateException) { emptyList() }
}
