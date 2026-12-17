package com.locket.app.integration.push

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.locket.app.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import com.google.firebase.installations.FirebaseInstallations
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.locket.app.app.LocketXApplication
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.registerNotificationToken
import com.locket.app.integration.widget.WidgetRefreshJob
import com.locket.app.integration.widget.WidgetRefreshReceiver

/** Experimental, enabled for configured builds. No periodic registration job. */
internal object PushBridge {
    const val TAG = "LocketXPush"
    private const val JOB_ID = 41204
    internal const val ACK = "push_registration_ack"
    internal const val REGISTERED_FID = "push_registered_fid"
    @Volatile internal var loggingOut = false
        private set
    internal val registrationLock = kotlinx.coroutines.sync.Mutex()
    private val immediateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val immediateRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    // The server keeps one chat-notification token per account, so a side
    // variant (e.g. com.locket.app.fpsdiag) logged into the same account
    // steals chat push from the main build the moment it registers. Only
    // the published identities may touch push-token operations; every
    // other applicationId is fully isolated.
    private val PUSH_ALLOWED_PACKAGES = setOf("com.locket.app", "com.locket.Locket")

    internal fun isPushAllowed(context: Context): Boolean =
        context.packageName in PUSH_ALLOWED_PACKAGES

    internal fun logPushIsolation(context: Context) {
        Log.i(TAG, "Push isolation: package ${context.packageName} may not register notification token")
    }

    /**
     * Register in the foreground as soon as the app is visible. JobScheduler is
     * only a retry path: on many devices the job is deferred until long after
     * the user has closed the app, which leaves the server without a token.
     */
    fun registerNow(context: Context) {
        if (!isPushAllowed(context)) { logPushIsolation(context); return }
        val app = context.applicationContext as LocketXApplication
        if (loggingOut || !app.sessionManager.isLoggedIn ||
            app.sessionManager.currentUser.uid.isBlank()) return
        if (messaging(app) == null || !immediateRunning.compareAndSet(false, true)) return
        immediateScope.launch {
            try {
                // Force one idempotent refresh per process: the server can lose
                // the stored token while our persisted ACK still matches.
                PushRegistrar.register(app, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Immediate registration failed code=" + e.javaClass.simpleName)
            } finally {
                immediateRunning.set(false)
            }
        }
    }

    internal fun messaging(context: Context): FirebaseMessaging? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        return runCatching { FirebaseMessaging.getInstance() }.getOrNull()
    }

    // Only our own Firebase project may receive the periodic widget signal.
    const val WIDGET_TOPIC = "widget-refresh"
    private var requestedWidgetTopic: Boolean? = null
    private var topicGeneration = 0L

    internal fun isWidgetCronConfigured(context: Context): Boolean =
        !BuildConfig.FCM_DIAGNOSTIC && runCatching {
            val options = FirebaseApp.getInstance().options
            options.projectId == "locket-4421d" && options.gcmSenderId == "796160198324"
        }.getOrDefault(false)

    @Synchronized
    fun reconcileWidgetTopic(context: Context, forceOff: Boolean = false, tokenChanged: Boolean = false) {
        if (!isPushAllowed(context)) { logPushIsolation(context); return }
        val app = context.applicationContext as LocketXApplication
        if (!isWidgetCronConfigured(app)) return
        val fcm = messaging(app) ?: return
        val desired = !forceOff && !loggingOut && app.sessionManager.isLoggedIn &&
            app.sessionManager.currentUser.uid.isNotBlank() && WidgetRefreshReceiver.hasWidgets(app)
        if (!tokenChanged && requestedWidgetTopic == desired) return
        requestedWidgetTopic = desired
        val generation = ++topicGeneration
        // The SDK persists topic operations and retries transient failures.
        try {
            val task = if (desired) fcm.subscribeToTopic(WIDGET_TOPIC) else fcm.unsubscribeFromTopic(WIDGET_TOPIC)
            task.addOnCompleteListener { result ->
                synchronized(this) {
                    if (generation == topicGeneration && !result.isSuccessful) requestedWidgetTopic = null
                }
                Log.i(TAG, "Widget topic desired=$desired success=${result.isSuccessful}")
            }
        } catch (_: Exception) {
            requestedWidgetTopic = null
            Log.w(TAG, "Widget topic operation could not start")
        }
    }

