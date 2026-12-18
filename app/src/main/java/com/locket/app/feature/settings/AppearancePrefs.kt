package com.locket.app.feature.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.locket.app.R
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.integration.widget.WidgetFrameRenderer

internal object AppearancePrefs {
    val icons = intArrayOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.drawable.custom_icon_7, R.drawable.custom_icon_8, R.drawable.custom_icon_9, R.drawable.custom_icon_10, R.drawable.custom_icon_11, R.drawable.custom_icon_12, R.drawable.custom_icon_13, R.mipmap.ic_launcher, R.drawable.custom_icon_15, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.drawable.custom_icon_18, R.drawable.custom_icon_19, R.drawable.custom_icon_20, R.mipmap.ic_launcher, R.drawable.custom_icon_22, R.drawable.custom_icon_23, R.drawable.custom_icon_24, R.drawable.custom_icon_25, R.drawable.custom_icon_26, R.mipmap.ic_launcher, R.drawable.custom_icon_28, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.drawable.custom_icon_31, R.drawable.custom_icon_32, R.drawable.custom_icon_33, R.drawable.custom_icon_34, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher, R.mipmap.ic_launcher)
    // Only the 22 approved Locket X Edition icons exist (default + 21 themes);
    // the 56 old artworks are removed. Their LauncherIcon aliases stay in the
    // manifest pointing at the default icon, so a user still on an old icon
    // keeps a launcher entry after updating and is migrated to the default.
    val approvedIcons = intArrayOf(0, 34, 8, 9, 7, 11, 18, 25, 31, 20, 24, 19, 22, 28, 33, 23, 32, 15, 10, 26, 13, 12)
    val frames = WidgetFrameRenderer.names
    val themes = listOf("Mặc định", "Vàng", "Hồng", "Xanh dương", "Tím", "Xanh lá")
    private fun prefs(c: Context) = c.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun icon(c: Context) = prefs(c).getInt("icon", 0).coerceIn(0, icons.lastIndex)
    fun frame(c: Context) = prefs(c).getInt("frame", 0).coerceIn(0, frames.lastIndex)
    fun cameraTheme(c: Context) = prefs(c).getInt("camera", 0).coerceIn(0, themes.lastIndex)
    fun setFrame(c: Context, v: Int) { prefs(c).edit().putInt("frame", v).apply(); LocketXWidgetUpdater.updateAll(c) }
    fun setCameraTheme(c: Context, v: Int) { prefs(c).edit().putInt("camera", v).apply() }
    fun cameraColors(index: Int): List<Color> = when(index) {
        1 -> listOf(Color(0xFF080704), Color(0xFF241A00))
        2 -> listOf(Color(0xFF520B2B), Color(0xFF6B2115))
        3 -> listOf(Color(0xFF051327), Color(0xFF104165))
        4 -> listOf(Color(0xFF1B0D2C), Color(0xFF42165F))
        5 -> listOf(Color(0xFF061F17), Color(0xFF0D432E))
        else -> listOf(LocketXBlack, LocketXBlack)
    }
    fun cameraBrush(index: Int): Brush = Brush.verticalGradient(cameraColors(index))
    // Manifest component names use the namespace, not an overridden applicationId.
    private const val launcherPrefix = "com.locket.app.LauncherIcon"

    private fun component(c: Context, index: Int) =
        ComponentName(c.packageName, launcherPrefix + index)

    @Suppress("DEPRECATION")
    private fun enabledLauncherIcons(c: Context): Set<Int> =
        c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(c.packageName),
            0
        ).mapNotNull { resolved ->
            val name = resolved.activityInfo.name
            if (!name.startsWith(launcherPrefix)) null
            else name.removePrefix(launcherPrefix).toIntOrNull()?.takeIf { it in icons.indices }
        }.toSet()

    // Called only from foreground entry points, off the UI thread.
    // Recover a missing launcher target or clean up duplicate enabled aliases.
    @Synchronized
    fun launcherIcon(c: Context): Int {
        val saved = icon(c)
        val enabled = enabledLauncherIcons(c)
        // A removed old icon migrates to the default instead of losing the launcher.
        val actual = when {
            saved !in approvedIcons -> 0
            saved in enabled -> saved
            else -> enabled.minOrNull()?.takeIf { it in approvedIcons } ?: saved
        }
        applyIcon(c, actual, enabled)
        return actual
    }

    @Synchronized
    fun setIcon(c: Context, index: Int) {
        require(index in icons.indices)
        applyIcon(c, index, enabledLauncherIcons(c))
    }

    private fun applyIcon(c: Context, index: Int, enabled: Set<Int>) {
        val pm = c.packageManager
        val enableTarget = index !in enabled
        val disableOthers = enabled.filter { it != index }
        val flags = PackageManager.DONT_KILL_APP

        if (enableTarget || disableOthers.isNotEmpty()) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val changes = buildList {
                    if (enableTarget) add(PackageManager.ComponentEnabledSetting(
                        component(c, index), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags
                    ))
                    disableOthers.forEach { other ->
                        add(PackageManager.ComponentEnabledSetting(
                            component(c, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags
                        ))
                    }
                }
                pm.setComponentEnabledSettings(changes)
            } else {
                // Older Android: enable first, so a launcher target always exists.
                if (enableTarget) pm.setComponentEnabledSetting(
                    component(c, index), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, flags
                )
                disableOthers.forEach { other ->
                    pm.setComponentEnabledSetting(
                        component(c, other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, flags
                    )
                }
            }
        }
        if (icon(c) != index) prefs(c).edit().putInt("icon", index).apply()
    }
}
