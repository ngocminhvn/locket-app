package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.*

internal suspend fun LocketXApiClient.fetchRollcallPost(owner: String, postId: String, author: String): Result<JsonObject> = withContext(Dispatchers.IO) {
    try {
        require(owner.isNotBlank() && postId.isNotBlank() && author.isNotBlank())
        check(getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("post_uid", postId)
                addProperty("post_user_uid", author)
            })
        }
        val response = callEndpoint("getRollcallPost", payload, expectedOwner = owner)
            ?: error("Không tải được Rollcall")
        check(getUid() == owner && response.get("status")?.asInt == 200) { "Không xác nhận được Rollcall" }
        val errors = response.get("errors")
        check(errors == null || errors.isJsonNull || (errors.isJsonArray && errors.asJsonArray.size() == 0))
        val post = asObj(response, "data") ?: error("Thiếu dữ liệu Rollcall")
        check(optString(post, "uid") == postId &&
            listOf("user", "user_id", "user_uid").any { optString(post, it) == author }) { "Rollcall không khớp" }
        Result.success(post)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

/**
 * Rollcall callable with a strict acknowledgement check. The original
 * validator only rejects status >= 400 or a non-empty errors array, and
 * some LocketX mutations omit status entirely, so a missing status is
 * accepted only when the callable result object itself is present and
 * carries no error. Callers that need a stronger acknowledgement (a
 * created comment, a refreshed post list) validate it themselves.
 */
internal suspend fun LocketXApiClient.rollcallCall(
    endpoint: String, args: JsonObject, owner: String, beforeRequest: suspend () -> Unit = {}
): JsonObject {
    check(owner.isNotBlank() && getUid() == owner && ensureFreshToken() && getUid() == owner) {
        "Chưa đăng nhập hoặc phiên đã thay đổi"
    }
    val payload = JsonObject().apply { add("data", args) }
    var httpCode: Int? = null
    beforeRequest()
    val bytes = callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
        propagateFailure = true, cancellable = true, expectedUid = owner,
        onHttpCode = { httpCode = it })
        ?: error("Máy chủ không trả dữ liệu")
    check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
    val root = runCatching { gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java) }
        .getOrNull() ?: error(momentResponseDiagnostic(endpoint, httpCode,
            bytes.toString(Charsets.UTF_8), "Phản hồi không đúng định dạng"))
    val result = root.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
        ?: error(momentResponseDiagnostic(endpoint, httpCode,
            bytes.toString(Charsets.UTF_8), "Máy chủ chưa xác nhận thao tác Rollcall"))
    val status = result.get("status")?.takeUnless { it.isJsonNull }
        ?.let { runCatching { it.asString.toIntOrNull() }.getOrNull() }
    val hasErrors = listOf(root, result).any { node ->
        val errors = node.get("errors")
        errors != null && !errors.isJsonNull &&
            (!errors.isJsonArray || errors.asJsonArray.size() > 0)
    }
    val hasError = listOf(root, result).any { node ->
        val error = node.get("error")
        error != null && !error.isJsonNull &&
            !(error.isJsonPrimitive && error.asJsonPrimitive.isString && error.asString.isBlank())
    }
    if (endpoint == "postRollcall" && status == 451 && (httpCode == 451 || (httpCode?.let { it in 200..299 } == true))) {
        // Existing API contract explicitly identifies content rejection.
        // Other failures remain ambiguous; never infer rejection from timeout.
        throw LocketXApiClient.RollcallPostRejected(momentResponseDiagnostic(endpoint, httpCode,
            bytes.toString(Charsets.UTF_8), "Rollcall bị từ chối vì nội dung không phù hợp"))
    }
    check((httpCode?.let { it in 200..299 } == true) && !hasError && !hasErrors &&
        (result.get("status")?.takeUnless { it.isJsonNull } == null || (status != null && status in 200..299))) {
        momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8),
            if (status == 451) "Rollcall bị từ chối vì nội dung không phù hợp"
            else "Máy chủ từ chối thao tác Rollcall${status?.let { " (status $it)" } ?: ""}")
    }
    return result
}

internal fun LocketXApiClient.rollcallIds(vararg values: String) {
    require(values.all { it.isNotBlank() }) { "Thiếu định danh Rollcall" }
}

