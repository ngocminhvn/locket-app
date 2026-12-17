package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.*
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.model.User
import com.locket.app.core.model.momentMissingFields
import com.locket.app.core.nativebridge.RustLocketXCore
import com.locket.app.core.model.momentAge

internal suspend fun LocketXApiClient.fetchMomentsFeed(syncToken: String? = null): Result<FeedSync> = withContext(Dispatchers.IO) {
    try {
        if (!ensureFreshToken()) error("Chưa đăng nhập")
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                // Goc getLatestMomentV2 (bundle ~1025200, flows 9):
                // {should_count_missed_moments: true, last_fetch: 1,
                //  sync_token, include_group_moments}.
                addProperty("should_count_missed_moments", true)
                addProperty("last_fetch", 1)
                addProperty("include_group_moments", true)
                if (!syncToken.isNullOrBlank()) addProperty("sync_token", syncToken)
            })
        }
        if (RustLocketXCore.isAvailable) {
            var httpCode: Int? = null
            val responseBody = callEndpointBytes("getLatestMomentV2", payload,
                onHttpCode = { httpCode = it })
                ?: error("Không tải được feed")
            // Defensive: the verified 304 is result.status in the body,
            // but a real HTTP 304 must read as not-modified, not a
            // parse failure that retries the whole worker.
            if (httpCode == 304) {
                return@withContext Result.success(FeedSync(emptyList(), syncToken, notModified = true))
            }
            val delta = RustLocketXCore.parseFeed(responseBody)
            val nextToken = delta.syncToken?.takeIf { it.isNotBlank() } ?: syncToken
            val names = cachedUserNames(delta.moments.map { it.userUid })
            val resolved = delta.moments.map { moment ->
                names[moment.userUid]?.let { name ->
                    moment.copy(userName = name.first, userAvatarUrl = name.second)
                } ?: moment
            }
            return@withContext Result.success(FeedSync(resolved, nextToken, delta.notModified))
        }

        // Compatibility fallback for builds where the native libraries have
        // not been produced yet. Keep it until all four packaged ABIs have
        // passed parser parity and device smoke tests.
        var fallbackHttpCode: Int? = null
        val fallbackBytes = callEndpointBytes("getLatestMomentV2", payload,
            onHttpCode = { fallbackHttpCode = it }) ?: error("Không tải được feed")
        if (fallbackHttpCode == 304) {
            return@withContext Result.success(FeedSync(emptyList(), syncToken, notModified = true))
        }
        val fallbackRoot = gson.fromJson(fallbackBytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val response = fallbackRoot?.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: fallbackRoot ?: error("Không tải được feed")
        val status = response.get("status")?.asInt ?: 0
        val nextToken = optString(response, "sync_token").ifBlank { syncToken }
        if (status == 304) return@withContext Result.success(FeedSync(emptyList(), nextToken, notModified = true))
        if (status != 200) error(callableError(response, "Feed trả result.status $status"))
        val errors = response.get("errors")
        if (errors?.isJsonArray == true && errors.asJsonArray.size() > 0) error(callableError(response, "Máy chủ trả lỗi feed"))
        val records = momentArray(response)?.mapNotNull { item ->
            if (item.isJsonObject) parseMomentJson(item.asJsonObject) else null
        }.orEmpty()
        val names = cachedUserNames(records.map { it.userUid })
        val resolved = records.map { m ->
            val name = names[m.userUid]
            if (name != null) m.copy(userName = name.first, userAvatarUrl = name.second).decodedFrom(m) else m
        }
        Result.success(FeedSync(resolved, nextToken))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** Read-only Time Travel sampling. Both boundaries are epoch milliseconds. */
internal suspend fun LocketXApiClient.getSampledMoments(owner: String, start: Long, end: Long, count: Int): Result<List<Moment>> = withContext(Dispatchers.IO) {
    try {
        require(start < end && count in 1..120)
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("start", start)
                addProperty("end", end)
                addProperty("count", count)
            })
        }
        val bytes = checkNotNull(callEndpointBytes("getSampledMoments", payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = owner))
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val result = root.get("result")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: error("Rewind: thiếu kết quả từ máy chủ")
        val errors = result.get("errors")
        check(root.get("error")?.isJsonNull != false && result.get("status")?.asInt == 200 &&
            (errors == null || errors.isJsonNull || errors.isJsonArray && errors.asJsonArray.size() == 0)) {
            "Máy chủ không trả được Rewind"
        }
        val rows = momentArray(result) ?: error("Rewind: định dạng dữ liệu không hợp lệ")
        val records = rows.mapNotNull { item ->
            if (item.isJsonObject) parseMomentJson(item.asJsonObject) else null
        }.filter { it.timestampSeconds >= start / 1000 && it.timestampSeconds < end / 1000 }
        check(rows.size() == 0 || records.isNotEmpty()) { "Rewind: dữ liệu không khớp tháng yêu cầu" }
        Result.success(records)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal fun LocketXApiClient.momentArray(response: JsonObject): JsonArray? {
    val data = response.get("data") ?: return null
    return when {
        data.isJsonArray -> data.asJsonArray
        data.isJsonObject -> data.asJsonObject.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
        else -> null
    }
}

