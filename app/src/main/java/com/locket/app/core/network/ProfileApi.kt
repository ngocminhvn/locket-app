package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.*
import com.locket.app.core.model.Friend
import com.locket.app.core.model.User
import com.locket.app.core.model.decodeBirthday
import com.locket.app.core.model.parseBirthday
import com.locket.app.core.model.parseFirestoreBirthday
import com.locket.app.core.network.LocketXApiClient.UploadResult

internal suspend fun LocketXApiClient.fetchUserProfile(userUid: String): Result<User> = withContext(Dispatchers.IO) {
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
        val firestoreUrl = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$userUid"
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

internal suspend fun LocketXApiClient.fetchAccountDetails(): Result<AccountDetails> = withContext(Dispatchers.IO) {
    try {
        check(ensureFreshToken()) { "Chưa đăng nhập" }
        val uid = getUid().orEmpty()
        val token = getToken().orEmpty()
        val payload = JsonObject().apply { addProperty("idToken", token) }
        val req = Request.Builder()
            .url("https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${LocketXApiClient.FIREBASE_API_KEY}")
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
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
        val profileRequest = Request.Builder().url("${LocketXApiClient.FIRESTORE_BASE_URL}/users/$uid")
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

internal suspend fun LocketXApiClient.changeAccountEmail(email: String): Result<Unit> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.requestUserDataExport(email: String): Result<JsonObject> = withContext(Dispatchers.IO) {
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
internal fun LocketXApiClient.lookupEmailVerified(idToken: String): Boolean? {
    return try {
        val payload = JsonObject().apply { addProperty("idToken", idToken) }
        val req = Request.Builder()
            .url("https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${LocketXApiClient.FIREBASE_API_KEY}")
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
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
internal fun LocketXApiClient.sendVerificationEmail(idToken: String): Result<Unit> {
    return try {
        val payload = JsonObject().apply {
            addProperty("requestType", "VERIFY_EMAIL")
            addProperty("idToken", idToken)
        }
        val req = Request.Builder()
            .url("https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=${LocketXApiClient.FIREBASE_API_KEY}")
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { response ->
            val respStr = response.body?.string() ?: ""
            if (response.isSuccessful) Result.success(Unit)
            else Result.failure(Exception(momentResponseDiagnostic("Firebase Auth", response.code, respStr, parseFirebaseError(respStr))))
        }
    } catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.requestEditedPhoneCode(phone: String): Result<Unit> = withContext(Dispatchers.IO) {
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

internal suspend fun LocketXApiClient.verifyEditedPhone(phone: String, code: String): Result<Unit> = withContext(Dispatchers.IO) {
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

internal suspend fun LocketXApiClient.fetchOwnBirthday(owner: String): Result<Int?> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        val token = checkNotNull(getToken())
        val request = Request.Builder().url("${LocketXApiClient.FIRESTORE_BASE_URL}/users/$owner")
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

internal suspend fun LocketXApiClient.changeBirthday(month: Int, day: Int): Result<Unit> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.updateBirthday(owner: String, mdd: Int): Result<Boolean> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.fetchSharedBirthdays(owner: String, ids: List<String>): Result<Map<String, Int>> = withContext(Dispatchers.IO) {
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
            android.util.Log.d("LocketXBirthday", "fetchUsers: requested=${batch.size}, matched=$matched, shared=$shared, valid=${result.size - previousCount}")
            check(matched > 0) { "Không nhận được hồ sơ bạn bè" }
        }
        check(getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        Result.success(result)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal suspend fun LocketXApiClient.changeProfileInfo(firstName: String, lastName: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
internal fun profilePicturePayload(pictureUrl: String?): JsonObject {
    val data = JsonObject().apply {
        if (pictureUrl == null) add("profile_picture_url", JsonNull.INSTANCE)
        else addProperty("profile_picture_url", pictureUrl)
    }
    return JsonObject().apply { add("data", data) }
}

internal suspend fun LocketXApiClient.changeProfilePictureUrl(
    owner: String, pictureUrl: String?
): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = profilePicturePayload(pictureUrl)
        val resp = callEndpoint("changeProfileInfo", payload, expectedOwner = owner)
        if (callableSuccess(resp)) Result.success(true)
        else Result.failure(Exception(callableError(resp, "Lỗi đổi ảnh đại diện")))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// Never send a DELETE to a profile-supplied URL. Rebuild it from an exact object allowlist.
internal fun ownedAvatarObject(owner: String, url: String): String? {
    if (!owner.matches(Regex("[A-Za-z0-9_-]+"))) return null
    val bucket = LocketXApiClient.STORAGE_BUCKET
    val base = "https://firebasestorage.googleapis.com/v0/b/$bucket/o/"
    val source = url.substringBefore('?')
    for (ext in listOf("jpg", "jpeg", "webp")) {
        val path = "users/$owner/public/profile_pic.$ext"
        val target = base + path.replace("/", "%2F")
        if (source.replace("%2f", "%2F") == target || source == base + path ||
            source == "gs://$bucket/$path") return target
    }
    return null
}

private suspend fun LocketXApiClient.readOwnPhoto(owner: String): String? {
    val token = getToken()
    check(getUid() == owner && !token.isNullOrBlank()) { "Phiên đăng nhập đã thay đổi" }
    val request = Request.Builder().url("${LocketXApiClient.FIRESTORE_BASE_URL}/users/$owner")
        .header("Authorization", "Bearer $token").build()
    return awaitHttp(request, client) { response ->
        check(response.isSuccessful) { "Không đọc được hồ sơ" }
        val doc = gson.fromJson(response.body?.string(), JsonObject::class.java)
        val field = asObj(asObj(doc, "fields"), "profile_picture_url")
            ?: error("Thiếu dữ liệu ảnh hồ sơ")
        // Missing fields, empty strings and malformed values are not proof of deletion.
        if (field.size() == 1 && field.has("nullValue") && field["nullValue"].isJsonNull) null
        else field["stringValue"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeIf { it.isNotBlank() } ?: error("Dữ liệu ảnh hồ sơ không hợp lệ")
    }
}

// A successful result means the profile was cleared. The Boolean reports Storage cleanup.
internal suspend fun LocketXApiClient.removeProfilePicture(
    owner: String, expectedUrl: String
): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        check(owner.isNotBlank() && getUid() == owner && ensureFreshToken()) { "Chưa đăng nhập" }
        val old = readOwnPhoto(owner)
        if (old == null) return@withContext Result.success(true)
        check(old == expectedUrl) { "Ảnh đã thay đổi. Hãy mở lại hồ sơ." }
        changeProfilePictureUrl(owner, null).getOrThrow()
        check(readOwnPhoto(owner) == null) { "Ảnh hồ sơ chưa được xóa" }
        val target = ownedAvatarObject(owner, old) ?: return@withContext Result.success(false)
        val token = getToken()
        check(getUid() == owner && !token.isNullOrBlank()) { "Phiên đăng nhập đã thay đổi" }
        ensureActive()
        val request = Request.Builder().url(target).header("Authorization", "Bearer $token")
            .delete().build()
        val cleaned = try {
            awaitHttp(request, nonReplayClient) { it.isSuccessful || it.code == 404 }
        } catch (e: java.io.IOException) {
            false
        }
        Result.success(cleaned)
    } catch (e: CancellationException) {
        throw e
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
internal suspend fun LocketXApiClient.generateInviteToken(): Result<String> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.createInviteLink(platform: String = "Link"): Result<String> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.uploadProfilePicture(imageBytes: ByteArray): UploadResult = withContext(Dispatchers.IO) {
    val token = getToken()
    val uid = getUid()
    if (token.isNullOrBlank() || uid.isNullOrBlank()) {
        return@withContext UploadResult(false, errorMessage = "Chưa đăng nhập")
    }
    try {
        val encodedPath = "users%2F$uid%2Fpublic%2Fprofile_pic.jpg"
        val uploadUrl = "https://firebasestorage.googleapis.com/v0/b/${LocketXApiClient.STORAGE_BUCKET}/o?uploadType=media&name=$encodedPath"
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
            val publicUrl = "https://firebasestorage.googleapis.com/v0/b/${LocketXApiClient.STORAGE_BUCKET}/o/$encodedPath?alt=media&token=$downloadTokens"
            UploadResult(success = true, downloadUrl = publicUrl)
        } else {
            UploadResult(false, errorMessage = momentResponseDiagnostic("locket-img/profile", response.code, respStr, "Upload ảnh đại diện thất bại"))
        }
    } catch (e: Exception) {
        UploadResult(false, errorMessage = e.localizedMessage ?: "Lỗi tải ảnh lên Storage")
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
internal suspend fun LocketXApiClient.fetchUserProfileFromDoc(uid: String): Friend? {
    if (uid.isBlank()) return null
    val account = avatarProfiles.account()?.takeIf { it.uid == getUid() }
    val token = getToken()
    if (token.isNullOrBlank()) return null
    val startedAt = nameNow()
    return try {
        val url = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$uid"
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

internal suspend fun LocketXApiClient.searchUserByUsername(username: String): Result<User?> = withContext(Dispatchers.IO) {
    try {
        val owner = getUid()?.takeIf { it.isNotBlank() } ?: error("Chưa đăng nhập")
        val target = PublicLocketXInvite.parse(username)
            ?: error("Nhập username đầy đủ hoặc link Locket hợp lệ")
        val token = target.inviteToken ?: run {
            val url = PublicLocketXInvite.profileUrl(checkNotNull(target.username))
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
            PublicLocketXInvite.extractToken(html)
        }
        check(getUid() == owner && ensureFreshToken() && getUid() == owner) { "Phiên đăng nhập đã thay đổi" }
        val profile = fetchUserProfile(PublicLocketXInvite.uid(token)).getOrThrow()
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
