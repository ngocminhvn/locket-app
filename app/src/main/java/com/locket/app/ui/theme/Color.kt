package com.locket.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

// Static UI palette: Android 2.4.1 color audit, with chat alpha from 1.247.3.
// Dynamic moment/avatar palettes are intentionally independent.
val LocketBlack = Color(0xFF060505)
val LocketModalBg = Color(0xFF171717)
val LocketSheetBg = Color(0xFF242424)
val LocketSheetSurface = Color(0xFF2B2B2B)
val LocketDarkGray = LocketModalBg
val LocketCardGray = LocketSheetSurface
val LocketPillBg = Color(0xEB201F1F)
val LocketPillBorder = Color(0x33FFFFFF)
val LocketYellow = Color(0xFFFFB703)
val LocketYellowDark = Color(0xFFE5B400)
val LocketOnYellow = Color(0xFF1A1200)
val LocketGold = Color(0xFFFFB800)
val LocketGoldLight = Color(0xFFFFF1CD)
val LocketGoldHighlightStart = Color(0xFFFFE399)
val LocketGoldHighlightEnd = Color(0xFFFFF6DD)
val LocketGoldBanner = Color(0xFF352D1C)
val LocketQrScan = Color(0xFFFFD60A)
val LocketTextWhite = Color.White
val LocketTextDim = Color(0xFF9E9E9E)
val LocketPlaceholderText = Color(0xFF888888)
val LocketRed = Color(0xFFFF4343)
internal val LocketErrorSurface = Color(0xFF481A1A)
internal val LocketErrorText = Color(0xFFFFDAD6)
val LocketSearchBg = Color(0xFF191919)
internal val LocketSearchFieldBg = Color(0xFF333333)
internal val LocketDisabledBg = Color(0xFF242326)
internal val LocketRecordingRed = Color(0xFFFF453A)
internal val LocketStreakYellow = Color(0xFFFFC700)
internal const val LOCKET_STREAK_HEX = "#FFC700"
internal val LocketMutedLabel = Color.White.copy(alpha = 0.50f)
val LocketAvatarBg = Color(0xFF383737)
val LocketChatReceived = Color(0xFF333333)
val LocketChatSent = Color.White.copy(alpha = 0.90f)
val LocketJournalDayBg = Color(0xFF252525)
val LocketMomentGround = Color(0xFF707070)
val LocketGlassHighlight = Color(0x40FFFFFF)
val LocketGlassShadow = Color(0x0DFFFFFF)

/** Opaque tonal overlay using the already resolved Home/Moment background. */
internal fun ambientOverlayColor(base: Color?, fallback: Color, lift: Float = 0f): Color =
    base?.let { lerp(it.copy(alpha = 1f), Color.White, lift) } ?: fallback

/** Tinted, translucent moment chrome. Reuse the dark ambient palette; no extra sampling. */
internal fun momentChromeTint(base: Color?, fallback: Color, alpha: Float = 0.82f, lift: Float = 0.10f): Color =
    base?.let { ambientOverlayColor(it, Color.White, lift).copy(alpha = alpha) } ?: fallback
