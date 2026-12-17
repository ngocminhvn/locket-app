package com.locket.app.feature.moment

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private class PhotoZoomOverlay {
    var current by mutableStateOf<PhotoZoomState?>(null)
    var origin by mutableStateOf(Offset.Zero)
}

private val LocalPhotoZoomOverlay = compositionLocalOf<PhotoZoomOverlay?> { null }

/** Draw the same image layer above the screen, outside the card/pager clips. No second image request. */
@Composable
internal fun PhotoZoomHost(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val host = remember { PhotoZoomOverlay() }
    CompositionLocalProvider(LocalPhotoZoomOverlay provides host) {
        Box(modifier.onGloballyPositioned { host.origin = it.positionInRoot() }) {
            content()
            Canvas(Modifier.matchParentSize()) {
                val photo = host.current ?: return@Canvas
                val layer = photo.layer ?: return@Canvas
                val w = photo.imageSize.width.toFloat()
                val h = photo.imageSize.height.toFloat()
                if (w <= 0f || h <= 0f || layer.size == IntSize.Zero) return@Canvas
                drawRect(Color.Black.copy(alpha = 0.88f * photo.reveal))
                val origin = photo.origin - host.origin + photo.pan
                val pivot = Offset(w / 2f, h / 2f)
                val radius = 46.dp.toPx() * (1f - ((photo.scale - 1f) / 0.4f).coerceIn(0f, 1f))
                val outline = Path().apply {
                    addRoundRect(RoundRect(Rect(0f, 0f, w, h), CornerRadius(radius)))
                }
                withTransform({
                    translate(origin.x, origin.y)
                    rotate(photo.rotation, pivot)
                    scale(photo.scale, photo.scale, pivot)
                }) {
                    clipPath(outline) { drawLayer(layer) }
                }
            }
        }
    }
}

/** Optional single-finger playback gestures; the existing two-finger zoom always wins. */
internal interface VideoGestureControls {
    fun togglePlayback()
    fun beginFastForward(): Boolean
    fun endFastForward()
}

