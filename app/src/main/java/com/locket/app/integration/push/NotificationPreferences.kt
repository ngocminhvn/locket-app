package com.locket.app.integration.push

import android.content.Context

/**
 * Per-account notification toggles, mirroring the original's
 * `notification_preferences` (verified statically: keys `new_moments`,
 * `memory_moments`, `new_rollcall_posts`, `rollcall_prompt`,
 * `live_activities`, `daily_reminder`, written through the
 * `setUserPreferences` callable as `notification_preferences.<key>`).
 *
 * The local copy is what the FCM handler filters on, so a toggle takes
 * effect immediately even before/without the server write; the server copy
 * lets the original sender stop sending. Defaults are all on, matching the
 * original sheet default when the user has no preferences yet.
 */
internal enum class NotificationPreference(val serverKey: String) {
    NEW_MOMENTS("new_moments"),
    MEMORY_MOMENTS("memory_moments"),
    NEW_ROLLCALL_POSTS("new_rollcall_posts")
}

internal object NotificationPreferences {
    private const val PREFS = "notification_preferences"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(owner: String, preference: NotificationPreference) =
        "$owner:${preference.serverKey}"

    fun isEnabled(context: Context, owner: String, preference: NotificationPreference): Boolean {
        if (owner.isBlank()) return true
        return prefs(context).getBoolean(key(owner, preference), true)
    }

    fun setEnabled(context: Context, owner: String, preference: NotificationPreference, enabled: Boolean) {
        if (owner.isBlank()) return
        prefs(context).edit().putBoolean(key(owner, preference), enabled).apply()
    }

    /**
     * Which toggle governs an FCM event type, or null when the type is not
     * covered by these toggles (chat, reactions, friend requests, Rollcall
     * prompt/comments keep their existing behaviour, as in the original).
     */
    internal fun preferenceForType(type: String?): NotificationPreference? = when (type) {
        "moment" -> NotificationPreference.NEW_MOMENTS
        "monthly-rewind", "memory", "memory-moment" -> NotificationPreference.MEMORY_MOMENTS
        "rollcall-post" -> NotificationPreference.NEW_ROLLCALL_POSTS
        else -> null
    }

    /** True when a notification for [type] may be shown for [owner]. */
    fun allows(context: Context, owner: String, type: String?): Boolean {
        val preference = preferenceForType(type) ?: return true
        return isEnabled(context, owner, preference)
    }
}
