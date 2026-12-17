package com.locket.app.integration.push

import android.content.Context
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.locket.app.R
import com.locket.app.feature.settings.AppearancePrefs

/**
 * Presentation only: no changes to notification delivery, channels or scheduling.
 * Android/OEM SystemUI may override the tint or display the application icon instead.
 */
internal object NotificationAppearance {
    // Cache just the accent of the currently selected icon, not its bitmap.
    @Volatile private var cachedAccent: Pair<Int, Int>? = null

    fun apply(context: Context, builder: NotificationCompat.Builder): NotificationCompat.Builder =
        builder.setSmallIcon(R.drawable.ic_notification_heart).setColor(accent(context))

    private fun accent(context: Context): Int {
        val fallback = ContextCompat.getColor(context, R.color.locketx_yellow)
        val index = AppearancePrefs.icon(context)
        if (index == 0) return fallback
        val resource = AppearancePrefs.icons[index]
        cachedAccent?.takeIf { it.first == resource }?.let { return it.second }

        // Sample the central artwork, away from transparent rounded corners.
        // Only run on demand when a different icon is selected.
        val color = runCatching {
            val bitmap = ContextCompat.getDrawable(context, resource)?.toBitmap(24, 24)
                ?: return@runCatching fallback
            var red = 0
            var green = 0
            var blue = 0
            var count = 0
            for (y in 9..14) for (x in 9..14) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) < 128) continue
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
                count++
            }
            if (count == 0) fallback else Color.rgb(red / count, green / count, blue / count)
        }.getOrDefault(fallback)
        cachedAccent = resource to color
        return color
    }
}
