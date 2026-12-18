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
    val icons = intArrayOf(R.mipmap.ic_launcher, R.drawable.custom_icon_1, R.drawable.custom_icon_2, R.drawable.custom_icon_3, R.drawable.custom_icon_4, R.drawable.custom_icon_5, R.drawable.custom_icon_6, R.drawable.custom_icon_7, R.drawable.custom_icon_8, R.drawable.custom_icon_9, R.drawable.custom_icon_10, R.drawable.custom_icon_11, R.drawable.custom_icon_12, R.drawable.custom_icon_13, R.drawable.custom_icon_14, R.drawable.custom_icon_15, R.drawable.custom_icon_16, R.drawable.custom_icon_17, R.drawable.custom_icon_18, R.drawable.custom_icon_19, R.drawable.custom_icon_20, R.drawable.custom_icon_21, R.drawable.custom_icon_22, R.drawable.custom_icon_23, R.drawable.custom_icon_24, R.drawable.custom_icon_25, R.drawable.custom_icon_26, R.drawable.custom_icon_27, R.drawable.custom_icon_28, R.drawable.custom_icon_29, R.drawable.custom_icon_30, R.drawable.custom_icon_31, R.drawable.custom_icon_32, R.drawable.custom_icon_33, R.drawable.custom_icon_34, R.drawable.custom_icon_35, R.drawable.custom_icon_36, R.drawable.custom_icon_37, R.drawable.custom_icon_38, R.drawable.custom_icon_39, R.drawable.custom_icon_40, R.drawable.custom_icon_41, R.drawable.custom_icon_42, R.drawable.custom_icon_43, R.drawable.custom_icon_44, R.drawable.custom_icon_45, R.drawable.custom_icon_46, R.drawable.custom_icon_47, R.drawable.custom_icon_48, R.drawable.custom_icon_49, R.drawable.custom_icon_50, R.drawable.custom_icon_51, R.drawable.custom_icon_52, R.drawable.custom_icon_53, R.drawable.custom_icon_54, R.drawable.custom_icon_55, R.drawable.custom_icon_56, R.drawable.custom_icon_57, R.drawable.custom_icon_58, R.drawable.custom_icon_59, R.drawable.custom_icon_60, R.drawable.custom_icon_61, R.drawable.custom_icon_62, R.drawable.custom_icon_63, R.drawable.custom_icon_64, R.drawable.custom_icon_65, R.drawable.custom_icon_66, R.drawable.custom_icon_67, R.drawable.custom_icon_68, R.drawable.custom_icon_69, R.drawable.custom_icon_70, R.drawable.custom_icon_71, R.drawable.custom_icon_72, R.drawable.custom_icon_73, R.drawable.custom_icon_74, R.drawable.custom_icon_75, R.drawable.custom_icon_76, R.drawable.custom_icon_77)
    // Picker shows only the 22 approved Locket X Edition icons (default + 21 themes).
    // All 78 resources and LauncherIcon aliases stay in the manifest, so a user
    // still on an old icon keeps their launcher entry after updating.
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
        val actual = if (saved in enabled) saved else enabled.minOrNull() ?: saved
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
