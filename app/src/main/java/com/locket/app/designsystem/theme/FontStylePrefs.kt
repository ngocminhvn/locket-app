package com.locket.app.designsystem.theme

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.core.content.res.ResourcesCompat
import com.locket.app.R

internal enum class FontStyle(val label: String, val description: String) {
    ANDROID("Android", "Roboto"),
    IOS("Gần iOS", "Sunghyun Sans"),
    INTER("Gần iOS", "Inter Variable"),
    NUNITO("Hiện tại", "Nunito")
}

internal object FontStylePrefs {
    private const val KEY = "font_style"
    fun prefs(context: Context) = context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun get(context: Context): FontStyle =
        FontStyle.entries.firstOrNull { it.name == prefs(context).getString(KEY, FontStyle.NUNITO.name) } ?: FontStyle.NUNITO
    fun set(context: Context, style: FontStyle) { prefs(context).edit().putString(KEY, style.name).apply() }

    fun widgetTypeface(context: Context, bold: Boolean = false): Typeface {
        return when (get(context)) {
            FontStyle.ANDROID -> Typeface.create(if (bold) "sans-serif" else "sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
            FontStyle.IOS -> ResourcesCompat.getFont(context, if (bold) R.font.sunghyun_bold else R.font.sunghyun_medium)
                ?: Typeface.DEFAULT
            FontStyle.NUNITO, FontStyle.INTER -> {
                val resource = if (get(context) == FontStyle.INTER) R.font.inter_variable else R.font.nunito_variable
                val base = ResourcesCompat.getFont(context, resource) ?: Typeface.DEFAULT
                if (Build.VERSION.SDK_INT >= 28) Typeface.create(base, if (bold) 700 else 500, false)
                else Typeface.create(base, if (bold) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }
}
