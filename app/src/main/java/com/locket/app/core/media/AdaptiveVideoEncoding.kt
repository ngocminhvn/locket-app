package com.locket.app.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EncoderSelector
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume
import com.locket.app.core.network.VideoUploadPolicy

@OptIn(UnstableApi::class)
internal object AdaptiveVideoEncoding {
    private fun duration(file: File): Long? = runCatching {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally { reader.release() }
    }.getOrNull()

    // The SDR upload compressor forces AVC. Do not apply it to HDR or to a
    // file whose video track could not be inspected.
    private fun canCompressSdr(file: File): Boolean = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val video = (0 until extractor.trackCount).asSequence()
                .map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?: return@runCatching false
            val transfer = if (video.containsKey(MediaFormat.KEY_COLOR_TRANSFER))
                video.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else null
            transfer != MediaFormat.COLOR_TRANSFER_HLG && transfer != MediaFormat.COLOR_TRANSFER_ST2084
        } finally { extractor.release() }
    }.getOrDefault(false)

    // The durable source decision precedes any network request. A retry must
    // never replace the bytes of a file bound to a resumable session.
    suspend fun prepare(context: Context, original: File, enabled: Boolean): File = withContext(Dispatchers.IO) {
        val selected = File(original.parentFile, "video-upload.mp4")
        val marker = File(original.parentFile, "video-prepared")
        val partial = File(original.parentFile, "video-export.part.mp4")
        if (selected.isFile && selected.length() > 0) return@withContext selected
        if (marker.exists() || File(original.parentFile, "video-session.json").exists()) return@withContext original
        partial.delete()
        val ms = if (enabled && canCompressSdr(original)) duration(original) else null
        val bitrate = if (enabled && ms != null) VideoUploadPolicy.bitrate(original.length(), ms) else null
        if (bitrate != null && ms != null) {
            try {
                val exported = withTimeoutOrNull(90_000L) { export(context, original, partial, bitrate) } == true
                val actualMs = if (exported && partial.isFile) duration(partial) else null
                if (actualMs != null && kotlin.math.abs(actualMs - ms) <= 500L &&
                    partial.length() in 1 until original.length() && partial.length() <= VideoUploadPolicy.TARGET_BYTES * 11 / 10) {
                    check(partial.renameTo(selected)) { "Không lưu được video đã nén" }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Original remains valid for the existing upload path. */ }
            finally { partial.delete() }
        }
        // A zero-byte marker is sufficient; the immutable output was renamed first.
        check(marker.createNewFile() || marker.isFile) { "Không lưu được trạng thái chuẩn bị video" }
        if (selected.isFile && selected.length() > 0) selected else original
    }

    private suspend fun export(context: Context, input: File, output: File, bitrate: Int): Boolean =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                val encoder = DefaultEncoderFactory.Builder(context)
                    .setVideoEncoderSelector(EncoderSelector { mime ->
                        com.google.common.collect.ImmutableList.copyOf(
                            EncoderSelector.DEFAULT.selectEncoderInfos(mime).filter { EncoderUtil.isHardwareAccelerated(it, mime) }
                        )
                    })
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                    .build()
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoder)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (continuation.isActive) continuation.resume(true)
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    }).build()
                continuation.invokeOnCancellation {
                    Handler(Looper.getMainLooper()).post { transformer.cancel() }
                }
                try { transformer.start(MediaItem.fromUri(Uri.fromFile(input)), output.absolutePath) }
                catch (_: Exception) { if (continuation.isActive) continuation.resume(false) }
            }
        }
}