internal suspend fun LocketXApiClient.postRollcall(
    owner: String, weekOfYear: Int, year: Int,
    items: List<RollcallItemUpload>, taggedUsers: List<String> = emptyList(),
    beforeRequest: suspend () -> Unit = {}
): Result<JsonObject> = withContext(Dispatchers.IO) {
    try {
        require(weekOfYear in 1..53 && year in 2024..2099) { "Tuần Rollcall không hợp lệ" }
        require(items.size == 2) { "Rollcall cần đúng 2 ảnh" }
        require(items.all {
            it.mainUrl.startsWith("https://") && it.thumbnailUrl.startsWith("https://") &&
                it.width > 0 && it.height > 0 && it.creationDateMs > 0
        }) { "Ảnh Rollcall chưa sẵn sàng" }
        val args = JsonObject().apply {
            addProperty("week_of_year", weekOfYear)
            addProperty("year", year)
            add("items", JsonArray().apply {
                items.forEach { item ->
                    add(JsonObject().apply {
                        addProperty("main_url", item.mainUrl)
                        addProperty("thumbnail_url", item.thumbnailUrl)
                        addProperty("creation_date", item.creationDateMs)
                        addProperty("width", item.width)
                        addProperty("height", item.height)
                    })
                }
            })
            add("tagged_users", JsonArray().apply {
                taggedUsers.distinct().filter { it.isNotBlank() }.forEach { add(it) }
            })
        }
        Result.success(rollcallCall("postRollcall", args, owner, beforeRequest))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

/** Returns the server-created comment object; never fabricates one. */
internal suspend fun LocketXApiClient.postRollcallComment(
    owner: String, body: String, postItemUid: String,
    postUid: String, postUserUid: String, replyUserUid: String? = null
): Result<JsonObject> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postItemUid, postUid, postUserUid)
        val text = body.trim()
        require(text.isNotEmpty()) { "Bình luận trống" }
        val args = JsonObject().apply {
            addProperty("body", text)
            addProperty("post_item_uid", postItemUid)
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
            // The original client always sends the key; JSON encoding drops
            // an undefined reply. Omit it instead of sending an explicit
            // null whose server semantics are unverified.
            if (!replyUserUid.isNullOrBlank()) addProperty("reply_user_uid", replyUserUid)
        }
        val result = rollcallCall("postRollcallComment", args, owner)
        val data = result.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        val comment = sequenceOf(
            data?.get("comment"),
            data?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.get("comment"),
            result.get("comment")
        ).firstOrNull { it?.isJsonObject == true }?.asJsonObject
        check(comment != null && optString(comment, "uid").isNotBlank() &&
            optString(comment, "body").isNotBlank()) {
            "Máy chủ chưa xác nhận bình luận Rollcall"
        }
        Result.success(comment)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.likeRollcallComment(
    owner: String, postUid: String, postUserUid: String,
    postCommentId: String, like: Boolean
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postUid, postUserUid, postCommentId)
        rollcallCall("likeRollcallComment", JsonObject().apply {
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
            addProperty("post_comment_id", postCommentId)
            addProperty("like", like)
        }, owner)
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.deleteRollcallComment(
    owner: String, postUid: String, postUserUid: String, postCommentId: String
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postUid, postUserUid, postCommentId)
        rollcallCall("deleteRollcallComment", JsonObject().apply {
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
            addProperty("post_comment_id", postCommentId)
        }, owner)
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.reportRollcallComment(
    owner: String, postUid: String, postUserUid: String, postCommentId: String
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postUid, postUserUid, postCommentId)
        rollcallCall("reportRollcallComment", JsonObject().apply {
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
            addProperty("post_comment_id", postCommentId)
        }, owner)
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.reportRollcallPost(
    owner: String, postUid: String, postUserUid: String
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postUid, postUserUid)
        rollcallCall("reportRollcallPost", JsonObject().apply {
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
        }, owner)
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.deleteRollcallPost(owner: String, postUid: String): Result<Unit> =
    withContext(Dispatchers.IO) {
        try {
            rollcallIds(postUid)
            rollcallCall("deleteRollcallPost", JsonObject().apply {
                addProperty("post_uid", postUid)
            }, owner)
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

/** Reaction on one photo. scale/x/y keep the original Android values. */
internal suspend fun LocketXApiClient.postRollcallReaction(
    owner: String, postItemUid: String, postUid: String,
    postUserUid: String, reaction: String, rotation: Double = 0.0
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        rollcallIds(postItemUid, postUid, postUserUid)
        require(reaction.isNotBlank()) { "Thiếu cảm xúc" }
        rollcallCall("postRollcallReaction", JsonObject().apply {
            addProperty("post_item_uid", postItemUid)
            addProperty("post_uid", postUid)
            addProperty("post_user_uid", postUserUid)
            addProperty("reaction", reaction)
            addProperty("scale", 1)
            addProperty("x", 0)
            addProperty("y", 1)
            addProperty("rotation", rotation)
        }, owner)
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal fun LocketXApiClient.rollcallObjectPath(owner: String, rendition: String, objectId: String): String {
    require(rendition == "main" || rendition == "thumbnail") { "Bản ảnh Rollcall không hợp lệ" }
    require(objectId.matches(Regex("[0-9a-fA-F-]{36}"))) { "Định danh ảnh Rollcall không hợp lệ" }
    return "users/$owner/rollcall_posts/$rendition/$objectId.jpg"
}

/**
 * Upload one JPEG rendition to the dedicated locket-rollcall bucket with
 * the original custom metadata. Multipart upload streams the file; the
 * same object path is reused on retry, so a retry overwrites rather than
 * creating a second object. A 401 is the only automatic retry, after a
 * token refresh, because the first request was rejected before upload.
 */
internal suspend fun LocketXApiClient.uploadRollcallImage(
    file: File, owner: String, rendition: String, objectId: String
): Result<String> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken() && getUid() == owner) {
            "Chưa đăng nhập hoặc phiên đã thay đổi"
        }
        require(file.isFile && file.length() > 0) { "Ảnh Rollcall chưa sẵn sàng" }
        val path = rollcallObjectPath(owner, rendition, objectId)
        val encodedPath = URLEncoder.encode(path, Charsets.UTF_8.name()).replace("+", "%20")
        val metadata = JsonObject().apply {
            addProperty("name", path)
            addProperty("contentType", "image/jpeg")
            addProperty("cacheControl", "public, max-age=31536000, immutable")
            add("metadata", JsonObject().apply {
                addProperty("creator", owner)
                addProperty("visibility", "private")
            })
        }.toString()
        fun requestBody(): okhttp3.RequestBody {
            val boundary = "locket-rollcall-${java.util.UUID.randomUUID()}"
            val prefix = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" +
                "$metadata\r\n--$boundary\r\nContent-Type: image/jpeg\r\n\r\n")
                .toByteArray(Charsets.UTF_8)
            val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            return object : okhttp3.RequestBody() {
                override fun contentType() =
                    "multipart/related; boundary=$boundary".toMediaType()
                override fun contentLength() = prefix.size + file.length() + suffix.size
                override fun writeTo(sink: okio.BufferedSink) {
                    sink.write(prefix)
                    file.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                        }
                    }
                    sink.write(suffix)
                }
            }
        }
        var attempt = 0
        while (true) {
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            val token = checkNotNull(getToken()?.takeIf { it.isNotBlank() }) { "Chưa đăng nhập" }
            val request = Request.Builder()
                .url("https://firebasestorage.googleapis.com/v0/b/locket-rollcall/o?uploadType=multipart")
                .addHeader("Authorization", "Bearer $token")
                .post(requestBody())
                .build()
            val (code, responseBody) = awaitHttp(request, nonReplayClient) {
                it.code to it.body.string()
            }
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            if (code == 401 && attempt == 0 && refreshIdToken(token)) {
                attempt++
                continue
            }
            if (code !in 200..299) {
                error(momentResponseDiagnostic("locket-rollcall", code, responseBody,
                    "Upload ảnh Rollcall thất bại"))
            }
            val json = runCatching {
                gson.fromJson(responseBody, JsonObject::class.java)
            }.getOrNull() ?: error("Storage không trả thông tin ảnh Rollcall")
            check(optString(json, "bucket") in setOf("", "locket-rollcall") &&
                optString(json, "name") in setOf("", path)) {
                "Storage trả về ảnh Rollcall không khớp"
            }
            val downloadToken = optString(json, "downloadTokens").substringBefore(',')
            check(downloadToken.isNotBlank()) { "Storage không trả URL ảnh Rollcall" }
            return@withContext Result.success(
                "https://firebasestorage.googleapis.com/v0/b/locket-rollcall/o/" +
                    "$encodedPath?alt=media&token=$downloadToken"
            )
        }
        @Suppress("UNREACHABLE_CODE")
        Result.failure(IllegalStateException("Upload ảnh Rollcall thất bại"))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

/** Best-effort cleanup of an uploaded rendition that was never posted. */
internal suspend fun LocketXApiClient.deleteRollcallImage(
    owner: String, rendition: String, objectId: String
): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken() && getUid() == owner) {
            "Chưa đăng nhập hoặc phiên đã thay đổi"
        }
        val path = rollcallObjectPath(owner, rendition, objectId)
        val encodedPath = URLEncoder.encode(path, Charsets.UTF_8.name()).replace("+", "%20")
        val token = checkNotNull(getToken()?.takeIf { it.isNotBlank() }) { "Chưa đăng nhập" }
        val request = Request.Builder()
            .url("https://firebasestorage.googleapis.com/v0/b/locket-rollcall/o/$encodedPath")
            .addHeader("Authorization", "Bearer $token")
            .delete()
            .build()
        val code = awaitHttp(request, nonReplayClient) { it.code }
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        if (code in 200..299 || code == 404) Result.success(true)
        else Result.failure(Exception("Không xóa được ảnh Rollcall chưa đăng (HTTP $code)"))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}
