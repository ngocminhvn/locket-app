package com.locket.app.integration.shortcuts

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.util.Log
import com.locket.app.MainActivity
import com.locket.app.R

/**
 * Dynamic launcher shortcuts, mirroring the original's App Intents
 * (Open Locket / Post Rollcall). Dynamic rather than static because the
 * launcher entry is one of many activity-aliases (custom app icons): the
 * shortcuts must attach to whichever alias is currently enabled, and they
 * only exist while an account is signed in.
 */
internal object AppShortcuts {
    const val EXTRA_SHORTCUT = "shortcut"
    const val SHORTCUT_CAMERA = "camera"
    const val SHORTCUT_ROLLCALL = "rollcall"

    private const val ID_CAMERA = "open_camera"
    private const val ID_ROLLCALL = "post_rollcall"
    private const val TAG = "LocketXShortcuts"

    /** Publish when signed in, remove when signed out. Safe to call often. */
    fun refresh(context: Context, signedIn: Boolean) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        try {
            if (!signedIn) {
                manager.removeDynamicShortcuts(listOf(ID_CAMERA, ID_ROLLCALL))
                return
            }
            val launcher = enabledLauncherComponent(context)
            val camera = ShortcutInfo.Builder(context, ID_CAMERA)
                .setShortLabel("Mở LocketX")
                .setLongLabel("Mở LocketX để chụp Locket mới")
                .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(shortcutIntent(context, SHORTCUT_CAMERA))
                .apply { launcher?.let { setActivity(it) } }
                .build()
            val rollcall = ShortcutInfo.Builder(context, ID_ROLLCALL)
                .setShortLabel("Đăng Rollcall")
                .setLongLabel("Đăng bài Rollcall")
                .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher_round))
                .setIntent(shortcutIntent(context, SHORTCUT_ROLLCALL))
                .apply { launcher?.let { setActivity(it) } }
                .build()
            manager.dynamicShortcuts = listOf(camera, rollcall)
        } catch (e: Exception) {
            // Shortcuts are a convenience surface; never break startup/login.
            Log.w(TAG, "Unable to refresh dynamic shortcuts", e)
        }
    }

    private fun shortcutIntent(context: Context, shortcut: String): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_SHORTCUT, shortcut)

    /**
     * The currently enabled launcher alias (custom icon), or null when the
     * default entry is in use and the system association is already right.
     */
    internal fun enabledLauncherComponent(context: Context): ComponentName? {
        val resolved = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(context.packageName),
            0
        )
        return pickLauncherAlias(resolved.map { it.activityInfo.name })
            ?.let { ComponentName(context.packageName, it) }
    }

    /** Pure selection rule, unit-tested: prefer an enabled LauncherIcon alias. */
    internal fun pickLauncherAlias(activityNames: List<String>): String? =
        activityNames
            .filter { it.startsWith("com.locket.app.LauncherIcon") }
            .minByOrNull { it.removePrefix("com.locket.app.LauncherIcon").toIntOrNull() ?: Int.MAX_VALUE }
}
