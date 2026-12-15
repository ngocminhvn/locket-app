package com.locket.app.ui.screens

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Produce the actual square MP4 used by native Camera2 review/save/upload.
 * Center-crop the display-oriented frame without stretching or adding bars.
 * Combine an optional selfie mirror into the same Media3 export. A square
 * source without mirroring needs no new encode; the caller owns the source. */
@OptIn(UnstableApi::class)
internal suspend fun prepareNativeSquareVideo(context: Context, source: File, mirror: Boolean): File {
    val sourceSquare = withContext(Dispatchers.IO) { isSquareVideo(source) }
    if (sourceSquare && !mirror) return source
    val output = withContext(Dispatchers.IO) {
        File.createTempFile("locket-square-", ".mp4", context.cacheDir).apply { delete() }
    }
    var completed = false
    try {
        val exported = withTimeoutOrNull(90_000L) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val transformer = Transformer.Builder(context.applicationContext)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (continuation.isActive) continuation.resume(Unit)
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult,
                                exportException: ExportException) {
                                if (continuation.isActive) continuation.resumeWithException(exportException)
                            }
                        }).build()
                    continuation.invokeOnCancellation {
                        if (Looper.myLooper() == Looper.getMainLooper()) transformer.cancel()
                        else Handler(Looper.getMainLooper()).post { transformer.cancel() }
                    }
                    try {
                        val effects = mutableListOf<Effect>()
                        if (mirror) effects.add(ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build())
                        if (!sourceSquare) effects.add(Presentation.createForAspectRatio(
                            1f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        ))
                        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source)))
                            .setEffects(Effects(emptyList(), effects))
                            .build()
                        transformer.start(item, output.absolutePath)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }
            true
        } == true
        check(exported) { "Xử lý video vuông quá thời gian chờ" }
        withContext(Dispatchers.IO) {
            check(output.isFile && output.length() > 0L && isSquareVideo(output)) {
                "Không tạo được video vuông 1:1"
            }
        }
        completed = true
        return output
    } finally {
        if (!completed) output.delete()
    }
}

/** Check the encoded dimensions, not the review view's measured bounds. */
private fun isSquareVideo(file: File): Boolean {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
        return width != null && height != null && width > 0 && width == height
    } finally { retriever.release() }
}
