package com.locket.app.ui.screens

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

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
    var progress by mutableFloatStateOf(0f)
        private set

    fun updateProgress(value: Float) { progress = value }
    val expanding: Boolean get() = flight?.destination == MomentSurface.Feed
    val running: Boolean get() = flight != null

    fun bounds(surface: MomentSurface, id: String, rect: Rect?) {
        entries.getOrPut(surface to id) { Entry() }.bounds = rect
        if (flight?.id == id && flight?.destination == surface) target = rect
    }

    fun painter(surface: MomentSurface, id: String, painter: Painter) {
        entries.getOrPut(surface to id) { Entry() }.painter = painter
    }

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
        progress = 0f
        flight = Flight(id, destination, rect, painter)
    }

    fun finish() {
        flight = null
        target = null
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

@Composable
internal fun MomentGridTransitionOverlay(transition: MomentGridTransition) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        val flight = transition.flight
        if (flight != null) key(flight) {
            val density = LocalDensity.current
            LaunchedEffect(flight) {
                try {
                    val destination = withTimeoutOrNull(650L) {
                        snapshotFlow { transition.target }.filterNotNull().first()
                    }
                    if (destination != null) {
                        withFrameNanos { }
                        withFrameNanos { }
                        animate(0f, 1f, animationSpec = tween(300, easing = FastOutSlowInEasing)) { value, _ ->
                            transition.updateProgress(value)
                        }
                    }
                } finally {
                    if (transition.flight === flight) transition.finish()
                }
            }
            val t = transition.progress
            val end = transition.target ?: flight.start
            fun mix(a: Float, b: Float) = a + (b - a) * t
            val rect = Rect(mix(flight.start.left, end.left), mix(flight.start.top, end.top),
                mix(flight.start.right, end.right), mix(flight.start.bottom, end.bottom))
            val radius = if (flight.destination == MomentSurface.Grid) mix(46f, 18f) else mix(18f, 46f)
            Image(flight.painter, null,
                modifier = Modifier.absoluteOffset {
                    IntOffset((rect.left - origin.x).roundToInt(), (rect.top - origin.y).roundToInt())
                }.size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
                    .clip(RoundedCornerShape(radius.dp)),
                contentScale = ContentScale.Crop)
        }
    }
}
