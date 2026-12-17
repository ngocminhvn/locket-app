package com.locket.app.feature.rollcall

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.RollcallItemUpload
import com.locket.app.core.network.deleteRollcallImage
import com.locket.app.core.network.postRollcall
import com.locket.app.core.network.uploadRollcallImage

/**
 * Rollcall photo preparation and upload session.
 *
 * Renditions follow the original Android defaults: main longest side 2160,
 * thumbnail longest side 600, both JPEG quality 50. Photos are processed one
 * at a time and each decoded bitmap is released before the next photo, so a
 * two-photo Rollcall never holds both full-size decodes in RAM.
 */
internal data class PreparedRollcallPhoto(
    val objectId: String,
    val mainFile: File,
    val thumbnailFile: File,
    val creationDateMs: Long,
    val width: Int,
    val height: Int
)

internal class RollcallUploadJob(
    val photos: List<PreparedRollcallPhoto>
) {
    // Key: "<photoIndex>:<rendition>". A retry reuses every URL already
    // uploaded and only sends the renditions that are still missing.
    private val uploadedUrls = mutableMapOf<String, String>()
    var postAttempted: Boolean = false
        private set
    var posted: Boolean = false
        private set

    suspend fun upload(
        api: LocketXApiClient,
        owner: String,
        weekOfYear: Int,
        year: Int,
        beforePost: suspend () -> Unit,
        onProgress: (String, Float) -> Unit
    ): Result<Unit> {
        if (postAttempted) return Result.failure(IllegalStateException("Chưa xác nhận lần đăng Rollcall trước"))
        val totalSteps = photos.size * 2 + 1
        var completed = uploadedUrls.size
        fun progress(label: String) {
            onProgress(label, completed.toFloat() / totalSteps)
        }
        try {
            photos.forEachIndexed { index, photo ->
                for ((rendition, file) in listOf("main" to photo.mainFile, "thumbnail" to photo.thumbnailFile)) {
                    val key = "$index:$rendition"
                    if (uploadedUrls.containsKey(key)) continue
                    progress("Đang tải ảnh ${index + 1}/${photos.size}…")
                    val url = api.uploadRollcallImage(file, owner, rendition, photo.objectId)
                        .getOrThrow()
                    uploadedUrls[key] = url
                    completed++
                    progress("Đang tải ảnh ${index + 1}/${photos.size}…")
                }
            }
            progress("Đang đăng Rollcall…")
            val items = photos.mapIndexed { index, photo ->
                RollcallItemUpload(
                    mainUrl = checkNotNull(uploadedUrls["$index:main"]),
                    thumbnailUrl = checkNotNull(uploadedUrls["$index:thumbnail"]),
                    creationDateMs = photo.creationDateMs,
                    width = photo.width,
                    height = photo.height
                )
            }
            api.postRollcall(owner, weekOfYear, year, items, beforeRequest = {
                beforePost()
                postAttempted = true
            }).getOrThrow()
            posted = true
            onProgress("Đã đăng Rollcall", 1f)
            return Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
    }

    /** Called only after a typed server rejection and durable guard removal. */
    fun allowRetryAfterRejection(rejection: LocketXApiClient.RollcallPostRejected) {
        check(!posted)
        postAttempted = false
    }

    /** Delete uploaded-but-unposted objects, then the local renditions. */
    suspend fun discard(api: LocketXApiClient, owner: String) {
        if (!posted && !postAttempted) {
            for ((key, _) in uploadedUrls.toList()) {
                val index = key.substringBefore(':').toIntOrNull() ?: continue
                val rendition = key.substringAfter(':')
                val photo = photos.getOrNull(index) ?: continue
                runCatching { api.deleteRollcallImage(owner, rendition, photo.objectId) }
            }
            uploadedUrls.clear()
        }
        deleteFiles()
    }

    fun deleteFiles() {
        photos.forEach {
            it.mainFile.delete()
            it.thumbnailFile.delete()
        }
    }
}

internal suspend fun prepareRollcallPhotos(
    context: Context,
    uris: List<Uri>,
    onProgress: (String, Float) -> Unit
): List<PreparedRollcallPhoto> = withContext(Dispatchers.IO) {
    require(uris.size == 2 && uris.distinct().size == 2) { "Vui lòng chọn đúng 2 ảnh" }
    val directory = File(context.cacheDir, "rollcall-upload").apply { mkdirs() }
    val prepared = mutableListOf<PreparedRollcallPhoto>()
    try {
        uris.forEachIndexed { index, uri ->
            currentCoroutineContext().ensureActive()
            onProgress("Đang chuẩn bị ảnh ${index + 1}/${uris.size}…", index.toFloat() / uris.size)
            prepared += prepareOne(context, uri, directory)
            onProgress("Đang chuẩn bị ảnh ${index + 1}/${uris.size}…", (index + 1).toFloat() / uris.size)
        }
        prepared
    } catch (e: CancellationException) {
        prepared.forEach { it.mainFile.delete(); it.thumbnailFile.delete() }
        throw e
    } catch (e: Exception) {
        prepared.forEach { it.mainFile.delete(); it.thumbnailFile.delete() }
        throw e
    }
}

private suspend fun prepareOne(context: Context, uri: Uri, directory: File): PreparedRollcallPhoto {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: error("Không đọc được ảnh đã chọn")
    check(bounds.outWidth > 0 && bounds.outHeight > 0 &&
        bounds.outMimeType?.startsWith("image/") == true) {
        "Ảnh đã chọn không đúng định dạng"
    }

    var orientation = ExifInterface.ORIENTATION_NORMAL
    var exifDateMs: Long? = null
    runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val exif = ExifInterface(input)
            orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            exifDateMs = listOf(
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_DATETIME
            ).firstNotNullOfOrNull { tag -> parseExifDate(exif.getAttribute(tag)) }
        }
    }
    val creationDateMs = exifDateMs ?: mediaStoreDateTaken(context, uri)
        ?: System.currentTimeMillis()

    // Sample down to at most twice the main rendition's longest side; the
    // exact scale below then preserves quality without a huge decode.
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2160) sample *= 2
    val decoded = resolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    } ?: error("Không đọc được ảnh đã chọn")

    var oriented: Bitmap? = null
    var mainBitmap: Bitmap? = null
    var thumbnailBitmap: Bitmap? = null
    val objectId = UUID.randomUUID().toString()
    val mainFile = File(directory, "$objectId-main.jpg")
    val thumbnailFile = File(directory, "$objectId-thumbnail.jpg")
    try {
        currentCoroutineContext().ensureActive()
        oriented = applyOrientation(decoded, orientation)
        val swapsAxes = orientation in setOf(
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE
        )
        val width = if (swapsAxes) bounds.outHeight else bounds.outWidth
        val height = if (swapsAxes) bounds.outWidth else bounds.outHeight

        mainBitmap = scaleToLongestSide(oriented, 2160)
        writeJpeg(mainBitmap, mainFile)
        currentCoroutineContext().ensureActive()
        thumbnailBitmap = scaleToLongestSide(mainBitmap, 600)
        writeJpeg(thumbnailBitmap, thumbnailFile)
        return PreparedRollcallPhoto(
            objectId = objectId,
            mainFile = mainFile,
            thumbnailFile = thumbnailFile,
            creationDateMs = creationDateMs,
            width = width,
            height = height
        )
    } catch (e: CancellationException) {
        mainFile.delete(); thumbnailFile.delete()
        throw e
    } catch (e: Exception) {
        mainFile.delete(); thumbnailFile.delete()
        throw e
    } finally {
        if (thumbnailBitmap != null && thumbnailBitmap !== mainBitmap) thumbnailBitmap.recycle()
        if (mainBitmap != null && mainBitmap !== oriented) mainBitmap.recycle()
        if (oriented != null && oriented !== decoded) oriented.recycle()
        decoded.recycle()
    }
}

