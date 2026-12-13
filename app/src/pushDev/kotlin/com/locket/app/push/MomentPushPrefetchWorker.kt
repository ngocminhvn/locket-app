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

/** Best-effort warming for ordinary moments and Rollcall using one shared budget.
 * Never trust media URLs in push data, modify server state or mark a moment viewed. */
internal object MomentPushPrefetch {
    private const val TAG = "moment_push_prefetch"
    private const val BUDGET_KEY = "moment_push_prefetch_budget_v1"
    internal const val MAX_AGE_MS = 600_000L
    internal val runner = Mutex()

    internal fun validId(value: String?): Boolean =
        value != null && value.length in 1..128 && value.isNotBlank() &&
            value.none { it == '/' || it.isISOControl() }

    internal fun allowed(app: LocketApplication, rollcall: Boolean = false): Boolean {
        if (!PushBridge.isPushAllowed(app) || PushBridge.loggingOut ||
            app.backgroundMediaEpoch() == null || (!rollcall && WidgetRefreshReceiver.hasWidgets(app))) return false
        val notifications = app.getSystemService(NotificationManager::class.java) ?: return false
        val channel = if (rollcall) {
            notifications.getNotificationChannel("rollcall-post")
                ?: notifications.getNotificationChannel("rollcall")
        } else notifications.getNotificationChannel("moment_notifications")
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

    fun schedule(app: LocketApplication, owner: String, momentId: String?) =
        enqueue(app, owner, momentId, null)

    fun scheduleRollcall(app: LocketApplication, owner: String, postId: String?, author: String?) {
        if (!validId(author) || author == owner) return
        enqueue(app, owner, postId, author)
    }

    private fun enqueue(app: LocketApplication, owner: String, id: String?, rollcallAuthor: String?) {
        val rollcall = rollcallAuthor != null
        if (!validId(id) || owner.isBlank() || !allowed(app, rollcall) ||
            !app.sessionManager.isLoggedIn || app.sessionManager.currentUser.uid != owner) return
        val request = OneTimeWorkRequestBuilder<MomentPushPrefetchWorker>()
            .setInputData(workDataOf("owner" to owner, "moment" to id, "rollcallAuthor" to rollcallAuthor,
                "received" to System.currentTimeMillis()))
            .setInitialDelay(Random.nextLong(5L, 16L), TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true).build())
            .addTag(TAG).addTag("$TAG:$owner").build()
        // Failure to enqueue optional warming must never suppress the notification.
        runCatching {
            val key = if (rollcall) "$TAG:$owner:rollcall:$id:$rollcallAuthor" else "$TAG:$owner:$id"
            WorkManager.getInstance(app).enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, request)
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
        val rollcallAuthor = inputData.getString("rollcallAuthor")
        val rollcall = rollcallAuthor != null
        if (!MomentPushPrefetch.validId(id) || owner.isBlank() ||
            (rollcall && (!MomentPushPrefetch.validId(rollcallAuthor) || rollcallAuthor == owner))) return Result.success()
        val generation = session.avatarGeneration
        val epoch = app.backgroundMediaEpoch() ?: return Result.success()
        fun active(): Boolean = session.isLoggedIn && !session.roomCacheClearPending &&
            session.currentUser.uid == owner && session.avatarGeneration == generation &&
            app.backgroundMediaEpoch() == epoch && MomentPushPrefetch.allowed(app, rollcall) &&
            System.currentTimeMillis() - received in 0L..MomentPushPrefetch.MAX_AGE_MS
        fun deleted(): Boolean = runCatching {
            val raw = session.readAux(owner, "confirmed-deleted-moments") ?: "[]"
            JsonParser.parseString(raw).asJsonArray.any { it.isJsonPrimitive && it.asString == id }
        }.getOrDefault(true)

        fun suppressed(sender: String): Boolean = sender.isBlank() ||
            listOf("prefetch-hidden-senders-v1", "prefetch-blocked-senders-v1").any { key ->
                runCatching {
                    JsonParser.parseString(session.readAux(owner, key) ?: "[]").asJsonArray.any {
                        it.isJsonPrimitive && it.asString == sender
                    }
                }.getOrDefault(true)
            }

        fun client() = LocketApiClient(
            getToken = { session.idToken.takeIf { active() } },
            getUid = { owner.takeIf { active() } },
            getRefreshToken = { session.refreshToken.takeIf { active() } },
            isTokenStale = { session.isTokenStale },
            tokenRefreshLock = session.tokenRefreshLock,
            replaceTokens = session::replaceTokens
        )

        try {
            withTimeoutOrNull(30_000L) {
                MomentPushPrefetch.runner.withLock {
                    if (!active() || (!rollcall && deleted())) return@withLock
                    if (rollcall) {
                        val author = checkNotNull(rollcallAuthor)
                        if (suppressed(author) || !MomentPushPrefetch.consumeBudget(app, owner)) return@withLock
                        warmRollcall(app, client(), owner, id, author) { active() && !suppressed(author) }
                        return@withLock
                    }
                    val existing = app.momentCacheWriteLock.withLock {
                        if (active()) app.cache.momentsByIds(listOf(id))[id] else null
                    }
                    // The metadata is already warm. Do not spend budget or
                    // download a possibly expired signed URL from an older row.
                    if (!active() || deleted() || existing != null ||
                        !MomentPushPrefetch.consumeBudget(app, owner)) return@withLock
                    val page = client().fetchHistoryPage().getOrNull() ?: return@withLock
                    val moment = page.moments.firstOrNull { it.id == id } ?: return@withLock
                    fun eligible() = active() && !deleted() && !suppressed(moment.userUid)
                    currentCoroutineContext().ensureActive()
                    if (!eligible() || !moment.thumbnailUrl.startsWith("https://")) return@withLock
                    app.momentCacheWriteLock.withLock {
                        if (eligible()) app.cache.insertPrefetchedMoment(owner, moment) { eligible() }
                    }
                    if (!eligible()) return@withLock
                    val cached = withContext(Dispatchers.IO) {
                        app.imageLoader.diskCache?.openSnapshot(moment.thumbnailUrl)?.use { true } ?: false
                    }
                    if (!cached && eligible()) {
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

    // Use the same authorized current-week read as RollcallBrowseDialog. No
    // extra week scans, no push-supplied URLs, no cached comments or mutations.
    private suspend fun warmRollcall(
        app: LocketApplication, api: LocketApiClient, owner: String, postId: String,
        author: String, active: () -> Boolean
    ) {
        if (!active()) return
        val today = java.time.LocalDate.now()
        val anchor = today.minusDays((today.dayOfWeek.value % 7).toLong())
        val fields = java.time.temporal.WeekFields.ISO
        val args = com.google.gson.JsonObject().apply {
            addProperty("week_of_year", anchor.get(fields.weekOfWeekBasedYear()))
            addProperty("year", anchor.get(fields.weekBasedYear()))
            addProperty("source", "feed")
        }
        val response = api.fetchSocialData("getRollcallPosts", args, owner).getOrNull() ?: return
        if (!active()) return
        fun string(row: com.google.gson.JsonObject, key: String): String? =
            row.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val post = response.getAsJsonArray("posts").firstOrNull { value ->
            if (!value.isJsonObject) false else {
                val row = value.asJsonObject
                string(row, "uid") == postId &&
                    (string(row, "user") ?: string(row, "user_id") ?: string(row, "user_uid")) == author
            }
        }?.asJsonObject ?: return
        val items = post.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        val urls = items.asSequence().filter { it.isJsonObject }.take(2).mapNotNull { item ->
                sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                    .mapNotNull { string(item.asJsonObject, it) }
                    .firstOrNull { it.startsWith("https://") }
            }.distinct().toList()
        for (url in urls) {
            currentCoroutineContext().ensureActive()
            if (!active()) return
            val cached = withContext(Dispatchers.IO) {
                app.imageLoader.diskCache?.openSnapshot(url)?.use { true } ?: false
            }
            if (!cached && active()) app.imageLoader.execute(diskPhotoRequest(app, url))
        }
    }
}
