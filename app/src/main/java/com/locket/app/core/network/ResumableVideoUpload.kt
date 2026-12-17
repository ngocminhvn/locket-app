package com.locket.app.core.network

import android.util.AtomicFile
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import org.json.JSONObject

/** Session URLs are bearer-like credentials: keep only in the private job directory. */
internal class ResumableVideoUpload(
    private val exchange: suspend (Request) -> Reply,
    private val auth: suspend () -> String
) {
    internal data class Reply(val code: Int, val headers: okhttp3.Headers, val body: String) {
        val ok get() = code in 200..299
        val status get() = headers["x-goog-upload-status"]
    }

    suspend fun upload(file: File, owner: String, objectId: String): String {
        val name = "users/$owner/moments/videos/$objectId.mp4"
        val endpoint = "https://firebasestorage.googleapis.com/v0/b/locket-video/o"
        val objectUrl = okhttp3.HttpUrl.Builder().scheme("https").host("firebasestorage.googleapis.com")
            .addPathSegments("v0/b/locket-video/o").addPathSegment(name).build()
        val total = file.length()
        require(total in 1..100_000_000L)
        val journal = AtomicFile(File(file.parentFile, "video-session.json"))
        fun validatedUrl(raw: String): String {
            val url = raw.toHttpUrlOrNull() ?: error("URL phiên upload không hợp lệ")
            require(url.isHttps && url.host == "firebasestorage.googleapis.com" && url.port == 443 &&
                url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
                url.encodedPath.startsWith("/v0/b/locket-video/o") &&
                url.queryParameter("upload_id")?.isNotBlank() == true) { "URL phiên upload không hợp lệ" }
            return url.toString()
        }
        fun downloadUrl(body: String): String {
            val obj = JsonParser.parseString(body).asJsonObject
            require(obj.get("name")?.asString == name && obj.get("bucket")?.asString == "locket-video" &&
                obj.get("size")?.asLong == total && obj.get("contentType")?.asString == "video/mp4") {
                "Storage trả metadata video không khớp"
            }
            val token = obj.get("downloadTokens")?.asString?.substringBefore(',').orEmpty()
            require(token.isNotBlank()) { "Storage không trả URL video" }
            return objectUrl.newBuilder().addQueryParameter("alt", "media").addQueryParameter("token", token).build().toString()
        }
        suspend fun request(builder: Request.Builder): Reply {
            val token = auth()
            return exchange(builder.header("Authorization", "Bearer $token").build())
        }
        suspend fun metadata(): String? {
            val reply = request(Request.Builder().url(objectUrl))
            if (reply.code == 404) return null
            check(reply.ok) { "Kiểm tra video Storage thất bại (HTTP ${reply.code})" }
            return downloadUrl(reply.body)
        }
        fun save(url: String, granularity: Int) {
            val out = journal.startWrite()
            try {
                out.write(JSONObject().put("url", url).put("size", total).put("name", name)
                    .put("granularity", granularity).toString().toByteArray(Charsets.UTF_8))
                journal.finishWrite(out)
            } catch (e: Exception) { journal.failWrite(out); throw e }
        }
        var session: String? = null
        var granularity = VideoUploadPolicy.MIN_GRANULARITY
        if (journal.baseFile.exists() || File(journal.baseFile.path + ".bak").exists()) {
            val saved = JSONObject(String(journal.readFully(), Charsets.UTF_8))
            check(saved.getLong("size") == total && saved.getString("name") == name) { "Phiên upload không khớp tệp" }
            session = validatedUrl(saved.getString("url"))
            granularity = saved.getInt("granularity")
            VideoUploadPolicy.nextChunk(0, total, granularity)
        }
        val empty = ByteArray(0).toRequestBody(null)
        var offset = 0L
        var failures = 0
        var query = session != null
        while (true) {
            try {
                if (session == null) {
                    val url = endpoint.toHttpUrlOrNull()!!.newBuilder().addQueryParameter("name", name)
                        .addQueryParameter("uploadType", "resumable").build()
                    val body = JSONObject().put("contentType", "video/mp4")
                        .put("cacheControl", "public, max-age=604800").toString()
                        .toRequestBody("application/json".toMediaType())
                    val start = request(Request.Builder().url(url).header("x-goog-upload-protocol", "resumable")
                        .header("x-goog-upload-command", "start").header("x-goog-upload-content-type", "video/mp4")
                        .header("x-goog-upload-content-length", total.toString()).post(body))
                    check(start.ok && start.status == "active") { "Không tạo được phiên upload (HTTP ${start.code})" }
                    val next = validatedUrl(start.headers["x-goog-upload-url"].orEmpty())
                    granularity = start.headers["x-goog-upload-chunk-granularity"]?.toIntOrNull()
                        ?: VideoUploadPolicy.MIN_GRANULARITY
                    VideoUploadPolicy.nextChunk(0, total, granularity)
                    save(next, granularity)
                    session = next
                    offset = 0
                    query = false
                }
                val current = checkNotNull(session)
                fun command(value: String) = Request.Builder().url(current)
                    .header("x-goog-upload-protocol", "resumable").header("x-goog-upload-command", value)
                if (query) {
                    val reply = request(command("query").post(empty))
                    if (reply.code == 404 || reply.code == 410 || reply.status == "cancelled") {
                        metadata()?.let { return it }
                        check(++failures <= 3) { "Phiên upload đã hết hạn" }
                        journal.delete()
                        session = null
                        continue
                    }
                    if (reply.code == 429 || reply.code >= 500) throw IOException("Storage tạm thời không khả dụng")
                    check(reply.ok || reply.code == 308) { "Không kiểm tra được phiên upload (HTTP ${reply.code})" }
                    if (reply.status == "final") return metadata() ?: error("Không tìm thấy video đã hoàn tất")
                    check(reply.status == "active") { "Trạng thái phiên upload không hợp lệ" }
                    offset = VideoUploadPolicy.acknowledged(reply.headers["x-goog-upload-size-received"], total)
                    query = false
                }
                val size = VideoUploadPolicy.nextChunk(offset, total, granularity)
                val final = offset + size == total
                val bytes = ByteArray(size)
                if (size > 0) RandomAccessFile(file, "r").use { it.seek(offset); it.readFully(bytes) }
                val reply = request(command(if (!final) "upload" else if (size == 0) "finalize" else "upload, finalize")
                    .header("x-goog-upload-offset", offset.toString())
                    .post(bytes.toRequestBody("application/octet-stream".toMediaType())))
                if (reply.code == 429 || reply.code >= 500 || reply.code == 404 || reply.code == 410) {
                    throw IOException("Storage tạm thời không khả dụng")
                }
                check(reply.ok || reply.code == 308) { "Upload video thất bại (HTTP ${reply.code})" }
                if (reply.status == "final" && final) return downloadUrl(reply.body)
                check(reply.status == "active") { "Storage chưa xác nhận hoàn tất video" }
                val confirmed = reply.headers["x-goog-upload-size-received"]?.let {
                    VideoUploadPolicy.acknowledged(it, total)
                }
                if (confirmed == null || confirmed <= offset) {
                    if (++failures > 3) error("Upload video không tiến triển")
                    query = true
                } else {
                    check(confirmed <= offset + size) { "Offset Storage vượt phần đã gửi" }
                    offset = confirmed
                    failures = 0
                }
            } catch (e: CancellationException) { throw e }
            catch (_: IOException) {
                if (++failures > 3) error("Mất kết nối khi tải video; có thể gửi lại")
                query = session != null
                delay(1000L * failures)
            }
        }
    }
}
