package com.locket.app.designsystem.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.wexpa.liquidglass.GlassTabBarStyle
import com.wexpa.liquidglass.Glass
import com.wexpa.liquidglass.GlassInteraction
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.cameraChromeTint
import com.locket.app.designsystem.theme.momentChromeTint

// One optical preset for the entire bottom navigation group.
private val navigationStyle = GlassTabBarStyle.Calm(true).copy(
    height = 54.dp, contentPadding = 4.dp, pillInset = 4.dp
)

// Use exactly the central bar's optical material and directional lighting.
// Auxiliary actions get a restrained touch glow, without moving their bounds
// or acting as draggable tab selectors.
private fun ambientNavigationStyle(base: Color?, strongAmbientTint: Boolean, cameraChrome: Boolean = false): GlassTabBarStyle {
    val resolvedBase = base ?: LocketXBlack
    val bar = navigationStyle.bar
    val pill = navigationStyle.pill
    val restingBar = bar.copy(
        tint = if (cameraChrome) cameraChromeTint(resolvedBase, lift = 0.12f, alpha = 0.80f)
            else ambientOverlayColor(resolvedBase, bar.tint, lift = 0.055f).copy(alpha = bar.tint.alpha),
        tintLift = bar.tintLift * 0.30f,
        specular = bar.specular * 0.30f,
        edgeLight = bar.edgeLight * 0.30f,
        fresnel = bar.fresnel * 0.30f,
        bevel = bar.bevel * 0.35f,
        capFold = bar.capFold * 0.30f
    )
    val restingPill = pill.copy(
        tint = if (cameraChrome) cameraChromeTint(resolvedBase, lift = 0.20f, alpha = 0.85f)
            else lerp(pill.tint, resolvedBase.copy(alpha = pill.tint.alpha), 0.40f),
        tintLift = 0f
    )
    // Moment already has its own ambient lift. Preserve the existing flat
    // resting material there; keep Calm geometry, lighting and held-lens gestures.
    return navigationStyle.copy(
        bar = if (strongAmbientTint) restingBar.copy(
            tint = momentChromeTint(resolvedBase, bar.tint, alpha = 0.80f, lift = 0.055f),
            tintLift = 0f,
            specular = 0f,
            edgeLight = 0f,
            fresnel = 0f,
            bevel = 0.dp,
            capFold = 0f,
            contactShadow = 0f,
            innerShadow = 0f
        ) else restingBar,
        pill = restingPill
    )
}

@Composable
internal fun rememberLocketXSideNavigationGlass(base: Color?, strongAmbientTint: Boolean = false): Glass = remember(base, strongAmbientTint) {
    val style = ambientNavigationStyle(base, strongAmbientTint)
    Glass(style = style.bar, light = style.light).interactive(response = GlassInteraction.Calm.copy(
        pressScale = 1f, pressGrowth = 0.dp, gel = false, pull = false
    ))
}

/** TKB SV's upstream Liquid Glass pipeline, with LocketX's background unchanged. */
@Composable
internal fun LocketXNavigationGlassTheme(
    background: Color = LocketXBlack,
    content: @Composable () -> Unit
) {
    // Match TKB's full-resolution recording and default optical settings.
    com.wexpa.liquidglass.LiquidGlassTheme(
        dark = true, background = background, content = content
    )
}

/** Calm geometry, refraction, selector and gestures with a toned moment surface.
 * Item content and color remain owned by the caller.
 */
@Composable
internal fun LocketXGlassTabBar(
    itemCount: Int,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    ambientBase: Color? = null,
    strongAmbientTint: Boolean = false,
    cameraChrome: Boolean = false,
    item: @Composable (index: Int, isSelected: Boolean) -> Unit
) {
    val style = remember(ambientBase, strongAmbientTint, cameraChrome) {
        ambientNavigationStyle(ambientBase, strongAmbientTint, cameraChrome)
    }
    CompositionLocalProvider(LocalHapticFeedback provides SilentHapticFeedback) {
        com.wexpa.liquidglass.GlassTabBar(
            itemCount = itemCount,
            selectedIndex = selectedIndex,
            onSelected = onSelected,
            modifier = modifier,
            style = style,
            item = item
        )
    }
}

private object SilentHapticFeedback : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}
