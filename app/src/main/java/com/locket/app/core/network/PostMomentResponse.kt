package com.locket.app.core.network

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.locket.app.core.common.safeMomentDiagnostic

private val diagnosticGson = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()

private fun redactJson(element: JsonElement): JsonElement {
    if (element.isJsonObject) {
        val copy = JsonObject()
        for ((key, value) in element.asJsonObject.entrySet()) {
            val normalized = key.lowercase().filter { it.isLetterOrDigit() }
            if (normalized.contains("token") || normalized.contains("password") ||
                normalized.contains("secret") || normalized in setOf("authorization", "apikey", "cookie", "setcookie", "verificationcode", "otp", "sessioninfo", "credential")) {
                copy.addProperty(key, "[REDACTED]")
            } else copy.add(key, redactJson(value))
        }
        return copy
    }
    if (element.isJsonArray) return com.google.gson.JsonArray().apply {
        element.asJsonArray.forEach { add(redactJson(it)) }
    }
    return element
}

internal fun momentResponseDiagnostic(endpoint: String, code: Int?, body: String, reason: String): String {
    val json = runCatching { JsonParser.parseString(body) }.getOrNull()
    val rendered = if (json == null) body else diagnosticGson.toJson(redactJson(json))
    return "$endpoint · HTTP ${code ?: "không có dữ liệu"}\n${safeMomentDiagnostic(reason)}\nPhản hồi máy chủ:\n${safeMomentDiagnostic(rendered.ifBlank { "(trống)" })}"
}

/**
 * Live postMomentV2 replies have HTTP 200, a canonical UID and no status.
 * An absent/null status is not a failure; an explicit invalid status, errors,
 * or missing canonical UID remains unconfirmed. Never replay a POST here.
 */
internal fun parsePostMomentResponse(
    code: Int,
    body: String,
    expectedRestoreDate: Int? = null,
    previousStreakCount: Int? = null
): LocketXApiClient.PostResult {
    fun fail(reason: String, rateLimited: Boolean = false) = LocketXApiClient.PostResult(false,
        errorMessage = momentResponseDiagnostic("postMomentV2", code, body, reason),
        restoreRateLimited = rateLimited)
    if (code !in 200..299 || (expectedRestoreDate != null && code != 200)) return fail("HTTP không thành công")
    val root = runCatching { JsonParser.parseString(body) }.getOrNull()
        ?.takeIf { it.isJsonObject }?.asJsonObject ?: return fail("JSON phản hồi không hợp lệ")
    fun hasError(value: JsonElement?): Boolean =
        value != null && !value.isJsonNull && (!value.isJsonArray || value.asJsonArray.size() != 0)
    val result = root.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
        ?: return fail("Thiếu result")
    val statusValue = result.get("status")?.takeUnless { it.isJsonNull }
    val status = statusValue?.let { runCatching { it.asString.toInt() }.getOrNull() }
    val statusLabel = statusValue?.toString() ?: "không có"
    if (expectedRestoreDate != null) {
        val errors = result.get("errors")?.takeIf { it.isJsonArray }?.asJsonArray
        val messages = errors?.mapNotNull { it.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString }.orEmpty()
        if (status == 400 && "Streak couldn't be restored" in messages)
            return fail("Máy chủ từ chối: ngày này không khôi phục được nữa")
        if (status == 401 && "Too many requests" in messages)
            return fail("Gửi quá nhanh, chờ vài phút rồi thử lại", rateLimited = true)
    }
    if (statusValue != null && (status == null || status !in 200..299))
        return fail("result.status: $statusLabel — không thành công")
    if (hasError(root.get("error")) || hasError(root.get("errors")) ||
        hasError(result.get("error")) || hasError(result.get("errors")))
        return fail("result.status: $statusLabel — máy chủ trả lỗi")
    val data = result.get("data")
    val item = when {
        data?.isJsonObject == true -> data.asJsonObject
        data?.isJsonArray == true -> data.asJsonArray.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        else -> null
    }
    if (hasError(item?.get("error")) || hasError(item?.get("errors")))
        return fail("result.status: $statusLabel — dữ liệu trả lỗi")
    fun uid(obj: JsonObject?): String? = obj?.get("canonical_uid")
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it.isNotBlank() }
    val id = uid(item) ?: uid(result)
    if (expectedRestoreDate != null) {
        val containers = listOfNotNull(result, item)
        fun strictInt(value: JsonElement?): Int? = value?.takeIf {
            it.isJsonPrimitive && it.asJsonPrimitive.isNumber
        }?.asString?.toIntOrNull()
        val dates = containers.mapNotNull { it.get("streak_recovery_yyyymmdd") }
        if (dates.isEmpty() || dates.any { strictInt(it) != expectedRestoreDate })
            return fail("Chưa xác nhận được ngày khôi phục; không gửi lại để tránh đăng trùng")
        val streaks = containers.mapNotNull { it.get("streak") }
        if (previousStreakCount != null && streaks.any {
            !it.isJsonObject || strictInt(it.asJsonObject.get("count")) != previousStreakCount + 1
        }) return fail("Chưa xác nhận được số ngày chuỗi sau khôi phục")
        return LocketXApiClient.PostResult(success = true, momentId = id)
    }
    return LocketXApiClient.PostResult(success = true, momentId = id
        ?: return fail("result.status: $statusLabel — thiếu canonical_uid, chưa xác nhận đã đăng"))
}
