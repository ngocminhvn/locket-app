package com.locket.app.push

import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import coil3.imageLoader
import com.google.gson.JsonParser
import com.locket.app.LocketApplication
import com.locket.app.api.LocketApiClient
import com.locket.app.ui.components.diskPhotoRequest
import com.locket.app.widget.WidgetRefreshReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Best-effort warming for a new ordinary moment when no widget is installed.
 * Never trust media URLs in push data, modify server state or mark a moment viewed. */
internal object MomentPushPrefetch {
    private const val TAG = "moment_push_prefetch"
    private const val BUDGET_KEY = "moment_push_prefetch_budget_v1"
    internal const val MAX_AGE_MS = 600_000L
    internal val runner = Mutex()

    internal fun validId(value: String?): Boolean =
        value != null && value.length in 1..128 && value.isNotBlank() &&
            value.none { it == '/' || it.isISOControl() }

    internal fun allowed(app: LocketApplication): Boolean {
        if (!PushBridge.isPushAllowed(app) || PushBridge.loggingOut ||
            app.backgroundMediaEpoch() == null || WidgetRefreshReceiver.hasWidgets(app)) return false
        val notifications = app.getSystemService(NotificationManager::class.java) ?: return false
        val channel = notifications.getNotificationChannel("moment_notifications")
            ?: notifications.getNotificationChannel("high-priority")
        if (!notifications.areNotificationsEnabled() ||
            channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val network = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return !network.isActiveNetworkMetered &&
            network.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }

    // This version reads one existing 24-row history page, not an unverified
    // document-by-ID endpoint. Use a stricter budget than the original app.
    internal fun consumeBudget(app: LocketApplication, owner: String): Boolean = synchronized(app.sessionManager) {
        val session = app.sessionManager
        if (!session.isLoggedIn || session.currentUser.uid != owner) return@synchronized false
        val now = System.currentTimeMillis()
        val recent = session.readAux(owner, BUDGET_KEY).orEmpty().split(';')
            .mapNotNull { it.toLongOrNull() }.filter { now - it in 0L until 3_600_000L }.takeLast(6)
        if (recent.size >= 6) return@synchronized false
        session.writeAux(owner, BUDGET_KEY, (recent + now).joinToString(";"))
        true
    }

    fun schedule(app: LocketApplication, owner: String, momentId: String?) {
        if (!validId(momentId) || owner.isBlank() || !allowed(app) ||
            !app.sessionManager.isLoggedIn || app.sessionManager.currentUser.uid != owner) return
        val request = OneTimeWorkRequestBuilder<MomentPushPrefetchWorker>()
            .setInputData(workDataOf("owner" to owner, "moment" to momentId,
                "received" to System.currentTimeMillis()))
            .setInitialDelay(Random.nextLong(5L, 16L), TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true).build())
            .addTag(TAG).addTag("$TAG:$owner").build()
        // Failure to enqueue optional warming must never suppress the notification.
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork("$TAG:$owner:$momentId", ExistingWorkPolicy.KEEP, request)
        }
    }

    fun cancel(context: Context) {
        val app = context.applicationContext as LocketApplication
        val owner = app.sessionManager.currentUser.uid
        if (owner.isNotBlank()) WorkManager.getInstance(app).cancelAllWorkByTag("$TAG:$owner")
    }
}

class MomentPushPrefetchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as LocketApplication
        val session = app.sessionManager
        val owner = inputData.getString("owner").orEmpty()
        val id = inputData.getString("moment").orEmpty()
        val received = inputData.getLong("received", 0L)
        if (!MomentPushPrefetch.validId(id) || owner.isBlank()) return Result.success()
        val generation = session.avatarGeneration
        val epoch = app.backgroundMediaEpoch() ?: return Result.success()
        fun active(): Boolean = session.isLoggedIn && !session.roomCacheClearPending &&
            session.currentUser.uid == owner && session.avatarGeneration == generation &&
            app.backgroundMediaEpoch() == epoch && MomentPushPrefetch.allowed(app) &&
            System.currentTimeMillis() - received in 0L..MomentPushPrefetch.MAX_AGE_MS
        fun deleted(): Boolean = runCatching {
            val raw = session.readAux(owner, "confirmed-deleted-moments") ?: "[]"
            JsonParser.parseString(raw).asJsonArray.any { it.isJsonPrimitive && it.asString == id }
        }.getOrDefault(true)

        try {
            withTimeoutOrNull(30_000L) {
                MomentPushPrefetch.runner.withLock {
                    if (!active() || deleted() || !MomentPushPrefetch.consumeBudget(app, owner)) return@withLock
                    val existing = app.momentCacheWriteLock.withLock {
                        if (active()) app.cache.momentsByIds(listOf(id))[id] else null
                    }
                    if (!active() || deleted()) return@withLock
                    val moment = existing ?: run {
                        val api = LocketApiClient(
                            getToken = { session.idToken.takeIf { active() } },
                            getUid = { owner.takeIf { active() } },
                            getRefreshToken = { session.refreshToken.takeIf { active() } },
                            isTokenStale = { session.isTokenStale },
                            tokenRefreshLock = session.tokenRefreshLock,
                            replaceTokens = session::replaceTokens
                        )
                        val page = api.fetchHistoryPage().getOrNull() ?: return@withLock
                        page.moments.firstOrNull { it.id == id } ?: return@withLock
                    }
                    currentCoroutineContext().ensureActive()
                    if (!active() || deleted() || !moment.thumbnailUrl.startsWith("https://")) return@withLock
                    if (existing == null) {
                        app.momentCacheWriteLock.withLock {
                            if (active() && !deleted()) app.cache.insertPrefetchedMoment(owner, moment) {
                                active() && !deleted()
                            }
                        }
                    }
                    if (!active() || deleted()) return@withLock
                    val cached = withContext(Dispatchers.IO) {
                        app.imageLoader.diskCache?.openSnapshot(moment.thumbnailUrl)?.use { true } ?: false
                    }
                    if (!cached && active() && !deleted()) {
                        app.imageLoader.execute(diskPhotoRequest(app, moment.thumbnailUrl))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional prefetch must not cause retry storms or affect normal sync.
        }
        return Result.success()
    }
}
