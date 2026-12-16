package com.locket.app.ui.components

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.theme.LocketBlack
import com.locket.app.ui.theme.LocketOnYellow
import com.locket.app.ui.theme.LocketSpacing
import com.locket.app.ui.theme.LocketTheme
import com.locket.app.ui.theme.LocketYellow
import com.locket.app.ui.theme.locketTextStyle
import kotlinx.coroutines.delay

/**
 * Draw-phase skeleton shimmer matching the original 1,800 ms cycle,
 * gated by [ValueAnimator.areAnimatorsEnabled] and a timeout so stuck loads
 * do not animate indefinitely.
 */
@Composable
internal fun Modifier.locketShimmer(
    baseColor: Color = Color.White.copy(alpha = 0.08f),
    highlightColor: Color = Color.White.copy(alpha = 0.18f),
    timeoutMs: Long = 8_000L,
    onTimeout: (() -> Unit)? = null
): Modifier {
    val active = LocalTabMediaActive.current
    var timedOut by remember { mutableStateOf(false) }
    LaunchedEffect(active, timeoutMs) {
        if (!active) return@LaunchedEffect
        timedOut = false
        delay(timeoutMs)
        timedOut = true
        onTimeout?.invoke()
    }
    if (!active || timedOut || !ValueAnimator.areAnimatorsEnabled()) {
        return background(baseColor)
    }
    val transition = rememberInfiniteTransition(label = "locket-shimmer")
    val progress by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "locket-shimmer-progress"
    )
    return drawBehind {
        val width = size.width
        val height = size.height
        val startX = width * progress
        val brush = Brush.linearGradient(
            colors = listOf(baseColor, highlightColor, baseColor),
            start = Offset(startX, 0f),
            end = Offset(startX + width * 0.8f, height * 0.4f)
        )
        drawRect(brush)
    }
}

/**
 * Shared empty state following original Locket proportions (100 dp icon @ 0.8 alpha,
 * 22 sp / 27.72 sp title, 19 sp / 23.94 sp subtitle @ 0.5 alpha) with repo font & colors.
 */
@Composable
internal fun LocketEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = LocketSpacing.xxxl, vertical = LocketSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(100.dp)
        )
        Spacer(Modifier.height(18.dp))
        Text(
            text = title,
            color = Color.White,
            style = locketTextStyle(22.sp, 27.72.sp, FontWeight.Bold),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(LocketSpacing.sm))
        Text(
            text = subtitle,
            color = Color.White.copy(alpha = 0.5f),
            style = locketTextStyle(19.sp, 23.94.sp, FontWeight.Medium),
            textAlign = TextAlign.Center
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(LocketSpacing.xl))
            Button(
                onClick = onAction,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LocketYellow,
                    contentColor = LocketOnYellow
                ),
                contentPadding = PaddingValues(horizontal = LocketSpacing.xxl, vertical = LocketSpacing.md)
            ) {
                Text(
                    text = actionLabel,
                    style = locketTextStyle(16.sp, 20.sp, FontWeight.Bold)
                )
            }
        }
    }
}

@Preview(name = "Empty chat", widthDp = 360, showBackground = true)
@Preview(name = "Empty chat, large text", widthDp = 320, fontScale = 2f, showBackground = true)
@Composable
private fun LocketEmptyStatePreview() {
    LocketTheme {
        Box(Modifier.background(LocketBlack)) {
            LocketEmptyState(
                icon = Icons.Default.ChatBubbleOutline,
                title = "Chưa có cuộc trò chuyện",
                subtitle = "Kết bạn để bắt đầu trò chuyện.",
                actionLabel = "Thêm bạn",
                onAction = {}
            )
        }
    }
}
