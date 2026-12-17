package com.locket.app.core.network

import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.*
import com.locket.app.core.nativebridge.RustLocketXCore

/** Verified group callable operations. Writes require explicit user action. */
internal suspend fun LocketXApiClient.groupCall(endpoint: String, args: JsonObject, owner: String): Result<JsonObject> = withContext(Dispatchers.IO) {
    try {
        require(endpoint in setOf("createGroup", "groupChatOp", "groupUserOp", "updateGroup",
            "getGroupsState", "getGroupMessages", "getGroupChatsUpdates"))
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        // createGroup and groupUserOp share the `group_membership` reCAPTCHA
        // context in the original client. The token is optional there: it is
        // omitted when App Check is available or reCAPTCHA cannot run.
        val callArgs = if (endpoint == "createGroup" || endpoint == "groupUserOp") {
            val recaptchaToken = RecaptchaTokens.token("group_membership")
            if (recaptchaToken != null) {
                args.deepCopy().apply { addProperty("recaptcha_token", recaptchaToken) }
            } else args
        } else args
        val payload = JsonObject().apply { add("data", callArgs) }
        var httpCode: Int? = null
        val bytes = checkNotNull(callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = owner, onHttpCode = { httpCode = it }))
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val result = root.get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
        val status = result.get("status")?.let { runCatching { it.asInt }.getOrNull() }
        val hasErrors = result.get("errors")?.let { !it.isJsonNull && (!it.isJsonArray || it.asJsonArray.size() > 0) } == true
        val callableError = root.get("error")?.takeUnless { it.isJsonNull }
        check(status == 200 && !hasErrors && callableError == null) {
            // Do not log response bodies, group IDs, message text or credentials.
            val operation = args.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: "read"
            android.util.Log.w("LocketXGroups", "Rejected group call: endpoint=$endpoint op=$operation status=$status errors=$hasErrors callableError=${callableError != null}")
            momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8),
                if (status == null) "Chưa xác nhận được thao tác nhóm (thiếu status)"
                else "Máy chủ từ chối thao tác nhóm (status $status)")
        }
        Result.success(result.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject())
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal fun LocketXApiClient.groupEvents(owner: String): kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.callbackFlow {
    check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
    val token = checkNotNull(getToken())
    check(getUid() == owner)
    val request = Request.Builder().url("wss://api.locketcamera.com/wss_v2/groups")
        .header("Authorization", "Bearer $token").build()
    val socket = client.newWebSocket(request, object : okhttp3.WebSocketListener() {
        override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) {
            trySend("")
        }
        override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
            if (getUid() != owner) { close(); return }
            val event = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: return
            if (event.get("type")?.asString in setOf("groupUpdates", "groupChatUpdate"))
                trySend(event.get("group_id")?.takeUnless { it.isJsonNull }?.asString.orEmpty())
        }
        override fun onClosing(webSocket: okhttp3.WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            close()
        }
        override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) { close(t) }
        override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) { close() }
    })
    awaitClose { socket.cancel() }
}

/** Read-only social browsing. Never create memberships or mark read implicitly. */
internal suspend fun LocketXApiClient.fetchSocialData(endpoint: String, args: JsonObject, owner: String): Result<JsonObject> = withContext(Dispatchers.IO) {
    try {
        val kind = when (endpoint) {
            "getGroupsState" -> 1
            "getGroupMessages" -> 2
            "getRollcallPosts" -> 3
            else -> error("API không được hỗ trợ")
        }
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        val payload = JsonObject().apply { add("data", args) }
        val bytes = callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8), propagateFailure = true, cancellable = true, expectedUid = owner)
            ?: error("Không tải được dữ liệu")
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        check(bytes.size <= 16 * 1024 * 1024) { "Phản hồi quá lớn" }
        val parsed = RustLocketXCore.parseSocial(bytes, kind)
        val data = if (parsed != null) gson.fromJson(parsed.toString(Charsets.UTF_8), JsonObject::class.java) else {
            val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
            val result = root.get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
            check(result.get("status")?.asInt == 200) { "Máy chủ từ chối hoặc chưa bật tính năng" }
            val outer = result.getAsJsonObject("data") ?: error("Thiếu dữ liệu")
            outer.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: outer
        }
        val key = when (kind) { 1 -> "groups"; 2 -> "messages"; else -> "posts" }
        check(data.get(key)?.isJsonArray == true) { "Phản hồi không đúng định dạng" }
        Result.success(data)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

// ==========================================
// ROLLCALL
// ==========================================

/** One processed Rollcall photo, exactly as the original Android client
 * puts it in postRollcall.items[] (decompiled.js processAsset). */
internal data class RollcallItemUpload(
    val mainUrl: String,
    val thumbnailUrl: String,
    val creationDateMs: Long,
    val width: Int,
    val height: Int
)
