package com.locket.app.core.network

import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.*
import com.locket.app.core.network.LocketXApiClient.AuthResult

internal suspend fun LocketXApiClient.signInWithEmail(email: String, pass: String): AuthResult = withContext(Dispatchers.IO) {
    try {
        val url = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${LocketXApiClient.FIREBASE_API_KEY}"
        val json = JsonObject().apply {
            addProperty("email", email)
            addProperty("password", pass)
            addProperty("returnSecureToken", true)
        }
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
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

internal suspend fun LocketXApiClient.sendVerificationCode(phone: String): Result<String> = withContext(Dispatchers.IO) {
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

internal suspend fun LocketXApiClient.checkVerificationCode(phone: String, code: String): AuthResult = withContext(Dispatchers.IO) {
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

internal fun LocketXApiClient.exchangeCustomToken(customToken: String): AuthResult {
    try {
        val url = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=${LocketXApiClient.FIREBASE_API_KEY}"
        val json = JsonObject().apply {
            addProperty("token", customToken)
            addProperty("returnSecureToken", true)
        }
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(url)
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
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
internal suspend fun LocketXApiClient.createAccountWithEmailPasswordV2(email: String, password: String): AuthResult = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.validateUsernameV2(username: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.setUsernameV2(username: String): Result<Boolean> = withContext(Dispatchers.IO) {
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
internal suspend fun LocketXApiClient.refreshIdToken(rejectedToken: String? = null): Boolean {
    val owner = getUid()?.takeIf(String::isNotBlank) ?: return false
    return tokenRefreshLock.withLock {
        if (getUid() != owner) return@withLock false
        val current = getToken()?.takeIf(String::isNotBlank) ?: return@withLock false
        if (!rejectedToken.isNullOrBlank() && current != rejectedToken) return@withLock true
        refreshIdTokenUnlocked(owner, current)
    }
}

internal suspend fun LocketXApiClient.recoverMissingIdToken(): Boolean {
    val owner = getUid()?.takeIf(String::isNotBlank) ?: return false
    return tokenRefreshLock.withLock {
        if (getUid() != owner) return@withLock false
        val current = getToken()
        if (!current.isNullOrBlank()) return@withLock true
        refreshIdTokenUnlocked(owner, current)
    }
}

internal suspend fun LocketXApiClient.refreshIdTokenUnlocked(owner: String, current: String?): Boolean = withContext(Dispatchers.IO) {
    val refreshToken = getRefreshToken()?.takeIf(String::isNotBlank) ?: return@withContext false
    if (getUid() != owner || getToken() != current) return@withContext false
    try {
        val formBody = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build()
        val request = Request.Builder()
            .url("https://securetoken.googleapis.com/v1/token?key=${LocketXApiClient.FIREBASE_API_KEY}")
            .addHeader("X-Android-Package", LocketXApiClient.ANDROID_PACKAGE)
            .addHeader("X-Android-Cert", LocketXApiClient.ANDROID_CERT)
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

internal suspend fun LocketXApiClient.ensureFreshToken(): Boolean {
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
