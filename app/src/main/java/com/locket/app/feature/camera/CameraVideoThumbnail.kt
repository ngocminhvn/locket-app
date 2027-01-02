package com.locket.app.feature.camera

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.locket.app.core.model.MomentVideoLimits
import java.io.File

// Call on an IO dispatcher. Camera output is already validated during normalization.
// Gallery originals must pass format and duration checks before decoding.
internal fun cameraVideoThumbnail(file: File, importMime: String? = null): Bitmap? {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        if (importMime != null) {
            check(importMime == "video/mp4" &&
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") {
                "Chỉ hỗ trợ video MP4"
            }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            check(duration != null && duration in 1L..MomentVideoLimits.MAX_DURATION_MS) {
                "Video tối đa 20 giây. Hãy cắt video trước khi chọn."
            }
        }
        return retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } finally {
        retriever.release()
    }
}
