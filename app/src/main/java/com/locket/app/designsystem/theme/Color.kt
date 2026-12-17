package com.locket.app.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.locket.app.core.model.Moment

// Static UI palette: Android 2.4.1 color audit, with chat alpha from 1.247.3.
// Dynamic moment/avatar palettes are intentionally independent.
val LocketXBlack = Color(0xFF060505)
val LocketXModalBg = Color(0xFF171717)
val LocketXSheetBg = Color(0xFF242424)
val LocketXSheetSurface = Color(0xFF2B2B2B)
val LocketXDarkGray = LocketXModalBg
val LocketXCardGray = LocketXSheetSurface
val LocketXPillBg = Color(0xEB201F1F)
val LocketXPillBorder = Color(0x33FFFFFF)
val LocketXYellow = Color(0xFFFFB703)
val LocketXYellowDark = Color(0xFFE5B400)
val LocketXOnYellow = Color(0xFF1A1200)
val LocketXGold = Color(0xFFFFB800)
val LocketXGoldLight = Color(0xFFFFF1CD)
val LocketXGoldHighlightStart = Color(0xFFFFE399)
val LocketXGoldHighlightEnd = Color(0xFFFFF6DD)
val LocketXGoldBanner = Color(0xFF352D1C)
val LocketXQrScan = Color(0xFFFFD60A)
val LocketXTextWhite = Color.White
val LocketXTextDim = Color(0xFF9E9E9E)
val LocketXPlaceholderText = Color(0xFF888888)
val LocketXRed = Color(0xFFFF4343)
internal val LocketXErrorSurface = Color(0xFF481A1A)
internal val LocketXErrorText = Color(0xFFFFDAD6)
val LocketXSearchBg = Color(0xFF191919)
internal val LocketXSearchFieldBg = Color(0xFF333333)
internal val LocketXDisabledBg = Color(0xFF242326)
internal val LocketXRecordingRed = Color(0xFFFF453A)
internal val LocketXStreakYellow = Color(0xFFFFC700)
internal const val LOCKET_STREAK_HEX = "#FFC700"
internal val LocketXMutedLabel = Color.White.copy(alpha = 0.50f)
val LocketXAvatarBg = Color(0xFF383737)
val LocketXChatReceived = Color(0xFF333333)
val LocketXChatSent = Color.White.copy(alpha = 0.90f)
val LocketXJournalDayBg = Color(0xFF252525)
val LocketXMomentGround = Color(0xFF707070)
val LocketXGlassHighlight = Color(0x40FFFFFF)
val LocketXGlassShadow = Color(0x0DFFFFFF)

/** Opaque tonal overlay using the already resolved Home/Moment background. */
internal fun ambientOverlayColor(base: Color?, fallback: Color, lift: Float = 0f): Color =
    base?.let { lerp(it.copy(alpha = 1f), Color.White, lift) } ?: fallback

/**
 * Moment surfaces lift the source hue, not just white. Blend back to the
 * previous neutral lift for near-gray images so monochrome moments stay neutral.
 * Work in sRGB channels and leave the existing glass alpha/optics unchanged.
 */
internal fun momentChromeTint(
    base: Color?, fallback: Color, alpha: Float = 0.82f,
    lift: Float = 0.10f, chromaticLift: Float = 0.12f
): Color {
    val color = base ?: return fallback
    val peak = maxOf(color.red, color.green, color.blue)
    val floor = minOf(color.red, color.green, color.blue)
    val chroma = peak - floor
    val saturation = if (peak > 0f) chroma / peak else 0f
    val weight = ((saturation - 0.10f) / 0.50f).coerceIn(0f, 1f)
    val neutral = ambientOverlayColor(color, Color.White, lift)
    if (weight == 0f || chroma <= 0f) return neutral.copy(alpha = alpha)
    val delta = chromaticLift * (1f - peak)
    fun channel(value: Float, neutralValue: Float): Float {
        val hue = (value - floor) / chroma
        val tinted = value + delta * (0.52f + 0.48f * hue)
        return (neutralValue + (tinted - neutralValue) * weight).coerceIn(0f, 1f)
    }
    return Color(
        red = channel(color.red, neutral.red),
        green = channel(color.green, neutral.green),
        blue = channel(color.blue, neutral.blue),
        alpha = alpha
    )
}

/** Camera chrome uses an sRGB lift to match the neutral reference without
 * discarding the selected camera theme. These tones are not Moment tints. */
internal fun cameraChromeTint(base: Color?, lift: Float, alpha: Float = 1f): Color {
    val color = base ?: LocketXBlack
    fun channel(value: Float) = value + (1f - value) * lift
    return Color(channel(color.red), channel(color.green), channel(color.blue), alpha)
}
