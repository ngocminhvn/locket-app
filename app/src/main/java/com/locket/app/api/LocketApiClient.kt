package com.locket.app.api

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.locket.app.model.UploadCaption
import com.locket.app.model.momentAge
import com.locket.app.model.momentMissingFields
import com.locket.app.model.ChatMessage
import com.locket.app.model.Conversation
import com.locket.app.model.Friend
import com.locket.app.model.FriendRequest
import com.locket.app.model.RecommendedFriend
import com.locket.app.model.Moment
import com.locket.app.model.User
import com.locket.app.model.parseBirthday
import com.locket.app.model.parseFirestoreBirthday
import com.locket.app.model.decodeBirthday
import com.locket.app.rust.RustLocketCore
import com.locket.app.storage.AvatarProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class LocketApiClient(
    getToken: () -> String?,
    getUid: () -> String?,
    getRefreshToken: () -> String? = { null },
    private val isTokenStale: () -> Boolean = { false },
    private val tokenRefreshLock: kotlinx.coroutines.sync.Mutex = kotlinx.coroutines.sync.Mutex(),
    replaceTokens: (String, String?, String?, String, String) -> Boolean = { _, _, _, _, _ -> false }
) {
    @Volatile private var invalidated = false
    private val tokenProvider = getToken
    private val uidProvider = getUid
    private val refreshProvider = getRefreshToken
    private val tokenWriter = replaceTokens
    private val getToken: () -> String? = { if (invalidated) null else tokenProvider() }
    private val getUid: () -> String? = { if (invalidated) null else uidProvider() }
    private val getRefreshToken: () -> String? = { if (invalidated) null else refreshProvider() }
    private val replaceTokens: (String, String?, String?, String, String) -> Boolean =
        { owner, oldId, oldRefresh, nextId, nextRefresh ->
            !invalidated && tokenWriter(owner, oldId, oldRefresh, nextId, nextRefresh)
        }

    // Retired UI clients must never read credentials belonging to the next
    // active account, even if a Compose callback retains the old client.
    internal fun invalidateAccountSession() {
        invalidated = true
        client.dispatcher.cancelAll()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Chat and moment posts must not be replayed after an ambiguous network failure.
    private val nonReplayClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    private val gson = Gson()
    private data class CallableMeta(val result: java.lang.ref.WeakReference<JsonObject>, val endpoint: String, val code: Int?)
    private val callableMeta = ArrayDeque<CallableMeta>()
    private val realtime by lazy { FirestoreListen() }

    data class LiveDelta<T>(val upserts: List<T> = emptyList(), val deletedIds: Set<String> = emptySet(), val ready: Boolean = false)

    fun listenFeed(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<Moment>> = kotlinx.coroutines.flow.flow {
        check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
        val db = "projects/locket-4252a/databases/locket"
        realtime.listen(db, "$db/documents/history/$account", "entries", "date", 24, checkNotNull(getToken())).collect { event ->
            val records = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                parseRealtimeMoments(event.documents)
            }
            emit(LiveDelta(records, event.deletedIds, event.ready))
        }
    }

    data class MomentReaction(val uid: String, val emoji: String, val createdAt: Long, val intensity: Double?,
        val id: String, val seconds: Long?, val nanos: Int?, val viewed: Boolean)

    fun listenOwnMomentReactions(account: String, moment: Moment): kotlinx.coroutines.flow.Flow<List<MomentReaction>> = kotlinx.coroutines.flow.flow {
        check(account.isNotBlank() && account == getUid() && moment.userUid == account && !moment.isLocal &&
            moment.id.isNotBlank() && '/' !in moment.id && ensureFreshToken() && account == getUid()) { "Phiên hoặc khoảnh khắc không hợp lệ" }
        val db = "projects/locket-4252a/databases/(default)"
        val records = linkedMapOf<String, MomentReaction>()
        var ready = false
        realtime.listen(db, "$db/documents/moments/${moment.id}", "reactions", "created_at", 100, checkNotNull(getToken())).collect { event ->
            check(account == getUid()) { "Phiên đăng nhập đã thay đổi" }
            for (id in event.deletedIds + event.removedIds) records.remove(id)
            for (doc in event.documents) {
                val fields = doc.fieldsMap
                val id = doc.name.substringAfterLast('/')
                val uid = fields["user"]?.stringValue.orEmpty()
                val emoji = fields["string"]?.stringValue.orEmpty()
                val timestamp = fields["created_at"]?.takeIf { it.valueTypeCase == com.google.firestore.v1.Value.ValueTypeCase.TIMESTAMP_VALUE }?.timestampValue
                val created = (timestamp?.seconds ?: 0L) * 1000L + (timestamp?.nanos ?: 0) / 1_000_000L
                val intensity = fields["intensity"]?.let { value ->
                    when (value.valueTypeCase) {
                        com.google.firestore.v1.Value.ValueTypeCase.DOUBLE_VALUE -> value.doubleValue
                        com.google.firestore.v1.Value.ValueTypeCase.INTEGER_VALUE -> value.integerValue.toDouble()
                        else -> null
                    }
                }
                if (uid.isNotBlank() && emoji.isNotBlank() && emoji.length <= 64)
                    records[id] = MomentReaction(uid, emoji, created, intensity, id, timestamp?.seconds, timestamp?.nanos,
                        fields["viewed_at"]?.valueTypeCase in setOf(com.google.firestore.v1.Value.ValueTypeCase.INTEGER_VALUE,
                            com.google.firestore.v1.Value.ValueTypeCase.DOUBLE_VALUE, com.google.firestore.v1.Value.ValueTypeCase.TIMESTAMP_VALUE))
                else records.remove(id)
            }
            ready = ready || event.ready
            if (ready) emit(records.values.sortedByDescending { it.createdAt }.toList())
        }
    }

    fun listenChat(account: String, conversationId: String): kotlinx.coroutines.flow.Flow<LiveDelta<ChatMessage>> = kotlinx.coroutines.flow.flow {
        check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
        val db = "projects/locket-4252a/databases/(default)"
        realtime.listen(db, "$db/documents/conversations/$conversationId", "messages", "created_at", 100, checkNotNull(getToken())).collect { event ->
            val delta = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val records = parseRealtimeChat(event.documents, conversationId, account)
                LiveDelta(records.messages, event.deletedIds + records.removedAttachments, event.ready)
            }
            emit(delta)
        }
    }
    private data class CachedName(val value: Pair<String, String>, val expiresAt: Long, val username: String? = null)
    private val nameCache = java.util.concurrent.ConcurrentHashMap<String, CachedName>()
    private val nameResolveLock = kotlinx.coroutines.sync.Mutex()
    private val avatarProfiles get() = com.locket.app.LocketApplication.instance.avatarProfiles

    private fun profileAvatar(profile: JsonObject?, firestore: Boolean = false): String? {
        val field = profile?.get("profile_picture_url") ?: return null
        val value = if (firestore && field.isJsonObject) {
            val typed = field.asJsonObject
            if (typed.has("nullValue")) return ""
            typed.get("stringValue") ?: return null
        } else field
        return when {
            value.isJsonNull -> ""
            value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString
            else -> null
        }
    }

    private fun observeAvatar(
        account: AvatarProfiles.Account?, uid: String, profile: JsonObject, startedAt: Long,
        firestore: Boolean = false
    ) {
        if (account == null) return
        val url = profileAvatar(profile, firestore) ?: return
        avatarProfiles.record(account, uid, url, startedAt)
    }
    private fun nameKey(uid: String) = "${getUid().orEmpty()}:$uid"
    private fun nameNow() = System.currentTimeMillis()
    private fun storedName(uid: String): CachedName? {
        val account = getUid().orEmpty()
        if (account.isBlank()) return null
        return runCatching {
            val raw = com.locket.app.LocketApplication.instance.sessionManager.readAux(account, "profile:$uid") ?: return null
            val obj = org.json.JSONObject(raw)
            CachedName(obj.getString("name") to obj.getString("avatar"), obj.getLong("expires"),
                obj.optString("username").takeIf { obj.has("username") })
        }.getOrNull()
    }
    private fun cacheName(uid: String, pair: Pair<String, String>, account: String? = getUid(), username: String? = null) {
        if (account.isNullOrBlank() || getUid() != account || pair.first.isBlank() || pair.first == uid) return
        val entry = CachedName(pair, nameNow() + 86_400_000L, username ?: cachedName(uid)?.username)
        nameCache["$account:$uid"] = entry
        runCatching {
            com.locket.app.LocketApplication.instance.sessionManager.writeAux(account, "profile:$uid",
                org.json.JSONObject().put("name", pair.first).put("avatar", pair.second).put("expires", entry.expiresAt).put("username", entry.username).toString())
        }
    }
    private fun cachedName(uid: String): CachedName? = nameCache[nameKey(uid)] ?: storedName(uid)?.also {
        nameCache.putIfAbsent(nameKey(uid), it)
    }
    fun seedUserNames(friends: List<Friend>, fresh: Boolean = false) {
        for (friend in friends) {
            if (friend.uid.isBlank() || friend.displayName.isBlank() || friend.displayName == friend.uid) continue
            val key = nameKey(friend.uid)
            if (fresh) cacheName(friend.uid, friend.displayName to friend.avatarUrl, username = friend.username)
            else nameCache.putIfAbsent(key, storedName(friend.uid) ?: CachedName(friend.displayName to friend.avatarUrl, 0L))
        }
    }
    // Group identities outlive friendships; reuse the account-scoped profile cache.
    internal fun rememberGroupMemberNames(friends: List<Friend>) {
        val account = getUid() ?: return
        for (friend in friends) {
            val name = friend.displayName.takeIf { it.isNotBlank() && it != friend.uid }
                ?: friend.username.takeIf { it.isNotBlank() && it != friend.uid } ?: continue
            val pair = name to friend.avatarUrl
            if (storedName(friend.uid)?.value != pair) {
                cacheName(friend.uid, pair, account, friend.username)
            }
        }
    }

    internal fun cachedGroupMemberNames(uids: List<String>): Map<String, Pair<String, String>> {
        val account = avatarProfiles.account()?.takeIf { it.uid == getUid() }
        return cachedUserNames(uids).filter { (uid, pair) ->
            pair.first.isNotBlank() && pair.first != uid
        }.mapValues { (uid, pair) ->
            pair.first to (account?.let { avatarProfiles.source(it, uid, pair.second).url } ?: pair.second)
        }
    }

    fun clearUserNameCache() = nameCache.clear()
    private fun cachedUserNames(uids: List<String>): Map<String, Pair<String, String>> =
        uids.distinct().mapNotNull { uid -> cachedName(uid)?.value?.let { uid to it } }.toMap()


    companion object {
        const val FIREBASE_API_KEY = "AIzaSyB5dTd-xiLD5dEfWq5OpptnQtnMpE0W0u8"
        const val ANDROID_PACKAGE = "com.locket.Locket"
        const val ANDROID_CERT = "187A27D3D7364A044307F56E66230F973DCCD5B7"
        const val FUNCTIONS_BASE_URL = "https://api.locketcamera.com"
        const val STORAGE_BUCKET = "locket-img"
        const val FIRESTORE_BASE_URL = "https://firestore.googleapis.com/v1/projects/locket-4252a/databases/(default)/documents"
        const val FIRESTORE_HISTORY_URL = "https://firestore.googleapis.com/v1/projects/locket-4252a/databases/locket/documents"
    }

    data class AuthResult(
        val success: Boolean,
        val idToken: String? = null,
        val refreshToken: String? = null,
        val uid: String? = null,
        val email: String? = null,
        val errorMessage: String? = null
    )

    data class UploadResult(
        val success: Boolean,
        val downloadUrl: String? = null,
        val md5: String? = null,
        val errorMessage: String? = null
    )

    data class PostResult(
        val success: Boolean,
        val momentId: String? = null,
        val errorMessage: String? = null,
        val restoreRateLimited: Boolean = false
    )

    // ==========================================
    // 1. AUTHENTICATION
    // ==========================================

    suspend fun signInWithEmail(email: String, pass: String): AuthResult = withContext(Dispatchers.IO) {
        try {
            val url = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$FIREBASE_API_KEY"
            val json = JsonObject().apply {
                addProperty("email", email)
                addProperty("password", pass)
                addProperty("returnSecureToken", true)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build()

            val response = client.newCall(request).execute()
            val respStr = response.body?.string() ?: ""
            if (response.isSuccessful) {
                val respJson = gson.fromJson(respStr, JsonObject::class.java)
                AuthResult(
                    success = true,
                    idToken = respJson.get("idToken")?.asString,
                    refreshToken = respJson.get("refreshToken")?.asString,
                    uid = respJson.get("localId")?.asString,
                    email = email
                )
            } else {
                AuthResult(success = false, errorMessage = momentResponseDiagnostic("Firebase Auth", response.code, respStr, parseFirebaseError(respStr)))
            }
        } catch (e: Exception) {
            AuthResult(success = false, errorMessage = e.localizedMessage ?: "Lỗi kết nối mạng")
        }
    }

    suspend fun sendVerificationCode(phone: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("phone", phone)
                    addProperty("operation", "sign_in")
                    addProperty("device_model", "Android")
                    addProperty("use_password_if_available", true)
                })
            }
            val resp = callEndpoint("sendVerificationCode", payload)
            if (resp != null && resp.get("status")?.asInt == 200) {
                val data = resp.getAsJsonObject("data")
                val method = data?.get("method")?.asString ?: "code"
                Result.success(method)
            } else {
                val err = callableError(resp, "Không thể gửi mã xác nhận")
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun checkVerificationCode(phone: String, code: String): AuthResult = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("phone", phone)
                    addProperty("verification_code", code)
                })
            }
            val resp = callEndpoint("checkVerificationCode", payload)
            val customToken = resp?.getAsJsonObject("data")?.get("token")?.asString
            if (!customToken.isNullOrBlank()) {
                exchangeCustomToken(customToken)
            } else {
                val err = callableError(resp, "Mã xác nhận không đúng")
                AuthResult(success = false, errorMessage = err)
            }
        } catch (e: Exception) {
            AuthResult(success = false, errorMessage = e.localizedMessage ?: "Lỗi xác nhận mã")
        }
    }

    private fun exchangeCustomToken(customToken: String): AuthResult {
        try {
            val url = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=$FIREBASE_API_KEY"
            val json = JsonObject().apply {
                addProperty("token", customToken)
                addProperty("returnSecureToken", true)
            }
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build()

            val response = client.newCall(request).execute()
            val respStr = response.body?.string() ?: ""
            return if (response.isSuccessful) {
                val respJson = gson.fromJson(respStr, JsonObject::class.java)
                AuthResult(
                    success = true,
                    idToken = respJson.get("idToken")?.asString,
                    refreshToken = respJson.get("refreshToken")?.asString,
                    uid = respJson.get("localId")?.asString
                )
            } else {
                AuthResult(success = false, errorMessage = momentResponseDiagnostic("Firebase Auth", response.code, respStr, parseFirebaseError(respStr)))
            }
        } catch (e: Exception) {
            return AuthResult(success = false, errorMessage = e.localizedMessage)
        }
    }

    /**
     * Email signup through the V2 callable. The original client uses this when
     * App Check is unavailable and adds a reCAPTCHA `signup` token to the body.
     * A successful response returns a Firebase custom token.
     */
    suspend fun createAccountWithEmailPasswordV2(email: String, password: String): AuthResult = withContext(Dispatchers.IO) {
        try {
            val recaptchaToken = RecaptchaTokens.token("signup")
                ?: return@withContext AuthResult(success = false, errorMessage = "Không lấy được reCAPTCHA token")
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("email", email)
                    addProperty("password", password)
                    addProperty("recaptcha_token", recaptchaToken)
                })
            }
            val resp = callEndpoint("createAccountWithEmailPasswordV2", payload)
            val customToken = optString(asObj(resp, "data"), "token")
            if (callableSuccess(resp) && customToken.isNotBlank()) {
                exchangeCustomToken(customToken)
            } else {
                AuthResult(success = false, errorMessage = callableError(resp, "Không tạo được tài khoản"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AuthResult(success = false, errorMessage = e.localizedMessage ?: "Lỗi tạo tài khoản")
        }
    }

    /**
     * Checks username availability through the V2 callable. Falls back to the
     * V1 callable when reCAPTCHA cannot produce a token, matching the original
     * `AppCheck ? V1 : V2` branch.
     */
    suspend fun validateUsernameV2(username: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val recaptchaToken = RecaptchaTokens.token("validate_username")
            val endpoint = if (recaptchaToken != null) "validateUsernameV2" else "validateUsername"
            val data = JsonObject().apply {
                addProperty("username", username)
                recaptchaToken?.let { addProperty("recaptcha_token", it) }
            }
            val resp = callEndpoint(endpoint, JsonObject().apply { add("data", data) })
            if (callableSuccess(resp)) Result.success(true)
            else Result.failure(Exception(callableError(resp, "Username không hợp lệ")))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Claims a username through the V2 callable. The reCAPTCHA action is
     * `claim_username`; the V1 fallback keeps the original behavior when the
     * client cannot obtain a token.
     */
    suspend fun setUsernameV2(username: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val recaptchaToken = RecaptchaTokens.token("claim_username")
            val endpoint = if (recaptchaToken != null) "setUsernameV2" else "setUsername"
            val data = JsonObject().apply {
                addProperty("username", username)
                recaptchaToken?.let { addProperty("recaptcha_token", it) }
            }
            val resp = callEndpoint(endpoint, JsonObject().apply { add("data", data) })
            if (callableSuccess(resp)) Result.success(true)
            else Result.failure(Exception(callableError(resp, "Không đặt được username")))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // idToken chi song 1 gio -> refresh bang refreshToken da luu de app khoi hoi lai account.
    suspend fun refreshIdToken(rejectedToken: String? = null): Boolean {
        val owner = getUid()?.takeIf(String::isNotBlank) ?: return false
        return tokenRefreshLock.withLock {
            if (getUid() != owner) return@withLock false
            val current = getToken()?.takeIf(String::isNotBlank) ?: return@withLock false
            if (!rejectedToken.isNullOrBlank() && current != rejectedToken) return@withLock true
            refreshIdTokenUnlocked(owner, current)
        }
    }

    internal suspend fun recoverMissingIdToken(): Boolean {
        val owner = getUid()?.takeIf(String::isNotBlank) ?: return false
        return tokenRefreshLock.withLock {
            if (getUid() != owner) return@withLock false
            val current = getToken()
            if (!current.isNullOrBlank()) return@withLock true
            refreshIdTokenUnlocked(owner, current)
        }
    }

    private suspend fun refreshIdTokenUnlocked(owner: String, current: String?): Boolean = withContext(Dispatchers.IO) {
        val refreshToken = getRefreshToken()?.takeIf(String::isNotBlank) ?: return@withContext false
        if (getUid() != owner || getToken() != current) return@withContext false
        try {
            val formBody = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .build()
            val request = Request.Builder()
                .url("https://securetoken.googleapis.com/v1/token?key=$FIREBASE_API_KEY")
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .post(formBody)
                .build()
            val (status, body) = awaitHttp(request, client) { it.code to it.body.string() }
            if (status !in 200..299) return@withContext false
            val json = gson.fromJson(body, JsonObject::class.java)
            val next = optString(json, "id_token").takeIf(String::isNotBlank) ?: return@withContext false
            val nextRefresh = optString(json, "refresh_token").ifBlank { refreshToken }
            // Recovery without a readable ID token must prove the same owner.
            if (current.isNullOrBlank() && optString(json, "user_id") != owner) return@withContext false
            replaceTokens(owner, current, refreshToken, next, nextRefresh)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun ensureFreshToken(): Boolean {
        if (getToken().isNullOrBlank()) return false
        if (!isTokenStale()) return true
        val owner = getUid()?.takeIf(String::isNotBlank) ?: return false
        return tokenRefreshLock.withLock {
            if (getUid() != owner) return@withLock false
            val current = getToken()?.takeIf(String::isNotBlank) ?: return@withLock false
            if (!isTokenStale()) return@withLock true
            refreshIdTokenUnlocked(owner, current)
        }
    }

    // ==========================================
    // 2. USER PROFILE & FRIENDS (LIVE API)
    // ==========================================

    suspend fun fetchUserProfile(userUid: String): Result<User> = withContext(Dispatchers.IO) {
        val token = getToken()
        if (token.isNullOrBlank()) {
            return@withContext Result.failure(Exception("Chưa đăng nhập"))
        }
        val avatarAccount = avatarProfiles.account()?.takeIf { it.uid == getUid() }
        val previousOwnAvatar = if (avatarAccount?.uid == userUid)
            avatarProfiles.source(avatarAccount, userUid, "").url else ""
        val startedAt = nameNow()

        try {
            // First try callable fetchUserV2
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("user_uid", userUid)
                })
            }
            val resp = callEndpoint("fetchUserV2", payload)
            if (resp != null && resp.get("status")?.asInt == 200) {
                val data = resp.getAsJsonObject("data")
                val u = if (data.has("data")) data.getAsJsonObject("data") else data
                // Doc null-safe: response that co "badge": null — JsonNull.asString()
                // se throw, ca ham fail va Profile trang ten/anh (bug anh chup man hinh).
                val firstName = optString(u, "first_name")
                val lastName = optString(u, "last_name")
                val displayName = "$firstName $lastName".trim().ifBlank { firstName }
                observeAvatar(avatarAccount, userUid, u, startedAt)
                val user = User(
                    uid = userUid,
                    username = optString(u, "username"),
                    displayName = displayName,
                    profilePictureUrl = profileAvatar(u) ?: previousOwnAvatar,
                    badge = optString(u, "badge"),
                    birthdayMdd = parseBirthday(u, requireShared = false)
                )
                return@withContext Result.success(user)
            }

            // Fallback: Firestore document users/{uid}
            val firestoreUrl = "$FIRESTORE_BASE_URL/users/$userUid"
            val req = Request.Builder()
                .url(firestoreUrl)
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()

            val response = client.newCall(req).execute()
            if (response.isSuccessful) {
                val doc = gson.fromJson(response.body?.string(), JsonObject::class.java)
                val fields = doc.getAsJsonObject("fields")
                if (fields != null) observeAvatar(avatarAccount, userUid, fields, startedAt, firestore = true)
                val firstName = extractString(fields, "first_name")
                val lastName = extractString(fields, "last_name")
                val displayName = "$firstName $lastName".trim().ifBlank { firstName }
                val user = User(
                    uid = userUid,
                    username = extractString(fields, "username"),
                    displayName = displayName,
                    email = extractString(fields, "email"),
                    profilePictureUrl = profileAvatar(fields, firestore = true) ?: previousOwnAvatar,
                    badge = extractString(fields, "badge"),
                    birthdayMdd = if (userUid == getUid()) parseFirestoreBirthday(fields) else null
                )
                Result.success(user)
            } else {
                response.use { failure -> Result.failure(Exception(momentResponseDiagnostic("Firestore/users", failure.code,
                    failure.peekBody(16_384L).string(), "Không tải được hồ sơ người dùng"))) }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==========================================
    // HỒ SƠ (PROFILE) + MỜI BẠN BÈ
    // (batch 5 — tat ca da xac minh static trong bundle goc 1.247.3,
    // chua live-verify: xem ghi chu tung ham)
    // ==========================================

    data class AccountDetails(
        val email: String?,
        val phone: String?,
        val birthdayMdd: Int?,
        // Firebase Auth accounts:lookup "createdAt": epoch milliseconds when
        // the account was created. Null when the response omits it.
        val joinedAtMs: Long? = null
    )

    suspend fun fetchAccountDetails(): Result<AccountDetails> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            val uid = getUid().orEmpty()
            val token = getToken().orEmpty()
            val payload = JsonObject().apply { addProperty("idToken", token) }
            val req = Request.Builder()
                .url("https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=$FIREBASE_API_KEY")
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            val account = client.newCall(req).execute().use { response ->
                check(response.isSuccessful) { momentResponseDiagnostic("Firebase accounts:lookup", response.code,
                    response.peekBody(16_384L).string(), "Không đọc được tài khoản") }
                gson.fromJson(response.body?.string(), JsonObject::class.java)
                    .getAsJsonArray("users")?.firstOrNull()?.asJsonObject
                    ?: error("Không tìm thấy tài khoản")
            }
            check(optString(account, "localId") == uid) { "Tài khoản không khớp" }
            val joinedAtMs = optString(account, "createdAt").toLongOrNull()?.takeIf { it > 0 }
            var birthday: Int? = null
            var phone = optString(account, "phoneNumber").ifBlank { null }
            var email = optString(account, "email").ifBlank { null }
            val profileRequest = Request.Builder().url("$FIRESTORE_BASE_URL/users/$uid")
                .addHeader("Authorization", "Bearer $token").get().build()
            client.newCall(profileRequest).execute().use { response ->
                if (response.isSuccessful) {
                    val fields = asObj(gson.fromJson(response.body?.string(), JsonObject::class.java), "fields")
                    birthday = parseFirestoreBirthday(fields)
                    if (phone == null) phone = extractString(fields, "phone").ifBlank { extractString(fields, "phone_number") }.ifBlank { null }
                    if (email == null) email = extractString(fields, "email").ifBlank { null }
                }
            }
            Result.success(AccountDetails(email, phone, birthday, joinedAtMs))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun changeAccountEmail(email: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            val uid = getUid()?.takeIf(String::isNotBlank) ?: error("Chưa đăng nhập")
            val payload = JsonObject().apply { add("data", JsonObject().apply { addProperty("email", email.trim()) }) }
            val response = callEndpoint("updateEmailAddress", payload) ?: error("Không nhận được phản hồi")
            if (response.get("status")?.asInt == 601) error("Email đã được sử dụng")
            val customToken = optString(asObj(response, "data"), "token")
            check(response.get("status")?.asInt == 200 && customToken.isNotBlank()) { callableError(response, "Không đổi được email") }
            val auth = tokenRefreshLock.withLock {
                check(getUid() == uid) { "Phiên đăng nhập đã thay đổi" }
                val previousId = getToken() ?: error("Phiên đăng nhập đã thay đổi")
                val previousRefresh = getRefreshToken()
                val result = exchangeCustomToken(customToken)
                val id = result.idToken
                val refresh = result.refreshToken
                check(result.success && result.uid == uid && !id.isNullOrBlank() && !refresh.isNullOrBlank()) {
                    "Máy chủ đã phản hồi đổi email nhưng không xác thực lại được. Hãy kiểm tra tài khoản trước khi thử lại."
                }
                check(replaceTokens(uid, previousId, previousRefresh, id, refresh)) { "Phiên đăng nhập đã thay đổi" }
                result
            }
            // Goc (ChangeEmailSheet, bundle ~1358920, case 385/416): sau
            // signInWithCustomToken, neu currentUser.emailVerified == false
            // thi gui sendEmailVerification(). REST tuong duong: doc
            // emailVerified qua accounts:lookup, neu false thi gui
            // accounts:sendOobCode {requestType: VERIFY_EMAIL}. Chi gui
            // khi xac dinh chua verified; lookup loi thi bo qua vi email
            // da doi xong (khong bao loi gia cho thao tac chinh).
            val verified = lookupEmailVerified(auth.idToken!!)
            if (verified == false) {
                val sent = sendVerificationEmail(auth.idToken!!)
                if (sent.isFailure) error("Đã đổi email nhưng không gửi được email xác minh: ${sent.exceptionOrNull()?.message}")
            }
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Requests a personal data export. The original client appends a
     * `request_user_data_export` reCAPTCHA token when the data-export gate is
     * enabled.
     */
    suspend fun requestUserDataExport(email: String): Result<JsonObject> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            val recaptchaToken = RecaptchaTokens.token("request_user_data_export")
            val data = JsonObject().apply {
                addProperty("email", email.trim())
                recaptchaToken?.let { addProperty("recaptcha_token", it) }
            }
            val resp = callEndpoint("requestUserDataExport", JsonObject().apply { add("data", data) })
            if (callableSuccess(resp)) Result.success(resp ?: JsonObject())
            else Result.failure(Exception(callableError(resp, "Không yêu cầu được xuất dữ liệu")))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // accounts:lookup doc emailVerified cua idToken moi. Tra null khi
    // khong doc duoc (mang/loi server) — caller tu quyet dinh bo qua.
    private fun lookupEmailVerified(idToken: String): Boolean? {
        return try {
            val payload = JsonObject().apply { addProperty("idToken", idToken) }
            val req = Request.Builder()
                .url("https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=$FIREBASE_API_KEY")
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return null
                val user = gson.fromJson(response.body?.string(), JsonObject::class.java)
                    .getAsJsonArray("users")?.firstOrNull()?.asJsonObject ?: return null
                user.get("emailVerified")?.takeIf { it.isJsonPrimitive }?.asBoolean
            }
        } catch (e: Exception) { null }
    }

    // Gui email xac minh — REST tuong duong cua Firebase Auth SDK
    // currentUser.sendEmailVerification() (bundle ~1358920 case 416).
    // Tra loi server that khi bi tu choi (vd email da verified).
    private fun sendVerificationEmail(idToken: String): Result<Unit> {
        return try {
            val payload = JsonObject().apply {
                addProperty("requestType", "VERIFY_EMAIL")
                addProperty("idToken", idToken)
            }
            val req = Request.Builder()
                .url("https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=$FIREBASE_API_KEY")
                .addHeader("X-Android-Package", ANDROID_PACKAGE)
                .addHeader("X-Android-Cert", ANDROID_CERT)
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { response ->
                val respStr = response.body?.string() ?: ""
                if (response.isSuccessful) Result.success(Unit)
                else Result.failure(Exception(momentResponseDiagnostic("Firebase Auth", response.code, respStr, parseFirebaseError(respStr))))
            }
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun requestEditedPhoneCode(phone: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            val payload = JsonObject().apply { add("data", JsonObject().apply {
                addProperty("phone", phone)
                addProperty("operation", "change_number")
                addProperty("device_model", android.os.Build.MODEL)
            }) }
            val response = callEndpoint("sendVerificationCode", payload) ?: error("Không nhận được phản hồi")
            check(response.get("status")?.asInt == 200) { callableError(response, "Không gửi được mã xác nhận") }
            val method = optString(asObj(response, "data"), "method")
            check(method.isNotBlank() && method != "firebase") {
                "Máy chủ yêu cầu xác thực SMS qua Firebase SDK; luồng này chưa được hỗ trợ."
            }
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun verifyEditedPhone(phone: String, code: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            val payload = JsonObject().apply { add("data", JsonObject().apply {
                addProperty("phone", phone)
                addProperty("verification_code", code)
            }) }
            val response = callEndpoint("verifyEditedPhoneNumber", payload) ?: error("Không nhận được phản hồi")
            val status = response.get("status")?.asInt ?: 0
            val serverError = optString(asObj(response, "data"), "error")
            check(status in 200..299 && serverError.isBlank()) {
                serverError.ifBlank { callableError(response, "Không xác nhận được số điện thoại") }
            }
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun fetchOwnBirthday(owner: String): Result<Int?> = withContext(Dispatchers.IO) {
        try {
            check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
            val token = checkNotNull(getToken())
            val request = Request.Builder().url("$FIRESTORE_BASE_URL/users/$owner")
                .addHeader("Authorization", "Bearer $token").get().build()
            val birthday = client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Không tải được ngày sinh" }
                val fields = asObj(gson.fromJson(response.body?.string(), JsonObject::class.java), "fields")
                    ?: error("Thiếu dữ liệu hồ sơ")
                parseFirestoreBirthday(fields)
            }
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            Result.success(birthday)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun changeBirthday(month: Int, day: Int): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            check(ensureFreshToken()) { "Chưa đăng nhập" }
            java.time.MonthDay.of(month, day)
            val payload = JsonObject().apply { add("data", JsonObject().apply {
                add("birthday", JsonObject().apply { addProperty("encoded_mdd", month * 100 + day) })
            }) }
            val owner = getUid()?.takeIf(String::isNotBlank) ?: error("Chưa đăng nhập")
            val response = callEndpoint("changeProfileInfo", payload, expectedOwner = owner)
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            val data = asObj(response, "data")
            val status = response?.get("status")?.takeUnless { it.isJsonNull }?.asInt
            val flags = listOfNotNull(response?.get("success"), data?.get("success"))
                .filterNot { it.isJsonNull }.map { it.asBoolean }
            check(response != null && callableSuccess(response) &&
                (status == null || status in 200..299) && flags.none { !it } &&
                (status?.let { it in 200..299 } == true || flags.any { it })) {
                callableError(response, "Không đổi được sinh nhật")
            }
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Doi ten hien thi: changeProfileInfo {first_name, last_name} — dung
     * dung 2 field nhu callsite goc duy nhat doi ten (decompiled.js
     * ~1456708: trim() ca 2 truoc khi gui, khong gui field nao khac).
     */
    suspend fun updateBirthday(owner: String, mdd: Int): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            require(decodeBirthday(mdd) != null) { "Ngày sinh không hợp lệ" }
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    add("birthday", JsonObject().apply { addProperty("encoded_mdd", mdd) })
                })
            }
            val resp = callEndpoint("changeProfileInfo", payload)
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            if (callableSuccess(resp)) Result.success(true)
            else Result.failure(Exception(callableError(resp, "Không thể lưu sinh nhật")))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    // Only use birthdays explicitly exposed by fetchUsers; never read private user documents.
    suspend fun fetchSharedBirthdays(owner: String, ids: List<String>): Result<Map<String, Int>> = withContext(Dispatchers.IO) {
        try {
            val result = linkedMapOf<String, Int>()
            for (batch in ids.distinct().chunked(20)) {
                check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
                val payload = JsonObject().apply {
                    add("data", JsonObject().apply { add("user_uids", gson.toJsonTree(batch)) })
                }
                val response = callEndpoint("fetchUsers", payload, expectedOwner = owner)
                check(response != null && callableSuccess(response)) { "Không thể tải sinh nhật bạn bè" }
                fun findRows(value: JsonElement?, depth: Int = 0): JsonArray? = when {
                    depth > 3 -> null
                    value?.isJsonArray == true -> value.asJsonArray
                    value?.isJsonObject == true -> listOf("users", "data").firstNotNullOfOrNull { key ->
                        findRows(value.asJsonObject.get(key), depth + 1)
                    }
                    else -> null
                }
                val rows = findRows(response.get("data")) ?: error("Không thể tải sinh nhật bạn bè")
                var matched = 0
                var shared = 0
                val previousCount = result.size
                for (row in rows) {
                    if (!row.isJsonObject) continue
                    val user = row.asJsonObject
                    val uid = optString(user, "uid").ifBlank { optString(user, "user_uid") }
                    if (uid !in batch) continue
                    matched++
                    val visible = user.get("available_birthday")
                    if (visible?.isJsonPrimitive == true && visible.asJsonPrimitive.isBoolean && visible.asBoolean) shared++
                    parseBirthday(user, requireShared = true)?.let { result[uid] = it }
                }
                android.util.Log.d("LocketBirthday", "fetchUsers: requested=${batch.size}, matched=$matched, shared=$shared, valid=${result.size - previousCount}")
                check(matched > 0) { "Không nhận được hồ sơ bạn bè" }
            }
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            Result.success(result)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun changeProfileInfo(firstName: String, lastName: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("first_name", firstName.trim())
                    addProperty("last_name", lastName.trim())
                })
            }
            val resp = callEndpoint("changeProfileInfo", payload)
            if (callableSuccess(resp)) Result.success(true)
            else Result.failure(Exception(callableError(resp, "Lỗi đổi tên hồ sơ")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Doi anh dai dien (buoc 2): changeProfileInfo {profile_picture_url} —
     * callsite goc ~1336449, sau khi upload xong lay downloadURL.
     */
    suspend fun changeProfilePictureUrl(pictureUrl: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("profile_picture_url", pictureUrl)
                })
            }
            val resp = callEndpoint("changeProfileInfo", payload)
            if (callableSuccess(resp)) Result.success(true)
            else Result.failure(Exception(callableError(resp, "Lỗi đổi ảnh đại diện")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Tao invite token moi: generateInviteToken {} (khong argument).
     * Response goc: data.invite_token (getInviteTokenFromResponse,
     * decompiled.js ~1230953: r0.data.invite_token; phong thu them dang
     * invite_token truc tiep / data.data.invite_token).
     */
    suspend fun generateInviteToken(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply { add("data", JsonObject()) }
            val resp = callEndpoint("generateInviteToken", payload)
            val token = resp?.let {
                optString(asObj(it, "data"), "invite_token")
                    .ifBlank { optString(it, "invite_token") }
                    .ifBlank { optString(asObj(asObj(it, "data"), "data"), "invite_token") }
            } ?: ""
            if (token.isNotBlank()) Result.success(token)
            else Result.failure(Exception(callableError(resp, "Không tạo được mã mời")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Link moi day du cua goc (generateInviteLink, decompiled.js
     * ~1230800-1231260):
     *  1. generateInviteToken -> token
     *  2. deep link = https://locket.camera/invites/{token}?type={platform}
     *     (locketDomain tu app.config extra.firebase.dynamicLinks
     *     .locketDomain = "https://locket.camera"; parseInviteLink doc
     *     token = doan cuoi path, platform = ?type=)
     *  3. createDynamicLink {dynamicLinkInfo} -> short link
     *     (response data.data.link; domainUriPrefix
     *     "https://locket.camera/links", androidPackageName /
     *     iosBundleId = "com.locket.Locket", iosAppStoreId "1600525061").
     * Tra ve short link neu tao duoc; neu createDynamicLink loi thi
     * fallback ve deep link (van mo dung app goc qua parseInviteLink)
     * thay vi bao loi — QR van quet duoc.
     * platform mac dinh "Link" (1 trong invite_link_types cua Remote
     * Config; loai chung cho QR/chia se link).
     */
    suspend fun createInviteLink(platform: String = "Link"): Result<String> = withContext(Dispatchers.IO) {
        val tokenRes = generateInviteToken()
        if (tokenRes.isFailure) {
            return@withContext Result.failure(
                tokenRes.exceptionOrNull() ?: Exception("Không tạo được mã mời")
            )
        }
        val token = tokenRes.getOrThrow()
        val deepLink = "https://locket.camera/invites/$token?type=$platform"
        try {
            val dynamicLinkInfo = JsonObject().apply {
                addProperty("link", deepLink)
                addProperty("domainUriPrefix", "https://locket.camera/links")
                add("androidInfo", JsonObject().apply {
                    addProperty("androidPackageName", "com.locket.Locket")
                })
                add("iosInfo", JsonObject().apply {
                    addProperty("iosBundleId", "com.locket.Locket")
                    addProperty("iosAppStoreId", "1600525061")
                })
            }
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    add("dynamicLinkInfo", dynamicLinkInfo)
                })
            }
            val resp = callEndpoint("createDynamicLink", payload)
            val shortLink = resp?.let {
                optString(asObj(asObj(it, "data"), "data"), "link")
                    .ifBlank { optString(asObj(it, "data"), "link") }
                    .ifBlank { optString(it, "link") }
            } ?: ""
            Result.success(shortLink.ifBlank { deepLink })
        } catch (e: Exception) {
            // createDynamicLink loi (vd 401/App Check) — deep link van dung
            Result.success(deepLink)
        }
    }

    /**
     * Upload anh dai dien goc (uploadProfilePicture, decompiled.js
     * ~1336359-1336449): Storage bucket locket-img, path
     * users/{uid}/public/profile_pic.jpg, putFile -> getDownloadURL ->
     * changeProfileInfo {profile_picture_url}.
     * (Goc dung .jpg hoac .webp tuy dinh dang goc; repo nen anh chon ve
     * JPEG nen luon dung .jpg. Goc xoa file anh cu khi URL doi — repo
     * chua lam buoc xoa cu vi can parse filename tu URL cu.)
     * Dung cung kieu REST Storage nhu uploadMomentThumbnail da co.
     */
    suspend fun uploadProfilePicture(imageBytes: ByteArray): UploadResult = withContext(Dispatchers.IO) {
        val token = getToken()
        val uid = getUid()
        if (token.isNullOrBlank() || uid.isNullOrBlank()) {
            return@withContext UploadResult(false, errorMessage = "Chưa đăng nhập")
        }
        try {
            val encodedPath = "users%2F$uid%2Fpublic%2Fprofile_pic.jpg"
            val uploadUrl = "https://firebasestorage.googleapis.com/v0/b/$STORAGE_BUCKET/o?uploadType=media&name=$encodedPath"
            val request = Request.Builder()
                .url(uploadUrl)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Content-Type", "image/jpeg")
                .addHeader("Cache-Control", "public, max-age=604800")
                .post(imageBytes.toRequestBody("image/jpeg".toMediaType()))
                .build()
            val response = client.newCall(request).execute()
            val respStr = response.body?.string() ?: ""
            if (response.isSuccessful) {
                val json = gson.fromJson(respStr, JsonObject::class.java)
                val downloadTokens = json.get("downloadTokens")?.asString ?: ""
                val publicUrl = "https://firebasestorage.googleapis.com/v0/b/$STORAGE_BUCKET/o/$encodedPath?alt=media&token=$downloadTokens"
                UploadResult(success = true, downloadUrl = publicUrl)
            } else {
                UploadResult(false, errorMessage = momentResponseDiagnostic("locket-img/profile", response.code, respStr, "Upload ảnh đại diện thất bại"))
            }
        } catch (e: Exception) {
            UploadResult(false, errorMessage = e.localizedMessage ?: "Lỗi tải ảnh lên Storage")
        }
    }

    /**
     * Callable ghi (changeProfileInfo/...) tra ve dang khac
     * nhau tuy endpoint: {status: 200} (kieu sendFriendRequest) hoac
     * {success: true} / {data: {success: true}} (kieu changeProfileInfo
     * cua goc, ~1336372: r5.data.success). Thanh cong khi status 2xx,
     * hoac success == true; neu khong co ca 2 thi chi can khong co
     * mang errors.
     */
    private fun callableSuccess(resp: JsonObject?): Boolean {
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
    private fun callableError(resp: JsonObject?, fallback: String): String {
        if (resp == null) return fallback
        val meta = synchronized(callableMeta) { callableMeta.lastOrNull { it.result.get() === resp } }
        val endpoint = meta?.endpoint ?: "Callable"
        return momentResponseDiagnostic(endpoint, meta?.code, resp.toString(), fallback)
    }

    suspend fun fetchFriends(userUid: String, cached: List<Friend> = emptyList()): Result<List<Friend>> = withContext(Dispatchers.IO) {
        val token = getToken()
        if (token.isNullOrBlank()) {
            return@withContext Result.failure(Exception("Chưa đăng nhập"))
        }

        try {
            // Query Firestore collection users/{uid}/friends
            val url = "$FIRESTORE_BASE_URL/users/$userUid/friends"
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
    suspend fun resolveUserNames(uids: List<String>): Map<String, Pair<String, String>> =
        resolveUserNames(uids, needsUsername = false)

    internal suspend fun refreshFriendAvatars(uids: List<String>, force: Boolean = false): Map<String, Pair<String, String>> =
        resolveUserNames(uids, needsUsername = false, refreshAvatars = true, forceAvatars = force)

    private suspend fun resolveUserNames(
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

    /**
     * Fallback (c): doc Firestore users/{uid} — dung khi fetchUsers khong
     * tra ten cho uid do (giong fallback cua fetchFriends).
     * Field da xac minh trong bundle goc: schema user (zod, ~637800) co
     * uid/first_name/last_name/username/profile_picture_url; ham
     * fetchUserByUidWithCache (~1025296) tra first_name/last_name/
     * profile_picture_url. Tra null neu doc khong ton tai, request loi,
     * hoac khong co ten/username/avatar nao dung duoc.
     */
    private suspend fun fetchUserProfileFromDoc(uid: String): Friend? {
        if (uid.isBlank()) return null
        val account = avatarProfiles.account()?.takeIf { it.uid == getUid() }
        val token = getToken()
        if (token.isNullOrBlank()) return null
        val startedAt = nameNow()
        return try {
            val url = "$FIRESTORE_BASE_URL/users/$uid"
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            val resp = client.newCall(req).execute()
            if (!resp.isSuccessful) return null
            val doc = gson.fromJson(resp.body?.string(), JsonObject::class.java)
            val fields = doc.getAsJsonObject("fields") ?: return null
            observeAvatar(account, uid, fields, startedAt, firestore = true)
            val first = extractString(fields, "first_name").trim()
            val last = extractString(fields, "last_name").trim()
            val username = extractString(fields, "username").trim()
            val avatar = profileAvatar(fields, firestore = true).orEmpty()
            val displayName = when {
                first.isNotEmpty() && last.isNotEmpty() -> "$first $last"
                first.isNotEmpty() -> first
                last.isNotEmpty() -> last
                username.isNotEmpty() -> username
                else -> ""
            }
            if (displayName.isBlank() && username.isBlank() && avatar.isBlank()) return null
            Friend(
                uid = uid,
                username = username.ifBlank { uid },
                displayName = displayName.ifBlank { username.ifBlank { uid } },
                avatarUrl = avatar
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // Public profile pages do not receive account credentials, cookies, or
    // authentication headers. Do not follow redirects to other endpoints.
    private val publicInviteClient by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
    }

    suspend fun searchUserByUsername(username: String): Result<User?> = withContext(Dispatchers.IO) {
        try {
            val owner = getUid()?.takeIf { it.isNotBlank() } ?: error("Chưa đăng nhập")
            val target = PublicLocketInvite.parse(username)
                ?: error("Nhập username đầy đủ hoặc link Locket hợp lệ")
            val token = target.inviteToken ?: run {
                val url = PublicLocketInvite.profileUrl(checkNotNull(target.username))
                val request = Request.Builder().url(url).get().build()
                val html = awaitHttp(request, publicInviteClient) { response ->
                    if (response.code == 404) return@awaitHttp null
                    check(response.isSuccessful) { "Trang Locket trả HTTP ${response.code}" }
                    val limit = 256L * 1024L
                    val body = response.body
                    check(body.contentLength() <= limit && !body.source().request(limit + 1)) {
                        "Trang Locket quá lớn"
                    }
                    body.source().readUtf8()
                } ?: return@withContext Result.success(null)
                PublicLocketInvite.extractToken(html)
            }
            check(getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            val profile = fetchUserProfile(PublicLocketInvite.uid(token)).getOrThrow()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            check(profile.username.isNotBlank() && (target.username == null ||
                profile.username.equals(target.username, ignoreCase = true))) {
                "Hồ sơ không khớp username đã nhập"
            }
            Result.success(profile)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun sendFriendRequest(targetUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
            val resp = callEndpoint(endpoint, JsonObject().apply { add("data", data) })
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

    suspend fun removeFriend(targetUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
    suspend fun fetchIncomingFriendRequests(): Result<List<FriendRequest>> = withContext(Dispatchers.IO) {
        val token = getToken()
        val uid = getUid()
        if (token.isNullOrBlank() || uid.isNullOrBlank()) {
            return@withContext Result.failure(Exception("Chưa đăng nhập"))
        }

        try {
            val url = "$FIRESTORE_BASE_URL/users/$uid/incoming_friend_requests"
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
    suspend fun getFriendSuggestions(dismissedUserIds: List<String>): Result<List<RecommendedFriend>> = withContext(Dispatchers.IO) {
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
    suspend fun acceptFriendRequest(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val owner = getUid()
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
    suspend fun declineFriendRequest(userUid: String): Result<Boolean> =
        deleteFriendRequest(userUid, "incoming", "Lỗi từ chối kết bạn")

    suspend fun cancelOutgoingFriendRequest(account: String, userUid: String): Result<Boolean> =
        deleteFriendRequest(userUid, "outgoing", "Lỗi hủy lời mời", account)

    private suspend fun deleteFriendRequest(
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

    /** Authoritative streak metadata, independent of retained moment history. */
    internal suspend fun fetchServerStreak(owner: String): Result<ServerStreak> = withContext(Dispatchers.IO) {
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

    suspend fun fetchMomentsFeed(syncToken: String? = null): Result<FeedSync> = withContext(Dispatchers.IO) {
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
            if (RustLocketCore.isAvailable) {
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
                val delta = RustLocketCore.parseFeed(responseBody)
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
    internal suspend fun getSampledMoments(owner: String, start: Long, end: Long, count: Int): Result<List<Moment>> = withContext(Dispatchers.IO) {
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

    private fun momentArray(response: JsonObject): JsonArray? {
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
    internal suspend fun fetchHistoryEntry(owner: String, momentId: String): Result<Moment?> = withContext(Dispatchers.IO) {
        try {
            require(owner.isNotBlank() && momentId.isNotBlank() && '/' !in momentId)
            check(getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
            val token = getToken() ?: error("Chưa đăng nhập")
            val url = FIRESTORE_HISTORY_URL.toHttpUrl().newBuilder()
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

    internal suspend fun fetchRollcallPost(owner: String, postId: String, author: String): Result<JsonObject> = withContext(Dispatchers.IO) {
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

    suspend fun fetchHistoryPage(pageToken: HistoryCursor? = null, ownOnly: Boolean = false, friendUid: String? = null, limit: Int = 24): Result<HistoryPage> = withContext(Dispatchers.IO) {
        try {
            require(limit in 1..24)
            ensureFreshToken()
            val token = getToken()
            val uid = getUid()
            if (token.isNullOrBlank() || uid.isNullOrBlank()) {
                return@withContext Result.failure(IllegalStateException("Chưa đăng nhập"))
            }
            val url = "$FIRESTORE_HISTORY_URL/history/$uid:runQuery"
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
            if (RustLocketCore.isAvailable) {
                val page = RustLocketCore.parseHistory(responseBytes, uid, ownOnly, limit)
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

    private fun formatMomentAge(timestamp: Long): String = momentAge(System.currentTimeMillis() / 1000, timestamp)

    // Firestore REST wraps each nested field in its Value representation.
    private fun unwrapFirestore(value: JsonElement): JsonElement {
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
    private fun firestoreOverlays(fields: JsonObject): String =
        runCatching { fields.get("overlays")?.let(::unwrapFirestore)?.takeIf { it.isJsonArray }?.toString() }.getOrNull() ?: "[]"

    private fun parseMomentJson(mObj: JsonObject): Moment? {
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

    suspend fun reactToMoment(momentUid: String, ownerUid: String, reaction: String, intensity: Double = 1.0, expectedAccount: String? = getUid()): Result<Boolean> = withContext(Dispatchers.IO) {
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
    suspend fun markReactionAsViewed(moment: Moment, reaction: MomentReaction, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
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

    suspend fun markMomentAsViewed(momentUid: String, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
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

    suspend fun getMomentViews(momentUid: String): Result<MomentViewsPage> = withContext(Dispatchers.IO) {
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
    suspend fun deleteMoment(ownerUid: String, momentUid: String, deleteGlobally: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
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
    suspend fun reportMoment(ownerUid: String, momentUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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

    /**
     * Chan 1 nguoi: callable blockFriend {user_uid} (spec JSON: verified
     * static, request_fields [user_uid]). Goc co hop thoai xac nhan
     * (block_friend_confirmation_title/body): nguoi bi chan khong nhan
     * tin / xem Locket / gui loi moi ket ban duoc nua, va Locket khong
     * thong bao cho ho. Sau khi chan, server ghi doc vao collection
     * users/{uid}/blocked_users (xem fetchBlockedUsers).
     */
    suspend fun blockFriend(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
    suspend fun unblockUser(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
     * (hide_friend_confirmation_body/_secondary): an thi khong xem Locket
     * cua nguoi do nua va ho khong nhan Locket moi minh gui; ho khong duoc
     * thong bao, 2 ben van o trong danh sach ban be cua nhau — nen repo
     * chi bo moment cua ho khoi feed hien thi, KHONG xoa khoi friends.
     */
    suspend fun toggleFriendHidden(userUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
    suspend fun fetchBlockedUsers(): Result<List<com.locket.app.model.BlockedUser>> = withContext(Dispatchers.IO) {
        val token = getToken()
        val uid = getUid()
        if (token.isNullOrBlank() || uid.isNullOrBlank()) {
            return@withContext Result.failure(Exception("Chưa đăng nhập"))
        }

        try {
            val url = "$FIRESTORE_BASE_URL/users/$uid/blocked_users"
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
                    resolved != null -> com.locket.app.model.BlockedUser(
                        uid = blockedUid,
                        displayName = resolved.first,
                        avatarUrl = resolved.second
                    )
                    docName != null -> com.locket.app.model.BlockedUser(
                        uid = blockedUid,
                        displayName = docName.first,
                        avatarUrl = docName.second
                    )
                    else -> {
                        val docFriend = fetchUserProfileFromDoc(blockedUid)
                        if (docFriend != null) {
                            com.locket.app.model.BlockedUser(
                                uid = blockedUid,
                                username = docFriend.username,
                                displayName = docFriend.displayName,
                                avatarUrl = docFriend.avatarUrl
                            )
                        } else {
                            com.locket.app.model.BlockedUser(uid = blockedUid, displayName = blockedUid)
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

    /**
     * Doc tro chuyen that cua Firestore: users/{uid}/conversations/{convId}.
     * Field da xac minh tu mapper doc->conversation trong bundle goc
     * (orig/evidence_goc/decompiled.js, ham _temp gan dong 1287225):
     * - uid: id cuoc tro chuyen
     * - latest_message: {body, created_at (Timestamp .seconds), sender,
     *   latest_reaction: {sender, emoji, created_at} | null}
     * - is_read: boolean — false = chua doc
     * - members: [uid, uid] — cac thanh vien
     *
     * KHONG co field unread_count nao trong doc (da grep toan bundle) nen
     * unreadCount = 1 khi is_read == false, 0 khi is_read == true.
     * Neu field is_read vang mat thi coi nhu da doc (khong dam bao chua doc
     * khi khong co bang chung).
     * timeAgo tinh tu latest_message.created_at that (truoc day hardcode "1d").
     */
    private fun parseConversationDocument(doc: JsonObject, userUid: String): Conversation? =
        parseConversation(optString(doc, "name"), RestFields(asObj(doc, "fields")), userUid)

    private fun parseConversation(name: String, fields: FirestoreFields, userUid: String): Conversation? {
        val convId = fields.text("uid").ifBlank { name.substringAfterLast('/') }
        if (convId.isBlank()) return null

        // Nguoi doi dien: members[] tru myUid (fallback: field user_id/other_user_id cu)
        val members = fields.strings("members")
        val otherUid = members.firstOrNull { it != userUid }
            ?: fields.text("user_id").ifBlank { fields.text("other_user_id") }

        // Tin cuoi: latest_message that; fallback field cu neu server con ghi
        val latestMsg = fields.map("latest_message")
        val lastMsg = latestMsg?.text("body").orEmpty()
        val lastMsgAtMs = latestMsg?.timestamp("created_at")?.toEpochMilli()
        val latestSender = latestMsg?.text("sender").orEmpty()
        val latestThumb = latestMsg?.text("thumbnail_url").orEmpty()
        val fallbackMsg = fields.text("last_message")
        val fallbackAtMs = fields.timestamp("last_message_date")?.toEpochMilli()

        // Preview that, theo thu tu uu tien:
        // 1. body that cua tin cuoi; 2. "Da gui khoanh khac" CHI khi tin cuoi
        // that su la 1 moment (co thumbnail, khong body) do chinh minh gui;
        // 3. field last_message cu (neu server con ghi); 4. de trong.
        // Khong bia chuoi chung cho moi hang khi khong co du lieu that.
        val finalMsg = when {
            lastMsg.isNotBlank() -> lastMsg
            latestThumb.isNotBlank() && latestSender == userUid -> "Đã gửi khoảnh khắc"
            fallbackMsg.isNotBlank() -> fallbackMsg
            else -> ""
        }
        val lastMessageAtMs = lastMsgAtMs ?: fallbackAtMs
        val timeAgo = lastMessageAtMs?.let { formatTimeAgo(it / 1000) } ?: ""

        // Chua doc: chi khi is_read == false ro rang
        val isRead = fields.boolean("is_read")
        val unread = if (isRead == false) 1 else 0


        return Conversation(
                        id = convId,
                        friend = Friend(uid = otherUid, username = otherUid, displayName = ""),
                        lastMessage = finalMsg,
                        timeAgo = timeAgo,
                        unreadCount = unread,
                        lastMessageAtMs = lastMessageAtMs,
                        otherLastReadAtMs = fields.timestamp("other_last_read_message_created_at")?.toEpochMilli(),
                        otherLastDeliveredAtMs = fields.timestamp("other_last_delivered_message_created_at")?.toEpochMilli(),
                        sendReadReceipt = fields.boolean("send_read_receipt")
                    )
    }

    fun listenConversations(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<Conversation>> = kotlinx.coroutines.flow.flow {
        check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
        val db = "projects/locket-4252a/databases/(default)"
        realtime.listen(db, "$db/documents/users/$account", "conversations", "__name__", null, checkNotNull(getToken())).collect { event ->
            val records = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                event.documents.map {
                    requireNotNull(parseConversation(it.name, ProtoFields(it.fieldsMap), account)) { "Missing realtime conversation id" }
                }
            }
            emit(LiveDelta(records, event.deletedIds + event.removedIds, event.ready))
        }
    }

    fun listenInbox(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<String>> = kotlinx.coroutines.flow.flow {
        check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
        val db = "projects/locket-4252a/databases/(default)"
        val documentToSender = mutableMapOf<String, String>()
        realtime.listen(db, "$db/documents/users/$account", "incoming_friend_requests", "__name__", null, checkNotNull(getToken())).collect { event ->
            if (event.ready) documentToSender.clear()
            val removed = (event.deletedIds + event.removedIds).map { documentToSender.remove(it) ?: it }.toSet()
            val added = event.documents.map { doc ->
                val docId = doc.name.substringAfterLast('/')
                val sender = ProtoFields(doc.fieldsMap).text("requesting_user").ifBlank { docId }
                documentToSender[docId] = sender
                sender
            }.filter { it.isNotBlank() }
            emit(LiveDelta(added, removed, event.ready))
        }
    }

    fun listenFriends(account: String) = listenSocialDocumentIds(account, "friends")

    fun listenOutgoingFriendRequests(account: String) = listenSocialDocumentIds(account, FriendsApi.OUTGOING_COLLECTION)

    suspend fun fetchOutgoingFriendRequestIds(account: String): List<String> = withContext(Dispatchers.IO) {
        check(account == getUid() && ensureFreshToken() && account == getUid()) { "Phiên đăng nhập không hợp lệ" }
        FriendsApi.listOutgoingIds(client, gson, FIRESTORE_BASE_URL, account, checkNotNull(getToken()))
    }

    suspend fun resolveOutgoingFriendRequests(account: String, ids: List<String>): List<FriendRequest> = withContext(Dispatchers.IO) {
        check(account == getUid())
        val names = resolveUserNames(ids, needsUsername = true)
        check(account == getUid())
        ids.map { uid ->
            val name = names[uid]
            FriendRequest(uid, username = cachedName(uid)?.username.orEmpty(),
                displayName = name?.first ?: uid, avatarUrl = name?.second.orEmpty())
        }
    }

    private fun listenSocialDocumentIds(account: String, collection: String): kotlinx.coroutines.flow.Flow<LiveDelta<String>> = kotlinx.coroutines.flow.flow {
        check(account == getUid() && ensureFreshToken() && account == getUid()) { "Phiên đăng nhập không hợp lệ" }
        val db = "projects/locket-4252a/databases/(default)"
        realtime.listen(db, "$db/documents/users/$account", collection, "__name__", null, checkNotNull(getToken())).collect { event ->
            emit(LiveDelta(event.documents.map { it.name.substringAfterLast('/') }.filter { it.isNotBlank() }, event.deletedIds + event.removedIds, event.ready))
        }
    }

    suspend fun fetchConversations(userUid: String, resolveNames: Boolean = true): Result<List<Conversation>> = withContext(Dispatchers.IO) {
        try {
            check(userUid == getUid() && ensureFreshToken() && userUid == getUid()) { "Chưa đăng nhập" }
            val token = checkNotNull(getToken())
            val url = "$FIRESTORE_BASE_URL/users/$userUid/conversations".toHttpUrl()
            val conversations = linkedMapOf<String, Conversation>()
            val seenTokens = hashSetOf<String>()
            var pageToken: String? = null
            do {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                check(userUid == getUid()) { "Phiên đăng nhập đã thay đổi" }
                val pageUrl = url.newBuilder().apply {
                    pageToken?.let { addQueryParameter("pageToken", it) }
                }.build()
                val request = Request.Builder().url(pageUrl)
                    .addHeader("Authorization", "Bearer $token").build()
                val page = awaitHttp(request, client) { response ->
                    if (!response.isSuccessful) error(momentResponseDiagnostic("Firestore/conversations", response.code,
                        response.peekBody(16_384L).string(), "Không tải được dữ liệu"))
                    gson.fromJson(response.body.string(), JsonObject::class.java)
                        ?: error("Phản hồi trò chuyện trống")
                }
                check(!page.has("error") && (page.size() == 0 || page.has("documents") || page.has("nextPageToken"))) {
                    "Phản hồi trò chuyện không hợp lệ"
                }
                page.get("documents")?.asJsonArray?.forEach { entry ->
                    val document = entry.asJsonObject
                    require(asObj(document, "fields") != null) { "Tài liệu trò chuyện thiếu dữ liệu" }
                    val conversation = requireNotNull(parseConversationDocument(document, userUid))
                    conversations[conversation.id] = conversation
                }
                pageToken = page.get("nextPageToken")?.let { next ->
                    require(next.isJsonPrimitive && next.asJsonPrimitive.isString)
                    next.asString.takeIf { it.isNotBlank() }
                }
                check(pageToken == null || seenTokens.add(pageToken)) { "Con trỏ trò chuyện bị lặp" }
            } while (pageToken != null)
            val convList = conversations.values.toList()
            // Resolve ten that — khong gan uid lam ten nua.
            // Chuoi fallback: (b) fetchUsers (batch 10) -> (c) Firestore
            // users/{uid} doc (xem fetchUserProfileFromDoc) -> (d) UID that.
            // (a) Room friends cache do ViewModel overlay them sau khi goi ham nay.
            val names = if (resolveNames) resolveUserNames(convList.map { it.friend.uid }.distinct())
                else cachedUserNames(convList.map { it.friend.uid })
            val resolved = convList.map { c ->
                val resolvedName = names[c.friend.uid]
                if (resolvedName != null) {
                    c.copy(friend = c.friend.copy(displayName = resolvedName.first, avatarUrl = resolvedName.second))
                } else {
                    val docFriend = if (resolveNames) fetchUserProfileFromDoc(c.friend.uid) else null
                    if (docFriend != null) {
                        c.copy(friend = docFriend)
                    } else {
                        c.copy(friend = c.friend.copy(displayName = c.friend.uid))
                    }
                }
            }

            Result.success(resolved.sortedWith(compareByDescending<Conversation> { it.lastMessageAtMs }.thenBy { it.id }))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Lay tin nhan that cua 1 cuoc tro chuyen tu Firestore REST:
     * GET conversations/{conversationId}/messages (pageSize 100), sap xep
     * theo created_at giam dan o server — giong goc: onSnapshot tren
     * messagesCollection orderBy('created_at', 'desc').limit(N) (bundle
     * ~1732028); hien thi thi dao lai cu -> moi o client.
     * Field doc xem parseChatMessageJson.
     *
     * Phan trang tin cu: Firestore REST list tra `nextPageToken` trong
     * response khi con trang sau — truyen lai lam `pageToken` de lay tiep
     * 100 tin cu hon. Token nay la cursor theo document cuoi trang (ben
     * khi tin moi den trong luc polling), khong phai offset. Chon cach nay
     * thay vi cursor created_at nhu startAfter(Timestamp) cua goc (bundle
     * ~1732860: orderBy desc + limit + startAfter(Timestamp.fromMillis(
     * oldestCreatedAt))): REST list khong co startAfter, muon dung kieu
     * goc phai doi sang runQuery/structuredQuery nhu fetchHistoryPage,
     * trong khi nextPageToken cua list da du va dung chuan REST.
     * Het tin cu khi nextPageToken == null.
     */
    data class ChatMessagesPage(val messages: List<ChatMessage>, val nextPageToken: String?)

    suspend fun fetchChatMessages(conversationId: String, pageToken: String? = null, pageSize: Int = 100): Result<ChatMessagesPage> = withContext(Dispatchers.IO) {
        val token = getToken()
        if (token.isNullOrBlank()) {
            return@withContext Result.failure(Exception("Chưa đăng nhập"))
        }
        val myUid = getUid() ?: ""
        try {
            val urlBuilder = StringBuilder("$FIRESTORE_BASE_URL/conversations/$conversationId/messages?pageSize=${pageSize.coerceIn(1, 100)}&orderBy=created_at%20desc")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
            val req = Request.Builder()
                .url(urlBuilder.toString())
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            val (code, responseBytes) = awaitHttpBytes(req)
            if (code !in 200..299) {
                return@withContext Result.failure(Exception(momentResponseDiagnostic("Firestore/messages", code,
                    responseBytes.toString(Charsets.UTF_8), "Không tải được tin nhắn")))
            }
            if (RustLocketCore.isAvailable) {
                val page = RustLocketCore.parseChat(responseBytes, conversationId, myUid)
                return@withContext Result.success(ChatMessagesPage(page.messages, page.nextPageToken))
            }
            val json = gson.fromJson(responseBytes.toString(Charsets.UTF_8), JsonObject::class.java)
            val documents = json.getAsJsonArray("documents") ?: JsonArray()
            val messages = mutableListOf<ChatMessage>()
            for (docElem in documents) {
                val parsed = parseChatMessageJson(docElem.asJsonObject, conversationId, myUid)
                if (parsed != null) messages.add(parsed)
            }
            // Sap xep cu -> moi de hien thi; dedupe theo id that (khong sinh id gia)
            val deduped = messages.distinctBy { it.id }.sortedWith(compareBy<ChatMessage> { it.createdAtMs }.thenBy { it.id })
            val nextPageToken = json.get("nextPageToken")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
            Result.success(ChatMessagesPage(deduped, nextPageToken))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Domain module shares this facade's existing transport and deletion policy.
    private val chatActions by lazy {
        ChatActionsApi(
            callEndpoint = { endpoint, payload, owner -> callEndpoint(endpoint, payload, expectedOwner = owner) },
            describeFailure = { resp, fallback -> callableError(resp, fallback) },
            confirmDeletion = { endpoint, payload, id, fallback, policy ->
                confirmDeletion(endpoint, payload, id, fallback, policy)
            }
        )
    }

    suspend fun markConversationAsRead(conversationId: String, owner: String): Result<Boolean> =
        chatActions.markConversationAsRead(conversationId, owner)

    suspend fun sendChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> =
        chatActions.sendChatMessageReaction(conversationId, messageId, emoji)

    suspend fun removeChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> =
        chatActions.removeChatMessageReaction(conversationId, messageId, emoji)

    suspend fun deleteChatMessage(messageUid: String, conversationUid: String): Result<Boolean> =
        chatActions.deleteChatMessage(messageUid, conversationUid)

    suspend fun reportMessage(messageUid: String, conversationUid: String): Result<Boolean> =
        chatActions.reportMessage(messageUid, conversationUid)

    internal suspend fun sendChatMessage(
        receiverUid: String, message: String, momentUid: String?, clientToken: String, expectedUid: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = RustLocketCore.buildSendChatMessagePayload(receiverUid, message, momentUid, clientToken)
            check(getUid() == expectedUid) { "Phiên đăng nhập đã thay đổi" }
            if (!ensureFreshToken()) error("Phiên đăng nhập hết hạn hoặc không thể làm mới")
            // Preserve the actual callable error instead of masking every
            // network/server failure behind the same generic toast.
            var httpCode: Int? = null
            val bytes = callEndpointBytes("sendChatMessageV2", payload, propagateFailure = true, cancellable = true,
                expectedUid = expectedUid, onHttpCode = { httpCode = it })
                ?: error("Máy chủ không trả dữ liệu")
            val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
                ?: error("Phản hồi gửi tin nhắn trống")
            val result = asObj(root, "result") ?: root
            val status = optString(result, "status").toIntOrNull()
            val callableError = asObj(root, "error")
            if (callableError == null && status != null && status in 200..299) {
                Result.success(true)
            } else {
                val errors = result.get("errors")?.takeIf { it.isJsonArray }?.asJsonArray
                val firstError = errors?.firstOrNull()
                val detail = when {
                    firstError?.isJsonPrimitive == true -> firstError.asString
                    firstError?.isJsonObject == true -> optString(firstError.asJsonObject, "message")
                    else -> ""
                }.ifBlank { optString(result, "message") }
                    .ifBlank { optString(callableError, "message") }
                    .ifBlank { optString(callableError, "status") }
                    .ifBlank { if (status != null) "Máy chủ trả mã $status" else "Phản hồi không có trạng thái xác nhận" }
                Result.failure(Exception(momentResponseDiagnostic("sendChatMessageV2", httpCode, bytes.toString(Charsets.UTF_8), detail)))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ==========================================
    // 5. UPLOAD & POST MOMENT
    // ==========================================

    suspend fun uploadMomentThumbnail(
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
            val uploadUrl = "https://firebasestorage.googleapis.com/v0/b/$STORAGE_BUCKET/o?uploadType=media&name=$encodedPath"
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
                    val publicUrl = "https://firebasestorage.googleapis.com/v0/b/$STORAGE_BUCKET/o/$encodedPath?alt=media&token=$downloadTokens"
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

    suspend fun uploadMomentVideo(file: File, expectedUid: String, objectId: String): UploadResult = withContext(Dispatchers.IO) {
        val uid = getUid()
        val token = getToken()
        if (uid != expectedUid || getUid() != expectedUid)
            return@withContext UploadResult(success = false, errorMessage = "Phiên đăng nhập đã thay đổi")
        if (uid.isNullOrBlank() || token.isNullOrBlank() || !file.isFile || file.length() == 0L) {
            return@withContext UploadResult(false, errorMessage = "Video không hợp lệ hoặc chưa đăng nhập")
        }
        if (file.length() > com.locket.app.model.MomentVideoLimits.MAX_BYTES) {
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

    internal suspend fun uploadVideoResumable(file: File, expectedUid: String, objectId: String): UploadResult = withContext(Dispatchers.IO) {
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

    private fun requireValidMediaObjectId(id: String) {
        require(id.length == 20 && id.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }) {
            "Định danh tệp tải lên không hợp lệ"
        }
    }

    internal suspend fun postMoment(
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
            val url = "$FUNCTIONS_BASE_URL/postMomentV2"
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

    /** Verified group callable operations. Writes require explicit user action. */
    internal suspend fun groupCall(endpoint: String, args: JsonObject, owner: String): Result<JsonObject> = withContext(Dispatchers.IO) {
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
                android.util.Log.w("LocketGroups", "Rejected group call: endpoint=$endpoint op=$operation status=$status errors=$hasErrors callableError=${callableError != null}")
                momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8),
                    if (status == null) "Chưa xác nhận được thao tác nhóm (thiếu status)"
                    else "Máy chủ từ chối thao tác nhóm (status $status)")
            }
            Result.success(result.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject())
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    internal fun groupEvents(owner: String): kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.callbackFlow {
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
    internal suspend fun fetchSocialData(endpoint: String, args: JsonObject, owner: String): Result<JsonObject> = withContext(Dispatchers.IO) {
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
            val parsed = RustLocketCore.parseSocial(bytes, kind)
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

    /**
     * Rollcall callable with a strict acknowledgement check. The original
     * validator only rejects status >= 400 or a non-empty errors array, and
     * some Locket mutations omit status entirely, so a missing status is
     * accepted only when the callable result object itself is present and
     * carries no error. Callers that need a stronger acknowledgement (a
     * created comment, a refreshed post list) validate it themselves.
     */
    private suspend fun rollcallCall(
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
            throw RollcallPostRejected(momentResponseDiagnostic(endpoint, httpCode,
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

    private fun rollcallIds(vararg values: String) {
        require(values.all { it.isNotBlank() }) { "Thiếu định danh Rollcall" }
    }

    internal class RollcallPostRejected(message: String) : IllegalStateException(message)

    internal suspend fun postRollcall(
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
    internal suspend fun postRollcallComment(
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

    internal suspend fun likeRollcallComment(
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

    internal suspend fun deleteRollcallComment(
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

    internal suspend fun reportRollcallComment(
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

    internal suspend fun reportRollcallPost(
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

    internal suspend fun deleteRollcallPost(owner: String, postUid: String): Result<Unit> =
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
    internal suspend fun postRollcallReaction(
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

    private fun rollcallObjectPath(owner: String, rendition: String, objectId: String): String {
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
    internal suspend fun uploadRollcallImage(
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
    internal suspend fun deleteRollcallImage(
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

    private suspend fun confirmDeletion(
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
        android.util.Log.w("LocketApi", "$endpoint did not return a valid deletion acknowledgement")
        return Result.failure(Exception(momentResponseDiagnostic(endpoint, httpCode, bytes.toString(Charsets.UTF_8), fallback)))
    }

    /**
     * Experimental: fields previously verified statically against the API contract.
     * No live response fixture yet. Reject ambiguous acknowledgements instead of
     * treating any non-error JSON as success. Never log the FCM token or body.
     */
    internal suspend fun registerNotificationToken(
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
            // Simple callables answer {"result": true}; Locket's wrapped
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

    private suspend fun callEndpoint(endpoint: String, payload: JsonObject, expectedOwner: String? = null): JsonObject? {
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

    /** Transport only: keep callable response bytes intact for one Rust parse. */
    private suspend fun callEndpointBytes(
        endpoint: String, payload: JsonObject, propagateFailure: Boolean = false,
        cancellable: Boolean = false, onHttpCode: (Int) -> Unit = {}
    ): ByteArray? =
        callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure, cancellable, onHttpCode = onHttpCode)

    private suspend fun callEndpointBytes(
        endpoint: String, payload: ByteArray, propagateFailure: Boolean = false,
        cancellable: Boolean = false, expectedUid: String? = null, requiredHttpCode: Int? = null,
        onHttpCode: (Int) -> Unit = {}
    ): ByteArray? {
        val url = "$FUNCTIONS_BASE_URL/$endpoint"
        val encoded = payload.toRequestBody("application/json".toMediaType())
        // Non-idempotent mutations must not be replayed by OkHttp after an
        // ambiguous connection failure; the caller reconciles server state.
        val isChatSend = endpoint in setOf("sendChatMessageV2", "createGroup", "groupChatOp", "groupUserOp", "updateGroup",
            "postRollcall", "postRollcallComment", "likeRollcallComment", "deleteRollcallComment",
            "reportRollcallComment", "reportRollcallPost", "deleteRollcallPost", "postRollcallReaction")
        val requestOwner = expectedUid ?: getUid()
        val transport = if (isChatSend) nonReplayClient else client
        val body = if (isChatSend) object : okhttp3.RequestBody() {
            override fun contentType() = encoded.contentType()
            override fun contentLength() = encoded.contentLength()
            override fun writeTo(sink: okio.BufferedSink) = encoded.writeTo(sink)
            override fun isOneShot() = true
        } else encoded
        fun buildRequest(token: String?): Request {
            val builder = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .post(body)
            if (!token.isNullOrBlank()) builder.addHeader("Authorization", "Bearer $token")
            return builder.build()
        }
        return try {
            if (cancellable) {
                fun tokenForRequest(): String? {
                    check(getUid() == requestOwner) { "Phiên đăng nhập đã thay đổi" }
                    val token = getToken()
                    check(getUid() == requestOwner && (expectedUid == null || !token.isNullOrBlank())) { "Phiên đăng nhập đã thay đổi" }
                    return token
                }
                suspend fun fetch(token: String?) =
                    awaitHttp(buildRequest(token), transport) { it.code to it.body.callableBytes() }
                val token = tokenForRequest()
                var reply = fetch(token)
                if (reply.first == 401 && refreshIdToken(token)) reply = fetch(tokenForRequest())
                onHttpCode(reply.first)
                if (requiredHttpCode != null && reply.first != requiredHttpCode ||
                    reply.first !in 200..299 && (!isChatSend || reply.second.isEmpty())) {
                    error(momentResponseDiagnostic(endpoint, reply.first, reply.second.toString(Charsets.UTF_8), "HTTP không thành công"))
                }
                return reply.second
            }
            withContext(Dispatchers.IO) {
                check(getUid() == requestOwner) { "Phiên đăng nhập đã thay đổi" }
                val usedToken = getToken()
                check(getUid() == requestOwner) { "Phiên đăng nhập đã thay đổi" }
                var resp = transport.newCall(buildRequest(usedToken)).execute()
                if (resp.code == 401) {
                    val unauthorizedBody = resp.use { response ->
                        if (propagateFailure) response.peekBody(16_384L).string() else ""
                    }
                    // idToken het han (song 1 gio) -> refresh roi thu lai dung 1 lan
                    if (refreshIdToken(usedToken)) {
                        val refreshed = getToken()
                        check(getUid() == requestOwner) { "Phiên đăng nhập đã thay đổi" }
                        resp = transport.newCall(buildRequest(refreshed)).execute()
                    } else {
                        if (propagateFailure) error(momentResponseDiagnostic(endpoint, 401, unauthorizedBody, "Phiên đăng nhập hết hạn"))
                        return@withContext null
                    }
                }
                resp.use { response ->
                    onHttpCode(response.code)
                    val bytes = response.body.callableBytes()
                    if (requiredHttpCode != null && response.code != requiredHttpCode ||
                        propagateFailure && !response.isSuccessful && bytes.isEmpty()) {
                        error(momentResponseDiagnostic(endpoint, response.code, bytes.toString(Charsets.UTF_8), "HTTP không thành công"))
                    }
                    bytes
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (propagateFailure) {
                val message = e.message.orEmpty()
                if (message.startsWith("$endpoint ·")) throw e
                throw IllegalStateException("$endpoint · ${e.javaClass.simpleName}: ${safeMomentDiagnostic(message)}", e)
            }
            null
        }
    }

    private fun okhttp3.ResponseBody.callableBytes(): ByteArray {
        val limit = 16L * 1024 * 1024
        require(contentLength() <= limit) { "Phản hồi máy chủ quá lớn" }
        val buffer = source()
        require(!buffer.request(limit + 1)) { "Phản hồi máy chủ quá lớn" }
        return buffer.readByteArray()
    }

    private suspend fun awaitHttpBytes(request: Request): Pair<Int, ByteArray> =
        awaitHttp(request, client) { it.code to it.body.callableBytes() }

    private suspend fun <T> awaitHttp(request: Request, transport: OkHttpClient, read: (okhttp3.Response) -> T): T =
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

    private fun extractString(fields: JsonObject?, fieldName: String): String {
        val v = fields?.getAsJsonObject(fieldName)?.get("stringValue") ?: return ""
        return if (v.isJsonNull) "" else try { v.asString } catch (e: Exception) { "" }
    }

    /** Doc object con cua JSON callable: null khi field vang mat / null / khong phai object. */
    private fun asObj(obj: JsonObject?, fieldName: String): JsonObject? {
        val el = obj?.get(fieldName) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    /** Doc chuoi tu JSON callable: tra "" khi field vang mat hoac null (JsonNull.asString() se throw). */
    private fun optString(obj: JsonObject?, fieldName: String): String {
        val el = obj?.get(fieldName) ?: return ""
        return if (el.isJsonNull) "" else try { el.asString } catch (e: Exception) { "" }
    }

    /**
     * Doc timestamp that cua Firestore REST.
     * Dang chuan: fields.<name>.timestampValue = chuoi RFC3339.
     * Dang phong thu: mapValue {seconds, nanos} (neu server luu dang map).
     * Tra ve epoch millis, hoac null neu khong doc duoc.
     */
    private fun extractTimestampMs(fields: JsonObject?, fieldName: String): Long? {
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
    private fun formatTimeAgo(epochSeconds: Long): String {
        val diff = (System.currentTimeMillis() / 1000) - epochSeconds
        return when {
            diff < 60 -> "vừa xong"
            diff < 3600 -> "${diff / 60}m"
            diff < 86400 -> "${diff / 3600}h"
            else -> "${diff / 86400}d"
        }
    }

    /**
     * Parse 1 document tin nhan Firestore REST thanh ChatMessage.
     * Field da xac minh tu ham toMessage trong bundle goc (xem Models.kt).
     * Tra ve null neu doc khong co body/sender/created_at hop le.
     */
    private fun parseChatMessageJson(doc: JsonObject, conversationId: String, myUid: String): ChatMessage? {
        val fields = asObj(doc, "fields") ?: return null
        val id = optString(doc, "name").substringAfterLast('/')
        return parseChatMessage(id, RestFields(fields), conversationId, myUid)
    }

    private fun parseFirebaseError(respStr: String): String {
        return try {
            val json = gson.fromJson(respStr, JsonObject::class.java)
            json.getAsJsonObject("error")?.get("message")?.asString ?: respStr
        } catch (e: Exception) {
            respStr
        }
    }

    private fun generateRandomId(length: Int = 20): String {
        val allowedChars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return (1..length)
            .map { allowedChars[Random.nextInt(allowedChars.length)] }
            .joinToString("")
    }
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
