package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.util.*
import com.locket.app.core.model.BlockedUser
import com.locket.app.core.model.Friend
import com.locket.app.core.model.FriendRequest
import com.locket.app.core.model.RecommendedFriend

internal suspend fun LocketXApiClient.fetchFriends(userUid: String, cached: List<Friend> = emptyList()): Result<List<Friend>> = withContext(Dispatchers.IO) {
    val token = getToken()
    if (token.isNullOrBlank()) {
        return@withContext Result.failure(Exception("Chưa đăng nhập"))
    }

    try {
        // Query Firestore collection users/{uid}/friends
        val url = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$userUid/friends"
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        val response = client.newCall(req).execute()
        if (!response.isSuccessful) {
            return@withContext response.use { failure ->
                Result.failure(Exception(momentResponseDiagnostic("Firestore/friends", failure.code,
                    failure.peekBody(16_384L).string(), "Không tải được dữ liệu")))
            }
        }

        val json = gson.fromJson(response.body?.string(), JsonObject::class.java)
        val documents = json.getAsJsonArray("documents") ?: JsonArray()

        val friendUids = mutableListOf<String>()
        for (docElem in documents) {
            val doc = docElem.asJsonObject
            val docName = doc.get("name")?.asString ?: ""
            val friendUid = docName.substringAfterLast("/")
            if (friendUid.isNotBlank()) {
                friendUids.add(friendUid)
            }
        }

        if (friendUids.isEmpty()) {
            return@withContext Result.success(emptyList())
        }

        val avatarAccount = avatarProfiles.account()?.takeIf { it.uid == userUid }
        val cachedByUid = cached.associateBy { it.uid }
        val freshNames = friendUids.toSet().filterTo(mutableSetOf()) { uid ->
            val name = cachedByUid[uid]?.displayName
            !name.isNullOrBlank() && name != uid &&
                cachedName(uid)?.expiresAt?.let { expiry -> expiry > nameNow() } == true
        }
        val reusable = friendUids.mapNotNull { uid ->
            cachedByUid[uid]?.takeIf { uid in freshNames && avatarAccount?.let { avatarProfiles.isFresh(it, uid) } == true }
        }
        val friendsList = reusable.toMutableList()
        val reusedIds = reusable.map { it.uid }.toSet()

        // 1. Try callable fetchUsers (chia nho: server chi nhan toi da 20 uid/call,
        // 21+ tra "Malformed request", da verify live voi 23 ban)
        val allUsers = mutableListOf<com.google.gson.JsonElement>()
        for (batch in friendUids.filterNot { it in reusedIds }.chunked(20)) {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    add("user_uids", gson.toJsonTree(batch))
                })
            }
            val startedAt = nameNow()
            val usersResp = callEndpoint("fetchUsers", payload)
            val dataElem = usersResp?.get("data")
            val batchArr = when {
                dataElem?.isJsonArray == true -> dataElem.asJsonArray
                dataElem?.isJsonObject == true && dataElem.asJsonObject.has("users") -> dataElem.asJsonObject.getAsJsonArray("users")
                dataElem?.isJsonObject == true && dataElem.asJsonObject.has("data") -> dataElem.asJsonObject.getAsJsonArray("data")
                else -> null
            }
            batchArr?.forEach { element ->
                val profile = element.asJsonObject
                val uid = optString(profile, "uid")
                if (uid in batch) {
                    observeAvatar(avatarAccount, uid, profile, startedAt)
                    allUsers.add(element)
                }
            }
        }
        val dataArr: JsonArray? = if (allUsers.isNotEmpty()) {
            JsonArray().apply { allUsers.forEach { add(it) } }
        } else null

        if (dataArr != null && dataArr.size() > 0) {
            for (uElem in dataArr) {
                val u = uElem.asJsonObject
                val fUid = u.get("uid")?.asString ?: ""
                val fFirst = if (u.has("first_name") && !u.get("first_name").isJsonNull) u.get("first_name").asString.trim() else ""
                val fLast = if (u.has("last_name") && !u.get("last_name").isJsonNull) u.get("last_name").asString.trim() else ""
                val uName = if (u.has("username") && !u.get("username").isJsonNull) u.get("username").asString.trim() else ""
                val avatar = profileAvatar(u).orEmpty()

                val fDisplayName = when {
                    fFirst.isNotEmpty() && fLast.isNotEmpty() -> "$fFirst $fLast"
                    fFirst.isNotEmpty() -> fFirst
                    fLast.isNotEmpty() -> fLast
                    uName.isNotEmpty() -> uName
                    else -> fUid
                }

                if (fUid.isNotBlank()) {
                    friendsList.add(
                        Friend(
                            uid = fUid,
                            username = uName.ifBlank { fUid },
                            displayName = fDisplayName,
                            avatarUrl = avatar,
                            isBestFriend = true
                        )
                    )
                }
            }
        }

        // 2. For any friend not returned by fetchUsers, fetch document users/{uid} individually
        val missingUids = friendUids.filter { uid -> friendsList.none { it.uid == uid } }
        if (getUid() == userUid) seedUserNames(friendsList.filterNot { it.uid in freshNames }, fresh = true)
        val fallback = kotlinx.coroutines.coroutineScope {
            missingUids.chunked(4).flatMap { batch ->
                batch.map { uid -> async { uid to fetchUserProfileFromDoc(uid) } }.map { it.await() }
            }
        }
        if (getUid() == userUid) seedUserNames(fallback.mapNotNull { it.second }.filterNot { it.uid in freshNames }, fresh = true)
        friendsList.addAll(fallback.map { (uid, friend) -> friend ?: cachedByUid[uid] ?: Friend(uid, uid, uid) })
        Result.success(friendsList.map { friend ->
            val previous = cachedByUid[friend.uid]
            val named = if (previous != null &&
                (friend.uid in freshNames || friend.displayName.isBlank() || friend.displayName == friend.uid))
                friend.copy(displayName = previous.displayName, username = previous.username)
            else friend
            named.copy(avatarUrl = avatarAccount?.let {
                avatarProfiles.source(it, friend.uid, named.avatarUrl.ifBlank { previous?.avatarUrl.orEmpty() }).url
            } ?: named.avatarUrl)
        })
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Resolve ten hien thi + avatar cho 1 danh sach uid qua callable fetchUsers.
 * Response that: data = [{uid, first_name, last_name, username, profile_picture_url, badge, temp}].
 * Fallback dung nhu app goc: "first last" -> username -> uid.
 */
