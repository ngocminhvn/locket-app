package com.locket.app.feature.camera

import androidx.compose.runtime.*
import com.locket.app.feature.capture.GalleryCropSource
import com.locket.app.feature.capture.SquareCrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** Only bytes already prepared for the outbox are eligible for the final review. */
internal fun decodePostedPhoto(bytes: ByteArray, displaySide: Int): Bitmap {
    require(displaySide > 0)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= displaySide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: error("Không giải mã được ảnh chuẩn bị gửi")
}

internal class ReviewSelection(
    val source: GalleryCropSource?,
    val failed: Boolean,
    val retry: () -> Unit
)

@Composable
internal fun rememberReviewSelection(
    gallerySource: GalleryCropSource?,
    crop: SquareCrop?,
    adjustingCrop: Boolean
): ReviewSelection {
    var cropResult by remember(gallerySource) { mutableStateOf<Pair<SquareCrop, GalleryCropSource>?>(null) }
    var cropFailed by remember(gallerySource, crop) { mutableStateOf(false) }
    var cropRetry by remember(gallerySource) { mutableIntStateOf(0) }
    LaunchedEffect(gallerySource, crop, adjustingCrop, cropRetry) {
        if (gallerySource == null || crop == null || adjustingCrop || cropResult?.first == crop) return@LaunchedEffect
        var unpublished: Bitmap? = null
        try {
            val image = checkNotNull(gallerySource.image)
            cropResult = null
            val selected = withContext(Dispatchers.IO) {
                image.select(gallerySource.bitmap, crop).also {
                    if (it.bitmap !== gallerySource.bitmap) unpublished = it.bitmap
                }
            }
            cropResult = crop to selected
            unpublished = null
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { cropFailed = true }
        finally { unpublished?.recycle() }
    }
    val selection = cropResult?.takeIf { it.first == crop && !adjustingCrop }?.second
    return ReviewSelection(selection, cropFailed) { cropFailed = false; cropRetry++ }
}
