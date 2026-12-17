package com.locket.app.core.network

import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.*
import com.locket.app.core.model.MomentVideoLimits
import com.locket.app.core.model.UploadCaption
import com.locket.app.core.network.LocketXApiClient.UploadResult
import com.locket.app.core.network.LocketXApiClient.PostResult
import com.locket.app.core.common.safeMomentDiagnostic

internal suspend fun LocketXApiClient.uploadMomentThumbnail(
    file: File,
    expectedUid: String,
    objectId: String
): UploadResult = withContext(Dispatchers.IO) {
    val uid = getUid()
    val token = getToken()
    if (uid != expectedUid || getUid() != expectedUid)
        return@withContext UploadResult(success = false, errorMessage = "Phiên đăng nhập đã thay đổi")
    requireValidMediaObjectId(objectId)
    // Match the actual durable payload, including journals written by old APKs.
    // Never send files at or above the observed exclusive 1 MiB limit.
    if (!file.isFile || file.length() !in 1L until 1_048_576L) {
        return@withContext UploadResult(false, errorMessage = "Ảnh phải nhỏ hơn 1 MiB; hãy chọn lại ảnh")
    }
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
    val mime = bounds.outMimeType
    val extension = when (mime) {
        "image/webp" -> "webp"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        else -> return@withContext UploadResult(false, errorMessage = "Định dạng ảnh không được hỗ trợ")
    }
    val encodedPath = "users%2F$uid%2Fmoments%2Fthumbnails%2F$objectId.$extension"

    if (token.isNullOrBlank()) {
        return@withContext UploadResult(
            success = false,
            errorMessage = "Chưa đăng nhập, vui lòng đăng nhập trước khi đăng ảnh"
        )
    }

    try {
        val md5Hex = file.inputStream().use(::thumbnailMd5)
        if (getUid() != expectedUid) return@withContext UploadResult(false, errorMessage = "Phiên đăng nhập đã thay đổi")
        val uploadUrl = "https://firebasestorage.googleapis.com/v0/b/${LocketXApiClient.STORAGE_BUCKET}/o?uploadType=media&name=$encodedPath"
        val contentType = checkNotNull(mime)
        val body = file.asRequestBody(contentType.toMediaType())
        val request = Request.Builder()
            .url(uploadUrl)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", contentType)
            .addHeader("Cache-Control", "public, max-age=604800")
            .post(body)
            .build()

        awaitHttp(request, client) { it.code to it.body.string() }.let { (code, responseBody) ->
            val respStr = responseBody
            if (code in 200..299) {
                val json = gson.fromJson(respStr, JsonObject::class.java)
                val downloadTokens = optString(json, "downloadTokens").substringBefore(',')
                if (downloadTokens.isBlank()) return@withContext UploadResult(false, errorMessage = "Storage không trả URL ảnh")
                val publicUrl = "https://firebasestorage.googleapis.com/v0/b/${LocketXApiClient.STORAGE_BUCKET}/o/$encodedPath?alt=media&token=$downloadTokens"
                UploadResult(
                    success = true,
                    downloadUrl = publicUrl,
                    md5 = md5Hex
                )
            } else {
                UploadResult(
                    success = false,
                    errorMessage = momentResponseDiagnostic("locket-img", code, respStr, "Upload Storage thất bại")
                )
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        UploadResult(success = false, errorMessage = e.localizedMessage ?: "Lỗi tải ảnh lên Storage")
    }
}

internal suspend fun LocketXApiClient.uploadMomentVideo(file: File, expectedUid: String, objectId: String): UploadResult = withContext(Dispatchers.IO) {
    val uid = getUid()
    val token = getToken()
    if (uid != expectedUid || getUid() != expectedUid)
        return@withContext UploadResult(success = false, errorMessage = "Phiên đăng nhập đã thay đổi")
    if (uid.isNullOrBlank() || token.isNullOrBlank() || !file.isFile || file.length() == 0L) {
        return@withContext UploadResult(false, errorMessage = "Video không hợp lệ hoặc chưa đăng nhập")
    }
    if (file.length() > com.locket.app.core.model.MomentVideoLimits.MAX_BYTES) {
        return@withContext UploadResult(false, errorMessage = "Video vượt quá 100 MB")
    }
    requireValidMediaObjectId(objectId)
    val path = "users%2F$uid%2Fmoments%2Fvideos%2F$objectId.mp4"
    val bucket = "locket-video"
    val endpoint = "https://firebasestorage.googleapis.com/v0/b/$bucket/o"
    try {
        val request = Request.Builder()
            .url("$endpoint?uploadType=media&name=$path")
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Cache-Control", "public, max-age=604800")
            .post(file.asRequestBody("video/mp4".toMediaType()))
            .build()
        awaitHttp(request, client) { it.code to it.body.string() }.let { (code, responseBody) ->
            val body = responseBody
            if (code !in 200..299) {
                UploadResult(false, errorMessage = momentResponseDiagnostic("locket-video", code, body, "Upload Storage thất bại"))
            } else {
                val json = gson.fromJson(body, JsonObject::class.java)
                val downloadToken = optString(json, "downloadTokens").substringBefore(',')
                if (downloadToken.isBlank()) UploadResult(false, errorMessage = "Storage không trả URL video")
                else UploadResult(true, downloadUrl = "$endpoint/$path?alt=media&token=$downloadToken")
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        UploadResult(false, errorMessage = e.localizedMessage ?: "Lỗi tải video")
    }
}

internal suspend fun LocketXApiClient.uploadVideoResumable(file: File, expectedUid: String, objectId: String): UploadResult = withContext(Dispatchers.IO) {
    requireValidMediaObjectId(objectId)
    try {
        val uploader = ResumableVideoUpload(
            exchange = { request ->
                awaitHttp(request, nonReplayClient) { response ->
                    ResumableVideoUpload.Reply(response.code, response.headers, response.body.string())
                }
            },
            auth = {
                check(getUid() == expectedUid && ensureFreshToken() && getUid() == expectedUid) { "Phiên đăng nhập không hợp lệ" }
                checkNotNull(getToken())
            }
        )
        UploadResult(true, downloadUrl = uploader.upload(file, expectedUid, objectId))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) {
        // Never expose a resumable session URL or authorization material.
        UploadResult(false, errorMessage = "Không tải được video thử nghiệm; vui lòng gửi lại")
    }
}

internal fun LocketXApiClient.requireValidMediaObjectId(id: String) {
    require(id.length == 20 && id.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }) {
        "Định danh tệp tải lên không hợp lệ"
    }
}

internal suspend fun LocketXApiClient.postMoment(
    thumbnailUrl: String,
    caption: UploadCaption,
    recipients: List<String>,
    md5: String,
    videoUrl: String? = null,
    // Ngay YYYYMMDD (Gregorian) can bao server cap nhat streak, chi
    // truyen khi streak chua ghi nhan hom nay (getStreakUploadPayload,
    // bundle ~1257420-1257480: last_updated_yyyymmdd !== today ->
    // {update_streak_for_yyyymmdd: today}, nguoc lai khong co field).
    // null = hom nay da ghi nhan roi, khong gui field.
    updateStreakForYyyymmdd: String? = null,
    expectedUid: String,
    restoreStreakForYyyymmdd: Int? = null,
    selfOnly: Boolean = false,
    groupId: String? = null,
    recoveryPreviousCount: Int? = null
): PostResult = withContext(Dispatchers.IO) {
    val owner = getUid()
    val token = getToken()
    if (owner != expectedUid || getUid() != expectedUid)
        return@withContext PostResult(success = false, errorMessage = "Phiên đăng nhập đã thay đổi")
    if (token.isNullOrBlank()) {
        return@withContext PostResult(
            success = false,
            errorMessage = "Chưa đăng nhập"
        )
    }

    try {
        val url = "${LocketXApiClient.FUNCTIONS_BASE_URL}/postMomentV2"
        val innerData = JsonObject().apply {
            addProperty("thumbnail_url", thumbnailUrl)
            if (caption.caption.isNotBlank()) addProperty("caption", caption.caption)
            MomentAudience.write(this, expectedUid, recipients, selfOnly, groupId)
            require(groupId == null || restoreStreakForYyyymmdd == null) { "Không thể dùng bài nhóm để khôi phục chuỗi" }
            if (caption.overlays.size() > 0) add("overlays", caption.overlays)
            addProperty("md5", md5)
            if (!videoUrl.isNullOrBlank()) addProperty("video_url", videoUrl)
            if (restoreStreakForYyyymmdd != null) {
                require(updateStreakForYyyymmdd == null && videoUrl == null && recipients.isEmpty())
                addProperty("restore_streak_for_yyyymmdd", restoreStreakForYyyymmdd)
            } else if (!updateStreakForYyyymmdd.isNullOrBlank()) {
                addProperty("update_streak_for_yyyymmdd", updateStreakForYyyymmdd.toInt())
            }
        }
        val payload = JsonObject().apply {
            add("data", innerData)
        }

        val jsonBody = payload.toString().toRequestBody("application/json".toMediaType())
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = jsonBody.contentType()
            override fun contentLength() = jsonBody.contentLength()
            override fun writeTo(sink: okio.BufferedSink) = jsonBody.writeTo(sink)
            override fun isOneShot() = true
        }
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()

        awaitHttp(request, nonReplayClient) { it.code to it.body.string() }.let { (code, responseBody) ->
            parsePostMomentResponse(code, responseBody, restoreStreakForYyyymmdd, recoveryPreviousCount)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        PostResult(success = false, errorMessage = "postMomentV2 · Lỗi kết nối/xử lý (${e.javaClass.simpleName}): ${safeMomentDiagnostic(e.localizedMessage.orEmpty())}")
    }
}

// ==========================================
// UTILITY HELPERS
// ==========================================
