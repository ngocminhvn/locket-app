package com.locket.app.designsystem.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXSpacing
import com.locket.app.designsystem.theme.LocketXTheme
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.locketXTextStyle

/**
 * Shared empty state following original LocketX proportions (100 dp icon @ 0.8 alpha,
 * 22 sp / 27.72 sp title, 19 sp / 23.94 sp subtitle @ 0.5 alpha) with repo font & colors.
 */
@Composable
internal fun LocketXEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String = "",
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = LocketXSpacing.xxxl, vertical = if (compact) 14.dp else LocketXSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(if (compact) 56.dp else 100.dp)
        )
        Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
        Text(
            text = title,
            color = Color.White,
            style = if (compact) locketXTextStyle(16.sp, 21.sp, FontWeight.SemiBold) else locketXTextStyle(22.sp, 27.72.sp, FontWeight.Bold),
            textAlign = TextAlign.Center
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(LocketXSpacing.sm))
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = 0.65f),
                style = locketXTextStyle(19.sp, 23.94.sp, FontWeight.Medium),
                textAlign = TextAlign.Center
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(LocketXSpacing.xl))
            Button(
                onClick = onAction,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = LocketXYellow,
                    contentColor = LocketXOnYellow
                ),
                contentPadding = PaddingValues(horizontal = LocketXSpacing.xxl, vertical = LocketXSpacing.md)
            ) {
                Text(
                    text = actionLabel,
                    style = locketXTextStyle(16.sp, 20.sp, FontWeight.Bold)
                )
            }
        }
    }
}

@Preview(name = "Empty chat", widthDp = 360, showBackground = true)
@Preview(name = "Empty chat, large text", widthDp = 320, fontScale = 2f, showBackground = true)
@Composable
private fun LocketXEmptyStatePreview() {
    LocketXTheme {
        Box(Modifier.background(LocketXBlack)) {
            LocketXEmptyState(
                icon = Icons.Default.ChatBubbleOutline,
                title = "Chưa có cuộc trò chuyện",
                subtitle = "Kết bạn để bắt đầu trò chuyện.",
                actionLabel = "Thêm bạn",
                onAction = {}
            )
        }
    }
}
