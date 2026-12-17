package com.locket.app.feature.camera

// Stable persisted values, independent of enum names or ordinal positions.
internal enum class CameraEnginePreference(val storedValue: String) {
    CAMERAX("camerax"), CAMERA2("camera2");

    companion object {
        fun fromStoredValue(value: String?): CameraEnginePreference =
            entries.firstOrNull { it.storedValue == value } ?: CAMERAX
    }
}

internal enum class CameraBackend { CAMERAX, CAMERA2 }

internal enum class CameraOpenFailure {
    BACKEND_UNSUPPORTED, SESSION_CONFIGURATION, PREVIEW_TIMEOUT,
    PERMISSION, CAMERA_IN_USE, CAMERA_DISABLED, DISCONNECTED, CANCELLED, UNKNOWN
}

internal fun CameraEnginePreference.initialBackend(): CameraBackend = when (this) {
    CameraEnginePreference.CAMERAX -> CameraBackend.CAMERAX
    CameraEnginePreference.CAMERA2 -> CameraBackend.CAMERA2
}
