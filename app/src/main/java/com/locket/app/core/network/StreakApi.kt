package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.*
import com.locket.app.core.model.Moment

/** Authoritative streak metadata, independent of retained moment history. */
internal suspend fun LocketXApiClient.fetchServerStreak(owner: String): Result<ServerStreak> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                add("excluded_users", JsonArray())
                addProperty("fetch_streak", true)
                addProperty("should_count_missed_moments", true)
            })
        }
        val bytes = callEndpointBytes("getLatestMomentV2", payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = owner)
            ?: error("Không tải được trạng thái chuỗi")
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val result = asObj(root, "result") ?: error("Thiếu phản hồi trạng thái chuỗi")
        check(callableSuccess(result)) { callableError(result, "Không tải được trạng thái chuỗi") }
        val streak = asObj(result, "streak") ?: error("Máy chủ chưa trả thông tin chuỗi")
        val count = streak.get("count")?.asInt ?: error("Thiếu số ngày chuỗi")
        check(count >= 0) { "Số ngày chuỗi không hợp lệ" }
        val rawDate = optString(streak, "last_updated_yyyymmdd")
        val last = if (rawDate.isBlank() || rawDate == "0") null else
            java.time.LocalDate.parse(rawDate, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        check(count == 0 || last != null) { "Thiếu ngày cập nhật chuỗi" }
        // Optional metadata does not change existing restore eligibility.
        val past = asObj(streak, "past_streak")?.let { previous ->
            runCatching {
                val previousCount = previous.get("count")?.asString?.toIntOrNull() ?: error("Missing count")
                require(previousCount > 0)
                val date = java.time.LocalDate.parse(optString(previous, "last_updated_yyyymmdd"),
                    java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                PastStreak(previousCount, date)
            }.getOrNull()
        }
        Result.success(ServerStreak(count, last, past))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

data class FeedSync(val moments: List<Moment>, val syncToken: String?, val notModified: Boolean = false)