internal suspend fun LocketXApiClient.resolveUserNames(uids: List<String>): Map<String, Pair<String, String>> =
    resolveUserNames(uids, needsUsername = false)

internal suspend fun LocketXApiClient.resolveUserNames(
    uids: List<String>, needsUsername: Boolean, refreshAvatars: Boolean = false, forceAvatars: Boolean = false
): Map<String, Pair<String, String>> = withContext(Dispatchers.IO) {
    val distinct = uids.filter { it.isNotBlank() }.distinct()
    if (distinct.isEmpty()) return@withContext emptyMap()
    nameResolveLock.withLock {
    val account = getUid()
    val avatarAccount = avatarProfiles.account()?.takeIf { it.uid == account }
    val result = cachedUserNames(distinct).toMutableMap()
    fun needsProfile(uid: String): Boolean = cachedName(uid)?.let {
        it.expiresAt <= nameNow() || (needsUsername && it.username == null)
    } ?: true
    val missing = distinct.filter { uid ->
        needsProfile(uid) || refreshAvatars && avatarAccount != null &&
            (forceAvatars || !avatarProfiles.isFresh(avatarAccount, uid))
    }
    // fetchUsers chi nhan toi da 20 uid/call (21+ server tra "Malformed request", da verify live)
    // -> chia nho moi batch 10 uid cho an toan.
    for (batch in missing.chunked(20)) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    add("user_uids", gson.toJsonTree(batch))
                })
            }
            val startedAt = nameNow()
            val resp = callEndpoint("fetchUsers", payload)
            val dataElem = resp?.get("data")
            val dataArr = when {
                dataElem?.isJsonArray == true -> dataElem.asJsonArray
                dataElem?.isJsonObject == true && dataElem.asJsonObject.has("users") -> dataElem.asJsonObject.getAsJsonArray("users")
                dataElem?.isJsonObject == true && dataElem.asJsonObject.has("data") -> dataElem.asJsonObject.getAsJsonArray("data")
                else -> null
            }
            if (dataArr != null) {
                for (uElem in dataArr) {
                    val u = uElem.asJsonObject
                    val uid = u.get("uid")?.asString ?: continue
                    if (uid !in batch) continue
                    observeAvatar(avatarAccount, uid, u, startedAt)
                    val first = u.get("first_name")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: ""
                    val last = u.get("last_name")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: ""
                    val username = u.get("username")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: ""
                    val displayName = when {
                        first.isNotEmpty() && last.isNotEmpty() -> "$first $last"
                        first.isNotEmpty() -> first
                        last.isNotEmpty() -> last
                        username.isNotEmpty() -> username
                        else -> uid
                    }
                    if (getUid() != account) return@withLock emptyMap<String, Pair<String, String>>()
                    if (displayName != uid && needsProfile(uid)) {
                        val fallbackAvatar = profileAvatar(u) ?: result[uid]?.second.orEmpty()
                        val pair = displayName to (avatarAccount?.let { avatarProfiles.source(it, uid, fallbackAvatar).url } ?: fallbackAvatar)
                        result[uid] = pair
                        cacheName(uid, pair, account, username)
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            // Keep known cached names if refresh fails.
        }
    }
    val unresolved = missing.filter { uid ->
        needsProfile(uid) || refreshAvatars && avatarAccount != null && !avatarProfiles.isFresh(avatarAccount, uid)
    }
    val fallback = kotlinx.coroutines.coroutineScope {
        unresolved.chunked(4).flatMap { batch -> batch.map { uid -> async { fetchUserProfileFromDoc(uid) } }.mapNotNull { it.await() } }
    }
    if (getUid() != account) return@withLock emptyMap<String, Pair<String, String>>()
    fallback.filter { needsProfile(it.uid) && it.displayName != it.uid && it.displayName.isNotBlank() }.forEach { friend ->
        val pair = friend.displayName to friend.avatarUrl
        result[friend.uid] = pair
        cacheName(friend.uid, pair, account, friend.username)
    }
    if (avatarAccount != null) {
        if (!avatarProfiles.isActive(avatarAccount)) return@withLock emptyMap<String, Pair<String, String>>()
        result.replaceAll { uid, pair -> pair.first to avatarProfiles.source(avatarAccount, uid, pair.second).url }
    }
    result
    }
}

