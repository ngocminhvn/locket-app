package com.locket.app.integration.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import com.locket.app.core.storage.SessionManager
import com.locket.app.integration.push.PushBridge

class LocketXWidgetProvider : AppWidgetProvider() {
    override fun onEnabled(context: Context) {
        WidgetRefreshJob.schedule(context)
        PushBridge.reconcileWidgetTopic(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetRefreshJob.schedule(context)
        PushBridge.reconcileWidgetTopic(context)
        LocketXWidgetUpdater.updateAll(context, forceRender = true)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        // Resize must re-apply the square layout sizing; a minimal partial
        // update intentionally carries no layout actions.
        LocketXWidgetUpdater.updateAll(context, forceRender = true)
        WidgetRefreshJob.schedule(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val session = SessionManager(context)
        val owner = session.currentUser.uid
        appWidgetIds.forEach {
            LocketXWidgetUpdater.clearRenderedCache(context, it)
            session.writeAux(owner, "widget_friend:$it", null)
            session.writeAux(owner, "widget_render:$it", null)
            session.writeAux(owner, "widget_structural:$it", null)
            session.writeAux(owner, "widget_badge_render:$it", null)
            session.writeAux(owner, "widget_displayed_moment:$it", null)
            session.writeAux(owner, "widget_manual_moment:$it", null)
            session.writeAux(owner, "widget_manual_selection:$it", null)
        }
    }

    override fun onDisabled(context: Context) {
        WidgetRefreshJob.cancel(context)
        PushBridge.reconcileWidgetTopic(context, forceOff = true)
    }
}
