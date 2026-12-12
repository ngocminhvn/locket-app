package com.locket.app.ui.components

import android.content.Context
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Scale

private val photoBucketsPx = intArrayOf(160, 224, 320, 448, 640, 896, 1080, 1200, 1440, 1600, 1920, 2160)
private const val PHOTO_KEY_PREFIX = "locket:photo:"

private fun photoBucketPx(sizePx: Int): Int = photoBucketsPx.firstOrNull { it >= sizePx } ?: sizePx

/** Round up for the square crop. Keep the signed URL intact for both cache tiers. */
internal fun photoMemoryKey(url: String, sizePx: Int): String =
    "$PHOTO_KEY_PREFIX${photoBucketPx(sizePx)}:$url"

internal fun isPhotoMemoryKeyFor(key: String, url: String): Boolean =
    key.startsWith(PHOTO_KEY_PREFIX) && key.removePrefix(PHOTO_KEY_PREFIX).substringAfter(':') == url

internal fun photoRequest(context: Context, url: String, sizePx: Int): ImageRequest.Builder {
    val bucket = photoBucketPx(sizePx)
    return ImageRequest.Builder(context).data(url.takeIf(String::isNotBlank))
        .size(bucket, bucket)
        .precision(Precision.EXACT)
        .scale(Scale.FILL)
        .memoryCacheKey(photoMemoryKey(url, sizePx))
        .allowHardware(false) // The widget draws these same bitmaps on a software Canvas.
        .crossfade(false)
}
