package com.locket.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.theme.locketTextStyle

/** Both chat windows reserve the larger keyboard/navigation inset, never their sum. */
@Composable
internal fun Modifier.chatBottomInsets(): Modifier =
    windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom))

/** Direct-chat header is the visual baseline. The group variant adds an info action. */
@Composable
internal fun ChatHeader(
    title: String,
    onBack: () -> Unit,
    avatar: (@Composable () -> Unit)? = null,
    onInfo: (() -> Unit)? = null,
    background: Brush = SolidColor(Color.Black),
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().background(background)
            .statusBarsPadding()
            .padding(horizontal = 4.dp, vertical = 10.dp).padding(bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại", tint = Color.White)
        }
        Spacer(Modifier.width(6.dp))
        Row(
            modifier = Modifier.weight(1f)
                .then(if (onInfo != null) Modifier.clickable(onClick = onInfo) else Modifier),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (avatar != null) {
                avatar()
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onInfo != null) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Thông tin nhóm",
                    tint = Color.White, modifier = Modifier.padding(end = 10.dp).size(26.dp))
            }
        }
    }
}

/** Same composer geometry and typography in direct and group chats; callbacks own sending. */
@Composable
internal fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSendText: (String) -> Unit,
    onQuickEmoji: (String) -> Unit,
    onMoreEmojis: () -> Unit,
    sending: Boolean,
    showQuickEmojis: Boolean = true,
    sendOnIme: Boolean = false,
    background: Brush = SolidColor(Color(0xFF1C1C1E)),
    chrome: Brush = SolidColor(Color.Transparent)
) {
    val shape = RoundedCornerShape(34.dp)
    Row(
        modifier = Modifier.fillMaxWidth().background(chrome)
            .padding(top = 12.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(shape).background(background)
            .border(0.5.dp, Color.White.copy(alpha = 0.055f), shape)
            .heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            textStyle = locketTextStyle(16.sp, 21.sp, FontWeight.Medium).copy(color = Color.White),
            cursorBrush = SolidColor(Color.White),
            singleLine = false,
            minLines = 1,
            maxLines = if (sendOnIme) 3 else 5,
            keyboardOptions = KeyboardOptions(imeAction = if (sendOnIme) ImeAction.Send else ImeAction.Default),
            keyboardActions = KeyboardActions(onSend = { if (!sending && value.isNotBlank()) onSendText(value) }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(
                        "Gửi tin nhắn...",
                        color = Color.White.copy(alpha = 0.60f),
                        style = locketTextStyle(16.sp, 21.sp, FontWeight.Medium),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    inner()
                }
            }
        )
        if (value.isNotBlank()) {
            IconButton(onClick = { onSendText(value) }, enabled = !sending, modifier = Modifier.size(36.dp)) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color.White.copy(alpha = if (sending) 0.4f else 0.9f)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.ArrowUpward, "Gửi", tint = Color.Black, modifier = Modifier.size(20.dp))
                }
            }
        } else if (showQuickEmojis) {
            for (emoji in listOf("🔥", "😍", "💛")) {
                Box(Modifier.size(34.dp).clip(CircleShape).clickable(enabled = !sending) { onQuickEmoji(emoji) },
                    contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 27.sp)
                }
            }
            IconButton(onClick = onMoreEmojis, enabled = !sending, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.AddReaction, "Thêm biểu cảm", tint = Color.White.copy(alpha = 0.55f))
            }
        }
    }
}
