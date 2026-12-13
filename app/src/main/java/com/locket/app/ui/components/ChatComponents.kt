package com.locket.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.platform.LocalConfiguration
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
                modifier = Modifier.weight(1f, fill = false)
            )
            if (onInfo != null) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Thông tin nhóm",
                    tint = Color.White, modifier = Modifier.padding(start = 4.dp, end = 10.dp).size(24.dp))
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
    chrome: Brush = SolidColor(Color.Transparent),
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(34.dp)
    Row(
        modifier = modifier.fillMaxWidth().background(chrome)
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
            for (emoji in listOf("🔥", "💛", "😍")) {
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


// A single emoji (including skin tones, flags, keycaps and ZWJ sequences) is
// rendered as a large, unframed glyph. Ordinary text and multiple emoji stay
// in the normal bubble. Restrict the match to the whole message.
private const val EMOJI_BASE = "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2300}-\\x{23FF}\\x{2B00}-\\x{2BFF}\\x{00A9}\\x{00AE}\\x{203C}\\x{2049}\\x{2122}\\x{2139}\\x{3030}\\x{303D}\\x{3297}\\x{3299}]"
private const val EMOJI_PART = "$EMOJI_BASE\\x{FE0F}?[\\x{1F3FB}-\\x{1F3FF}]?"
private val singleChatEmoji = Regex(
    "(?:[0-9#*]\\x{FE0F}?\\x{20E3}|[\\x{1F1E6}-\\x{1F1FF}]{2}|$EMOJI_PART(?:\\x{200D}$EMOJI_PART)*(?:[\\x{E0020}-\\x{E007E}]+\\x{E007F})?)"
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMessageContent(
    text: String,
    own: Boolean,
    background: Color,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null
) {
    val emojiOnly = singleChatEmoji.matches(text.trim())
    val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.72f).dp.coerceAtMost(300.dp)
    val shape = RoundedCornerShape(28.dp)
    val interaction = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = {}, onLongClick = onLongClick)
    } else Modifier
    val surface = if (emojiOnly) {
        Modifier.padding(horizontal = 4.dp)
    } else {
        Modifier.clip(shape).background(background)
            .then(if (own) Modifier else Modifier.border(0.5.dp, Color.White.copy(alpha = 0.06f), shape))
            .padding(horizontal = 18.dp, vertical = 12.dp)
    }
    Text(
        text = if (emojiOnly) text.trim() else text,
        color = if (own) Color.Black else Color.White,
        fontSize = if (emojiOnly) 56.sp else 16.sp,
        lineHeight = if (emojiOnly) 60.sp else 21.sp,
        fontWeight = FontWeight.Medium,
        softWrap = !emojiOnly,
        modifier = modifier.widthIn(max = maxWidth).then(interaction).then(surface)
    )
}
