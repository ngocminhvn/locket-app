package com.locket.app.integration.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.*
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.locket.app.MainActivity
import com.locket.app.app.LocketXApplication
import com.locket.app.core.model.Friend
import com.locket.app.core.model.FriendRequest
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.fetchIncomingFriendRequests

/** FCM is an invalidation signal; only authenticated inbox records can generate notifications. */
class FriendRequestPushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ok = try {
            withTimeoutOrNull(60_000L) {
                FriendRequestPushJob.lock.withLock { refresh(inputData.getString("owner")) }
            } == true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
        return if (ok) Result.success() else if (runAttemptCount < 2) Result.retry() else Result.failure()
    }

    private suspend fun refresh(expectedOwner: String?): Boolean {
        val app = applicationContext as LocketXApplication
        val session = app.sessionManager
        val owner = session.currentUser.uid
        val generation = session.avatarGeneration
        fun active() = session.isLoggedIn && owner.isNotBlank() && session.currentUser.uid == owner &&
            session.avatarGeneration == generation
        if (!active() || owner != expectedOwner) return true
        val api = LocketXApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )
        if (!api.ensureFreshToken()) return !active()
        val requests = api.fetchIncomingFriendRequests().getOrNull() ?: return !active()
        currentCoroutineContext().ensureActive()
        if (!active()) return true
        withContext(Dispatchers.Main) { FriendRequestPushJob.reconcile(app, owner, requests, fromPush = true) }
        android.util.Log.i("LocketXPush", "Friend request inbox refreshed")
        return true
    }

}

object FriendRequestPushJob {
        internal val lock = Mutex()
        private const val JOB_ID = 41205
        private const val WORK_TAG = "friend_request_oneshot"
        private const val PENDING = "push_outgoing_pending"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL = "friend_requests"
        private const val SEEN = "push_friend_request_uids"

        private fun tag(owner: String, uid: String) = "friend-request:$owner:$uid"

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Lời mời kết bạn", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Thông báo khi có lời mời kết bạn LocketX"
                    enableVibration(true)
                }
            )
        }

        /** Shared by foreground Firestore/REST and the FCM job, all on Main.
         * The first ordinary snapshot is a baseline, not a batch of new invites. */
        fun reconcile(app: LocketXApplication, owner: String, requests: List<FriendRequest>, fromPush: Boolean = false) {
            val session = app.sessionManager
            if (!session.isLoggedIn || session.currentUser.uid != owner || owner.isBlank()) return
            val gson = Gson()
            val previous = session.readAux(owner, SEEN)?.let { raw ->
                runCatching { gson.fromJson<Set<String>>(raw, object : TypeToken<Set<String>>() {}.type) }.getOrNull()
            } ?: session.readAux(owner, "inbox")?.let { raw ->
                runCatching { gson.fromJson<List<FriendRequest>>(raw, object : TypeToken<List<FriendRequest>>() {}.type)
                    .map { it.uid }.toSet() }.getOrNull()
            }
            val current = requests.map { it.uid }.filter { it.isNotBlank() }.toSet()
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            (previous.orEmpty() - current).forEach { manager.cancel(tag(owner, it), NOTIFICATION_ID) }
            if (previous != null || fromPush) {
                requests.filter { it.uid.isNotBlank() && it.uid !in previous.orEmpty() }.distinctBy { it.uid }.forEach {
                    notify(app, manager, owner, it)
                }
            }
            session.writeAux(owner, SEEN, gson.toJson(current))
        }

        fun schedule(context: Context) {
            val app = context.applicationContext as LocketXApplication
            val owner = app.sessionManager.currentUser.uid
            if (!app.sessionManager.isLoggedIn || owner.isBlank()) return
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            val builder = OneTimeWorkRequestBuilder<FriendRequestPushWorker>()
                .setInputData(workDataOf("owner" to owner))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10L, TimeUnit.SECONDS)
                .addTag(WORK_TAG)
            if (Build.VERSION.SDK_INT >= 31) builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            WorkManager.getInstance(app).enqueueUniqueWork("$WORK_TAG:$owner", ExistingWorkPolicy.APPEND_OR_REPLACE, builder.build())
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag(WORK_TAG)
        }

        // Only confirmed outgoing requests are tracked; a newly discovered friend
        // alone is not evidence of an accepted outgoing invitation.
        private fun pending(app: LocketXApplication, owner: String): Set<String> =
            app.sessionManager.readAux(owner, PENDING)?.let { raw ->
                runCatching { Gson().fromJson<Set<String>>(raw, object : TypeToken<Set<String>>() {}.type) }.getOrNull()
            }.orEmpty()

        fun rememberOutgoing(app: LocketXApplication, owner: String, uids: Collection<String>) {
            if (!app.sessionManager.isLoggedIn || app.sessionManager.currentUser.uid != owner) return
            val ids = pending(app, owner) + uids.filter { it.isNotBlank() }
            app.sessionManager.writeAux(owner, PENDING, Gson().toJson(ids))
        }

        fun forgetOutgoing(app: LocketXApplication, owner: String, uid: String) {
            if (app.sessionManager.currentUser.uid != owner) return
            app.sessionManager.writeAux(owner, PENDING, Gson().toJson(pending(app, owner) - uid))
        }

        fun reconcileAccepted(app: LocketXApplication, owner: String, friends: List<Friend>) {
            if (!app.sessionManager.isLoggedIn || app.sessionManager.currentUser.uid != owner) return
            val old = pending(app, owner)
            val accepted = friends.filter { it.uid in old }.distinctBy { it.uid }
            if (accepted.isEmpty()) return
            app.sessionManager.writeAux(owner, PENDING, Gson().toJson(old - accepted.map { it.uid }.toSet()))
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            if (!manager.areNotificationsEnabled() || (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return
            createChannel(app)
            accepted.forEach { friend ->
                val intent = Intent(app, MainActivity::class.java).putExtra("open_friends", true)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val click = PendingIntent.getActivity(app, 41206, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val name = friend.displayName.takeIf { it.isNotBlank() && it != friend.uid }
                val n = NotificationAppearance.apply(app, NotificationCompat.Builder(app, CHANNEL))
                    .setContentTitle("Đã kết bạn")
                    .setContentText(name?.let { "$it đã đồng ý kết bạn" } ?: "Lời mời kết bạn đã được chấp nhận")
                    .setContentIntent(click).setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
                try { manager.notify("friend-accepted:$owner:${friend.uid}", NOTIFICATION_ID, n) }
                catch (_: SecurityException) { }
            }
        }

        fun clear(context: Context, owner: String, uid: String) {
            context.getSystemService(NotificationManager::class.java)?.cancel(tag(owner, uid), NOTIFICATION_ID)
        }

        private fun notify(context: Context, manager: NotificationManager, owner: String, request: FriendRequest) {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    context, android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED) return
            if (!manager.areNotificationsEnabled()) return
            createChannel(context)
            val name = request.displayName.takeIf { it.isNotBlank() && it != request.uid }
                ?: request.username.takeIf { it.isNotBlank() }
            val intent = Intent(context, MainActivity::class.java)
                .putExtra("open_friends", true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(context, 41205, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationAppearance.apply(context, NotificationCompat.Builder(context, CHANNEL))
                .setContentTitle("Lời mời kết bạn")
                .setContentText(name?.let { "$it đã gửi lời mời kết bạn" } ?: "Bạn có lời mời kết bạn mới")
                .setContentIntent(pending)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(tag(owner, request.uid), NOTIFICATION_ID, notification)
                android.util.Log.i("LocketXPush", "Friend request notification posted")
            }
            catch (_: SecurityException) { }
        }
    }
