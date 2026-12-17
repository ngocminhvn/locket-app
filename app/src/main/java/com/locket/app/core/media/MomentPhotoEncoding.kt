package com.locket.app.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Live storage verification: exactly 1 MiB was rejected; keep encoded files
// slightly below the observed limit. An already-valid original can use the
// full verified exclusive limit without another lossy encode.
internal const val MOMENT_IMAGE_LIMIT = 1_048_576
private const val ENCODE_TARGET = 1_040_000
private val supportedImageTypes = setOf("image/jpeg", "image/png", "image/webp")

/** Read at most the exclusive upload limit, without loading a large original into RAM. */
internal fun readSmallMomentOriginal(input: InputStream): ByteArray? {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return result.toByteArray().takeIf { it.isNotEmpty() }
        if (result.size() + count >= MOMENT_IMAGE_LIMIT) return null
        result.write(buffer, 0, count)
    }
}

private fun validOriginal(bytes: ByteArray): Boolean {
    if (bytes.isEmpty() || bytes.size >= MOMENT_IMAGE_LIMIT) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return bounds.outMimeType in supportedImageTypes && bounds.outWidth > 0 && bounds.outHeight > 0
}

/** Discard excess encoder bytes rather than allocating an unbounded output buffer. */
private class BoundedImageOutput(private val limit: Int) : OutputStream() {
    private val bytes = ByteArrayOutputStream()
    private var exceeded = false
    /** Total bytes the encoder produced, including discarded overflow. */
    var totalBytes = 0L
        private set
    override fun write(b: Int) {
        totalBytes++
        if (exceeded) return
        if (bytes.size() == limit) { exceeded = true; return }
        bytes.write(b)
    }
    override fun write(b: ByteArray, off: Int, len: Int) {
        totalBytes += len
        if (exceeded) return
        if (len > limit - bytes.size()) { exceeded = true; return }
        bytes.write(b, off, len)
    }
    fun result(): ByteArray? = if (exceeded || bytes.size() == 0) null else bytes.toByteArray()
}

