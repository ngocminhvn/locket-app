package com.locket.app.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Small, honest haptics like original 2.2.3's LocketHaptics: a light tick
 * on capture, send and reaction only. Respects the system touch-feedback
 * setting and never vibrates when the user turned haptics off.
 */
internal object LocketHaptics {
    fun tick(view: View) {
        if (!enabled(view.context)) return
        val performed = view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.VIRTUAL_KEY
        )
        if (!performed) vibrate(view.context, 12L)
    }

    fun capture(view: View) {
        if (!enabled(view.context)) return
        val performed = view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (!performed) vibrate(view.context, 18L)
    }

    private fun enabled(context: Context): Boolean = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
        ) != 0
    }.getOrDefault(true)

    private fun vibrate(context: Context, millis: Long) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                    ?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(
                VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        }
    }
}
