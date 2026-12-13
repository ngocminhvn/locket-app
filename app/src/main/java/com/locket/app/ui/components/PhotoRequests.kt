package com.locket.app.ui.components

import android.content.Context
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import coil3.size.Precision
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Scale

private val photoBucketsPx = intArrayOf(160, 224, 320, 448, 640, 896, 1080, 1200, 1440, 1600, 1920, 2160)
private const val PHOTO_KEY_PREFIX = "locket:photo:"

private fun photoBucketPx(sizePx: Int): Int = photoBucketsPx.firstOrNull { it >= sizePx } ?: sizePx

// Keep software as the production default until device A/B validates hardware.
internal enum class PhotoRequestPurpose { Ui, SoftwareBitmap }
private const val ENABLE_UI_HARDWARE = false

/** Keep hardware and software memory entries separate; retain full signed URL. */
internal fun photoMemoryKey(url: String, sizePx: Int, hardware: Boolean = false): String =
    "$PHOTO_KEY_PREFIX${photoBucketPx(sizePx)}:${if (hardware) "hw" else "sw"}:$url"

internal fun isPhotoMemoryKeyFor(key: String, url: String): Boolean =
    key.startsWith(PHOTO_KEY_PREFIX) && key.removePrefix(PHOTO_KEY_PREFIX).substringAfter(':').let {
        it == url || it == "sw:$url" || it == "hw:$url"
    }

internal fun photoRequest(context: Context, url: String, sizePx: Int,
    purpose: PhotoRequestPurpose = PhotoRequestPurpose.SoftwareBitmap): ImageRequest.Builder {
    val bucket = photoBucketPx(sizePx)
    val hardware = purpose == PhotoRequestPurpose.Ui && ENABLE_UI_HARDWARE
    return ImageRequest.Builder(context).data(url.takeIf(String::isNotBlank))
        .diskCacheKey(url)
        .size(bucket, bucket)
        .precision(Precision.EXACT)
        .scale(Scale.FILL)
        .memoryCacheKey(photoMemoryKey(url, sizePx, hardware))
        .allowHardware(hardware)
        .crossfade(false)
}

/** Offscreen warming: at most a minimal decode, never a retained bitmap. */
internal fun diskPhotoRequest(context: Context, url: String): ImageRequest =
    ImageRequest.Builder(context).data(url)
        .diskCacheKey(url)
        .size(1, 1)
        .precision(Precision.EXACT)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .allowHardware(false)
        .crossfade(false)
        .build()
