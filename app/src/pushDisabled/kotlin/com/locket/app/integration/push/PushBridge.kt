package com.locket.app.integration.push

import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import android.os.IBinder

// Unconfigured builds contain neither Firebase SDK nor enabled push components.
internal object PushBridge {
    fun schedule(context: Context) = Unit
    fun reconcileWidgetTopic(context: Context, forceOff: Boolean = false, tokenChanged: Boolean = false) = Unit
    suspend fun beforeLogout(context: Context, switchingAccount: Boolean = false) = Unit
    fun afterLogout() = Unit
}

class LocketXPushService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}

class PushRegistrationJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean = false
    override fun onStopJob(params: JobParameters): Boolean = false
}
