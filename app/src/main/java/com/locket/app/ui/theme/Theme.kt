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
    secondary = LocketYellow,
    onSecondary = LocketOnYellow,
    background = LocketBlack,
    onBackground = LocketTextWhite,
    surface = LocketDarkGray,
    onSurface = LocketTextWhite,
    surfaceVariant = LocketCardGray,
    surfaceContainerLowest = LocketBlack,
    surfaceContainerLow = LocketSearchBg,
    surfaceContainer = LocketModalBg,
    surfaceContainerHigh = LocketSheetBg,
    surfaceContainerHighest = LocketSheetSurface,
    outline = LocketPillBorder,
    outlineVariant = LocketGlassShadow,
    error = LocketRed,
    onError = Color.Black,
    onSurfaceVariant = LocketTextDim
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
            shapes = LocketShapes,
            typography = typography,
            content = content
        )
    }
}
