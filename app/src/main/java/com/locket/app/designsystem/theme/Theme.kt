package com.locket.app.designsystem.theme

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = LocketXYellow,
    onPrimary = LocketXOnYellow,
    primaryContainer = LocketXGoldBanner,
    onPrimaryContainer = LocketXGoldLight,
    inversePrimary = LocketXOnYellow,
    secondary = LocketXYellow,
    onSecondary = LocketXOnYellow,
    secondaryContainer = LocketXSheetSurface,
    onSecondaryContainer = LocketXTextWhite,
    tertiary = LocketXGoldLight,
    onTertiary = LocketXOnYellow,
    tertiaryContainer = LocketXGoldBanner,
    onTertiaryContainer = LocketXGoldLight,
    background = LocketXBlack,
    onBackground = LocketXTextWhite,
    surface = LocketXDarkGray,
    onSurface = LocketXTextWhite,
    surfaceVariant = LocketXCardGray,
    error = LocketXRed,
    onError = Color.Black,
    errorContainer = LocketXErrorSurface,
    onErrorContainer = LocketXErrorText,
    onSurfaceVariant = LocketXTextDim,
    surfaceTint = LocketXYellow,
    surfaceDim = LocketXBlack,
    surfaceBright = LocketXAvatarBg,
    surfaceContainerLowest = LocketXBlack,
    surfaceContainerLow = LocketXModalBg,
    surfaceContainer = LocketXSheetBg,
    surfaceContainerHigh = LocketXSheetSurface,
    surfaceContainerHighest = LocketXAvatarBg,
    inverseSurface = LocketXTextWhite,
    inverseOnSurface = LocketXBlack,
    outline = LocketXPlaceholderText,
    outlineVariant = LocketXAvatarBg,
    scrim = Color.Black,
    primaryFixed = LocketXGoldLight,
    primaryFixedDim = LocketXYellow,
    onPrimaryFixed = LocketXOnYellow,
    onPrimaryFixedVariant = LocketXGoldBanner,
    secondaryFixed = LocketXTextWhite,
    secondaryFixedDim = LocketXTextDim,
    onSecondaryFixed = LocketXBlack,
    onSecondaryFixedVariant = LocketXSheetSurface,
    tertiaryFixed = LocketXGoldHighlightEnd,
    tertiaryFixedDim = LocketXGoldHighlightStart,
    onTertiaryFixed = LocketXOnYellow,
    onTertiaryFixedVariant = LocketXGoldBanner
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocketXTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        // Remove only the legacy app-private emoji assets, never system fonts.
        withContext(Dispatchers.IO) {
            val folder = File(context.filesDir, "emoji")
            listOf("ios26_4.ttf", "ios26_4.ttf.tmp", "unicode17.txt", "unicode17.txt.tmp").forEach { File(folder, it).delete() }
            if (folder.list()?.isEmpty() == true) folder.delete()
        }
    }
    var fontStyle by remember(context) { mutableStateOf(FontStylePrefs.get(context)) }
    DisposableEffect(context) {
        val prefs = FontStylePrefs.prefs(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            fontStyle = FontStylePrefs.get(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var reduced by remember { mutableStateOf(!android.animation.ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = android.provider.Settings.Global.getFloat(resolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(android.provider.Settings.Global.getUriFor(
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    val typography = remember(fontStyle) { locketXTypography(fontFamilyFor(fontStyle)) }
    CompositionLocalProvider(LocalReducedMotion provides reduced, LocalOverscrollFactory provides null, LocalLocketXFontStyle provides fontStyle) {
        MaterialExpressiveTheme(
            colorScheme = DarkColorScheme,
            typography = typography,
            shapes = LocketXShapes,
            content = content
        )
    }
}

internal val LocalReducedMotion = androidx.compose.runtime.staticCompositionLocalOf { false }