internal suspend fun LocketXApiClient.refreshFriendAvatars(uids: List<String>, force: Boolean = false): Map<String, Pair<String, String>> =
    resolveUserNames(uids, needsUsername = false, refreshAvatars = true, forceAvatars = force)

internal suspend fun LocketXApiClient.sendFriendRequest(targetUid: String, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        // Original useSendFriendRequest: with an App Check token it calls the
        // V1 callable; without one it requests a `send_friend_request`
        // reCAPTCHA token and calls V2 with the token in the body. This build
        // has no App Check, so the V2 branch is the one that can pass.
        val recaptchaToken = RecaptchaTokens.token("send_friend_request")
        val endpoint = if (recaptchaToken != null) "sendFriendRequestV2" else "sendFriendRequest"
        val data = JsonObject().apply {
            addProperty("user_uid", targetUid)
            recaptchaToken?.let { addProperty("recaptcha_token", it) }
        }
        val resp = callEndpoint(endpoint, JsonObject().apply { add("data", data) }, expectedOwner = owner)
        if (callableSuccess(resp)) {
            Result.success(true)
        } else {
            val err = callableError(resp, "Lỗi gửi kết bạn")
            Result.failure(Exception(err))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun LocketXApiClient.removeFriend(targetUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", targetUid)
            })
        }
        confirmDeletion("removeFriend", payload, targetUid, "Lỗi xóa bạn", DeleteConfirmation.Policy.REMOVE_FRIEND)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Inbox loi moi ket ban den: list documents Firestore REST
 * `users/{uid}/incoming_friend_requests` (database mac dinh, KHONG phai
 * database `locket` nhu history).
 * Goc: listener onSnapshot tren collection nay (bundle ~1229541, ham
 * _temp11/_temp13 dong 1227798/1227824): doc chi doc field
 * `requesting_user` = uid nguoi gui; khong doc field ngay gio nao,
 * khong dung id doc — nen ham nay lay uid tu field do (phong thu dung
 * id doc khi field vang mat). Ten/avatar resolve qua resolveUserNames
 * (fetchUsers batch 10) da co; uid nao khong resolve duoc thi fallback
 * doc users/{uid} nhu fetchFriends, cuoi cung hien uid that.
 * Khong cache Room: REST moi lan mo man Ban be la du.
 */