private fun encodeWithinLimit(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray? =
    encodeCounted(bitmap, format, quality).first

/** Encoded bytes (null when over target) plus the encoder's total output size. */
private fun encodeCounted(
    bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int
): Pair<ByteArray?, Long> {
    val output = BoundedImageOutput(ENCODE_TARGET)
    check(bitmap.compress(format, quality, output)) { "Không thể mã hóa ảnh" }
    return output.result() to output.totalBytes
}

internal data class PhotoEncodingStats(
    val mode: String,
    val quality: Int?,
    val attempts: Int,
    val elapsedMs: Long
)

/**
 * Preserve verified formats byte-for-byte when possible. Otherwise use the
 * reviewed square frame, try lossless and high-quality WebP first, and reduce
 * resolution only if the current size cannot fit. Never upscale or recycle
 * the review-owned bitmap. All calls belong on a worker dispatcher.
 */
@Suppress("DEPRECATION")
internal suspend fun encodeMomentThumbnail(
    source: Bitmap,
    original: ByteArray? = null,
    onStats: ((PhotoEncodingStats) -> Unit)? = null
): ByteArray {
    val started = if (onStats != null) SystemClock.elapsedRealtime() else 0L
    original?.takeIf(::validOriginal)?.let {
        onStats?.invoke(PhotoEncodingStats("Giữ nguyên file gốc", null, 0, SystemClock.elapsedRealtime() - started))
        return it
    }
    return encodeAdaptive(source, videoThumbnail = false, onStats = onStats, started = started)
}

internal suspend fun encodeVideoMomentThumbnail(source: Bitmap): ByteArray =
    encodeAdaptive(source, videoThumbnail = true)

@Suppress("DEPRECATION")
private suspend fun encodeAdaptive(
    source: Bitmap,
    videoThumbnail: Boolean,
    onStats: ((PhotoEncodingStats) -> Unit)? = null,
    started: Long = 0L
): ByteArray {
    var attempts = 0
    val side = minOf(source.width, source.height)
    require(side > 0)
    val format = when {
        videoThumbnail -> Bitmap.CompressFormat.JPEG
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Bitmap.CompressFormat.WEBP_LOSSY
        else -> Bitmap.CompressFormat.WEBP
    }
    // Camera and gallery already own the decoded frame. Bound the extra
    // working bitmap to avoid huge transient allocations for imported photos.
    var target = minOf(side, 4096)
    while (true) {
        currentCoroutineContext().ensureActive()
        val scale = target.toFloat() / side
        val frame = if (source.width == side && source.height == side && target == side) source
            else Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2,
                side, side, Matrix().apply { setScale(scale, scale) }, true)
        try {
            // Lossless is useful for smaller frames; larger noisy photos are
            // unlikely to fit and would waste an expensive encoding pass.
            if (!videoThumbnail && target <= 2048 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                attempts++
                encodeWithinLimit(frame, Bitmap.CompressFormat.WEBP_LOSSLESS, 80)?.let {
                    onStats?.invoke(PhotoEncodingStats("WebP Lossless", null, attempts, SystemClock.elapsedRealtime() - started))
                    return it
                }
            }
            if (videoThumbnail) {
                for (quality in intArrayOf(85, 75, 65)) {
                    currentCoroutineContext().ensureActive()
                    attempts++
                    encodeWithinLimit(frame, format, quality)?.let { return it }
                }
            } else {
                val context = currentCoroutineContext()
                var selectedQuality: Int? = null
                findPhotoQuality(onSelected = { selectedQuality = it }) { quality ->
                    context.ensureActive()
                    attempts++
                    encodeCounted(frame, format, quality)
                }?.let {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        "WebP Lossy" else "WebP (Android cũ)"
                    onStats?.invoke(PhotoEncodingStats(mode, selectedQuality, attempts, SystemClock.elapsedRealtime() - started))
                    return it
                }
            }
        } finally {
            if (frame !== source) frame.recycle()
        }
        check(target > 1) { "Không thể tạo ảnh nhỏ hơn 1 MiB" }
        target = (target * 0.8f).roundToInt().coerceIn(1, target - 1)
    }
}


// Try maximum quality first. If oversized, predict the fitting quality
// from the q100 output size (ln(size) grows ~linearly with quality) and
// probe there first, then binary-search the remaining ladder interval.
// The interval always contains every not-yet-excluded level and a fitting
// probe still verifies higher levels, so the selected quality is exactly
// the highest fitting ladder level the plain binary search would pick,
// under the same approximate-monotonicity assumption. A wrong prediction
// only costs encodes, never quality. Host benchmark (56 fixtures,
// libwebp): -19% encodes on lossy-search cases, quality parity 56/56.
internal fun findPhotoQuality(
    onSelected: ((Int) -> Unit)? = null,
    encode: (Int) -> Pair<ByteArray?, Long>
): ByteArray? {
    val (maxBytes, maxSize) = encode(100)
    if (maxBytes != null) { onSelected?.invoke(100); return maxBytes }
    val levels = intArrayOf(65, 75, 85, 90, 95)
    val predicted = if (maxSize > ENCODE_TARGET) {
        100.0 - kotlin.math.ln(maxSize.toDouble() / ENCODE_TARGET) / 0.0362
    } else {
        Double.NaN
    }
    var low = 0
    var high = levels.lastIndex
    var best: ByteArray? = null
    var bestQuality = 0
    var first = true
    while (low <= high) {
        val mid = if (first && predicted.isFinite()) {
            var idx = 0
            for (i in levels.indices) if (levels[i] <= predicted + 2.5) idx = i
            idx.coerceIn(low, high)
        } else {
            (low + high) ushr 1
        }
        first = false
        val candidate = encode(levels[mid]).first
        if (candidate == null) high = mid - 1
        else {
            best = candidate
            bestQuality = levels[mid]
            low = mid + 1
        }
    }
    if (best != null) onSelected?.invoke(bestQuality)
    return best
}