internal class PhotoZoomState(
    private val scope: CoroutineScope,
    private val onActive: (Boolean) -> Unit
) {
    private var host: PhotoZoomOverlay? = null
    internal var layer: GraphicsLayer? = null
        private set
    internal var origin by mutableStateOf(Offset.Zero)
    internal var imageSize by mutableStateOf(IntSize.Zero)
    var active by mutableStateOf(false)
        private set
    internal var scale by mutableFloatStateOf(1f)
        private set
    internal var pan by mutableStateOf(Offset.Zero)
        private set
    internal var rotation by mutableFloatStateOf(0f)
        private set
    internal var reveal by mutableFloatStateOf(0f)
        private set
    private var returnJob: Job? = null

    @Composable
    fun imageModifier(): Modifier {
        val overlay = LocalPhotoZoomOverlay.current
        val imageLayer = rememberGraphicsLayer()
        DisposableEffect(this, overlay, imageLayer) {
            host = overlay
            layer = imageLayer
            onDispose {
                reset()
                layer = null
                host = null
            }
        }
        return Modifier.onGloballyPositioned {
            origin = it.positionInRoot()
            imageSize = it.size
        }.drawWithContent {
            if (active) {
                imageLayer.record { this@drawWithContent.drawContent() }
                drawLayer(imageLayer)
            } else drawContent()
        }
    }

    private fun begin(): Boolean {
        val overlay = host ?: return false
        if (imageSize == IntSize.Zero) return false
        returnJob?.cancel()
        if (!active) {
            active = true
            onActive(true)
        }
        overlay.current = this
        return true
    }

    fun gestureModifier(enabled: Boolean, maxScale: Float = 4f, video: VideoGestureControls? = null,
        onVideoLongPress: (() -> Unit)? = null): Modifier =
        if (!enabled) Modifier else Modifier.pointerInput(this, maxScale, video, onVideoLongPress) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var owns = false
                var fastForwarding = false
                var singleCancelled = video != null && active
                var longPressHandled = false
                var menuOpened = false
                // The initial touch decides the action: lower fifth = 2x, elsewhere = existing menu.
                val bottomHold = down.position.y >= size.height * 0.8f
                val holdEligible = video != null && !singleCancelled && (bottomHold || onVideoLongPress != null)
                val deadline = android.os.SystemClock.uptimeMillis() + viewConfiguration.longPressTimeoutMillis
                try {
                    do {
                        val event = if (holdEligible && !singleCancelled && !longPressHandled) {
                            val remaining = deadline - android.os.SystemClock.uptimeMillis()
                            if (remaining > 0L) withTimeoutOrNull(remaining) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            } else null
                        } else awaitPointerEvent(PointerEventPass.Initial)
                        if (event == null) {
                            longPressHandled = true
                            if (bottomHold) {
                                fastForwarding = video?.beginFastForward() == true
                            } else {
                                menuOpened = true
                                onVideoLongPress?.invoke()
                            }
                            continue
                        }
                        if (menuOpened) {
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        val fingers = event.changes.count { it.pressed }
                        if (video != null && event.changes.any { it.id != down.id }) {
                            singleCancelled = true
                            if (fastForwarding) {
                                video.endFastForward()
                                fastForwarding = false
                            }
                        }
                        if (fingers >= 2) {
                            if (!owns) owns = begin()
                            if (owns) {
                                val factor = event.calculateZoom().takeIf { it.isFinite() && it > 0f } ?: 1f
                                val next = (scale * factor).coerceIn(1f, maxScale)
                                val angle = event.calculateRotation().takeIf { it.isFinite() } ?: 0f
                                val nextAngle = (rotation + angle).coerceIn(-45f, 45f)
                                val radians = (nextAngle - rotation) * (Math.PI / 180.0)
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val pivot = if (centroid.x.isFinite() && centroid.y.isFinite()) centroid - center else Offset.Zero
                                val relative = (pan - pivot) * (next / scale)
                                val rotated = Offset(
                                    (relative.x * cos(radians) - relative.y * sin(radians)).toFloat(),
                                    (relative.x * sin(radians) + relative.y * cos(radians)).toFloat()
                                )
                                val moved = pivot + rotated + event.calculatePan()
                                val limitX = size.width * next / 2f
                                val limitY = size.height * next / 2f
                                pan = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
                                scale = next
                                rotation = nextAngle
                                reveal = maxOf(reveal, ((next - 1f) / 0.3f).coerceIn(0f, 1f),
                                    (kotlin.math.abs(rotation) / 12f).coerceIn(0f, 1f))
                            }
                        }
                        if (owns) {
                            event.changes.forEach { it.consume() }
                        } else if (video != null && !singleCancelled) {
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed) {
                                singleCancelled = true
                                if (fastForwarding) {
                                    video.endFastForward()
                                    fastForwarding = false
                                }
                            } else if (fastForwarding) {
                                event.changes.forEach { it.consume() }
                            } else {
                                val delta = change.position - down.position
                                val held = change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                                if (delta.getDistance() > viewConfiguration.touchSlop) {
                                    singleCancelled = true
                                } else if (!change.pressed) {
                                    if (!held && !longPressHandled) {
                                        video.togglePlayback()
                                        change.consume()
                                    }
                                    singleCancelled = true
                                }
                            }
                            if (!fastForwarding && !singleCancelled && event.changes.any { it.pressed }) {
                                val finalEvent = awaitPointerEvent(PointerEventPass.Final)
                                if (finalEvent.changes.any { it.isConsumed }) singleCancelled = true
                            }
                        }
                    } while (event == null || event.changes.any { it.pressed })
                } finally {
                    if (fastForwarding) video?.endFastForward()
                    if (owns) release()
                }
            }
        }

    fun release() {
        if (!active) return
        returnJob?.cancel()
        val startScale = scale
        val startPan = pan
        val startRotation = rotation
        val startReveal = reveal
        returnJob = scope.launch {
            animate(0f, 1f, animationSpec = tween(180, easing = FastOutSlowInEasing)) { t, _ ->
                scale = startScale + (1f - startScale) * t
                pan = startPan * (1f - t)
                rotation = startRotation * (1f - t)
                reveal = startReveal * (1f - t)
            }
            finish()
        }
    }

    fun reset() {
        returnJob?.cancel()
        returnJob = null
        finish()
    }

    private fun finish() {
        if (host?.current === this) host?.current = null
        scale = 1f
        pan = Offset.Zero
        rotation = 0f
        reveal = 0f
        if (active) {
            active = false
            onActive(false)
        }
    }
}

@Composable
internal fun rememberPhotoZoom(key: Any?, enabled: Boolean = true, onActive: (Boolean) -> Unit = {}): PhotoZoomState {
    val scope = rememberCoroutineScope()
    val latestCallback by rememberUpdatedState(onActive)
    val state = remember(key) { PhotoZoomState(scope) { latestCallback(it) } }
    DisposableEffect(state) { onDispose { state.reset() } }
    LaunchedEffect(state, enabled) { if (!enabled) state.reset() }
    return state
}