internal suspend fun LocketXApiClient.fetchIncomingFriendRequests(): Result<List<FriendRequest>> = withContext(Dispatchers.IO) {
    val token = getToken()
    val uid = getUid()
    if (token.isNullOrBlank() || uid.isNullOrBlank()) {
        return@withContext Result.failure(Exception("Chưa đăng nhập"))
    }

    try {
        val url = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$uid/incoming_friend_requests"
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        val response = client.newCall(req).execute()
        if (!response.isSuccessful) {
            return@withContext response.use { failure ->
                Result.failure(Exception(momentResponseDiagnostic("Firestore/incoming_friend_requests", failure.code,
                    failure.peekBody(16_384L).string(), "Không tải được dữ liệu")))
            }
        }

        val json = gson.fromJson(response.body?.string(), JsonObject::class.java)
        val documents = json.getAsJsonArray("documents") ?: JsonArray()

        val senderUids = mutableListOf<String>()
        for (docElem in documents) {
            val doc = docElem.asJsonObject
            val fields = doc.getAsJsonObject("fields")
            val senderUid = extractString(fields, "requesting_user")
                .ifBlank { doc.get("name")?.asString?.substringAfterLast("/") ?: "" }
            if (senderUid.isNotBlank()) {
                senderUids.add(senderUid)
            }
        }

        val distinctUids = senderUids.distinct()
        if (distinctUids.isEmpty()) {
            return@withContext Result.success(emptyList())
        }

        val names = resolveUserNames(distinctUids)
        val requests = distinctUids.map { senderUid ->
            val resolved = names[senderUid]
            if (resolved != null) {
                FriendRequest(uid = senderUid, displayName = resolved.first, avatarUrl = resolved.second)
            } else {
                val docFriend = fetchUserProfileFromDoc(senderUid)
                if (docFriend != null) {
                    FriendRequest(
                        uid = senderUid,
                        username = docFriend.username,
                        displayName = docFriend.displayName,
                        avatarUrl = docFriend.avatarUrl
                    )
                } else {
                    FriendRequest(uid = senderUid, displayName = senderUid)
                }
            }
        }

        Result.success(requests)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Goi y ket ban: getFriendSuggestions {dismissed_user_ids, version: "v2"}.
 * Thay getFriendRecommendations v1 (Android 1.247.3, iOS khong co) bang
 * callable V2 cua iOS 2.74.0 (ServerFriendSuggestionsClientLive, literal
 * 0x2adb400; suggestFriends cu bi thay boi callable nay).
 * Live probe 2026-12-09 (acc test, chi doc): ca v1 lan V2 deu HTTP 401
 * UNAUTHENTICATED khi khong co header App Check, trong khi callable
 * thuong (getGroupsState) cung token tra 200 — endpoint goi y bi gate
 * App Check nhu suggestFriends/getUserByUsername truoc day. Repo chua
 * gui X-Firebase-AppCheck nen section goi y van co the trong cho toi khi
 * co App Check token hop le; doi ten callable khong tu mo gate.
 * DEFENSIVE: moi loi (401, mang, parse, chua dang nhap) tra danh sach
 * rong de UI an section, khong hien du lieu gia. Response shape V2 chua
 * live-verify duoc (401) nen parser chap nhan ca recommendations lan
 * suggestions, uid o user_uid/uid/user_id, ban chung o
 * mutual_friend_count/mutual_count. Ten/avatar resolve tu fetchUsers.
 */
internal suspend fun LocketXApiClient.getFriendSuggestions(dismissedUserIds: List<String>): Result<List<RecommendedFriend>> = withContext(Dispatchers.IO) {
    try {
        if (!ensureFreshToken()) return@withContext Result.success(emptyList())
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                val arr = JsonArray()
                dismissedUserIds.forEach { arr.add(it) }
                add("dismissed_user_ids", arr)
                addProperty("version", "v2")
            })
        }
        val response = callEndpoint("getFriendSuggestions", payload)
            ?: return@withContext Result.success(emptyList())
        val status = response.get("status")?.takeIf { it.isJsonPrimitive }?.asInt
        if (status != null && status != 200) return@withContext Result.success(emptyList())
        // Payload co the o response, response.data hoac response.data.data.
        val candidates = listOfNotNull(
            response,
            response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject,
            response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        )
        val payloadObj = candidates.firstOrNull {
            it.has("suggestions") || it.has("recommendations")
        } ?: return@withContext Result.success(emptyList())
        val recArr = payloadObj.getAsJsonArray("suggestions")
            ?: payloadObj.getAsJsonArray("recommendations")
            ?: JsonArray()
        val recs = mutableListOf<Pair<String, Int>>()
        for (elem in recArr) {
            if (!elem.isJsonObject) continue
            val obj = elem.asJsonObject
            val uid = listOf("user_uid", "uid", "user_id")
                .firstNotNullOfOrNull { key ->
                    obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                } ?: continue
            val mutual = listOf("mutual_friend_count", "mutual_count")
                .firstNotNullOfOrNull { key ->
                    obj.get(key)?.takeIf { it.isJsonPrimitive }?.asInt
                } ?: 0
            recs.add(uid to mutual)
        }
        if (recs.isEmpty()) return@withContext Result.success(emptyList())
        val names = resolveUserNames(recs.map { it.first })
        val out = recs.take(10).map { (uid, mutual) ->
            val resolved = names[uid]
            if (resolved != null) {
                RecommendedFriend(uid = uid, displayName = resolved.first, avatarUrl = resolved.second, mutualFriendCount = mutual)
            } else {
                val docFriend = fetchUserProfileFromDoc(uid)
                if (docFriend != null) {
                    RecommendedFriend(uid = uid, username = docFriend.username, displayName = docFriend.displayName, avatarUrl = docFriend.avatarUrl, mutualFriendCount = mutual)
                } else {
                    RecommendedFriend(uid = uid, displayName = uid, mutualFriendCount = mutual)
                }
            }
        }
        Result.success(out)
    } catch (e: Exception) {
        Result.success(emptyList())
    }
}