data class HistoryCursor(val date: String, val documentName: String)
data class HistoryPage(val moments: List<Moment>, val nextPageToken: HistoryCursor?, val partial: Boolean)

// Query by date with an exact timestamp/document-name boundary; preserve
// nanoseconds and tie-breaking so equal timestamps never skip records.

/** Read exactly one account-owned history document for optional push warming. */
internal suspend fun LocketXApiClient.fetchHistoryEntry(owner: String, momentId: String): Result<Moment?> = withContext(Dispatchers.IO) {
    try {
        require(owner.isNotBlank() && momentId.isNotBlank() && '/' !in momentId)
        check(getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val token = getToken() ?: error("Chưa đăng nhập")
        val url = LocketXApiClient.FIRESTORE_HISTORY_URL.toHttpUrl().newBuilder()
            .addPathSegment("history").addPathSegment(owner).addPathSegment("entries")
            .addPathSegment(momentId).build()
        val request = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").build()
        val doc = awaitHttp(request, client) { response ->
            if (response.code == 404) null
            else {
                check(response.isSuccessful) { "Không đọc được moment" }
                gson.fromJson(response.body.callableBytes().toString(Charsets.UTF_8), JsonObject::class.java)
            }
        }
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val fields = doc?.let { asObj(it, "fields") } ?: return@withContext Result.success(null)
        val values = RestFields(fields)
        val id = values.text("canonical_uid").ifBlank { optString(doc, "name").substringAfterLast('/') }
        val sender = values.text("user")
        val thumb = values.text("thumbnail_url")
        val timestampMs = values.timestamp("date")?.toEpochMilli()
        if (id != momentId || sender.isBlank() || !thumb.startsWith("https://") || timestampMs == null)
            return@withContext Result.success(null)
        val timestamp = Math.floorDiv(timestampMs, 1000L)
        val name = cachedUserNames(listOf(sender))[sender]
        Result.success(Moment(id = id, userUid = sender, userName = name?.first.orEmpty(),
            userAvatarUrl = name?.second.orEmpty(), thumbnailUrl = thumb,
            videoUrl = values.text("video_url").ifBlank { null }, caption = values.text("caption"),
            timestampSeconds = timestamp, timeAgo = formatMomentAge(timestamp), md5 = values.text("md5"),
            overlaysJson = firestoreOverlays(fields), missingFields = momentMissingFields(fields::has),
            groupId = values.text("group_id").takeIf { it.isNotBlank() },
            groupConversationOnly = values.boolean("group_conversation_only") == true, groupMetadataKnown = true,
            timestampSubsecondMs = Math.floorMod(timestampMs, 1000L).toInt()))
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.fetchHistoryPage(pageToken: HistoryCursor? = null, ownOnly: Boolean = false, friendUid: String? = null, limit: Int = 24): Result<HistoryPage> = withContext(Dispatchers.IO) {
    try {
        require(limit in 1..24)
        ensureFreshToken()
        val token = getToken()
        val uid = getUid()
        if (token.isNullOrBlank() || uid.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Chưa đăng nhập"))
        }
        val url = "${LocketXApiClient.FIRESTORE_HISTORY_URL}/history/$uid:runQuery"
        val query = JsonObject().apply {
            add("from", gson.toJsonTree(listOf(mapOf("collectionId" to "entries"))))
            if (ownOnly || !friendUid.isNullOrBlank()) add("where", gson.toJsonTree(mapOf("fieldFilter" to mapOf(
                "field" to mapOf("fieldPath" to "user"),
                "op" to "EQUAL",
                "value" to mapOf("stringValue" to (if (ownOnly) uid else requireNotNull(friendUid)))
            ))))
            add("orderBy", gson.toJsonTree(listOf(
                mapOf("field" to mapOf("fieldPath" to "date"), "direction" to "DESCENDING"),
                mapOf("field" to mapOf("fieldPath" to "__name__"), "direction" to "DESCENDING")
            )))
            addProperty("limit", limit)
            if (pageToken != null) add("startAt", JsonObject().apply {
                addProperty("before", false)
                add("values", gson.toJsonTree(listOf(
                    mapOf("timestampValue" to pageToken.date),
                    mapOf("referenceValue" to pageToken.documentName)
                )))
            })
        }
        val payload = JsonObject().apply { add("structuredQuery", query) }
        val request = Request.Builder().url(url)
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        val responseBytes = awaitHttp(request, client) { response ->
            if (!response.isSuccessful) error(momentResponseDiagnostic("Firestore/history", response.code,
                response.peekBody(16_384L).string(), "Không tải được lịch sử"))
            response.body.callableBytes()
        }
        if (RustLocketXCore.isAvailable) {
            val page = RustLocketXCore.parseHistory(responseBytes, uid, ownOnly, limit)
            val next = page.nextTimestamp?.let { date ->
                HistoryCursor(date, requireNotNull(page.nextDocument))
            }
            val names = if (ownOnly) emptyMap() else cachedUserNames(page.moments.map { it.userUid })
            val resolved = page.moments.map { moment ->
                names[moment.userUid]?.let { name -> moment.copy(userName = name.first, userAvatarUrl = name.second) } ?: moment
            }
            return@withContext Result.success(HistoryPage(resolved, next, page.partial))
        }
        val rows = gson.fromJson(responseBytes.toString(Charsets.UTF_8), JsonArray::class.java)
            ?: error("Phản hồi lịch sử trống")
        var partial = false
        val documents = rows.mapNotNull { row ->
            val entry = row.takeIf { it.isJsonObject }?.asJsonObject
            val document = entry?.get("document")
            if (entry == null || entry.has("error") || (document == null && !entry.has("readTime"))) partial = true
            document
        }
        val next = if (documents.size < limit) null else documents.asReversed().firstNotNullOfOrNull { row ->
            val doc = row.takeIf { it.isJsonObject }?.asJsonObject ?: return@firstNotNullOfOrNull null
            val fields = asObj(doc, "fields") ?: return@firstNotNullOfOrNull null
            val date = asObj(fields, "date")?.let { optString(it, "timestampValue") }.orEmpty()
            val name = optString(doc, "name")
            if (date.isBlank() || name.isBlank() || runCatching { java.time.Instant.parse(date) }.isFailure) null
            else HistoryCursor(date, name)
        }
        val records = documents.mapNotNull { row ->
            val doc = row.takeIf { it.isJsonObject }?.asJsonObject
            val fields = doc?.let { asObj(it, "fields") }
            if (doc == null || fields == null) {
                partial = true
                return@mapNotNull null
            }
            val name = optString(doc, "name")
            if (name.isBlank()) partial = true
            val values = RestFields(fields)
            val id = values.text("canonical_uid").ifBlank { name.substringAfterLast('/') }
            val thumb = values.text("thumbnail_url")
            val owner = values.text("user")
            if (ownOnly && owner.isNotBlank() && owner != uid) return@mapNotNull null
            val timestampMs = values.timestamp("date")?.toEpochMilli()
            if (id.isBlank() || thumb.isBlank() || owner.isBlank() || timestampMs == null) {
                partial = true
                return@mapNotNull null
            }
            val timestamp = Math.floorDiv(timestampMs, 1000L)
            Moment(id = id, userUid = owner, userName = "",
                thumbnailUrl = thumb, videoUrl = values.text("video_url").ifBlank { null },
                caption = values.text("caption"), timestampSeconds = timestamp,
                timeAgo = formatMomentAge(timestamp), md5 = values.text("md5"), overlaysJson = firestoreOverlays(fields),
                missingFields = momentMissingFields(fields::has),
            groupId = values.text("group_id").takeIf { it.isNotBlank() },
            groupConversationOnly = values.boolean("group_conversation_only") == true, groupMetadataKnown = true, timestampSubsecondMs = Math.floorMod(timestampMs, 1000L).toInt())
        }.orEmpty()
        val names = if (ownOnly) emptyMap() else cachedUserNames(records.map { it.userUid })
        val resolved = records.map { m ->
            val name = names[m.userUid]
            if (name != null) m.copy(userName = name.first, userAvatarUrl = name.second).decodedFrom(m) else m
        }
        Result.success(HistoryPage(resolved, next, partial))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal fun LocketXApiClient.formatMomentAge(timestamp: Long): String = momentAge(System.currentTimeMillis() / 1000, timestamp)

// Firestore REST wraps each nested field in its Value representation.
internal fun LocketXApiClient.unwrapFirestore(value: JsonElement): JsonElement {
    if (!value.isJsonObject) return value
    val obj = value.asJsonObject
    obj.get("mapValue")?.takeIf { it.isJsonObject }?.let { map ->
        return JsonObject().apply {
            map.asJsonObject.getAsJsonObject("fields")?.entrySet()?.forEach { (key, item) -> add(key, unwrapFirestore(item)) }
        }
    }
    obj.get("arrayValue")?.takeIf { it.isJsonObject }?.let { array ->
        return JsonArray().apply { array.asJsonObject.getAsJsonArray("values")?.forEach { add(unwrapFirestore(it)) } }
    }
    obj.get("integerValue")?.let { return it.asString.toLongOrNull()?.let { n -> com.google.gson.JsonPrimitive(n) } ?: it }
    for (key in listOf("stringValue", "doubleValue", "booleanValue", "timestampValue", "nullValue")) {
        obj.get(key)?.let { return if (key == "nullValue") com.google.gson.JsonNull.INSTANCE else it }
    }
    return value
}

internal fun LocketXApiClient.firestoreOverlays(fields: JsonObject): String =
    runCatching { fields.get("overlays")?.let(::unwrapFirestore)?.takeIf { it.isJsonArray }?.toString() }.getOrNull() ?: "[]"

internal fun LocketXApiClient.parseMomentJson(mObj: JsonObject): Moment? {
    val id = optString(mObj, "canonical_uid").ifBlank { optString(mObj, "id") }
    val thumb = optString(mObj, "thumbnail_url")
    val owner = optString(mObj, "user")
    val date = mObj.get("date")?.takeIf { it.isJsonObject }?.asJsonObject
    val timestamp = optString(date, "_seconds").toLongOrNull() ?: return null
    if (id.isBlank() || thumb.isBlank() || owner.isBlank()) return null
    return Moment(id = id, userUid = owner, userName = "", thumbnailUrl = thumb,
        videoUrl = optString(mObj, "video_url").ifBlank { null },
        caption = optString(mObj, "caption"), timestampSeconds = timestamp,
        timeAgo = formatMomentAge(timestamp), md5 = optString(mObj, "md5"),
        overlaysJson = mObj.get("overlays")?.takeIf { it.isJsonArray }?.toString() ?: "[]",
        missingFields = momentMissingFields(mObj::has),
        groupId = mObj.get("group_id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() },
        groupConversationOnly = mObj.get("group_conversation_only")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true,
        groupMetadataKnown = true,
        timestampSubsecondMs = (optString(date, "_nanoseconds").toIntOrNull()
            ?.takeIf { it in 0..999_999_999 } ?: 0) / 1_000_000)
}

internal suspend fun LocketXApiClient.reactToMoment(momentUid: String, ownerUid: String, reaction: String, intensity: Double = 1.0, expectedAccount: String? = getUid()): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val account = getUid()
        check(!account.isNullOrBlank() && account == expectedAccount && ownerUid.isNotBlank() && ownerUid != account &&
            momentUid.length in 1..128 && reaction.isNotBlank() && reaction.length <= 64 &&
            intensity.isFinite() && intensity in 0.0..1.0) { "Biểu cảm không hợp lệ" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("moment_uid", momentUid)
                addProperty("reaction", reaction)
                addProperty("intensity", intensity)
            })
        }
        confirmDeletion("reactToMoment", payload, momentUid, "Lỗi gửi biểu cảm", DeleteConfirmation.Policy.MOMENT_MUTATION, account)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Danh dau 1 moment da xem (callable markMomentAsViewed, spec JSON
 * xac minh LIVE: request {moment_uid}, tra status 200).
 * Goc chi goi khi chua co trong list viewedMomentUids noi bo, cap 100
 * (bundle ~1247103; gate RC androidMarkMomentAsViewed — repo khong
 * doc RC nen bo qua gate). Dedupe + cap nam o ViewModel.
 */
internal suspend fun LocketXApiClient.markReactionAsViewed(moment: Moment, reaction: MomentReaction, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && moment.userUid == owner && !moment.isLocal &&
            moment.id.length in 1..128 && reaction.id.isNotBlank() && !reaction.viewed) { "Hoạt động không hợp lệ" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("moment_uid", moment.id)
                addProperty("reaction_uid", reaction.id)
                if (reaction.seconds != null && reaction.nanos != null) add("reaction_created_at", JsonObject().apply {
                    addProperty("_seconds", reaction.seconds)
                    addProperty("_nanoseconds", reaction.nanos)
                })
            })
        }
        confirmDeletion("markReactionAsViewed", payload, reaction.id, "Chưa xác nhận đã xem biểu cảm",
            DeleteConfirmation.Policy.MOMENT_MUTATION, owner)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.markMomentAsViewed(momentUid: String, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("moment_uid", momentUid)
            })
        }
        confirmDeletion("markMomentAsViewed", payload, momentUid, "Lỗi đánh dấu đã xem", expectedOwner = owner)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Luot xem 1 moment: getMomentViews {moment_uid} (bundle 1025858,
 * callsite ~1598928; response data.data.moment_views =
 * [{user, viewed_at}], map qua toMomentView {userId, timestamp}).
 * CHI OWNER xem duoc — probe 27/11 tra 401 "User does not have access
 * to this moment" cho moment cua ban. Tra ve SO LUOT XEM (do dai
 * moment_views; optional end_before is requested only when the user loads another page.
 * The raw viewed_at timestamp is preserved; live cursor verification is still required.
 */
