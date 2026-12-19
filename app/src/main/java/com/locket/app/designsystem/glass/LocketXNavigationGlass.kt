package com.locket.app.designsystem.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.cameraChromeTint
import com.locket.app.designsystem.theme.momentChromeTint
import kotlin.math.abs
import kotlin.math.roundToInt

private val inset = 4.dp

internal fun Modifier.navigationSurface(
    base: Color?,
    strongAmbientTint: Boolean,
    cameraChrome: Boolean = false
): Modifier {
    val color = base ?: LocketXBlack
    val tint = when {
        strongAmbientTint -> momentChromeTint(color, LocketXBlack, alpha = 0.80f, lift = 0.055f)
        cameraChrome -> cameraChromeTint(color, lift = 0.12f, alpha = 0.80f)
        else -> ambientOverlayColor(color, LocketXBlack, lift = 0.055f).copy(alpha = 0.84f)
    }
    val surface = clip(CircleShape).background(tint)
    if (strongAmbientTint) return surface
    return surface.border(0.75.dp, Brush.verticalGradient(
        listOf(Color(0x26FFFFFF), Color(0x08FFFFFF), Color(0x14FFFFFF))
    ), CircleShape)
}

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
    val base = ambientBase ?: LocketXBlack
    val pill = if (cameraChrome) cameraChromeTint(base, lift = 0.20f, alpha = 0.85f)
        else lerp(base, Color.White, 0.18f).copy(alpha = 0.78f)
    val select by rememberUpdatedState(onSelected)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var held by remember { mutableStateOf<Float?>(null) }
    val position = animateFloatAsState(
        held ?: selectedIndex.toFloat(), tween(if (held == null) 180 else 60),
        label = "navigation selector"
    )
    Box(
        modifier.height(54.dp).navigationSurface(base, strongAmbientTint, cameraChrome)
            .selectableGroup()
            .pointerInput(itemCount, rtl) {
                // Leave taps (including Home reselect) to selectable. Claim only
                // horizontal drags before a child can commit its original tab.
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    val width = size.width.coerceAtLeast(1)
                    val cell = width.toFloat() / itemCount
                    fun indexAt(x: Float): Float {
                        val relative = if (rtl) width - x else x
                        return (relative / cell - 0.5f).coerceIn(0f, itemCount - 1f)
                    }
                    val slop = viewConfiguration.touchSlop
                    held = indexAt(down.position.x).roundToInt().toFloat()
                    var dragging = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            val point = change.position
                            val delta = point - down.position
                            if (point.y < -slop || point.y > size.height + slop) break
                            if (!dragging && abs(delta.x) > slop && abs(delta.x) > abs(delta.y)) {
                                dragging = true
                            }
                            if (dragging) {
                                change.consume()
                                held = indexAt(point.x)
                            }
                            if (!change.pressed) {
                                if (dragging && point.x in 0f..size.width.toFloat() &&
                                    point.y in 0f..size.height.toFloat()) {
                                    select(indexAt(point.x).roundToInt())
                                }
                                break
                            }
                        }
                    } finally {
                        held = null
                    }
                }
            }
    ) {
        Box(Modifier.fillMaxSize().padding(inset)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(1f / itemCount)
                .graphicsLayer {
                    translationX = size.width * position.value * (if (rtl) -1f else 1f)
                }
                .background(pill, CircleShape)
                .border(0.75.dp, Color.White.copy(alpha = if (held != null) 0.24f else 0.11f), CircleShape))
        }
        Row(Modifier.fillMaxSize()) {
            repeat(itemCount) { index ->
                val selected = index == selectedIndex
                Box(
                    Modifier.weight(1f).fillMaxHeight().selectable(
                        selected = selected,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { select(index) }
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    // Align content with the inset selector while keeping the edges tappable.
                    Box(Modifier.offset(x = inset * (1f - (2 * index + 1f) / itemCount))) {
                        item(index, selected)
                    }
                }
            }
        }
    }
}