private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun scaleToLongestSide(bitmap: Bitmap, longestSide: Int): Bitmap {
    val longest = max(bitmap.width, bitmap.height)
    if (longest <= longestSide && !bitmap.hasAlpha()) return bitmap
    val scale = if (longest > longestSide) longestSide.toFloat() / longest else 1f
    val width = max(1, (bitmap.width * scale).roundToInt())
    val height = max(1, (bitmap.height * scale).roundToInt())
    val scaled = if (width == bitmap.width && height == bitmap.height) bitmap
        else Bitmap.createScaledBitmap(bitmap, width, height, true)
    if (!scaled.hasAlpha()) return scaled
    // JPEG has no alpha; flatten on white instead of black fringes.
    val flattened = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(flattened).apply {
        drawColor(Color.WHITE)
        drawBitmap(scaled, 0f, 0f, null)
    }
    if (scaled !== bitmap) scaled.recycle()
    return flattened
}

private fun writeJpeg(bitmap: Bitmap, file: File) {
    file.outputStream().buffered().use { output ->
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 50, output)) {
            "Không tạo được ảnh Rollcall"
        }
    }
    check(file.length() > 0) { "Không tạo được ảnh Rollcall" }
}

private fun parseExifDate(value: String?): Long? {
    if (value.isNullOrBlank()) return null
    return runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply { isLenient = false }
            .parse(value.trim())?.time
    }.getOrNull()?.takeIf { it > 0 }
}

private fun mediaStoreDateTaken(context: Context, uri: Uri): Long? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED),
        null, null, null
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val taken = cursor.getLong(0)
        if (taken > 0) taken else cursor.getLong(1).takeIf { it > 0 }?.times(1000)
    }
}.getOrNull()