/**
 * Chap nhan loi moi ket ban: callable acceptFriendRequest {user_uid}
 * (spec JSON: verified static, request_fields [user_uid]; callsite goc
 * ~1587081 va ~1612173, sau do goc logAcceptedFriendRequest).
 */
internal suspend fun LocketXApiClient.acceptFriendRequest(userUid: String, owner: String? = getUid()): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        check(!owner.isNullOrBlank() && userUid.isNotBlank()) { "Phiên đăng nhập hoặc UID không hợp lệ" }
        check(ensureFreshToken() && getUid() == owner) { "Chưa đăng nhập hoặc phiên đã thay đổi" }
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", userUid)
            })
        }
        // Live response: HTTP 200 {"result":{"data":{"user_uid":"..."}}}
        // This endpoint does not require an application-level status.
        val bytes = callEndpointBytes("acceptFriendRequest", payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = owner, requiredHttpCode = 200)
            ?: error("Không nhận được phản hồi máy chủ")
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonElement::class.java)
        check(getUid() == owner && confirmsAcceptedFriend(root, userUid)) {
            momentResponseDiagnostic("acceptFriendRequest", 200, bytes.toString(Charsets.UTF_8), "Máy chủ chưa xác nhận chấp nhận kết bạn")
        }
        Result.success(true)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Tu choi loi moi ket ban den: callable deleteFriendRequest
 * {user_uid, direction: "incoming"}.
 * Gia tri direction da xac minh tai callsite goc ~1117715 (tu choi loi
 * moi den, kem logRejectedFriendRequest); "outgoing" la huy loi moi da
 * gui (~1612627, kem logRevokedFriendRequest) nen khong dung o day.
 * Spec JSON: verified static, request_fields [user_uid, direction].
 */
