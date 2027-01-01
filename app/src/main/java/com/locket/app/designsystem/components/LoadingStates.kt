package com.locket.app.designsystem.components
import com.locket.app.designsystem.theme.LocalReducedMotion

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

@Composable
internal fun delayedLoading(active: Boolean): Boolean {
    var ready by remember(active) { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active) {
            delay(200)
            ready = true
        }
    }
    return ready
}

@Composable
internal fun DelayedProgress(modifier: Modifier = Modifier, color: Color = Color.White, strokeWidth: Dp = 2.dp) {
    Box(modifier.size(32.dp)) {
        if (delayedLoading(true)) CircularProgressIndicator(modifier = Modifier.fillMaxSize(), color = color, strokeWidth = strokeWidth)
    }
}

// Only draw reads the phase. A screen shares one clock across its visible placeholders.
@Composable
internal fun rememberShimmer(active: Boolean): State<Float>? {
    if (!active || !LocalTabMediaActive.current) return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (!delayedLoading(lifecycle.isAtLeast(Lifecycle.State.RESUMED))) return null
    if (LocalReducedMotion.current) return remember { mutableStateOf(-1f) }
    return rememberInfiniteTransition(label = "loading").animateFloat(
        initialValue = -0.6f, targetValue = 1.6f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "highlight")
}

private val highlight = listOf(Color.White.copy(alpha = .065f), Color.White.copy(alpha = .16f),
    Color.White.copy(alpha = .065f))

internal fun Modifier.skeleton(phase: State<Float>?) = drawBehind {
    if (phase == null) return@drawBehind
    if (phase.value < -0.9f) {
        drawRect(highlight.first())
        return@drawBehind
    }
    val x = size.width * phase.value
    drawRect(Brush.linearGradient(highlight, Offset(x - size.width * .6f, 0f),
        Offset(x + size.width * .6f, size.height)))
}

@Composable
internal fun LoadingRows(photo: Boolean = false) {
    val phase = rememberShimmer(true)
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (photo) Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp)).skeleton(phase))
        repeat(if (photo) 1 else 3) { index ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).skeleton(phase))
                Spacer(Modifier.width(12.dp))
                Box(Modifier.fillMaxWidth(if (index == 1) .42f else .58f).height(14.dp).clip(CircleShape).skeleton(phase))
            }
        }
    }
}