// end_before is documented statically; preserve the raw viewed_at JSON.
// Cursor wire format remains subject to live verification.
data class MomentViewsPage(val viewers: List<Friend>)

internal suspend fun LocketXApiClient.getMomentViews(momentUid: String): Result<MomentViewsPage> = withContext(Dispatchers.IO) {
    try {
        val owner = getUid()
        check(!owner.isNullOrBlank() && momentUid.isNotBlank() && ensureFreshToken() && getUid() == owner) {
            "Phiên đăng nhập không hợp lệ"
        }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("moment_uid", momentUid)
            })
        }
        val bytes = callEndpointBytes("getMomentViews", payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = owner)
            ?: error("Không nhận được phản hồi")
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
            ?: error("Phản hồi không hợp lệ")
        val response = root.get("result")?.let {
            check(it.isJsonObject) { "Result không hợp lệ" }
            it.asJsonObject
        } ?: root
        fun hasFailure(obj: JsonObject): Boolean {
            val status = obj.get("status")?.takeUnless { it.isJsonNull }
            if (status != null && runCatching { status.asString.toInt() == 200 }.getOrDefault(false).not()) return true
            if (obj.get("success")?.takeUnless { it.isJsonNull }?.let {
                !it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean || !it.asBoolean
            } == true) return true
            return listOf("error", "errors").any { name ->
                obj.get(name)?.let { !it.isJsonNull && (!it.isJsonArray || it.asJsonArray.size() > 0) } == true
            }
        }
        val data = response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        val nested = data?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        check(listOfNotNull(root, response, data, nested).none(::hasFailure)) {
            callableError(response, "Không xem được lượt xem")
        }
        // moment_views nam o response.data (phong thu them data.data.*).
        val viewsArr: JsonArray? = when {
            response.has("moment_views") -> response.getAsJsonArray("moment_views")
            response.get("data")?.isJsonObject == true && response.getAsJsonObject("data").has("moment_views") -> response.getAsJsonObject("data").getAsJsonArray("moment_views")
            response.get("data")?.isJsonObject == true && response.getAsJsonObject("data").get("data")?.isJsonObject == true -> response.getAsJsonObject("data").getAsJsonObject("data").getAsJsonArray("moment_views")
            else -> null
        }
        if (viewsArr == null) error("Máy chủ trả thiếu moment_views")
        val count = listOfNotNull(nested, data, response).firstNotNullOfOrNull { it.get("count") }
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toIntOrNull()
        check(count == viewsArr.size()) { "Số lượt xem không khớp dữ liệu máy chủ" }
        val viewers = viewsArr.map { entry ->
            check(entry.isJsonObject) { "Dữ liệu lượt xem không hợp lệ" }
            val row = entry.asJsonObject
            val user = row.get("user")
            val profile = user?.takeIf { it.isJsonObject }?.asJsonObject
            val uid = (user?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: optString(profile, "uid").ifBlank { optString(profile, "user_uid") }
                    .ifBlank { optString(profile, "id") }
                    .ifBlank { optString(row, "user_uid") }).trim()
            check(uid.isNotBlank()) { "Máy chủ trả lượt xem thiếu UID" }
            val name = listOf(optString(profile, "first_name"), optString(profile, "last_name"))
                .filter { it.isNotBlank() }.joinToString(" ").ifBlank { optString(profile, "display_name") }
            val timestamp = row.get("viewed_at")?.takeIf { it.isJsonObject }?.asJsonObject
            Triple(Friend(uid = uid, username = optString(profile, "username"), displayName = name,
                avatarUrl = optString(profile, "profile_picture_url")),
                optString(timestamp, "_seconds").toLongOrNull() ?: 0L,
                optString(timestamp, "_nanoseconds").toIntOrNull() ?: 0)
        }.sortedWith(compareByDescending<Triple<Friend, Long, Int>> { it.second }
            .thenByDescending { it.third }.thenBy { it.first.uid }).map { it.first }.distinctBy { it.uid }
        Result.success(MomentViewsPage(viewers))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// ==========================================