internal suspend fun LocketXApiClient.declineFriendRequest(userUid: String): Result<Boolean> =
    deleteFriendRequest(userUid, "incoming", "Lỗi từ chối kết bạn")

internal suspend fun LocketXApiClient.cancelOutgoingFriendRequest(account: String, userUid: String): Result<Boolean> =
    deleteFriendRequest(userUid, "outgoing", "Lỗi hủy lời mời", account)

internal suspend fun LocketXApiClient.deleteFriendRequest(
    userUid: String, direction: String, error: String, account: String? = getUid()
): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", userUid)
                addProperty("direction", direction)
            })
        }
        // This callable's live success response is HTTP 200 {"result":{}}.
        // Handle it at the endpoint boundary, not through generic deletion policies.
        check(!account.isNullOrBlank() && getUid() == account && userUid.isNotBlank()) {
            "Phiên đăng nhập hoặc UID không hợp lệ"
        }
        check(ensureFreshToken() && getUid() == account) { "Phiên đăng nhập đã thay đổi" }
        val bytes = callEndpointBytes(
            "deleteFriendRequest", payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure = true, cancellable = true, expectedUid = account, requiredHttpCode = 200
        ) ?: error("Không nhận được phản hồi máy chủ")
        check(getUid() == account) { "Phiên đăng nhập đã thay đổi" }
        val body = bytes.toString(Charsets.UTF_8)
        val envelope = org.json.JSONObject(body)
        val result = envelope.optJSONObject("result")
        if (envelope.length() == 1 && result != null && result.length() == 0) {
            return@withContext Result.success(true)
        }
        val root = com.google.gson.JsonParser.parseString(body)
        if (DeleteConfirmation.confirms(root, userUid, DeleteConfirmation.Policy.FRIEND_REQUEST_ACK)) {
            Result.success(true)
        } else {
            Result.failure(Exception(momentResponseDiagnostic("deleteFriendRequest", 200, body, error)))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// ==========================================
// 3. MOMENTS & FEED (LIVE API)
// ==========================================

internal data class PastStreak(val count: Int, val lastUpdated: java.time.LocalDate)
internal data class ServerStreak(val count: Int, val lastUpdated: java.time.LocalDate?,
    val past: PastStreak? = null)

/**
 * Chan 1 nguoi: callable blockFriend {user_uid} (spec JSON: verified
 * static, request_fields [user_uid]). Goc co hop thoai xac nhan
 * (block_friend_confirmation_title/body): nguoi bi chan khong nhan
 * tin / xem LocketX / gui loi moi ket ban duoc nua, va LocketX khong
 * thong bao cho ho. Sau khi chan, server ghi doc vao collection
 * users/{uid}/blocked_users (xem fetchBlockedUsers).
 */
internal suspend fun LocketXApiClient.blockFriend(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", userUid)
            })
        }
        confirmDeletion("blockFriend", payload, userUid, "Lỗi chặn người dùng", DeleteConfirmation.Policy.MUTATION_ACK)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Bo chan 1 nguoi: callable unblockUser {user_uid} (spec JSON:
 * verified static, request_fields [user_uid]).
 */
internal suspend fun LocketXApiClient.unblockUser(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", userUid)
            })
        }
        confirmDeletion("unblockUser", payload, userUid, "Lỗi bỏ chặn người dùng")
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * An/hien moment cua 1 ban tren feed: callable toggleFriendHidden
 * {user_uid} (spec JSON: verified static, request_fields [user_uid]).
 * Server TU DOI trang thai (khong co param boolean — callsite goc
 * decompiled.js ~1116398 chi gui user_uid, loi thi hien
 * hide_friend_error). Theo chuoi xac nhan goc
 * (hide_friend_confirmation_body/_secondary): an thi khong xem LocketX
 * cua nguoi do nua va ho khong nhan LocketX moi minh gui; ho khong duoc
 * thong bao, 2 ben van o trong danh sach ban be cua nhau — nen repo
 * chi bo moment cua ho khoi feed hien thi, KHONG xoa khoi friends.
 */
