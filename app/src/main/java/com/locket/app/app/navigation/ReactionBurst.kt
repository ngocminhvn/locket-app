package com.locket.app.app.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Decorative particles only; the existing reaction API is still called once per tap. */
@Composable
internal fun ReactionBurst(emoji: String, footer: Dp, modifier: Modifier, onEnd: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val latestEnd by rememberUpdatedState(onEnd)
    val random = remember { kotlin.random.Random.Default }
    val particles = remember {
        List(12) { i ->
            ReactionParticle(
                lane = (i % 6 + 0.2f + random.nextFloat() * 0.6f) / 6f,
                drift = (random.nextFloat() - 0.5f) * 0.23f,
                delay = random.nextFloat() * 0.24f,
                size = 34f + random.nextFloat() * 18f,
                tilt = (random.nextFloat() - 0.5f) * 48f
            )
        }
    }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(1450, easing = LinearEasing))
        latestEnd()
    }
    BoxWithConstraints(modifier.clearAndSetSemantics { }) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val startY = heightPx - with(density) { (footer + 26.dp).toPx() }
        particles.forEach { particle ->
            Text(
                text = emoji,
                fontSize = particle.size.sp,
                modifier = Modifier.align(Alignment.TopStart).graphicsLayer {
                    val t = ((progress.value - particle.delay) / 0.76f).coerceIn(0f, 1f)
                    val lift = t * (2f - t)
                    translationX = widthPx * (particle.lane + particle.drift * t) - size.width / 2f
                    translationY = startY - (startY + size.height) * lift
                    val scale = 0.72f + 0.28f * (t * 5f).coerceAtMost(1f)
                    scaleX = scale
                    scaleY = scale
                    rotationZ = particle.tilt * t
                    alpha = (t * 12f).coerceAtMost(1f) * ((1f - t) * 4f).coerceAtMost(1f)
                }
            )
        }
    }
}

internal data class ReactionParticle(
    val lane: Float, val drift: Float, val delay: Float, val size: Float, val tilt: Float
)
