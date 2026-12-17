package com.locket.app.integration.widget

import android.app.job.JobScheduler
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import com.locket.app.app.LocketXApplication

/**
 * Event-driven widget refresh. No periodic work, alarm, screen-on listener
 * or elapsed-time throttle. Each signal is a durable one-shot work request.
 */
object WidgetRefreshJob {
    private const val PERIODIC = 41201
    private const val IMMEDIATE = 41202
    internal const val TAG = "widget_refresh_oneshot"
    internal const val OWNER = "owner"
    internal const val AUTOMATIC = "automatic"
    internal const val GENERATION = "generation"
    internal const val REQUESTED = "widget_refresh_requested_generation"
    internal const val COMPLETED = "widget_refresh_completed_generation"
    internal val lock = Mutex()

    private fun cancelLegacy(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.apply {
            cancel(PERIODIC)
            cancel(IMMEDIATE)
        }
        WidgetRefreshReceiver.cancelAlarm(context)
    }

    @Synchronized
    fun schedule(context: Context, immediate: Boolean = false, automatic: Boolean = false) {
        val app = context.applicationContext as LocketXApplication
        cancelLegacy(app)
        if (!WidgetRefreshReceiver.hasWidgets(app)) {
            cancel(app)
            return
        }
        if (!immediate) return
        val session = app.sessionManager
        val owner = session.currentUser.uid
        if (!session.isLoggedIn || owner.isBlank()) return

        val generation = (session.readAux(owner, REQUESTED)?.toLongOrNull() ?: 0L) + 1L
        session.writeAux(owner, REQUESTED, generation.toString())
        val builder = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(OWNER to owner, AUTOMATIC to automatic, GENERATION to generation))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10L, TimeUnit.SECONDS)
            .addTag(TAG)
        // Pre-Android 12 expedited work requires a foreground service and a
        // visible notification. Use regular one-shot work there instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        // Do not use KEEP: a push during an in-flight fetch must survive.
        // Workers coalesce generations under a lock, avoiding duplicate fetches.
        WorkManager.getInstance(app).enqueue(builder.build())
        Log.i("LocketXWidget", "Widget refresh enqueued; automatic=$automatic")
    }

    @Synchronized
    fun cancel(context: Context) {
        cancelLegacy(context)
        WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag(TAG)
    }
}

class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as LocketXApplication
        val session = app.sessionManager
        val owner = inputData.getString(WidgetRefreshJob.OWNER).orEmpty()
        val automatic = inputData.getBoolean(WidgetRefreshJob.AUTOMATIC, true)
        val generation = inputData.getLong(WidgetRefreshJob.GENERATION, 0L)
        val accountGeneration = session.avatarGeneration
        fun active() = owner.isNotBlank() && session.isLoggedIn &&
            session.currentUser.uid == owner && session.avatarGeneration == accountGeneration && WidgetRefreshReceiver.hasWidgets(app)
        fun retryOrStop(): Result = if (!active()) Result.success()
            else if (runAttemptCount < 2) Result.retry() else Result.failure()

        if (!active() || generation <= 0L) return Result.success()
        val acquired = withTimeoutOrNull(30_000L) {
            WidgetRefreshJob.lock.lock()
            true
        } ?: false
        if (!acquired) return retryOrStop()
        try {
            if (!active()) return Result.success()
            val completed = session.readAux(owner, WidgetRefreshJob.COMPLETED)?.toLongOrNull() ?: 0L
            // Automatic work can coalesce, but a manual refresh must still
            // perform its stronger reconciliation even if an FCM worker has
            // already covered its generation.
            if (automatic && generation <= completed) return Result.success()
            // Snapshot before fetching: events arriving during this fetch
            // keep their own durable request and are not marked as completed.
            val target = maxOf(generation, session.readAux(owner, WidgetRefreshJob.REQUESTED)?.toLongOrNull() ?: generation)
            val source = if (automatic) "fcm" else "manual"
            Log.i("LocketXWidget", "Widget refresh started; source=$source")
            val success = withTimeoutOrNull(120_000L) {
                LocketXWidgetUpdater.refreshAll(app, automatic = automatic)
            } == true
            Log.i("LocketXWidget", "Widget refresh source=$source success=$success")
            if (!active()) return Result.success()
            if (!success) return retryOrStop()
            session.writeAux(owner, WidgetRefreshJob.COMPLETED, maxOf(completed, target).toString())
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Log.w("LocketXWidget", "Widget refresh failed; automatic=$automatic")
            return retryOrStop()
        } finally {
            WidgetRefreshJob.lock.unlock()
        }
    }
}
