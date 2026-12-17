package com.locket.app.integration.push

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.locket.app.app.LocketXApplication

/** Retained solely to handle queued work from older APKs without network or cache I/O. */
class MomentPushPrefetchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}

internal object MomentPushPrefetch {
    fun cancel(context: Context) {
        val app = context.applicationContext as LocketXApplication
        val owner = app.sessionManager.currentUser.uid
        if (owner.isNotBlank()) WorkManager.getInstance(app).cancelAllWorkByTag("moment_push_prefetch:$owner")
    }
}
