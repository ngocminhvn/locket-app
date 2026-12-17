package com.locket.app.core.network

import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.*
import java.util.concurrent.TimeUnit
import com.locket.app.app.LocketXApplication
import com.locket.app.core.common.safeMomentDiagnostic

class LocketXApiClient(
    getToken: () -> String?,
    getUid: () -> String?,
    getRefreshToken: () -> String? = { null },
    internal val isTokenStale: () -> Boolean = { false },
    internal val tokenRefreshLock: kotlinx.coroutines.sync.Mutex = kotlinx.coroutines.sync.Mutex(),
    replaceTokens: (String, String?, String?, String, String) -> Boolean = { _, _, _, _, _ -> false }
) {
    @Volatile internal var invalidated = false
    internal val tokenProvider = getToken
    internal val uidProvider = getUid
    internal val refreshProvider = getRefreshToken
    internal val tokenWriter = replaceTokens
    internal val getToken: () -> String? = { if (invalidated) null else tokenProvider() }
    internal val getUid: () -> String? = { if (invalidated) null else uidProvider() }
    internal val getRefreshToken: () -> String? = { if (invalidated) null else refreshProvider() }
    internal val replaceTokens: (String, String?, String?, String, String) -> Boolean =
        { owner, oldId, oldRefresh, nextId, nextRefresh ->
            !invalidated && tokenWriter(owner, oldId, oldRefresh, nextId, nextRefresh)
        }

    // Retired UI clients must never read credentials belonging to the next
    // active account, even if a Compose callback retains the old client.
    internal fun invalidateAccountSession() {
        invalidated = true
        client.dispatcher.cancelAll()
    }

    internal val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Chat and moment posts must not be replayed after an ambiguous network failure.
    internal val nonReplayClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
    internal val gson = Gson()
    internal data class CallableMeta(val result: java.lang.ref.WeakReference<JsonObject>, val endpoint: String, val code: Int?)
    internal val callableMeta = ArrayDeque<CallableMeta>()
    internal val realtime by lazy { FirestoreListen() }

    data class LiveDelta<T>(val upserts: List<T> = emptyList(), val deletedIds: Set<String> = emptySet(), val ready: Boolean = false)

    internal val nameCache = java.util.concurrent.ConcurrentHashMap<String, CachedName>()
    internal val nameResolveLock = kotlinx.coroutines.sync.Mutex()
    internal val avatarProfiles get() = com.locket.app.app.LocketXApplication.instance.avatarProfiles

    // Public profile pages do not receive account credentials, cookies, or
    // authentication headers. Do not follow redirects to other endpoints.
    internal val publicInviteClient by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
    }

    // Domain module shares this facade's existing transport and deletion policy.
    internal val chatActions by lazy {
        ChatActionsApi(
            callEndpoint = { endpoint, payload, owner -> callEndpoint(endpoint, payload, expectedOwner = owner) },
            describeFailure = { resp, fallback -> callableError(resp, fallback) },
            confirmDeletion = { endpoint, payload, id, fallback, policy ->
                confirmDeletion(endpoint, payload, id, fallback, policy)
            }
        )
    }

    internal class RollcallPostRejected(message: String) : IllegalStateException(message)

    /** Transport only: keep callable response bytes intact for one Rust parse. */
    internal suspend fun callEndpointBytes(
        endpoint: String, payload: JsonObject, propagateFailure: Boolean = false,
        cancellable: Boolean = false, onHttpCode: (Int) -> Unit = {}
    ): ByteArray? =
        callEndpointBytes(endpoint, payload.toString().toByteArray(Charsets.UTF_8),
            propagateFailure, cancellable, onHttpCode = onHttpCode)

    internal suspend fun callEndpointBytes(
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
}
