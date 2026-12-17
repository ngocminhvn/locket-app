package com.locket.app.feature.upload

import android.content.Context

internal object VideoUploadSettings {
    private const val KEY = "experimental_video_upload"
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("video_upload_settings", Context.MODE_PRIVATE)
    fun enabled(context: Context) = prefs(context).getBoolean(KEY, false)
    fun set(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY, enabled).apply() }
}