internal suspend fun LocketXApiClient.toggleFriendHidden(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = JsonObject().apply {
            add("data", JsonObject().apply {
                addProperty("user_uid", userUid)
            })
        }
        confirmDeletion("toggleFriendHidden", payload, userUid, "Lỗi ẩn bạn bè", DeleteConfirmation.Policy.MUTATION_ACK)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Danh sach that cac tai khoan bi chan: list documents Firestore REST
 * `users/{uid}/blocked_users` (database mac dinh, KHONG phai database
 * `locket` nhu history). Goc: helper blockedUsersCollection(uid)
 * (decompiled.js ~950796) + listener onSnapshot tren collection nay
 * (BlockedUsersProvider, ~1246051).
 * Doc that: id = uid nguoi bi chan; field da xac minh trong doc la
 * first_name/last_name (provider chi giu doc co id + ten — xem _temp/
 * _temp2 gan dong 1246000). Ten/avatar uu tien doc field, roi
 * resolveUserNames (fetchUsers batch 10), roi doc users/{uid} nhu
 * fetchFriends, cuoi cung hien uid that. Khong cache Room: REST moi
 * lan mo danh sach la du.
 */
internal suspend fun LocketXApiClient.fetchBlockedUsers(): Result<List<com.locket.app.core.model.BlockedUser>> = withContext(Dispatchers.IO) {
    val token = getToken()
    val uid = getUid()
    if (token.isNullOrBlank() || uid.isNullOrBlank()) {
        return@withContext Result.failure(Exception("Chưa đăng nhập"))
    }

    try {
        val url = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$uid/blocked_users"
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        val response = client.newCall(req).execute()
        if (!response.isSuccessful) {
            return@withContext response.use { failure ->
                Result.failure(Exception(momentResponseDiagnostic("Firestore/blocked_users", failure.code,
                    failure.peekBody(16_384L).string(), "Không tải được dữ liệu")))
            }
        }

        val json = gson.fromJson(response.body?.string(), JsonObject::class.java)
        val documents = json.getAsJsonArray("documents") ?: JsonArray()

        val blockedUids = mutableListOf<String>()
        val docNames = mutableMapOf<String, Pair<String, String>>()
        for (docElem in documents) {
            val doc = docElem.asJsonObject
            val blockedUid = doc.get("name")?.asString?.substringAfterLast("/") ?: ""
            if (blockedUid.isBlank()) continue
            blockedUids.add(blockedUid)
            // Ten that luu ngay trong doc bi chan (first_name/last_name).
            val fields = doc.getAsJsonObject("fields")
            val first = extractString(fields, "first_name").trim()
            val last = extractString(fields, "last_name").trim()
            val displayName = "$first $last".trim()
            if (displayName.isNotBlank()) {
                docNames[blockedUid] = displayName to extractString(fields, "profile_picture_url")
            }
        }

        val distinctUids = blockedUids.distinct()
        if (distinctUids.isEmpty()) {
            return@withContext Result.success(emptyList())
        }

        val names = resolveUserNames(distinctUids)
        val blocked = distinctUids.map { blockedUid ->
            val docName = docNames[blockedUid]
            val resolved = names[blockedUid]
            when {
                resolved != null -> com.locket.app.core.model.BlockedUser(
                    uid = blockedUid,
                    displayName = resolved.first,
                    avatarUrl = resolved.second
                )
                docName != null -> com.locket.app.core.model.BlockedUser(
                    uid = blockedUid,
                    displayName = docName.first,
                    avatarUrl = docName.second
                )
                else -> {
                    val docFriend = fetchUserProfileFromDoc(blockedUid)
                    if (docFriend != null) {
                        com.locket.app.core.model.BlockedUser(
                            uid = blockedUid,
                            username = docFriend.username,
                            displayName = docFriend.displayName,
                            avatarUrl = docFriend.avatarUrl
                        )
                    } else {
                        com.locket.app.core.model.BlockedUser(uid = blockedUid, displayName = blockedUid)
                    }
                }
            }
        }

        Result.success(blocked)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// ==========================================
// 4. CHAT & CONVERSATIONS (LIVE API)
// ==========================================
