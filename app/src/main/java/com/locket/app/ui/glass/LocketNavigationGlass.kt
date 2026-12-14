package com.locket.app.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.locket.app.ui.theme.LocketBlack
import com.locket.app.ui.theme.momentChromeTint
import com.wexpa.liquidglass.GlassTabBarStyle
import com.wexpa.liquidglass.Glass
import com.wexpa.liquidglass.GlassInteraction

// One optical preset for the entire bottom navigation group.
private val navigationStyle = GlassTabBarStyle.Calm(true).copy(
    height = 54.dp, contentPadding = 4.dp, pillInset = 4.dp
)

// Use exactly the central bar's optical material and directional lighting.
// Auxiliary actions get a restrained touch glow, without moving their bounds
// or acting as draggable tab selectors.
private fun ambientNavigationStyle(base: Color?, strongAmbientTint: Boolean): GlassTabBarStyle =
    if (base == null) navigationStyle else navigationStyle.copy(
        bar = navigationStyle.bar.copy(tint = if (strongAmbientTint) {
            momentChromeTint(base, navigationStyle.bar.tint, alpha = 0.72f)
        } else base.copy(alpha = navigationStyle.bar.tint.alpha))
    )

@Composable
internal fun rememberLocketSideNavigationGlass(base: Color?, strongAmbientTint: Boolean = false): Glass = remember(base, strongAmbientTint) {
    val style = ambientNavigationStyle(base, strongAmbientTint)
    Glass(style = style.bar, light = style.light).interactive(response = GlassInteraction.Calm.copy(
        pressScale = 1f, pressGrowth = 0.dp, gel = false, pull = false
    ))
}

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
    ambientBase: Color? = null,
    strongAmbientTint: Boolean = false,
    item: @Composable (index: Int, isSelected: Boolean) -> Unit
) {
    val style = remember(ambientBase, strongAmbientTint) { ambientNavigationStyle(ambientBase, strongAmbientTint) }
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
