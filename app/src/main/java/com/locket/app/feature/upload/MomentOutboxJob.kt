package com.locket.app.feature.upload

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import com.locket.app.MainActivity
import com.locket.app.app.LocketXApplication
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.MomentAudience
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.postMoment
import com.locket.app.core.common.safeMomentDiagnostic
import com.locket.app.core.model.UploadCaption

/**
 * Durable outbox drain learned from original 2.2.3 (Room outbox + SendWorker).
 * This repo already journals every accepted moment on disk
 * ([MomentUploadStore]); the missing piece was a background drain so a
 * moment still sends after the app is closed or the network returns.
 *
 * Safety rules, identical to the in-app drain:
 * - A job whose POST was already attempted is never replayed here; the
 *   result is ambiguous and needs the user's in-app confirmation flow.
 * - Streak-restore jobs stay in-app (they need fresh server streak state).
 * - [gate] serializes this worker against the ViewModel drain, and both
 *   re-read the journal under the gate, so a job can never post twice.
 */
internal enum class MomentSendOutcome { SENT, QUEUED }

internal data class MomentOutboxUpdate(val item: StoredMomentUpload, val sent: Boolean, val canonicalId: String? = null)

internal object MomentOutboxJob {
    private const val TAG = "moment_outbox"
    private const val OWNER = "owner"
    internal val gate = Mutex()
    private data class ClaimKey(val owner: String, val id: Long)
    private val foregroundClaims = ConcurrentHashMap<ClaimKey, CompletableDeferred<MomentSendOutcome>>()
    private val _updates = MutableSharedFlow<MomentOutboxUpdate>(extraBufferCapacity = 32)
    val updates = _updates.asSharedFlow()

    fun claim(owner: String, id: Long): CompletableDeferred<MomentSendOutcome> =
        CompletableDeferred<MomentSendOutcome>().also {
            check(foregroundClaims.putIfAbsent(ClaimKey(owner, id), it) == null)
        }

    fun finish(owner: String, id: Long, outcome: MomentSendOutcome) {
        foregroundClaims.remove(ClaimKey(owner, id))?.complete(outcome)
    }

    fun foregroundClaim(owner: String, id: Long) = foregroundClaims[ClaimKey(owner, id)]
    fun publish(update: MomentOutboxUpdate) { _updates.tryEmit(update) }

    fun schedule(context: Context, owner: String, newJob: Boolean = false) {
        if (owner.isBlank()) return
        val request = OneTimeWorkRequestBuilder<MomentOutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(OWNER to owner))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        // Append only for newly accepted work, so an enqueue during the
        // previous worker's last read cannot be stranded. Startup just ensures work.
        try {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork("$TAG:$owner",
                    if (newJob) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request)
        } catch (e: Exception) {
            // The disk journal is still authoritative; startup/manual retry can recover.
            android.util.Log.w("LocketXUpload", "Outbox scheduling failed: " + e.javaClass.simpleName)
        }
    }

    fun cancel(context: Context, owner: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork("$TAG:$owner")
    }

    internal fun notifyFailure(context: Context, message: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel("moment_upload", "Gửi khoảnh khắc", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val launch = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            context, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, "moment_upload")
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Chưa gửi được khoảnh khắc")
            .setContentText(message)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify("moment_outbox", 1, notification) }
    }
}

internal class MomentOutboxWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val owner = inputData.getString("owner").orEmpty()
        val app = applicationContext as? LocketXApplication ?: return Result.failure()
        val session = app.sessionManager
        fun active() = session.isLoggedIn && session.currentUser.uid == owner && owner.isNotBlank()
        if (!active()) return Result.success()
        val store = MomentUploadStore(app.noBackupFilesDir)
        val api = LocketXApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )
        var retry = false
        // Snapshot ids first; each job is re-read fresh under the gate.
        val ids = MomentOutboxJob.gate.withLock {
            if (!active()) emptyList()
            else withContext(Dispatchers.IO) { store.read(owner).map { it.id } }
        }
        for (id in ids) {
            if (!active()) break
            // Let the visible Send button own its first attempt. Wait outside
            // the gate so the foreground uploader can acquire it.
            MomentOutboxJob.foregroundClaim(owner, id)?.await()
            if (!active()) break
            MomentOutboxJob.gate.withLock {
                if (!active()) return@withLock
                if (MomentOutboxJob.foregroundClaim(owner, id) != null) {
                    retry = true
                    return@withLock
                }
                val item = withContext(Dispatchers.IO) {
                    store.read(owner).firstOrNull { it.id == id }
                } ?: return@withLock
                if (item.attemptedPost || item.restoreDate != null || item.confirmed) return@withLock
                try {
                    val canonicalId = send(app, api, store, item) { active() }
                    MomentOutboxJob.publish(MomentOutboxUpdate(item, true, canonicalId))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (item.confirmed) {
                        MomentOutboxJob.publish(MomentOutboxUpdate(item, true))
                        return@withLock
                    }
                    item.failure = com.locket.app.core.common.safeMomentDiagnostic(
                        e.message ?: "Không gửi được khoảnh khắc")
                    withContext(Dispatchers.IO) { runCatching { store.save(item) } }
                    MomentOutboxJob.publish(MomentOutboxUpdate(item, false))
                    if (!item.attemptedPost) retry = true
                    if (item.attemptedPost || runAttemptCount >= 4) {
                        MomentOutboxJob.notifyFailure(applicationContext,
                            if (item.attemptedPost) "Mở LocketX để kiểm tra lần đăng trước."
                            else "Ảnh vẫn đang chờ gửi. Mở LocketX để thử lại.")
                    }
                }
            }
        }
        // Bounded retry: WorkManager backoff covers a network return; after
        // that the journal stays for the in-app retry flow, never dropped.
        return if (retry && runAttemptCount < 5) Result.retry() else Result.success()
    }

    private suspend fun send(
        app: LocketXApplication,
        api: LocketXApiClient,
        store: MomentUploadStore,
        item: StoredMomentUpload,
        active: () -> Boolean
    ): String? {
        com.locket.app.core.network.MomentAudience.validate(item.owner, item.recipients, item.selfOnly, item.groupId)
        val caption = UploadCaption.validate(item.caption, item.overlaysJson)
        check(active() && api.ensureFreshToken() && active()) { "Phiên đăng nhập không hợp lệ" }
        uploadMomentMedia(app, api, store, item, active)
        val session = app.sessionManager
        val today = java.time.LocalDate.now()
            .format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        val streak = today.takeIf { session.streakLastUpdatedYyyymmdd != it }
        check(active() && api.ensureFreshToken() && active()) { "Phiên đăng nhập không hợp lệ" }
        item.attemptedPost = true
        // Write-ahead marker: an ambiguous post is never blindly retried.
        withContext(Dispatchers.IO) { store.save(item) }
        check(active()) { "Phiên đăng nhập đã thay đổi" }
        val post = api.postMoment(
            thumbnailUrl = checkNotNull(item.thumbnailUrl),
            caption = caption,
            recipients = item.recipients,
            md5 = checkNotNull(item.md5),
            videoUrl = item.videoUrl,
            updateStreakForYyyymmdd = streak,
            expectedUid = item.owner,
            selfOnly = item.selfOnly,
            groupId = item.groupId
        )
        check(post.success) { post.errorMessage ?: "Lỗi đăng khoảnh khắc" }
        if (streak != null && active()) session.streakLastUpdatedYyyymmdd = streak
        item.confirmed = true
        item.failure = null
        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
            store.save(item)
            store.remove(item)
        }
        return post.momentId
    }
}
