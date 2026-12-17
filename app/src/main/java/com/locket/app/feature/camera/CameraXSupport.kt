package com.locket.app.feature.camera

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect as AndroidRect
import android.graphics.RectF
import android.util.Size as AndroidSize
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.PreviewView
import androidx.camera.video.*
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToInt

internal class CameraCapabilities(info: CameraInfo) {
    val hasFlash by lazy(LazyThreadSafetyMode.NONE) { info.hasFlashUnit() }
    val lowLightBoost by lazy(LazyThreadSafetyMode.NONE) { info.isLowLightBoostSupported }
    val stabilization by lazy(LazyThreadSafetyMode.NONE) { Preview.getPreviewCapabilities(info).isStabilizationSupported }
    val videoCapabilities by lazy(LazyThreadSafetyMode.NONE) { Recorder.getVideoCapabilities(info) }
    val hlgVideo by lazy(LazyThreadSafetyMode.NONE) {
        DynamicRange.HLG_10_BIT in videoCapabilities.supportedDynamicRanges
    }
}

internal class CameraControlUpdates {
    val signal = Channel<Unit>(Channel.CONFLATED)
    var zoom: Float? = null
    var exposure: Int? = null
    var zoomRequest: ListenableFuture<Void>? = null
    var exposureRequest: ListenableFuture<Int>? = null
}

// Ratios are hardware-reported zoom bounds, not a claim of optical lens availability.
internal fun cameraQuickZoomRatios(min: Float, max: Float): List<Float> {
    val values = mutableListOf<Float>()
    if (min < 0.99f) values += min
    values += listOf(1f, 2f, 3f, 5f).filter { it in min..max }
    if (values.isEmpty()) values += min
    if (max > values.last() + 0.1f && values.size < 5) values += max
    return values.distinct()
}

internal fun formatCameraZoom(ratio: Float): String =
    String.format(java.util.Locale.US, "%.1f", ratio).removeSuffix(".0") + "×"

// CameraX transforms are expressed in sensor coordinates and unrotated image
// buffer coordinates. Save only geometry, never a second preview bitmap.
internal fun visiblePreviewSensorRegion(view: PreviewView): RectF? {
    if (view.width <= 0 || view.height <= 0 ||
        view.previewStreamState.value != PreviewView.StreamState.STREAMING) return null
    val sensorToView = view.sensorToViewTransform ?: return null
    val viewToSensor = Matrix()
    if (!sensorToView.invert(viewToSensor)) return null
    val region = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
    if (!viewToSensor.mapRect(region) || region.isEmpty ||
        !region.left.isFinite() || !region.top.isFinite() ||
        !region.right.isFinite() || !region.bottom.isFinite()) return null
    return region
}

internal fun stillCropForPreview(image: ImageProxy, previewSensorRegion: RectF?): AndroidRect {
    val fallback = AndroidRect(image.cropRect)
    if (previewSensorRegion == null) return fallback
    val mapped = RectF(previewSensorRegion)
    if (!image.imageInfo.sensorToBufferTransformMatrix.mapRect(mapped) ||
        mapped.isEmpty || !mapped.left.isFinite() || !mapped.top.isFinite() ||
        !mapped.right.isFinite() || !mapped.bottom.isFinite()) return fallback

    // Metadata may be unavailable/inconsistent on OEM extension sessions.
    // Do not invent a zoom or crop a small sliver if the regions do not agree.
    val expectedArea = mapped.width() * mapped.height()
    if (!expectedArea.isFinite() || expectedArea <= 0f ||
        !mapped.intersect(RectF(fallback)) ||
        mapped.width() * mapped.height() < expectedArea * 0.98f) return fallback

    val crop = AndroidRect(
        mapped.left.roundToInt(), mapped.top.roundToInt(),
        mapped.right.roundToInt(), mapped.bottom.roundToInt()
    )
    if (crop.isEmpty) return fallback
    android.util.Log.d("LocketXCamera", "still viewport crop: $fallback -> $crop")
    return crop
}

