package com.locket.app.feature.history

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import coil3.toBitmap
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import coil3.imageLoader
import coil3.request.allowHardware
import coil3.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.locket.app.core.model.Moment
import com.locket.app.core.media.photoRequest

/** Local, explicitly requested export. No network writes or background service. */
@OptIn(UnstableApi::class)
internal object RewindVideoExporter {
    private const val SIDE = 720
    private const val FPS = 30

    suspend fun export(context: Context, moments: List<Moment>, speed: Float, imageDurationMs: Long,
        onProgress: (Float) -> Unit): File {
        require(moments.size >= 2) { "Cần ít nhất 2 LocketX" }
        require(speed in 0.5f..2f)
        require(imageDurationMs in 300L..2000L)
        val app = context.applicationContext
        val root = File(app.cacheDir, "moment_share")
        val work = withContext(Dispatchers.IO) {
            root.mkdirs()
            root.listFiles()?.filter { it.name.startsWith("rewind_") &&
                System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
            kotlin.io.path.createTempDirectory(root.toPath(), "rewind_").toFile()
        }
        val output = File(work, "rewind.mp4")
        var completed = false
        try {
            val items = ArrayList<EditedMediaItem>(moments.size)
            for ((index, moment) in moments.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val video = moment.videoUrl?.takeIf { it.isNotBlank() }
                val media = if (video != null) MediaItem.fromUri(video) else {
                    val photo = File(work, "photo_$index.jpg")
                    withContext(Dispatchers.IO) {
                        val request = photoRequest(app, moment.thumbnailUrl, SIDE)
                            .allowHardware(false).build()
                        val result = app.imageLoader.execute(request) as? SuccessResult
                            ?: error("Không tải được ảnh số ${index + 1}")
                        val bitmap = result.image.toBitmap(result.image.width, result.image.height, Bitmap.Config.ARGB_8888)
                        photo.outputStream().use {
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "Không tạo được ảnh" }
                        }
                        // Coil owns decoded bitmaps; never recycle its shared cache entries.
                    }
                    MediaItem.Builder().setUri(Uri.fromFile(photo)).setMimeType(MimeTypes.IMAGE_JPEG)
                        .setImageDurationMs(imageDurationMs).build()
                }
                val builder = EditedMediaItem.Builder(media)
                    .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(
                        SIDE, SIDE, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))))
                if (video == null) builder.setFrameRate(FPS)
                else {
                    builder.setRemoveAudio(true)
                    if (speed != 1f) builder.setSpeed(object : SpeedProvider {
                        override fun getSpeed(timeUs: Long): Float = speed
                        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
                    })
                }
                items.add(builder.build())
                onProgress(0.25f * (index + 1) / moments.size)
            }
            val composition = Composition.Builder(EditedMediaItemSequence.withVideoFrom(items)).build()
            encode(app, composition, output) { onProgress(0.25f + 0.75f * it) }
            check(output.isFile && output.length() > 0L) { "Video xuất ra trống" }
            completed = true
            return output
        } finally {
            // Only the final MP4 is retained for save/share; intermediates are removed.
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                if (!completed) work.deleteRecursively()
                else work.listFiles()?.filter { it != output }?.forEach { it.delete() }
            }
        }
    }

    private suspend fun encode(context: Context, composition: Composition, output: File,
        onProgress: (Float) -> Unit) = withContext(Dispatchers.Main.immediate) {
        coroutineScope {
            var transformer: Transformer? = null
            val poll = launch {
                val holder = ProgressHolder()
                while (true) {
                    val active = transformer
                    if (active != null && active.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                        onProgress(holder.progress / 100f)
                    delay(250)
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val encoder = Transformer.Builder(context)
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
                    transformer = encoder
                    continuation.invokeOnCancellation {
                        if (Looper.myLooper() == Looper.getMainLooper()) encoder.cancel()
                        else Handler(Looper.getMainLooper()).post { encoder.cancel() }
                    }
                    try { encoder.start(composition, output.absolutePath) }
                    catch (e: Exception) { if (continuation.isActive) continuation.resumeWithException(e) }
                }
            } finally { poll.cancel(); transformer?.cancel() }
        }
    }
}