    fun schedule(context: Context) {
        if (!isPushAllowed(context)) { logPushIsolation(context); return }
        val app = context.applicationContext as LocketXApplication
        reconcileWidgetTopic(app)
        if (isWidgetCronConfigured(app)) {
            // A private-project FCM token cannot receive pushes from the original sender.
            // Never overwrite the original account's notification registration for widget cron.
            app.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            return
        }
        if (loggingOut || !app.sessionManager.isLoggedIn || app.sessionManager.currentUser.uid.isBlank()) return
        if (messaging(app) == null) {
            Log.i(TAG, "FCM not configured")
            return
        }
        // The job is a retry path; do the first attempt while the app is visible.
        registerNow(app)
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val result = scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(app, PushRegistrationJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        if (result != JobScheduler.RESULT_SUCCESS) Log.w(TAG, "Registration job not scheduled")
    }

    suspend fun beforeLogout(context: Context, switchingAccount: Boolean = false) {
        loggingOut = true
        runCatching { MomentPushPrefetch.cancel(context) }
        ChatNotificationJob.cancel(context)
        WidgetRefreshJob.cancel(context)
        if (!isPushAllowed(context)) {
            // Isolated variant: never clear the server token or delete the
            // local one — either could disturb the main build's registration.
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            FriendRequestPushJob.cancel(context)
            logPushIsolation(context)
            return
        }
        if (isWidgetCronConfigured(context)) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            FriendRequestPushJob.cancel(context)
            reconcileWidgetTopic(context, forceOff = true)
            // Keep this installation token local. Unsubscribe is persisted by Firebase;
            // incoming messages are also rejected while logged out.
            return
        }
        if (BuildConfig.FCM_DIAGNOSTIC) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            FriendRequestPushJob.cancel(context)
            Log.i(TAG, "DIAG logout; push registration left unchanged")
            check(!switchingAccount) { "Account switching requires non-diagnostic push configuration" }
            return
        }
        try {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            FriendRequestPushJob.cancel(context)
            val app = context.applicationContext as LocketXApplication
            val session = app.sessionManager
            val owner = session.currentUser.uid
            fun active() = session.isLoggedIn && owner.isNotBlank() && session.currentUser.uid == owner
            if (messaging(context) == null) return
            // Original Android clears the server registration with JSON null, bounded to 3 seconds.
            val cleared = withTimeoutOrNull(3_000L) {
                registrationLock.withLock {
                    if (!active()) return@withLock false
                    val fid = session.readAux(owner, REGISTERED_FID) ?: suspendCancellableCoroutine<String> { continuation ->
                        FirebaseInstallations.getInstance().id.addOnCompleteListener { task ->
                            if (continuation.isActive) {
                                if (task.isSuccessful) continuation.resume(task.result)
                                else continuation.resumeWithException(IllegalStateException("FID unavailable"))
                            }
                        }
                    }
                    val api = LocketXApiClient(
                        getToken = { session.idToken.takeIf { active() } },
                        getUid = { owner.takeIf { active() } },
                        getRefreshToken = { session.refreshToken.takeIf { active() } },
                        isTokenStale = { session.isTokenStale },
                        tokenRefreshLock = session.tokenRefreshLock,
                        replaceTokens = session::replaceTokens
                    )
                    api.registerNotificationToken(owner, null, fid).isSuccess
                }
            }
            Log.i(TAG, if (cleared == true) "Server token clear acknowledged" else "Server token clear unconfirmed")
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Log.w(TAG, "Server token clear failed") }
        finally {
            val app = context.applicationContext as LocketXApplication
            app.sessionManager.writeAux(app.sessionManager.currentUser.uid, ACK, null)
            runCatching {
                messaging(context)?.let { fcm ->
                    fcm.isAutoInitEnabled = false
                    if (switchingAccount) {
                        // Do not race new-account registration against asynchronous
                        // deletion of the old installation's FCM token.
                        val revoked = withTimeoutOrNull(10_000L) {
                            suspendCancellableCoroutine<Boolean> { continuation ->
                                fcm.deleteToken().addOnCompleteListener { task ->
                                    if (continuation.isActive) continuation.resume(task.isSuccessful)
                                }
                            }
                        }
                        check(revoked == true) { "Unable to revoke previous notification token" }
                    } else {
                        fcm.deleteToken().addOnCompleteListener { task ->
                            Log.i(TAG, if (task.isSuccessful) "Local token revoked" else "Local token revocation failed")
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "Local token revocation could not complete")
                if (switchingAccount) throw it
            }
        }
    }

    fun afterLogout() {
        loggingOut = false
        PushRegistrar.resetProcessConfirmation()
    }
}
