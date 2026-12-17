package com.locket.app.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

internal fun Context.openAppPermissionSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
