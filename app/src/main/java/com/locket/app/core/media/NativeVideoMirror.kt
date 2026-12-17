package com.locket.app.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlin.math.abs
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
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.VideoEncoderSettings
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
import com.locket.app.core.model.MomentVideoLimits

/** Normalize captured/imported MP4 before review/save/upload. Never upscale.
 * Combine crop, resize and optional native selfie mirror in one export.
 * Preserve already compliant files and HDR instead of forcing HDR into AVC. */
@OptIn(UnstableApi::class)
internal suspend fun prepareSquareMomentVideo(context: Context, source: File, mirror: Boolean = false): File {
    val input = withContext(Dispatchers.IO) { readVideoGeometry(source) }
    val side = minOf(input.width, input.height, 720)
    if (input.width == side && input.height == side && !mirror) return source
    // AVC/HEVC encoders generally require even dimensions.
    val outputSide = side - side % 2
    check(outputSide >= 2) { "Kích thước video không hợp lệ" }
    val output = withContext(Dispatchers.IO) {
        File.createTempFile("locket-square-", ".mp4", context.cacheDir).apply { delete() }
    }
    var completed = false
    try {
        val exported = withTimeoutOrNull(90_000L) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val transformer = Transformer.Builder(context.applicationContext)
                        .setVideoMimeType(if (input.hdrTransfer != null) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                        .apply {
                            val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
                                // Prefer hardware but retain software alternatives
                                // for devices lacking a compatible hardware encoder.
                                .setVideoEncoderSelector(EncoderSelector { mime ->
                                    com.google.common.collect.ImmutableList.copyOf(
                                        EncoderSelector.DEFAULT.selectEncoderInfos(mime)
                                            .sortedByDescending { EncoderUtil.isHardwareAccelerated(it, mime) }
                                    )
                                })
                            if (input.hdrTransfer == null && input.durationMs > 2_500L) {
                                encoderFactory.setRequestedVideoEncoderSettings(
                                    VideoEncoderSettings.Builder().setBitrate(4_000_000).build())
                            }
                            setEncoderFactory(encoderFactory.build())
                        }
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
                        if (input.width != outputSide || input.height != outputSide) {
                            effects.add(Presentation.createForWidthAndHeight(
                                outputSide, outputSide, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                            ))
                        }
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
            val result = readVideoGeometry(output)
            check(result.width == outputSide && result.height == outputSide) {
                "Không tạo được video vuông đúng kích thước"
            }
            check(abs(result.durationMs - input.durationMs) <= 500L && (!input.hasAudio || result.hasAudio)) {
                "Video sau xử lý bị mất âm thanh hoặc sai thời lượng"
            }
            check(input.hdrTransfer == null || result.hdrTransfer == input.hdrTransfer) {
                "Thiết bị không giữ được HDR khi xử lý video"
            }
        }
        completed = true
        return output
    } finally {
        if (!completed) output.delete()
    }
}

private data class VideoGeometry(val width: Int, val height: Int, val durationMs: Long, val hdrTransfer: Int?, val hasAudio: Boolean)

/** Validate actual MP4 metadata, including HDR transfer on its video track. */
private fun readVideoGeometry(file: File): VideoGeometry {
    check(file.isFile && file.length() in 1L..MomentVideoLimits.MAX_BYTES) { "Video không hợp lệ hoặc vượt quá 100 MB" }
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
        android.util.Log.d("LocketXVideo", "MP4 metadata: ${width}x${height}, rotation=$rotation, durationMs=$duration, bytes=${file.length()}")
        check(width > 0 && height > 0) { "Video thiếu khung hình hợp lệ (${width}x${height})" }
        check(duration > 0L) { "Video không có thời lượng hợp lệ ($duration ms)" }
        check(duration <= MomentVideoLimits.MAX_DURATION_MS) { "Video vượt quá 20 giây ($duration ms)" }
        val extractor = MediaExtractor()
        var hasAudio = false
        val hdr = try {
            extractor.setDataSource(file.absolutePath)
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            hasAudio = tracks.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            tracks.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { format ->
                    if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        format.getInteger(MediaFormat.KEY_COLOR_TRANSFER).takeIf {
                            it == MediaFormat.COLOR_TRANSFER_HLG || it == MediaFormat.COLOR_TRANSFER_ST2084
                        }
                    } else null
                }
        } finally { extractor.release() }
        return VideoGeometry(width, height, duration, hdr, hasAudio)
    } finally { retriever.release() }
}