// 3b. XOA / BAO CAO MOMENT & CHAN / AN BAN
// ==========================================

/**
 * Xoa 1 moment cua minh: callable deleteMomentV2
 * {owner_uid, moment_uid, delete_globally} (spec JSON: verified static,
 * request_fields [owner_uid, moment_uid, delete_globally]).
 *
 * Y nghia delete_globally — xac minh tu bundle goc (decompiled.js
 * ~1099160-1099260 + chuoi i18n):
 * - true = xoa cho moi nguoi: "This will permanently delete your photo
 *   from your history and your friends will no longer be able to see
 *   the photo." (delete_photo_globally_confirmation). Goc goi true khi
 *   xoa anh moi nhat (delete_first_photo_alert_title: "Deleting your
 *   photos will now remove them for your friends"), va khi do con goi
 *   setHasDeletedFirstPhoto.
 * - false = chi xoa khoi lich su cua minh: "This will only delete the
 *   photo from your personal history. Anyone else who received it will
 *   still be able to view it." (delete_photo_confirmation).
 * Ca 2 truong hop goc deu dispatch addDeletedMoments truoc (danh dau
 * xoa local, decompiled.js ~1099060) — repo lam tuong duong bang cach
 * bo moment khoi Room cache o ViewModel khi server tra 200.
 */
