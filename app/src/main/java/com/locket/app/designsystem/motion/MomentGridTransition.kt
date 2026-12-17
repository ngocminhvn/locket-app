package com.locket.app.designsystem.motion

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal enum class MomentSurface { Grid, Feed }

/** Retain only a mounted card's already decoded thumbnail for the flight. */
internal class MomentGridTransition {
    private data class Entry(var bounds: Rect? = null, var painter: Painter? = null)
    internal data class Flight(val id: String, val destination: MomentSurface, val start: Rect, val painter: Painter)
    private val entries = mutableMapOf<Pair<MomentSurface, String>, Entry>()
    var flight by mutableStateOf<Flight?>(null)
        private set
    var target by mutableStateOf<Rect?>(null)
        private set
    private var targetPainter by mutableStateOf<Painter?>(null)
    var progress by mutableFloatStateOf(0f)
        private set

    fun updateProgress(value: Float) { progress = value }
    val expanding: Boolean get() = flight?.destination == MomentSurface.Feed
    val collapsing: Boolean get() = flight?.destination == MomentSurface.Grid
    val running: Boolean get() = flight != null

    fun bounds(surface: MomentSurface, id: String, rect: Rect?) {
        entries.getOrPut(surface to id) { Entry() }.bounds = rect
        if (flight?.id == id && flight?.destination == surface && rect != null) target = rect
    }

    fun painter(surface: MomentSurface, id: String, painter: Painter) {
        entries.getOrPut(surface to id) { Entry() }.painter = painter
        if (flight?.id == id && flight?.destination == surface) targetPainter = painter
    }

    fun destinationPainter(): Painter? = targetPainter

    fun remove(surface: MomentSurface, id: String) {
        entries.remove(surface to id)
    }

    fun begin(id: String?, destination: MomentSurface) {
        if (running || id == null) return
        val source = if (destination == MomentSurface.Grid) MomentSurface.Feed else MomentSurface.Grid
        val entry = entries[source to id] ?: return
        val rect = entry.bounds ?: return
        val painter = entry.painter ?: return
        target = null
        targetPainter = entries[destination to id]?.painter
        progress = 0f
        flight = Flight(id, destination, rect, painter)
    }

    fun finish() {
        flight = null
        target = null
        targetPainter = null
    }
}

internal val LocalMomentGridTransition = compositionLocalOf<MomentGridTransition?> { null }

@Composable
internal fun momentTransitionModifier(surface: MomentSurface, id: String?, measure: Boolean = true): Modifier {
    val transition = LocalMomentGridTransition.current ?: return Modifier
    if (id == null) return Modifier
    DisposableEffect(transition, surface, id) {
        onDispose { transition.remove(surface, id) }
    }
    LaunchedEffect(transition, surface, id, measure) {
        if (!measure) transition.bounds(surface, id, null)
    }
    return Modifier.onGloballyPositioned { coordinates ->
        if (measure) {
            val rect = coordinates.boundsInWindow()
            val full = coordinates.size
            transition.bounds(surface, id, rect.takeIf {
                it.width >= full.width - 2f && it.height >= full.height - 2f &&
                    it.width > 0f && it.height > 0f
            })
        }
    }.alpha(if (transition.flight?.id == id) 0f else 1f)
}

// Keep geometry interpolation in the drawing phase. No per-frame layout, image
// request, bitmap copy or recomposition of the pager is needed.
private val expandEase = CubicBezierEasing(0.18f, 0.72f, 0.20f, 1f)
private val collapseEase = CubicBezierEasing(0.28f, 0f, 0.20f, 1f)

private fun DrawScope.drawCropped(painter: Painter, rect: Rect, alpha: Float = 1f) {
    val intrinsic = painter.intrinsicSize
    val scale = if (intrinsic != Size.Unspecified && intrinsic.width.isFinite() && intrinsic.height.isFinite() &&
        intrinsic.width > 0f && intrinsic.height > 0f) {
        maxOf(rect.width / intrinsic.width, rect.height / intrinsic.height)
    } else 0f
    val drawSize = if (scale > 0f) Size(intrinsic.width * scale, intrinsic.height * scale)
        else Size(rect.width, rect.height)
    translate(rect.left + (rect.width - drawSize.width) / 2f,
        rect.top + (rect.height - drawSize.height) / 2f) {
        with(painter) { draw(size = drawSize, alpha = alpha) }
    }
}

@Composable
internal fun MomentGridTransitionOverlay(transition: MomentGridTransition) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        val flight = transition.flight
        if (flight != null) key(flight) {
            val clip = remember { Path() }
            LaunchedEffect(flight) {
                try {
                    val destination = withTimeoutOrNull(350L) {
                        snapshotFlow { transition.target }.filterNotNull().first()
                    }
                    if (destination != null) {
                        // Let the incoming pager/grid finish its initial measurement.
                        withFrameNanos { }
                        animate(0f, 1f, animationSpec = tween(
                            durationMillis = if (flight.destination == MomentSurface.Feed) 340 else 300,
                            easing = if (flight.destination == MomentSurface.Feed) expandEase else collapseEase
                        )) { value, _ -> transition.updateProgress(value) }
                    }
                } finally {
                    if (transition.flight === flight) transition.finish()
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                val t = transition.progress.coerceIn(0f, 1f)
                val end = transition.target ?: flight.start
                fun mix(a: Float, b: Float) = a + (b - a) * t
                val rect = Rect(mix(flight.start.left, end.left) - origin.x,
                    mix(flight.start.top, end.top) - origin.y,
                    mix(flight.start.right, end.right) - origin.x,
                    mix(flight.start.bottom, end.bottom) - origin.y)
                if (rect.width <= 0f || rect.height <= 0f) return@Canvas
                val radius = (if (flight.destination == MomentSurface.Grid) mix(46f, 18f)
                    else mix(18f, 46f)).dp.toPx().coerceAtMost(minOf(rect.width, rect.height) / 2f)
                clip.reset()
                clip.addRoundRect(RoundRect(rect, CornerRadius(radius)))
                clipPath(clip) {
                    drawCropped(flight.painter, rect)
                    // Refine the enlarged thumbnail using the actual feed image if
                    // it arrived during the transition; don't request another one.
                    if (flight.destination == MomentSurface.Feed) {
                        val quality = ((t - 0.48f) / 0.52f).coerceIn(0f, 1f)
                        transition.destinationPainter()?.let {
                            if (it !== flight.painter && quality > 0f) drawCropped(it, rect, quality)
                        }
                    }
                }
            }
        }
    }
}
