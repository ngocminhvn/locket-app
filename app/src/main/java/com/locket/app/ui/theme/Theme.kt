package com.locket.app.ui.theme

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
    primary = LocketYellow,
    onPrimary = LocketOnYellow,
    primaryContainer = LocketGoldBanner,
    onPrimaryContainer = LocketGoldLight,
    inversePrimary = LocketOnYellow,
    secondary = LocketYellow,
    onSecondary = LocketOnYellow,
    secondaryContainer = LocketSheetSurface,
    onSecondaryContainer = LocketTextWhite,
    tertiary = LocketGoldLight,
    onTertiary = LocketOnYellow,
    tertiaryContainer = LocketGoldBanner,
    onTertiaryContainer = LocketGoldLight,
    background = LocketBlack,
    onBackground = LocketTextWhite,
    surface = LocketDarkGray,
    onSurface = LocketTextWhite,
    surfaceVariant = LocketCardGray,
    error = LocketRed,
    onError = Color.Black,
    errorContainer = LocketErrorSurface,
    onErrorContainer = LocketErrorText,
    onSurfaceVariant = LocketTextDim,
    surfaceTint = LocketYellow,
    surfaceDim = LocketBlack,
    surfaceBright = LocketAvatarBg,
    surfaceContainerLowest = LocketBlack,
    surfaceContainerLow = LocketModalBg,
    surfaceContainer = LocketSheetBg,
    surfaceContainerHigh = LocketSheetSurface,
    surfaceContainerHighest = LocketAvatarBg,
    inverseSurface = LocketTextWhite,
    inverseOnSurface = LocketBlack,
    outline = LocketPlaceholderText,
    outlineVariant = LocketAvatarBg,
    scrim = Color.Black,
    primaryFixed = LocketGoldLight,
    primaryFixedDim = LocketYellow,
    onPrimaryFixed = LocketOnYellow,
    onPrimaryFixedVariant = LocketGoldBanner,
    secondaryFixed = LocketTextWhite,
    secondaryFixedDim = LocketTextDim,
    onSecondaryFixed = LocketBlack,
    onSecondaryFixedVariant = LocketSheetSurface,
    tertiaryFixed = LocketGoldHighlightEnd,
    tertiaryFixedDim = LocketGoldHighlightStart,
    onTertiaryFixed = LocketOnYellow,
    onTertiaryFixedVariant = LocketGoldBanner
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocketTheme(content: @Composable () -> Unit) {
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
    val typography = remember(fontStyle) { locketTypography(fontFamilyFor(fontStyle)) }
    CompositionLocalProvider(LocalOverscrollFactory provides null, LocalLocketFontStyle provides fontStyle) {
        MaterialExpressiveTheme(
            colorScheme = DarkColorScheme,
            typography = typography,
            shapes = LocketShapes,
            content = content
        )
    }
}
