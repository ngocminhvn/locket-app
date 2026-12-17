package com.locket.app.integration.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.locket.app.integration.push.PushBridge

/** Manual refresh and boot/upgrade housekeeping. Automatic refresh is driven by FCM. */
class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // WorkManager restores already-enqueued one-shot work across reboot.
                WidgetRefreshJob.schedule(context)
                val pending = goAsync()
                LocketXWidgetUpdater.updateAll(context, forceRender = true).invokeOnCompletion { pending.finish() }
                PushBridge.reconcileWidgetTopic(context)
            }
            MANUAL_WIDGET_UPDATE -> {
                if (hasWidgets(context)) WidgetRefreshJob.schedule(context, immediate = true)
            }
        }
    }

    companion object {
        const val MANUAL_WIDGET_UPDATE = "com.locket.app.widget.MANUAL_REFRESH"
        private const val ALARM_WIDGET_UPDATE = "ALARM_WIDGET_UPDATE"
        private const val REQUEST_CODE = 41203

        internal fun hasWidgets(context: Context): Boolean =
            AppWidgetManager.getInstance(context).getAppWidgetIds(
                ComponentName(context, LocketXWidgetProvider::class.java)).isNotEmpty()

        internal fun cancelAlarm(context: Context) {
            val intent = Intent(context, WidgetRefreshReceiver::class.java).setAction(ALARM_WIDGET_UPDATE)
            val pending = PendingIntent.getBroadcast(context, REQUEST_CODE, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pending != null) {
                context.getSystemService(AlarmManager::class.java)?.cancel(pending)
                pending.cancel()
            }
        }
    }
}