internal fun imageProxyToBitmap(
    image: ImageProxy, mirror: Boolean, bytes: ByteArray, rect: AndroidRect
): Bitmap {
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error("Không giải mã được ảnh JPEG")

    // The effective crop is expressed in the unrotated buffer coordinates.
    val scaleX = source.width.toFloat() / image.width
    val scaleY = source.height.toFloat() / image.height
    val left = (rect.left * scaleX).toInt().coerceIn(0, source.width - 1)
    val top = (rect.top * scaleY).toInt().coerceIn(0, source.height - 1)
    val right = (rect.right * scaleX).toInt().coerceIn(left + 1, source.width)
    val bottom = (rect.bottom * scaleY).toInt().coerceIn(top + 1, source.height)
    // Center-crop in sensor coordinates first (square is rotation invariant).
    // Combine rotation and optional horizontal mirror in one bitmap operation.
    val side = minOf(right - left, bottom - top)
    val x = left + (right - left - side) / 2
    val y = top + (bottom - top - side) / 2
    val transform = Matrix().apply {
        postRotate(image.imageInfo.rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    return try {
        Bitmap.createBitmap(source, x, y, side, side, transform, true).also {
            if (it !== source) source.recycle()
        }
    } catch (e: Exception) {
        source.recycle()
        throw e
    }
}

internal fun cameraPhotoResolutionSelector(highQuality: Boolean): ResolutionSelector =
    ResolutionSelector.Builder()
        .setResolutionStrategy(
            if (highQuality) {
                // Prefer a typical 12 MP 4:3 sensor output (about 3072 px square).
                // Prefer a nearby smaller size rather than a very large sensor mode.
                ResolutionStrategy(AndroidSize(4096, 3072), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            } else {
                ResolutionStrategy(AndroidSize(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            }
        )
        .build()

// CameraX may return an empty transparent bitmap when the surface copy fails.
// Opaque black is a valid camera frame, e.g. in a dark room.
internal fun hasPreviewPixels(bitmap: Bitmap): Boolean =
    bitmap.width > 0 && bitmap.height > 0 &&
        (bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) ushr 24 != 0 ||
            bitmap.getPixel(bitmap.width / 4, bitmap.height / 4) ushr 24 != 0 ||
            bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height * 3 / 4) ushr 24 != 0)

// Main-thread-only release handles, retained across CameraScreen instances.
// Never retain a CameraDevice, View, Activity or media in this gate.
internal object CameraReleaseGate {
    var native: CompletableDeferred<Boolean>? = null
    var cameraX: CompletableDeferred<Boolean>? = null
}

internal class CameraSessionConfigurationException(cause: IllegalArgumentException) : Exception(cause.message, cause)

/** Observe hardware closure on the main thread; unbind alone is not proof. */
internal fun awaitCameraXRelease(info: CameraInfo?, unbind: () -> Unit): CompletableDeferred<Boolean> {
    val released = CompletableDeferred<Boolean>()
    val state = info?.cameraState
    if (state == null) {
        unbind()
        released.complete(false)
        return released
    }
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    lateinit var observer: androidx.lifecycle.Observer<androidx.camera.core.CameraState>
    val timeout = Runnable {
        state.removeObserver(observer)
        released.complete(false)
    }
    observer = androidx.lifecycle.Observer { value ->
        if (value.type == androidx.camera.core.CameraState.Type.CLOSED) {
            state.removeObserver(observer)
            handler.removeCallbacks(timeout)
            released.complete(true)
        }
    }
    unbind()
    handler.postDelayed(timeout, 8_000L)
    state.observeForever(observer)
    return released
}

internal fun camera2ZoomState(ratio: Float, min: Float, max: Float): ZoomState = object : ZoomState {
    override fun getZoomRatio(): Float = ratio
    override fun getMinZoomRatio(): Float = min
    override fun getMaxZoomRatio(): Float = max
    override fun getLinearZoom(): Float =
        if (max > min) ((ratio - min) / (max - min)).coerceIn(0f, 1f) else 0f
}

/** Decode a Camera2 still JPEG to the same center-square review bitmap the
 * CameraX still path produces, applying rotation and optional mirror once. */
internal fun jpegBytesToSquareBitmap(bytes: ByteArray, rotationDegrees: Int, mirror: Boolean): Bitmap {
    val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        ?: error("Không giải mã được ảnh JPEG")
    val side = minOf(source.width, source.height)
    val x = (source.width - side) / 2
    val y = (source.height - side) / 2
    val transform = Matrix().apply {
        postRotate(rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
    return try {
        Bitmap.createBitmap(source, x, y, side, side, transform, true).also {
            if (it !== source) source.recycle()
        }
    } catch (e: Exception) {
        source.recycle()
        throw e
    }
}
