package com.locket.app.designsystem.theme

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.locket.app.R

// Nunito is bundled locally (SIL OFL 1.1); minSdk 26 supports variable fonts.
@OptIn(ExperimentalTextApi::class)
private val NunitoFamily = FontFamily(
    (200..900 step 100).map { weight ->
        Font(
            resId = R.font.nunito_variable,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight))
        )
    }
)

@OptIn(ExperimentalTextApi::class)
private val InterFamily = FontFamily(
    (100..900 step 100).map { weight ->
        Font(R.font.inter_variable, weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
    }
)

private val SunghyunFamily = FontFamily(
    Font(R.font.sunghyun_regular, FontWeight.Normal),
    Font(R.font.sunghyun_medium, FontWeight.Medium),
    Font(R.font.sunghyun_semibold, FontWeight.SemiBold),
    Font(R.font.sunghyun_bold, FontWeight.Bold)
)

internal fun fontFamilyFor(style: FontStyle): FontFamily = when (style) {
    FontStyle.ANDROID -> FontFamily.SansSerif
    FontStyle.IOS -> SunghyunFamily
    FontStyle.INTER -> InterFamily
    FontStyle.NUNITO -> NunitoFamily
}

internal val LocalLocketXFontStyle = staticCompositionLocalOf { FontStyle.NUNITO }
internal val LocketXFontFamily: FontFamily
    @Composable get() = fontFamilyFor(LocalLocketXFontStyle.current)

// Keep each Material role's existing size and leading ratio. Relative leading
// also follows fontSize overrides instead of retaining the parent role's sp height.
internal fun TextStyle.withLocketXSpacing(): TextStyle = copy(
    letterSpacing = 0.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None
    )
)

// Sunghyun Sans is the layout reference. Nominal UI sizes and leading ratios
// are shared by all four families; do not globally shrink or stretch glyphs.
@Composable
internal fun locketXTextStyle(size: TextUnit, line: TextUnit, weight: FontWeight): TextStyle =
    TextStyle(
        fontFamily = LocketXFontFamily,
        fontSize = size,
        lineHeight = (line.value / size.value).em,
        fontWeight = weight
    ).withLocketXSpacing()

// Fit only compact UI labels, not user content. Keep the reference size when
// it fits and preserve the user's selected family and system font scaling.
@Composable
internal fun compactLabelSize(size: TextUnit): TextAutoSize = remember(size) {
    TextAutoSize.StepBased(
        minFontSize = ((size.value * 0.85f * 4).toInt() / 4f).sp,
        maxFontSize = size,
        stepSize = 0.25.sp
    )
}

private fun TextStyle.forLocketX(family: FontFamily, weight: FontWeight): TextStyle =
    copy(
        fontFamily = family,
        fontWeight = weight,
        lineHeight = (lineHeight.value / fontSize.value).em
    ).withLocketXSpacing()

private val DefaultTypography = Typography()

internal fun locketXTypography(family: FontFamily) = DefaultTypography.run {
    copy(
        displayLarge = displayLarge.forLocketX(family, FontWeight.Bold),
        displayMedium = displayMedium.forLocketX(family, FontWeight.Bold),
        displaySmall = displaySmall.forLocketX(family, FontWeight.Bold),
        headlineLarge = headlineLarge.forLocketX(family, FontWeight.Bold),
        headlineMedium = headlineMedium.forLocketX(family, FontWeight.Bold),
        headlineSmall = headlineSmall.forLocketX(family, FontWeight.Bold),
        titleLarge = titleLarge.forLocketX(family, FontWeight.Bold),
        titleMedium = titleMedium.forLocketX(family, FontWeight.SemiBold),
        titleSmall = titleSmall.forLocketX(family, FontWeight.SemiBold),
        bodyLarge = bodyLarge.forLocketX(family, FontWeight.Medium),
        bodyMedium = bodyMedium.forLocketX(family, FontWeight.Medium),
        bodySmall = bodySmall.forLocketX(family, FontWeight.Medium),
        labelLarge = labelLarge.forLocketX(family, FontWeight.SemiBold),
        labelMedium = labelMedium.forLocketX(family, FontWeight.SemiBold),
        labelSmall = labelSmall.forLocketX(family, FontWeight.SemiBold)
    )
}
