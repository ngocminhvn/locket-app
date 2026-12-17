package com.locket.app.feature.profile

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.core.graphics.drawable.toBitmap as drawableToBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.theme.compactLabelSize

@Composable
internal fun SectionTitle(title: String) {
    Text(
        text = title,
        color = Color.White,
        style = profileTextStyle(20.sp, 25.sp, FontWeight.Bold),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 17.dp, vertical = 8.dp)
    )
}

@Composable
internal fun SettingsItem(
    icon: @Composable () -> Unit,
    title: String,
    textColor: Color = Color.White,
    trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit = {}
) {
    ProfileSettingsRow(icon = icon, title = title, titleColor = textColor, trailing = trailing, onClick = onClick)
}

@Composable
internal fun ShareActionItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    packageName: String? = null,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val appIcon = remember(context, packageName) {
        packageName?.let { name ->
            runCatching {
                context.packageManager.getApplicationIcon(name).drawableToBitmap(96, 96).asImageBitmap()
            }.getOrNull()
        }
    }
    val press = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.widthIn(min = 76.dp).clickable(interactionSource = press, indication = null, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .locketXPressScale(press)
                .clip(CircleShape)
                .background(Color(0xFF414143)),
            contentAlignment = Alignment.Center
        ) {
            if (appIcon != null) {
                Image(appIcon, contentDescription = null, modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
            } else {
                when (packageName) {
                    "com.facebook.orca" -> MessengerShareLogo()
                    "com.zing.zalo" -> Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Zalo", color = Color(0xFF0068FF), fontWeight = FontWeight.Bold, fontSize = 12.sp,
                            autoSize = compactLabelSize(12.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    "com.instagram.android" -> InstagramShareLogo()
                    else -> Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun MessengerShareLogo() {
    Canvas(Modifier.size(38.dp)) {
        val u = size.width / 24f
        val bubble = Path().apply {
            moveTo(12f * u, 1f * u)
            cubicTo(5.8f * u, 1f * u, 1f * u, 5.3f * u, 1f * u, 11.5f * u)
            cubicTo(1f * u, 15f * u, 2.5f * u, 17.7f * u, 5f * u, 19.5f * u)
            lineTo(5f * u, 23f * u)
            lineTo(9f * u, 20.9f * u)
            cubicTo(10f * u, 21.2f * u, 11f * u, 21.4f * u, 12f * u, 21.4f * u)
            cubicTo(18.2f * u, 21.4f * u, 23f * u, 17.1f * u, 23f * u, 11.5f * u)
            cubicTo(23f * u, 5.3f * u, 18.2f * u, 1f * u, 12f * u, 1f * u)
            close()
        }
        drawPath(bubble, Color(0xFF0866FF))
        val bolt = Path().apply {
            moveTo(4.8f * u, 14.7f * u)
            lineTo(10.3f * u, 8.8f * u)
            lineTo(13.6f * u, 11.4f * u)
            lineTo(19.2f * u, 8.5f * u)
            lineTo(13.7f * u, 14.6f * u)
            lineTo(10.4f * u, 12f * u)
            close()
        }
        drawPath(bolt, Color.White)
    }
}

@Composable
internal fun InstagramShareLogo() {
    Canvas(Modifier.size(38.dp)) {
        val u = size.width / 24f
        drawRoundRect(
            brush = Brush.linearGradient(listOf(Color(0xFFFEDA75), Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF), Color(0xFF4F5BD5)),
                start = Offset(0f, size.height), end = Offset(size.width, 0f)),
            cornerRadius = CornerRadius(6f * u)
        )
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(4.6f * u, 4.6f * u),
            size = Size(14.8f * u, 14.8f * u),
            cornerRadius = CornerRadius(4.5f * u),
            style = Stroke(1.7f * u)
        )
        drawCircle(Color.White, 3.6f * u, center = center, style = Stroke(1.7f * u))
        drawCircle(Color.White, 1.05f * u, center = Offset(16.8f * u, 7.2f * u))
    }
}
