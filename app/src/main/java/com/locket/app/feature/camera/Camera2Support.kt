package com.locket.app.feature.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Range
import android.util.Size
import androidx.camera.extensions.ExtensionMode

/** Prefer variable 60 fps when available, then variable 30 fps.
 * Never impose a 30 fps minimum on a dim scene or invent a HAL range. */
internal fun adaptivePhotoPreviewFps(ranges: Collection<Range<Int>>): Range<Int>? =
    ranges.filter { it.lower in 1..29 && it.upper in 30..60 }
        .maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenByDescending { it.lower })

/** The same advertised native capabilities drive Settings and capture requests. */
internal fun nativeLowLightRange(chars: CameraCharacteristics?): Range<Int>? {
    if (Build.VERSION.SDK_INT < 35 || chars == null) return null
    if (chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.contains(
            CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY) != true) return null
    return chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        ?.filter { it.upper <= 30 }
        ?.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
}

internal data class NativeCameraSettingsSupport(
    val front: Boolean, val lowLight: Boolean, val stabilization: Boolean,
    val extensions: Set<Int>
)

internal fun queryNativeCameraSettingsSupport(context: Context): NativeCameraSettingsSupport {
    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val ids = listOfNotNull(selectNativeCameraId(manager, false), selectNativeCameraId(manager, true)).distinct()
    val cameras = ids.mapNotNull { id ->
        runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
    }
    return NativeCameraSettingsSupport(
        front = cameras.any { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT },
        lowLight = cameras.any { nativeLowLightRange(it) != null },
        extensions = if (Build.VERSION.SDK_INT >= 31) {
            listOf(ExtensionMode.HDR, ExtensionMode.NIGHT, ExtensionMode.BOKEH, ExtensionMode.FACE_RETOUCH, ExtensionMode.AUTO)
                .filter { mode -> ids.any { id -> nativeExtensionSpec(manager, id, mode) != null } }.toSet()
        } else emptySet(),
        stabilization = cameras.any { chars ->
            val video = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            val optical = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            video?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true ||
                (Build.VERSION.SDK_INT >= 33 && video?.contains(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true) ||
                optical?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        }
    )
}

internal data class NativeExtensionSpec(
    val mode: Int, val previewSizes: List<Size>, val jpegSizes: List<Size>,
    val keys: Set<CaptureRequest.Key<*>>
)

@android.annotation.TargetApi(31)
internal fun nativeExtensionSpec(manager: CameraManager, id: String, preference: Int): NativeExtensionSpec? {
    if (Build.VERSION.SDK_INT < 31) return null
    val mode = when (preference) {
        ExtensionMode.HDR -> CameraExtensionCharacteristics.EXTENSION_HDR
        ExtensionMode.NIGHT -> CameraExtensionCharacteristics.EXTENSION_NIGHT
        ExtensionMode.BOKEH -> CameraExtensionCharacteristics.EXTENSION_BOKEH
        ExtensionMode.FACE_RETOUCH -> CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH
        ExtensionMode.AUTO -> CameraExtensionCharacteristics.EXTENSION_AUTOMATIC
        else -> return null
    }
    return runCatching {
        val chars = manager.getCameraExtensionCharacteristics(id)
        if (mode !in chars.supportedExtensions) return@runCatching null
        val previews = chars.getExtensionSupportedSizes(mode, SurfaceTexture::class.java)
        val jpegs = chars.getExtensionSupportedSizes(mode, ImageFormat.JPEG)
        if (previews.isEmpty() || jpegs.isEmpty()) return@runCatching null
        val keys: Set<CaptureRequest.Key<*>> = if (Build.VERSION.SDK_INT >= 33)
            chars.getAvailableCaptureRequestKeys(mode) else emptySet()
        NativeExtensionSpec(mode, previews, jpegs, keys)
    }.getOrNull()
}

internal fun selectNativeCameraId(manager: CameraManager, frontCamera: Boolean): String? {
    val wanted = if (frontCamera) {
        CameraCharacteristics.LENS_FACING_FRONT
    } else {
        CameraCharacteristics.LENS_FACING_BACK
    }
    val candidates = manager.cameraIdList.filter { id ->
        manager.getCameraCharacteristics(id)
            .get(CameraCharacteristics.LENS_FACING) == wanted
    }
    if (candidates.isEmpty()) return null
    // Prefer a logical multi-camera / main lens: largest active array with
    // a full hardware level, instead of assuming IDs "0"/"1".
    return candidates.maxByOrNull { id ->
        val chars = manager.getCameraCharacteristics(id)
        val array = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val area = (array?.width()?.toLong() ?: 0L) * (array?.height()?.toLong() ?: 0L)
        val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL,
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> 2L
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> 1L
            else -> 0L
        }
        level * 1_000_000_000_000L + area
    }
}
