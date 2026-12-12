package com.locket.app.ui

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
import com.locket.app.LocketApplication
import com.locket.app.MainActivity
import com.locket.app.api.LocketApiClient
import com.locket.app.model.UploadCaption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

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
internal object MomentOutboxJob {
    private const val TAG = "moment_outbox"
    private const val OWNER = "owner"
    internal val gate = Mutex()

    fun schedule(context: Context, owner: String) {
        if (owner.isBlank()) return
        val request = OneTimeWorkRequestBuilder<MomentOutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(OWNER to owner))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        // KEEP: one pending drain per account is enough; it re-reads the
        // whole journal, so jobs enqueued later are picked up too. If a
        // drain is already running and a new job lands after its last read,
        // the in-app drain or the next schedule call covers it.
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("$TAG:$owner", ExistingWorkPolicy.KEEP, request)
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
        val app = applicationContext as? LocketApplication ?: return Result.failure()
        val session = app.sessionManager
        fun active() = session.isLoggedIn && session.currentUser.uid == owner && owner.isNotBlank()
        if (!active()) return Result.success()
        val store = MomentUploadStore(app.noBackupFilesDir)
        val api = LocketApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )
        var retry = false
        // Snapshot ids first; each job is re-read fresh under the gate.
        val ids = withContext(Dispatchers.IO) { store.read(owner).map { it.id } }
        for (id in ids) {
            if (!active()) break
            val outcome = MomentOutboxJob.gate.withLock {
                if (!active()) return@withLock null
                val item = withContext(Dispatchers.IO) {
                    store.read(owner).firstOrNull { it.id == id }
                } ?: return@withLock null // already sent/cleaned by in-app drain
                // Ambiguous POST or streak restore: never replay in background.
                if (item.attemptedPost || item.restoreDate != null || item.confirmed) {
                    return@withLock null
                }
                runCatching { send(app, api, store, item) { active() } }
            }
            outcome?.onFailure { error ->
                if (error is CancellationException) throw error
                retry = true
                val message = com.locket.app.api.safeMomentDiagnostic(
                    error.message ?: "Không gửi được khoảnh khắc"
                )
                withContext(Dispatchers.IO) {
                    store.read(owner).firstOrNull { it.id == id && !it.attemptedPost }?.let {
                        it.failure = message
                        runCatching { store.save(it) }
                    }
                }
                if (runAttemptCount >= 4) {
                    MomentOutboxJob.notifyFailure(
                        applicationContext,
                        "Ảnh vẫn đang chờ gửi. Mở Locket để thử lại."
                    )
                }
            }
        }
        // Bounded retry: WorkManager backoff covers a network return; after
        // that the journal stays for the in-app retry flow, never dropped.
        return if (retry && runAttemptCount < 5) Result.retry() else Result.success()
    }

    private suspend fun send(
        app: LocketApplication,
        api: LocketApiClient,
        store: MomentUploadStore,
        item: StoredMomentUpload,
        active: () -> Boolean
    ) {
        com.locket.app.api.MomentAudience.validate(item.owner, item.recipients, item.selfOnly, item.groupId)
        val caption = UploadCaption.validate(item.caption, item.overlaysJson)
        check(active() && api.ensureFreshToken() && active()) { "Phiên đăng nhập không hợp lệ" }
        val mediaId = item.mediaObjectId ?: newMediaObjectId().also {
            item.mediaObjectId = it
            withContext(Dispatchers.IO) { store.save(item) }
        }
        while (true) {
            check(active()) { "Phiên đăng nhập đã thay đổi" }
            when (mediaPhase(item.thumbnailUrl, item.md5, item.hasVideo, item.videoUrl)) {
                MomentMediaPhase.THUMBNAIL -> {
                    val upload = api.uploadMomentThumbnail(item.thumbnail, item.owner, mediaId)
                    check(upload.success && !upload.downloadUrl.isNullOrBlank()) {
                        "Bước upload ảnh: " + com.locket.app.api.safeMomentDiagnostic(
                            upload.errorMessage ?: "Storage không trả URL ảnh"
                        )
                    }
                    item.md5 = checkNotNull(upload.md5)
                    item.thumbnailUrl = upload.downloadUrl
                }
                MomentMediaPhase.VIDEO -> {
                    val experimental = VideoUploadSettings.enabled(app)
                    val source = AdaptiveVideoEncoding.prepare(app, checkNotNull(item.video), experimental)
                    check(active()) { "Phiên đăng nhập đã thay đổi" }
                    val hasSession = File(item.directory, "video-session.json").exists() ||
                        File(item.directory, "video-session.json.bak").exists()
                    val upload = if (experimental || hasSession) {
                        api.uploadVideoResumable(source, item.owner, mediaId)
                    } else {
                        api.uploadMomentVideo(source, item.owner, mediaId)
                    }
                    check(upload.success && !upload.downloadUrl.isNullOrBlank()) {
                        "Bước upload video: " + com.locket.app.api.safeMomentDiagnostic(
                            upload.errorMessage ?: "Storage không trả URL video"
                        )
                    }
                    item.videoUrl = upload.downloadUrl
                }
                MomentMediaPhase.READY_TO_POST -> break
            }
            withContext(Dispatchers.IO) { store.save(item) }
        }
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
    }
}
