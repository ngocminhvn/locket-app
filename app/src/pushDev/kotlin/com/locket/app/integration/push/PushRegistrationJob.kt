package com.locket.app.integration.push

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.installations.FirebaseInstallationsException
import com.locket.app.BuildConfig
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.security.MessageDigest
import com.locket.app.app.LocketXApplication
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.registerNotificationToken

internal class PushRegistrationJob : JobService() {
    private var running: Job? = null
    private companion object {
        val diagnosticAttempted = AtomicBoolean(false)
    }

    override fun onStartJob(params: JobParameters): Boolean {
        running?.cancel()
        running = CoroutineScope(Dispatchers.Main).launch {
            try {
                if (BuildConfig.FCM_DIAGNOSTIC) {
                    if (diagnosticAttempted.compareAndSet(false, true)) diagnose()
                } else withTimeout(45_000L) { register() }
            } catch (_: TimeoutCancellationException) {
                Log.w(PushBridge.TAG, "Registration timed out")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Log.w(PushBridge.TAG, "Registration failed; retry on next app entry")
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return false
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }

    // Explicit diagnostic build only. Never upload, revoke, or log a registration token.
    private suspend fun diagnose() {
        var stage = "firebase_app"
        try {
            val firebase = FirebaseApp.getInstance()
            val options = firebase.options
            val project = options.projectId
            val sender = options.gcmSenderId ?: options.applicationId.split(':').getOrNull(1)
            val native = project == "locket-4252a" && sender == "641029076083"
            Log.i(PushBridge.TAG, "DIAG project=$project sender=$sender package=$packageName native=$native")
            if (!native) Log.i(PushBridge.TAG, "DIAG baseline only; authorized LocketX project configuration not supplied")
            withTimeout(60_000L) {
                stage = "fid"
                val installations = FirebaseInstallations.getInstance(firebase)
                val fid = installations.id.awaitValue()
                check(fid.isNotBlank())
                Log.i(PushBridge.TAG, "DIAG stage=fid result=ok (local ID only)")
                stage = "fis_auth"
                val auth = installations.getToken(true).awaitValue()
                check(auth.token.isNotBlank())
                Log.i(PushBridge.TAG, "DIAG stage=fis_auth result=ok (server auth token)")
                stage = "fcm_token"
                val token = checkNotNull(PushBridge.messaging(applicationContext)).token.awaitValue()
                check(token.isNotBlank())
                Log.i(PushBridge.TAG, "DIAG stage=fcm_token result=ok (SDK token; delivery unverified)")
            }
            Log.i(PushBridge.TAG, "DIAG complete native=$native; backend registration unchanged")
        } catch (_: TimeoutCancellationException) {
            Log.w(PushBridge.TAG, "DIAG stage=$stage result=failed code=TIMEOUT")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(PushBridge.TAG, "DIAG stage=$stage result=failed code=" + diagnosticCode(e))
        }
    }

    private fun diagnosticCode(error: Throwable): String {
        val causes = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(8).toList()
        causes.filterIsInstance<FirebaseInstallationsException>().firstOrNull()?.let { return "FIS_" + it.status.name }
        val allowed = setOf("SERVICE_NOT_AVAILABLE", "INTERNAL_SERVER_ERROR", "INSTANCE_ID_RESET",
            "MISSING_INSTANCEID_SERVICE", "AUTHENTICATION_FAILED", "INVALID_SENDER", "INVALID_PARAMETERS",
            "BAD_CONFIG", "TOO_MANY_REQUESTS", "UNAVAILABLE", "PERMISSION_DENIED", "FIS_AUTH_ERROR")
        for (cause in causes) {
            val message = cause.message.orEmpty()
            allowed.firstOrNull { code -> message == code || message.endsWith(": " + code) }?.let { return it }
        }
        return when {
            causes.any { it is SecurityException } -> "SECURITY_EXCEPTION"
            causes.any { it is IllegalArgumentException } -> "INVALID_ARGUMENT"
            causes.any { it is IllegalStateException } -> "INVALID_STATE"
            causes.any { it is java.io.IOException } -> "IO_EXCEPTION"
            else -> "UNKNOWN"
        }
    }

    private suspend fun register() {
        PushRegistrar.register(application as LocketXApplication)
    }
}

/**
 * Shared token registration used by the JobScheduler retry and the immediate
 * foreground attempt. The server already stores the token when it receives the
 * callable, so a missing acknowledgement must not be retried forever as if the
 * token had never been sent.
 */
internal object PushRegistrar {
    /**
     * Fingerprint confirmed by the server during this process. The persisted
     * ACK cannot be trusted forever: the server may drop or replace the stored
     * notification token (logout, account switch, backend cleanup) while the
     * local FID/token pair is unchanged. A cold start therefore re-sends the
     * same token once, which is idempotent. The background job keeps using the
     * persisted ACK so it does not hammer the server.
     */
    @Volatile private var confirmedFingerprint: String? = null

    fun resetProcessConfirmation() {
        confirmedFingerprint = null
    }

    suspend fun register(app: LocketXApplication, force: Boolean = false) {
        if (!PushBridge.isPushAllowed(app)) { PushBridge.logPushIsolation(app); return }
        val session = app.sessionManager
        val owner = session.currentUser.uid
        fun active() = session.isLoggedIn && owner.isNotBlank() && session.currentUser.uid == owner
        if (!active() || PushBridge.loggingOut || PushBridge.isWidgetCronConfigured(app)) return
        val messaging = PushBridge.messaging(app) ?: return
        Log.i(PushBridge.TAG, "Push registration attempt started")
        val token = messaging.token.awaitValue()
        if (!active()) return
        val installation = com.google.firebase.installations.FirebaseInstallations.getInstance().id.awaitValue()
        if (!active() || PushBridge.loggingOut) return
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest((installation + ":" + token).toByteArray()).joinToString("") { "%02x".format(it) }
        if (force && confirmedFingerprint == fingerprint) {
            Log.i(PushBridge.TAG, "Push registration already confirmed in this process")
            return
        }
        if (!force && session.readAux(owner, PushBridge.ACK) == fingerprint) {
            Log.i(PushBridge.TAG, "Push registration already acknowledged for this FID/token")
            return
        }
        val api = LocketXApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )
        val result = PushBridge.registrationLock.withLock {
            if (!active() || PushBridge.loggingOut) {
                Result.failure(IllegalStateException("Session changed"))
            } else {
                api.registerNotificationToken(owner, token, installation)
            }
        }
        if (!active() || PushBridge.loggingOut) return
        if (result.isSuccess) {
            session.writeAux(owner, PushBridge.ACK, fingerprint)
            session.writeAux(owner, PushBridge.REGISTERED_FID, installation)
            confirmedFingerprint = fingerprint
            Log.i(PushBridge.TAG, "Push registration accepted by server")
        } else {
            // Never log the token, FID, request body or response body.
            val reason = result.exceptionOrNull()?.javaClass?.simpleName ?: "unknown"
            Log.w(PushBridge.TAG, "Push registration failed code=$reason")
        }
    }
}

internal suspend fun <T> Task<T>.awaitValue(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (!continuation.isActive) return@addOnCompleteListener
        if (task.isSuccessful) continuation.resume(task.result)
        else continuation.resumeWithException(task.exception ?: IllegalStateException("FCM task failed"))
    }
}
