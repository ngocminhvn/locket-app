package com.locket.app.designsystem.ambient

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import coil3.toBitmap
import coil3.imageLoader
import coil3.request.crossfade
import coil3.request.allowHardware
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt
import com.locket.app.core.nativebridge.RustLocketXCore

internal val BackdropFallbackTint = Color(0xFF3D3D3D)
private val BackdropScrim = Color(0xFF0A090B)
internal const val HISTORY_SCRIM = 0.76f
internal const val CONVERSATION_SCRIM = 0.68f
private val colorCache = LruCache<String, Color>(128)
private val backdropEasing = CubicBezierEasing(0.215f, 0.61f, 0.355f, 1f)

@Composable
internal fun rememberMomentColor(url: String?, durationMs: Int = 220): Color {
    val context = LocalContext.current.applicationContext
    var target by remember { mutableStateOf(BackdropFallbackTint) }
    LaunchedEffect(context, url) {
        if (url.isNullOrBlank()) {
            target = BackdropFallbackTint
        } else {
            val next = colorCache.get(url) ?: withContext(Dispatchers.IO) {
                try {
                    val request = ImageRequest.Builder(context).data(url)
                        .size(64).allowHardware(false).crossfade(false)
                    .memoryCachePolicy(CachePolicy.DISABLED).build()
                    val result = context.imageLoader.execute(request) as? SuccessResult
                    result?.image?.toBitmap(64, 64, Bitmap.Config.ARGB_8888)
                        ?.let(::extractMomentColor)?.also { colorCache.put(url, it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            // Failed reads retain the last successful tint; retry on revisit.
            if (next != null) target = next
        }
    }
    val animated by animateColorAsState(target, tween(durationMs, easing = backdropEasing), label = "moment-backdrop-tint")
    return animated
}

/** Local approximation of native BackdropColor, whose exact algorithm is
 * unknown. Extract an un-darkened representative chromatic color from the
 * whole thumbnail. Neutral photos fall back to their average pixel color.
 */
internal fun extractMomentColor(bitmap: Bitmap): Color {
    sampleMomentColorsBitmap(bitmap, listOf(0 until bitmap.height))?.let { return it.single() }
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    return sampleMomentColors(pixels, width, height, listOf(0 until height)).single()
}

/** Rust sampling on the locked bitmap; null keeps the Kotlin path. */
internal fun sampleMomentColorsBitmap(bitmap: Bitmap, rows: List<IntRange>): List<Color>? {
    val regions = IntArray(rows.size * 2)
    rows.forEachIndexed { index, range ->
        regions[index * 2] = range.first
        regions[index * 2 + 1] = range.last + 1
    }
    val colors = com.locket.app.core.nativebridge.RustLocketXCore.sampleColors(bitmap, regions) ?: return null
    if (colors.size != rows.size) return null
    return colors.map { rgb ->
        if (rgb < 0) BackdropFallbackTint
        else Color((rgb shr 16) and 255, (rgb shr 8) and 255, rgb and 255)
    }
}

/** Each pixel's hue and weight are shared by all regions that contain it. */
internal fun sampleMomentColors(
    pixels: IntArray, width: Int, height: Int, rows: List<IntRange>
): List<Color> {
    val accumulators = rows.map { MomentColorAccumulator() }
    val hsv = FloatArray(3)
    val active = IntArray(rows.size)
    for (y in 0 until height) {
        var activeCount = 0
        for (region in rows.indices) {
            if (y in rows[region]) active[activeCount++] = region
        }
        for (x in 0 until width) {
            val pixel = pixels[y * width + x]
            if (AndroidColor.alpha(pixel) < 128) continue
            val r = AndroidColor.red(pixel)
            val g = AndroidColor.green(pixel)
            val b = AndroidColor.blue(pixel)
            val max = maxOf(r, g, b)
            val chroma = (max - minOf(r, g, b)) / 255.0
            val weight = if (max >= 38 && chroma >= 0.025) chroma * sqrt(chroma) else 0.0
            val bin = if (weight > 0.0) {
                AndroidColor.colorToHSV(pixel, hsv)
                (hsv[0] / 15f).toInt().coerceIn(0, 23)
            } else 0
            for (i in 0 until activeCount) accumulators[active[i]].add(r, g, b, bin, weight)
        }
    }
    return accumulators.map { it.color() }
}

private class MomentColorAccumulator {
    private val bins = 24
    private val weights = DoubleArray(bins)
    private val reds = DoubleArray(bins)
    private val greens = DoubleArray(bins)
    private val blues = DoubleArray(bins)
    private var count = 0
    private var sumR = 0L
    private var sumG = 0L
    private var sumB = 0L

    fun add(r: Int, g: Int, b: Int, bin: Int, weight: Double) {
        count++
        sumR += r
        sumG += g
        sumB += b
        if (weight == 0.0) return
        weights[bin] += weight
        reds[bin] += r * weight
        greens[bin] += g * weight
        blues[bin] += b * weight
    }

    fun color(): Color {
        if (count == 0) return BackdropFallbackTint
        if (weights.sum() / count < 0.003) {
            return Color((sumR / count).toInt(), (sumG / count).toInt(), (sumB / count).toInt())
        }
        fun neighborhood(values: DoubleArray, bin: Int): Double =
            values[bin] + 0.65 * (values[(bin + bins - 1) % bins] + values[(bin + 1) % bins])
        val best = (0 until bins).maxByOrNull { neighborhood(weights, it) } ?: return BackdropFallbackTint
        val weight = neighborhood(weights, best)
        if (weight <= 0.0) return BackdropFallbackTint
        return Color(
            (neighborhood(reds, best) / weight).toInt().coerceIn(0, 255),
            (neighborhood(greens, best) / weight).toInt().coerceIn(0, 255),
            (neighborhood(blues, best) / weight).toInt().coerceIn(0, 255)
        )
    }
}

/** The original JS interpolates RGB with gamma=1, not perceptual color space. */
internal fun backdropColor(tint: Color, scrim: Float): Color = Color(
    red = tint.red * (1f - scrim) + BackdropScrim.red * scrim,
    green = tint.green * (1f - scrim) + BackdropScrim.green * scrim,
    blue = tint.blue * (1f - scrim) + BackdropScrim.blue * scrim
)
