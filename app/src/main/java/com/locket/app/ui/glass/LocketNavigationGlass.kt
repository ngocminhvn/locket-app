package com.locket.app.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.locket.app.ui.theme.LocketBlack
import com.wexpa.liquidglass.GlassTabBarStyle
import com.wexpa.liquidglass.Glass
import com.wexpa.liquidglass.GlassInteraction
import com.wexpa.liquidglass.GlassStyle

// Keep the upstream selector geometry and gestures, but render a sharp,
 // tinted backdrop instead of frosted/refracting glass.
private fun GlassStyle.sharpTint() = copy(
    blurRadius = 0.dp, backdropBlur = 0.dp, backdropSigma = 0.dp,
    wideKernel = 0.dp, fineShare = 1f, rawBlur = 0.dp, rawShare = 0f,
    softDetail = 1f, refractionBand = 0.dp, refractionDepth = 0.dp,
    heldLens = 0f, heldMagnification = 0f, dispersion = 0f,
    mirror = 0f, rimMirror = 0f, capFold = 0f, edgeFold = 0f,
    foldAtCorners = 0f, legibility = 0f, adaptivity = 0f
)
private val navigationStyle = GlassTabBarStyle.Calm(true).let { style ->
    style.copy(
        height = 54.dp, contentPadding = 4.dp, pillInset = 4.dp,
        bar = style.bar.sharpTint(), pill = style.pill.sharpTint(),
        lens = style.lens.sharpTint(), deformItemsWithBar = false
    )
}

// Use exactly the central bar's optical material and directional lighting.
// Auxiliary actions get a restrained touch glow, without moving their bounds
// or acting as draggable tab selectors.
internal val LocketSideNavigationGlass = Glass(
    style = navigationStyle.bar,
    light = navigationStyle.light
).interactive(response = GlassInteraction.Calm.copy(
    pressScale = 1f, pressGrowth = 0.dp, gel = false, pull = false
))

/** TKB SV's upstream Liquid Glass pipeline, with Locket's background unchanged. */
@Composable
internal fun LocketNavigationGlassTheme(
    background: Color = LocketBlack,
    content: @Composable () -> Unit
) {
    // Match TKB's full-resolution recording and default optical settings.
    com.wexpa.liquidglass.LiquidGlassTheme(
        dark = true, background = background, content = content
    )
}

/** Same unmodified Calm optics, rim, selector and gestures as TKB SV.
 * Only the three geometry values retain Locket's existing navigation layout.
 * Item content and color remain owned by the caller.
 */
@Composable
internal fun LocketGlassTabBar(
    itemCount: Int,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    item: @Composable (index: Int, isSelected: Boolean) -> Unit
) {
    CompositionLocalProvider(LocalHapticFeedback provides SilentHapticFeedback) {
        com.wexpa.liquidglass.GlassTabBar(
            itemCount = itemCount,
            selectedIndex = selectedIndex,
            onSelected = onSelected,
            modifier = modifier,
            style = navigationStyle,
            item = item
        )
    }
}

private object SilentHapticFeedback : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}
