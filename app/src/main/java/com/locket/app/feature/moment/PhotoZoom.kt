package com.locket.app.feature.moment

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Zoom moment y như gốc 2.4.1 (audit 18/12/2026, class ci7/we6/qg7/lg2):
 * Modifier.transformable + rememberTransformableState, scale clamp 1..max,
 * rotation cộng dồn không giới hạn, pan bỏ qua hoàn toàn, tâm zoom là tâm
 * thẻ. Scale/rotation hiển thị đi qua animateFloatAsState spring() mặc định
 * (damping 1.0, stiffness 400) cả lúc pinch lẫn lúc thả: ngón đổi target,
 * ảnh đuổi theo bằng spring. Thả tay target về 1/0, không giữ trạng thái,
 * không double-tap, không backdrop. canPan = scale > 1 để chặn pager.
 */
@Composable
internal fun PhotoZoomHost(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier) { content() }
}

/** Optional single-finger playback gestures; the two-finger zoom always wins. */
internal interface VideoGestureControls {
    fun togglePlayback()
    fun beginFastForward(): Boolean
    fun endFastForward()
}

internal class PhotoZoomState(
    private val onActive: (Boolean) -> Unit
) {
    var active by mutableStateOf(false)
        private set
    internal var targetScale by mutableFloatStateOf(1f)
        private set
    internal var targetRotation by mutableFloatStateOf(0f)
        private set
    internal var transforming by mutableStateOf(false)
        private set

    internal fun onTransformation(zoomChange: Float, rotationChange: Float, maxScale: Float) {
        if (zoomChange.isFinite() && zoomChange > 0f) {
            targetScale = (targetScale * zoomChange).coerceIn(1f, maxScale)
        }
        if (rotationChange.isFinite()) targetRotation += rotationChange
    }

    internal fun setTransforming(value: Boolean) {
        transforming = value
        if (!value) release()
        updateActive()
    }

    /** Thả tay (hoặc Back/tap khi đang zoom): target về 1/0, spring tự chạy về. */
    fun release() {
        targetScale = 1f
        targetRotation = 0f
        updateActive()
    }

    fun reset() {
        transforming = false
        release()
        if (active) {
            active = false
            onActive(false)
        }
    }

    internal fun onAnimatedValue(scale: Float, rotation: Float) {
        val zooming = transforming || abs(scale - 1f) > 0.001f || abs(rotation) > 0.01f
        if (zooming != active) {
            active = zooming
            onActive(zooming)
        }
    }

    private fun updateActive() {
        if (transforming && !active) {
            active = true
            onActive(true)
        }
    }
}

@Composable
internal fun rememberPhotoZoom(key: Any?, enabled: Boolean = true, onActive: (Boolean) -> Unit = {}): PhotoZoomState {
    val latestCallback by rememberUpdatedState(onActive)
    val state = remember(key) { PhotoZoomState { latestCallback(it) } }
    DisposableEffect(state) { onDispose { state.reset() } }
    LaunchedEffect(state, enabled) { if (!enabled) state.reset() }
    return state
}

/**
 * Ảnh/video zoom tại chỗ quanh tâm, tràn ra ngoài thẻ như gốc. Bo góc giữ
 * nguyên theo thẻ (radius nhân theo scale vì clip nằm trong graphicsLayer).
 */
@Composable
internal fun PhotoZoomState.imageModifier(cornerRadius: Dp = 46.dp): Modifier {
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(),
        label = "photo zoom"
    )
    val animatedRotation by animateFloatAsState(
        targetValue = targetRotation,
        animationSpec = spring(),
        label = "photo rotation"
    )
    LaunchedEffect(animatedScale, animatedRotation, transforming) {
        onAnimatedValue(animatedScale, animatedRotation)
    }
    return Modifier
        .graphicsLayer {
            scaleX = animatedScale
            scaleY = animatedScale
            rotationZ = animatedRotation
        }
        .clip(RoundedCornerShape(cornerRadius))
}

@Composable
internal fun PhotoZoomState.gestureModifier(
    enabled: Boolean,
    maxScale: Float = 4f,
    video: VideoGestureControls? = null,
    onVideoLongPress: (() -> Unit)? = null
): Modifier {
    val transformableState = rememberTransformableState { zoomChange, _, rotationChange ->
        onTransformation(zoomChange, rotationChange, maxScale)
    }
    LaunchedEffect(transformableState.isTransformInProgress) {
        setTransforming(transformableState.isTransformInProgress)
    }
    if (!enabled) return Modifier
    val zoom = Modifier.transformable(
        state = transformableState,
        canPan = { targetScale > 1f }
    )
    return if (video == null) zoom
    else Modifier.videoGestureModifier(video, onVideoLongPress).then(zoom)
}

/**
 * Gesture 1 ngón riêng của repo cho video (tap pause, giữ 2x/menu). Chạy ở
 * Initial pass, không consume pinch: ngón thứ hai xuất hiện là huỷ ngay để
 * transformable nhận zoom.
 */
private fun Modifier.videoGestureModifier(
    video: VideoGestureControls,
    onVideoLongPress: (() -> Unit)?
): Modifier = pointerInput(video, onVideoLongPress) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var fastForwarding = false
        var cancelled = false
        var longPressHandled = false
        // The initial touch decides the action: lower fifth = 2x, elsewhere = menu.
        val bottomHold = down.position.y >= size.height * 0.8f
        val holdEligible = bottomHold || onVideoLongPress != null
        val deadline = android.os.SystemClock.uptimeMillis() + viewConfiguration.longPressTimeoutMillis
        try {
            do {
                val event = if (holdEligible && !cancelled && !longPressHandled) {
                    val remaining = deadline - android.os.SystemClock.uptimeMillis()
                    if (remaining > 0L) withTimeoutOrNull(remaining) {
                        awaitPointerEvent(PointerEventPass.Initial)
                    } else null
                } else awaitPointerEvent(PointerEventPass.Initial)
                if (event == null) {
                    longPressHandled = true
                    if (bottomHold) {
                        fastForwarding = video.beginFastForward()
                    } else {
                        onVideoLongPress?.invoke()
                    }
                    continue
                }
                if (event.changes.any { it.id != down.id }) {
                    cancelled = true
                    if (fastForwarding) {
                        video.endFastForward()
                        fastForwarding = false
                    }
                }
                if (!cancelled && !fastForwarding) {
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || change.isConsumed) {
                        cancelled = true
                    } else {
                        val delta = change.position - down.position
                        val held = change.uptimeMillis - down.uptimeMillis >=
                            viewConfiguration.longPressTimeoutMillis
                        if (delta.getDistance() > viewConfiguration.touchSlop) {
                            cancelled = true
                        } else if (!change.pressed) {
                            if (!held && !longPressHandled) {
                                video.togglePlayback()
                                change.consume()
                            }
                            cancelled = true
                        }
                    }
                } else if (fastForwarding) {
                    event.changes.forEach { it.consume() }
                }
            } while (event == null || event.changes.any { it.pressed })
        } finally {
            if (fastForwarding) video.endFastForward()
        }
    }
}
