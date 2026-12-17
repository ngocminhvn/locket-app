package com.locket.app.feature.caption

import android.animation.ValueAnimator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.rotate
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import com.locket.app.core.model.CaptionOverlay

/** Original drawing, no bundled assets. Only a finite snow burst animates. */
@Composable
internal fun Modifier.weatherDecoration(data: CaptionOverlay?): Modifier {
    if (data?.kind != "weather") return this
    val cover = data.cloudCover ?: 0f
    val snow = data.snow
    val params = remember(cover, snow) {
        if (!snow) floatArrayOf() else when {
            !cover.isFinite() || cover <= 0.1f -> floatArrayOf(10f, 496f, 992f, 2f)
            cover < 1f -> floatArrayOf(14f * cover + 10f, 700f * cover + 496f, 992f, 0.1f)
            else -> floatArrayOf(60f, 1700f, 1200f, 1.8f)
        }
    }
    val particles = remember(data, snow) {
        if (!snow) emptyList() else {
            val random = Random(42)
            // Bounded burst adapted to a 36 dp pill rather than full-screen iOS emitter.
            List((params[0] * 1.2f).toInt().coerceIn(10, 32)) {
                floatArrayOf(random.nextFloat(), random.nextFloat(), random.nextFloat(), random.nextFloat())
            }
        }
    }
    val elapsed = remember(data) { mutableFloatStateOf(0f) }
    LaunchedEffect(data, snow) {
        if (snow && ValueAnimator.areAnimatorsEnabled()) {
            delay((params[3] * 1000).toLong())
            val start = withFrameNanos { it }
            while (ValueAnimator.areAnimatorsEnabled()) {
                delay(33)
                val frame = withFrameNanos { it }
                val t = (frame - start) / 1_000_000_000f
                elapsed.floatValue = t
                if (t >= 7.5f) break
            }
            elapsed.floatValue = 0f
        }
    }
    if (cover <= 0f && !snow) return this
    return drawWithCache {
        val radius = size.height * 0.65f
        val clouds = if (cover > 0f) {
            val colors = listOf(Color.White.copy(alpha = cover * 0.24f), Color.White.copy(alpha = 0f))
            List(4) { i ->
                val center = Offset(size.width * (0.16f + i * 0.25f), size.height * (0.80f + (i % 2) * 0.12f))
                center to Brush.radialGradient(colors, center = center, radius = radius.coerceAtLeast(1f))
            }
        } else emptyList()
        onDrawBehind {
            for ((center, brush) in clouds) drawCircle(brush, radius, center)
            if (snow) {
                val time = elapsed.floatValue
                if (time > 0f && time < 7.5f) {
                    for (p in particles) {
                        val age = time - p[1] * 1.2f
                        if (age < 0f) continue
                        // Normalize source velocity/acceleration to the small caption geometry.
                        val y = -0.1f + age * (params[1] / 2500f) + age * age * (params[2] / 20000f)
                        if (y > 1.12f) continue
                        val x = (p[0] + age * (p[2] - 0.5f) * 0.12f).coerceIn(0f, 1f)
                        val center = Offset(size.width * x, size.height * y)
                        val r = (1.2f + p[3] * 1.5f).dp.toPx()
                        rotate((age * (0.1f + p[2] * 1.6f) * 180f / PI).toFloat(), center) {
                            repeat(3) { i ->
                                val angle = i * PI / 3
                                val delta = Offset((cos(angle)*r).toFloat(), (sin(angle)*r).toFloat())
                                drawLine(Color.White.copy(alpha = 0.9f), center - delta, center + delta, 0.7f.dp.toPx())
                            }
                        }
                    }
                }
            }
        }
    }
}
