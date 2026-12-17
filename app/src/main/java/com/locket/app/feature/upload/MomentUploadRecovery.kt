package com.locket.app.feature.upload

internal enum class MomentUploadRecovery { RESUME, REQUIRE_USER, CLEANUP }

internal fun uploadRecovery(confirmed: Boolean, attemptedPost: Boolean, failed: Boolean): MomentUploadRecovery = when {
    confirmed -> MomentUploadRecovery.CLEANUP
    attemptedPost || failed -> MomentUploadRecovery.REQUIRE_USER
    else -> MomentUploadRecovery.RESUME
}


internal enum class MomentMediaPhase { THUMBNAIL, VIDEO, READY_TO_POST }

internal fun mediaPhase(thumbnailUrl: String?, digest: String?, hasVideo: Boolean, videoUrl: String?): MomentMediaPhase =
    when {
        thumbnailUrl.isNullOrBlank() || digest.isNullOrBlank() -> MomentMediaPhase.THUMBNAIL
        hasVideo && videoUrl.isNullOrBlank() -> MomentMediaPhase.VIDEO
        else -> MomentMediaPhase.READY_TO_POST
    }

internal fun newMediaObjectId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(20)
