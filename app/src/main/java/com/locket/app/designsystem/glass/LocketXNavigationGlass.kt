package com.locket.app.designsystem.glass
import androidx.compose.ui.draw.drawBehind
import com.locket.app.designsystem.theme.LocalReducedMotion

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
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.locket.app.designsystem.components.headerChromeRim
import kotlin.math.tanh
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
    cameraChrome: Boolean = false,
    tabBar: Boolean = false,
    liveBase: (() -> Color)? = null
): Modifier {
    val surface = clip(CircleShape).drawBehind {
        val color = liveBase?.invoke() ?: base ?: LocketXBlack
        val tint = when {
            strongAmbientTint -> momentChromeTint(color, LocketXBlack, alpha = 0.80f, lift = 0.055f)
            cameraChrome -> cameraChromeTint(color, lift = 0.12f, alpha = 0.80f)
            else -> ambientOverlayColor(color, LocketXBlack, lift = 0.055f).copy(alpha = 0.84f)
        }
        drawRect(tint)
    }
    if (strongAmbientTint) return surface
    if (tabBar) return surface.border(0.8.dp, headerChromeRim, CircleShape)
    return surface.border(0.75.dp, androidx.compose.ui.graphics.Brush.verticalGradient(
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
    liveBase: (() -> Color)? = null,
    item: @Composable (index: Int, selection: Float) -> Unit
) {
    val base = ambientBase ?: LocketXBlack
    val reduced = LocalReducedMotion.current
    val select by rememberUpdatedState(onSelected)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val committed by rememberUpdatedState(selectedIndex)
    var position by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var pressed by remember { mutableIntStateOf(-1) }
    var release by remember { mutableIntStateOf(0) }
    var velocity by remember { mutableFloatStateOf(0f) }
    val touching = pressed >= 0
    val lift = animateFloatAsState(if (touching && !reduced) 1.04f else 1f, tween(75), label = "tab lift")

    // Follow the finger directly. A new touch cancels any running settle.
    LaunchedEffect(selectedIndex, touching, release, reduced) {
        if (touching) return@LaunchedEffect
        val target = selectedIndex.toFloat()
        if (reduced) {
            position = target
            velocity = 0f
            return@LaunchedEffect
        }
        var launch = velocity.takeIf { it * (target - position) > 0f } ?: 0f
        velocity = 0f
        // Short free flight at medium inertia, then settle onto the chosen tab.
        if (abs(launch) > 0.85f && abs(target - position) > 0.26f) {
            val start = position
            val startTime = withFrameNanos { it }
            while (pressed < 0) {
                val elapsed = ((withFrameNanos { it } - startTime) / 1_000_000_000f).coerceAtMost(0.093f)
                if (pressed >= 0) return@LaunchedEffect
                val decay = kotlin.math.exp(-5f * elapsed)
                val travel = launch * (1f - decay) / 5f
                val limit = abs(target - start) - 0.26f
                position = start + travel.coerceIn(-limit, limit)
                if (elapsed >= 0.093f || abs(travel) >= limit) {
                    launch = (launch * decay).coerceIn(-8f, 8f)
                    break
                }
            }
        }
        if (position != target) {
            animate(position, target, initialVelocity = launch,
                animationSpec = spring(dampingRatio = 0.87f, stiffness = 680f, visibilityThreshold = 0.001f)) { value, _ ->
                if (pressed < 0) position = value.coerceIn(-0.11f, itemCount - 1f + 0.11f)
            }
        }
    }
    Box(
        modifier.height(54.dp).navigationSurface(base, strongAmbientTint, cameraChrome, tabBar = true, liveBase = liveBase)
            .selectableGroup()
            .pointerInput(itemCount, rtl) {
                val last = itemCount - 1
                val edge = inset.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    // Own pointer taps and drags together. The child selectable
                    // nodes still handle TalkBack and keyboard activation.
                    down.consume()
                    val width = size.width.toFloat()
                    val cell = ((width - 2 * edge) / itemCount).coerceAtLeast(1f)
                    fun at(x: Float) = ((if (rtl) width - x else x) - edge) / cell - 0.5f
                    val start = at(down.position.x)
                    val tab = start.roundToInt().coerceIn(0, last)
                    val caught = abs(position - committed) > 0.05f && abs(start - position) < 0.47f
                    val origin = if (abs(start - position) < 0.53f) position else start.coerceIn(0f, last.toFloat())
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    pressed = tab
                    var dragging = false
                    var lastMove = down.uptimeMillis
                    var previous = start
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            val point = change.position
                            val current = at(point.x)
                            val delta = current - start
                            tracker.addPosition(change.uptimeMillis, point)
                            if (abs(current - previous) > 0.012f) lastMove = change.uptimeMillis
                            previous = current
                            if (abs(delta) > 0.037f) dragging = true
                            val outside = maxOf(-point.y, point.y - size.height)
                            if (outside > 110.dp.toPx() || (!dragging && outside > viewConfiguration.touchSlop)) {
                                change.consume()
                                break
                            }
                            change.consume()
                            if (dragging) {
                                val raw = origin + delta
                                val bounded = raw.coerceIn(0f, last.toFloat())
                                position = bounded + 0.135f * tanh((raw - bounded) / 0.36f)
                                pressed = position.roundToInt().coerceIn(0, last)
                            }
                            if (!change.pressed) {
                                val speed = if (dragging && change.uptimeMillis - lastMove <= 48L)
                                    (tracker.calculateVelocity().x / cell * (if (rtl) -1f else 1f)).coerceIn(-14f, 14f)
                                else 0f
                                val tap = !caught && (!dragging || (abs(delta) < 0.14f && abs(speed) < 1.7f))
                                val target = when {
                                    tap -> tab
                                    !dragging -> position.roundToInt().coerceIn(0, last)
                                    else -> navigationLanding(origin, position, speed, last)
                                }
                                velocity = if (tap) 0f else speed
                                if (target != committed || tap) select(target)
                                break
                            }
                        }
                    } finally {
                        pressed = -1
                        release++
                    }
                }
            }
    ) {
        Box(Modifier.fillMaxSize().padding(inset)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(1f / itemCount)
                .graphicsLayer {
                    translationX = size.width * position * (if (rtl) -1f else 1f)
                    scaleX = lift.value
                    scaleY = lift.value
                }
                .clip(CircleShape).drawBehind {
                    val live = liveBase?.invoke() ?: base
                    drawRect(if (cameraChrome) cameraChromeTint(live, lift = 0.20f, alpha = 0.85f)
                        else lerp(live, Color.White, 0.18f).copy(alpha = 0.78f))
                })
        }
        Row(Modifier.fillMaxSize()) {
            repeat(itemCount) { index ->
                val selected = index == selectedIndex
                val iconScale = animateFloatAsState(if (pressed == index && !reduced) 0.91f else 1f,
                    tween(65), label = "nav press")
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
                    Box(Modifier.offset(x = inset * (1f - (2 * index + 1f) / itemCount))
                        .graphicsLayer { scaleX = iconScale.value; scaleY = iconScale.value }) {
                        item(index, (1f - abs(position - index)).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }
}