internal suspend fun LocketXApiClient.deleteMoment(ownerUid: String, momentUid: String, deleteGlobally: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        check(ownerUid.isNotBlank() && ownerUid == getUid() && momentUid.isNotBlank()) { "Chỉ được xóa ảnh của chính bạn" }
        check(ensureFreshToken()) { "Chưa đăng nhập" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("owner_uid", ownerUid)
                addProperty("moment_uid", momentUid)
                addProperty("delete_globally", deleteGlobally)
            })
        }
        confirmDeletion("deleteMomentV2", payload, momentUid, "Máy chủ chưa xác nhận xóa khoảnh khắc", policy = DeleteConfirmation.Policy.MOMENT_MUTATION, expectedOwner = ownerUid)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Bao cao 1 moment cua nguoi khac: callable reportMoment
 * {owner_uid, moment_uid} (spec JSON: verified static; goc chi coi la
 * xong khi data.status == 200, decompiled.js ~1099329-1099409, kem
 * logReportedMoment + toast report_photo_toast_success; loi thi log
 * 'reportMoment failed'). Goc co hop thoai xac nhan rieng
 * (report_photo_confirmation_title/body) nen app cung hoi xac nhan
 * truoc khi gui.
 */
internal suspend fun LocketXApiClient.reportMoment(ownerUid: String, momentUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("owner_uid", ownerUid)
                addProperty("moment_uid", momentUid)
            })
        }
        val resp = callEndpoint("reportMoment", payload)
        if (resp != null && resp.get("status")?.asInt in 200..299) {
            Result.success(true)
        } else {
            val err = callableError(resp, "Lỗi báo cáo khoảnh khắc")
            Result.failure(Exception(err))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun LocketXApiClient.confirmDeletion(
    endpoint: String,
    payload: JsonObject,
    expectedId: String,
    fallback: String,
    policy: DeleteConfirmation.Policy = DeleteConfirmation.Policy.MUTATION_ACK,
    expectedOwner: String? = getUid()
): Result<Boolean> {
    check(!expectedOwner.isNullOrBlank() && getUid() == expectedOwner && expectedId.isNotBlank()) { "Phiên đăng nhập hoặc UID không hợp lệ" }
    check(ensureFreshToken()) { "Chưa đăng nhập" }
    var httpCode: Int? = null
    val bytes = callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
        propagateFailure = true, cancellable = true, expectedUid = expectedOwner, onHttpCode = { httpCode = it })
        ?: error("Không nhận được phản hồi máy chủ")
    val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonElement::class.java)
    check(getUid() == expectedOwner) { "Phiên đăng nhập đã thay đổi" }
    if (DeleteConfirmation.confirms(root, expectedId, policy)) return Result.success(true)
    android.util.Log.w("LocketXApi", "$endpoint did not return a valid deletion acknowledgement")
    return Result.failure(Exception(momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8), fallback)))
}
