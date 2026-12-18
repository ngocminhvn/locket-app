package com.locket.app.core.network

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.*

/**
 * Experimental: fields previously verified statically against the API contract.
 * No live response fixture yet. Reject ambiguous acknowledgements instead of
 * treating any non-error JSON as success. Never log the FCM token or body.
 */
internal suspend fun LocketXApiClient.registerNotificationToken(
    owner: String, token: String?, installationId: String
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Invalid session" }
        val payload = notificationTokenPayload(token, installationId)
        val bytes = checkNotNull(callEndpointBytes("setNotificationToken",
            payload.toString().toByteArray(Charsets.UTF_8), propagateFailure = true,
            cancellable = true, expectedUid = owner))
        // A successful callable may answer with {"result": true}, {"result": null}
        // or an empty object. The contract only guarantees that failures carry a
        // non-empty errors array (or a non-2xx status), so do not require an
        // explicit success flag here.
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
            ?: error("Empty registration response")
        fun meaningfulError(node: com.google.gson.JsonElement?): Boolean = when {
            node == null || node.isJsonNull -> false
            node.isJsonPrimitive -> node.asJsonPrimitive.let {
                (it.isBoolean && !it.asBoolean) || (it.isString && it.asString.isNotBlank())
            }
            node.isJsonArray -> node.asJsonArray.size() > 0
            else -> true
        }
        fun validate(obj: JsonObject) {
            val status = obj.get("status")?.takeUnless { it.isJsonNull }
                ?.let { runCatching { it.asInt }.getOrNull() }
            check(!meaningfulError(obj.get("error")) &&
                !meaningfulError(obj.get("errors")) &&
                (status == null || status in 200..299)) { "Registration rejected" }
        }
        // Simple callables answer {"result": true}; LocketX's wrapped
        // responses carry {status, errors} inside the callable result.
        validate(root)
        root.get("result")?.takeIf { it.isJsonObject }?.let { validate(it.asJsonObject) }
        check(getUid() == owner) { "Session changed during registration" }
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Write one `notification_preferences.<key>` toggle through the original
 * `setUserPreferences` callable (schema verified statically from the
 * original client: `{preferences: [{type, value}]}`). The local copy in
 * NotificationPreferences remains authoritative for on-device filtering;
 * this write lets the sender stop sending. Not live-verified yet.
 */
internal suspend fun LocketXApiClient.setNotificationPreference(
    owner: String, serverKey: String, enabled: Boolean
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                add("preferences", com.google.gson.JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "notification_preferences.$serverKey")
                        addProperty("value", enabled)
                    })
                })
            })
        }
        val response = callEndpoint("setUserPreferences", payload, expectedOwner = owner)
            ?: error("Không nhận được phản hồi")
        check(callableSuccess(response)) {
            callableError(response, "Không đồng bộ được cài đặt thông báo")
        }
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        Result.success(Unit)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
