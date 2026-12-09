package com.locket.app.ui.screens

// Stable persisted values, independent of enum names or ordinal positions.
internal enum class CameraEnginePreference(val storedValue: String) {
    AUTO("auto"), CAMERAX("camerax"), CAMERA2("camera2");

    companion object {
        fun fromStoredValue(value: String?): CameraEnginePreference =
            entries.firstOrNull { it.storedValue == value } ?: AUTO
    }
}

internal enum class CameraBackend { CAMERAX, CAMERA2 }

internal enum class CameraOpenFailure {
    BACKEND_UNSUPPORTED, SESSION_CONFIGURATION, PREVIEW_TIMEOUT,
    PERMISSION, CAMERA_IN_USE, CAMERA_DISABLED, DISCONNECTED, CANCELLED, UNKNOWN
}

internal fun CameraEnginePreference.initialBackend(): CameraBackend = when (this) {
    CameraEnginePreference.AUTO, CameraEnginePreference.CAMERAX -> CameraBackend.CAMERAX
    CameraEnginePreference.CAMERA2 -> CameraBackend.CAMERA2
}

// Call only for a current, active opening generation, after the old backend has
// fully released its hardware. Never call for photo or recording failures.
internal fun CameraEnginePreference.fallbackBackend(
    failedBackend: CameraBackend,
    failure: CameraOpenFailure,
    releaseConfirmed: Boolean,
    captureInFlight: Boolean
): CameraBackend? {
    if (this != CameraEnginePreference.AUTO || failedBackend != CameraBackend.CAMERAX ||
        !releaseConfirmed || captureInFlight) return null
    return when (failure) {
        CameraOpenFailure.BACKEND_UNSUPPORTED,
        CameraOpenFailure.SESSION_CONFIGURATION,
        CameraOpenFailure.PREVIEW_TIMEOUT -> CameraBackend.CAMERA2
        else -> null
    }
}
