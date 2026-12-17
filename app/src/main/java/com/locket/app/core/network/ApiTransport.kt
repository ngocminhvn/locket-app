package com.locket.app.core.network

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.*
import kotlin.random.Random
import com.locket.app.core.model.User
import com.locket.app.core.network.LocketXApiClient.CallableMeta

internal fun okhttp3.ResponseBody.callableBytes(): ByteArray {
    val limit = 16L * 1024 * 1024
    require(contentLength() <= limit) { "Phản hồi máy chủ quá lớn" }
    val buffer = source()
    require(!buffer.request(limit + 1)) { "Phản hồi máy chủ quá lớn" }
    return buffer.readByteArray()
}

/**
 * Callable ghi (changeProfileInfo/...) tra ve dang khac
 * nhau tuy endpoint: {status: 200} (kieu sendFriendRequest) hoac
 * {success: true} / {data: {success: true}} (kieu changeProfileInfo
 * cua goc, ~1336372: r5.data.success). Thanh cong khi status 2xx,
 * hoac success == true; neu khong co ca 2 thi chi can khong co
 * mang errors.
 */
internal fun LocketXApiClient.callableSuccess(resp: JsonObject?): Boolean {
    if (resp == null) return false
    // Firebase error envelope {error: {...}} has no status/success/errors,
    // so without this guard a 401/403 would read as success.
    if (resp.has("error") && !resp.get("error").isJsonNull) return false
    resp.get("status")?.takeIf { !it.isJsonNull }?.let {
        return try { it.asInt in 200..299 } catch (e: Exception) { false }
    }
    resp.get("success")?.takeIf { !it.isJsonNull }?.let {
        return try { it.asBoolean } catch (e: Exception) { false }
    }
    asObj(resp, "data")?.get("success")?.takeIf { !it.isJsonNull }?.let {
        return try { it.asBoolean } catch (e: Exception) { false }
    }
    val errors = resp.getAsJsonArray("errors")
    return errors == null || errors.size() == 0
}

/** Trich loi that tu response callable: errors[0] / error.message / message. */
internal fun LocketXApiClient.callableError(resp: JsonObject?, fallback: String): String {
    if (resp == null) return fallback
    val meta = synchronized(callableMeta) { callableMeta.lastOrNull { it.result.get() === resp } }
    val endpoint = meta?.endpoint ?: "Callable"
    return momentResponseDiagnostic(endpoint, meta?.code, resp.toString(), fallback)
}

internal suspend fun LocketXApiClient.callEndpoint(endpoint: String, payload: JsonObject, expectedOwner: String? = null): JsonObject? {
    // Preserve optional read/fallback behavior. User-initiated operations
    // propagate transport errors instead of replacing them with a null reply.
    val strict = endpoint in setOf("sendVerificationCode", "checkVerificationCode", "updateEmailAddress",
        "verifyEditedPhoneNumber", "changeProfileInfo", "setUserPreferences", "generateInviteToken",
        "sendFriendRequest", "sendFriendRequestV2",
        "createAccountWithEmailPasswordV2", "validateUsernameV2", "setUsernameV2", "requestUserDataExport",
        "reactToMoment", "reportMoment", "blockFriend", "toggleFriendHidden", "sendChatMessageReaction",
        "reportMessage", "getMomentViews", "getLatestMomentV2")
    var httpCode: Int? = null
    val bytes = callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
        propagateFailure = strict, cancellable = expectedOwner != null,
        expectedUid = expectedOwner, onHttpCode = { httpCode = it }) ?: return null
    return try {
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val result = root?.get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
        result?.also { obj ->
            synchronized(callableMeta) {
                callableMeta.removeAll { it.result.get() == null }
                if (callableMeta.size >= 64) callableMeta.removeFirst()
                callableMeta.addLast(CallableMeta(java.lang.ref.WeakReference(obj), endpoint, httpCode))
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) {
        if (strict) error(momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8),
            "JSON phản hồi không hợp lệ"))
        null
    }
}

internal suspend fun LocketXApiClient.awaitHttpBytes(request: Request): Pair<Int, ByteArray> =
    awaitHttp(request, client) { it.code to it.body.callableBytes() }

