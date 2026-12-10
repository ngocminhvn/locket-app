package com.locket.app.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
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

/** Apply the saved selfie mirror only to native Camera2 video. The existing
 * Media3 hardware encoder preserves orientation and audio; no new dependency.
 * The caller keeps the original until export succeeds. */
@OptIn(UnstableApi::class)
internal suspend fun mirrorNativeVideo(context: Context, source: File): File {
    val output = withContext(Dispatchers.IO) {
        File.createTempFile("locket-mirror-", ".mp4", context.cacheDir).apply { delete() }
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
                        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source)))
                            .setEffects(Effects(emptyList(), listOf(
                                ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build())))
                            .build()
                        transformer.start(item, output.absolutePath)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }
            true
        } == true
        check(exported) { "Lật video quá thời gian chờ" }
        check(output.isFile && output.length() > 0L) { "Không lật được video selfie" }
        completed = true
        return output
    } finally {
        if (!completed) output.delete()
    }
}
