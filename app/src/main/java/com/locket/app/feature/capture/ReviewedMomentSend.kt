package com.locket.app.feature.capture
import com.locket.app.feature.caption.CaptionKind

/** Immutable review state; equality deliberately includes the audience mode and crop. */
internal data class ReviewedMomentSend(
    val kind: CaptionKind,
    val caption: String,
    val recipients: List<String>,
    val overlaysJson: String,
    val selfOnly: Boolean,
    val owner: String,
    val groupId: String?,
    val sendAll: Boolean,
    val streakRecovery: Boolean,
    val crop: SquareCrop?
)