internal suspend fun <T> LocketXApiClient.awaitHttp(request: Request, transport: OkHttpClient, read: (okhttp3.Response) -> T): T =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val call = transport.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                continuation.resumeWith(runCatching { response.use(read) })
            }
        })
    }

internal fun LocketXApiClient.extractString(fields: JsonObject?, fieldName: String): String {
    val v = fields?.getAsJsonObject(fieldName)?.get("stringValue") ?: return ""
    return if (v.isJsonNull) "" else try { v.asString } catch (e: Exception) { "" }
}

/** Doc object con cua JSON callable: null khi field vang mat / null / khong phai object. */
internal fun LocketXApiClient.asObj(obj: JsonObject?, fieldName: String): JsonObject? {
    val el = obj?.get(fieldName) ?: return null
    return if (el.isJsonObject) el.asJsonObject else null
}

/** Doc chuoi tu JSON callable: tra "" khi field vang mat hoac null (JsonNull.asString() se throw). */
internal fun LocketXApiClient.optString(obj: JsonObject?, fieldName: String): String {
    val el = obj?.get(fieldName) ?: return ""
    return if (el.isJsonNull) "" else try { el.asString } catch (e: Exception) { "" }
}

/**
 * Doc timestamp that cua Firestore REST.
 * Dang chuan: fields.<name>.timestampValue = chuoi RFC3339.
 * Dang phong thu: mapValue {seconds, nanos} (neu server luu dang map).
 * Tra ve epoch millis, hoac null neu khong doc duoc.
 */
internal fun LocketXApiClient.extractTimestampMs(fields: JsonObject?, fieldName: String): Long? {
    val fieldObj = fields?.getAsJsonObject(fieldName) ?: return null
    fieldObj.get("timestampValue")?.takeIf { !it.isJsonNull }?.asString?.let { ts ->
        return try {
            java.time.Instant.parse(ts).toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }
    val seconds = fieldObj.getAsJsonObject("mapValue")
        ?.getAsJsonObject("fields")
        ?.getAsJsonObject("seconds")
        ?.get("integerValue")?.asString?.toLongOrNull()
    return seconds?.let { it * 1000 }
}

/** Cung cong thuc timeAgo dung o parseMomentJson: vua xong / Xm / Xh / Xd. */
internal fun LocketXApiClient.formatTimeAgo(epochSeconds: Long): String {
    val diff = (System.currentTimeMillis() / 1000) - epochSeconds
    return when {
        diff < 60 -> "vừa xong"
        diff < 3600 -> "${diff / 60}m"
        diff < 86400 -> "${diff / 3600}h"
        else -> "${diff / 86400}d"
    }
}

internal fun LocketXApiClient.parseFirebaseError(respStr: String): String {
    return try {
        val json = gson.fromJson(respStr, JsonObject::class.java)
        json.getAsJsonObject("error")?.get("message")?.asString ?: respStr
    } catch (e: Exception) {
        respStr
    }
}

internal fun LocketXApiClient.generateRandomId(length: Int = 20): String {
    val allowedChars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    return (1..length)
        .map { allowedChars[Random.nextInt(allowedChars.length)] }
        .joinToString("")
}



/** acceptFriendRequest acknowledgement; transport must already have verified HTTP 200. */
internal fun confirmsAcceptedFriend(root: JsonElement?, expectedUid: String): Boolean {
if (expectedUid.isBlank() || root?.isJsonObject != true) return false
val envelope = root.asJsonObject
val result = envelope.get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
val data = result.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
if (listOf(envelope, result, data).any { obj ->
    obj.get("error")?.let { !it.isJsonNull } == true ||
        obj.get("errors")?.let { !it.isJsonNull && (!it.isJsonArray || it.asJsonArray.size() > 0) } == true ||
        obj.get("status")?.takeUnless { it.isJsonNull }?.let {
            runCatching { it.asInt in 200..299 }.getOrDefault(false).not()
        } == true ||
        obj.get("success")?.takeUnless { it.isJsonNull }?.let {
            !it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean || !it.asBoolean
        } == true
}) return false
val uid = data.get("user_uid") ?: return false
return uid.isJsonPrimitive && uid.asJsonPrimitive.isString && uid.asString == expectedUid
}
