package com.locket.app.feature.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.theme.locketXTextStyle

/** Keep the same measured bounds and crossfade only the glyph during a send. */
@Composable
internal fun ChatSendGlyph(sending: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Crossfade(targetState = sending, modifier = modifier, animationSpec = tween(120),
        label = "chat send feedback") { pending ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (pending) CircularProgressIndicator(
                modifier = Modifier.fillMaxSize().padding(2.dp),
                color = tint, strokeWidth = 2.dp, trackColor = Color.Transparent
            ) else Icon(Icons.Default.ArrowUpward, "Gửi", tint = tint, modifier = Modifier.fillMaxSize())
        }
    }
}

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
                    tint = Color.White, modifier = Modifier.padding(start = 4.dp, end = 10.dp).size(20.dp))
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
    modifier: Modifier = Modifier,
    compactStyle: Boolean = false,
    quickEmojis: List<String> = if (compactStyle) listOf("💛", "😍", "🔥") else listOf("🔥", "💛", "😍"),
    actionsBlocked: Boolean = sending
) {
    val shape = RoundedCornerShape(34.dp)
    Row(
        modifier = modifier.fillMaxWidth().background(chrome)
            .padding(top = 12.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .clip(shape).background(background)
            .border(0.5.dp, Color.White.copy(alpha = 0.055f), shape)
            .heightIn(min = if (compactStyle) 54.dp else 60.dp)
            .padding(horizontal = if (compactStyle) 24.dp else 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            textStyle = locketXTextStyle(16.sp, 21.sp, if (compactStyle) FontWeight.SemiBold else FontWeight.Medium).copy(color = Color.White),
            cursorBrush = SolidColor(Color.White),
            singleLine = false,
            minLines = 1,
            maxLines = if (sendOnIme) 3 else 5,
            keyboardOptions = KeyboardOptions(imeAction = if (sendOnIme) ImeAction.Send else ImeAction.Default),
            keyboardActions = KeyboardActions(onSend = { if (!sending && !actionsBlocked && value.isNotBlank()) onSendText(value) }),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(
                        "Gửi tin nhắn...",
                        color = Color.White.copy(alpha = 0.60f),
                        style = locketXTextStyle(16.sp, 21.sp, if (compactStyle) FontWeight.SemiBold else FontWeight.Medium),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    inner()
                }
            }
        )
        ChatComposerActions(value.isNotBlank(), showQuickEmojis, sending, actionsBlocked,
            { onSendText(value) }, onQuickEmoji, onMoreEmojis, compactStyle, quickEmojis)
    }
}

@Composable
private fun ChatComposerActions(
    hasText: Boolean,
    showQuickEmojis: Boolean,
    sending: Boolean,
    actionsBlocked: Boolean,
    onSend: () -> Unit,
    onQuickEmoji: (String) -> Unit,
    onMoreEmojis: () -> Unit,
    compactStyle: Boolean,
    quickEmojis: List<String>
) {
    val emojiSlot = if (compactStyle) 36.dp else 34.dp
    // A cleared draft must not replace the send button before server acknowledgement.
    val showSend = hasText || sending
    val width = animateDpAsState(
        if (showSend) 36.dp else if (showQuickEmojis) emojiSlot * 4 else 0.dp,
        tween(150), label = "composer actions width"
    )
    val sendAlpha = animateFloatAsState(if (showSend) 1f else 0f, tween(150), label = "send alpha")
    val sendVisible by remember(sendAlpha) { derivedStateOf { sendAlpha.value > 0f } }
    val emojisVisible by remember(sendAlpha) { derivedStateOf { sendAlpha.value < 1f } }
    Box(
        Modifier.layout { measurable, constraints ->
            val actionWidth = width.value.roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
            val actions = measurable.measure(constraints.copy(minWidth = actionWidth, maxWidth = actionWidth))
            layout(actions.width, actions.height) { actions.placeRelative(0, 0) }
        }.clipToBounds(),
        contentAlignment = Alignment.CenterEnd
    ) {
        if (showQuickEmojis && (!showSend || emojisVisible)) {
            // Follow the moving start edge as the action area shrinks or expands.
            // Keep the send button anchored at the end throughout the transition.
            Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                .width(emojiSlot * 4).graphicsLayer { alpha = 1f - sendAlpha.value }) {
                for (emoji in quickEmojis.take(3)) {
                    Box(Modifier.size(emojiSlot).clip(CircleShape)
                        .clickable(enabled = !hasText && !sending && !actionsBlocked) { onQuickEmoji(emoji) },
                        contentAlignment = Alignment.Center) {
                        Text(emoji, fontSize = if (compactStyle) 24.sp else 27.sp)
                    }
                }
                IconButton(onClick = onMoreEmojis, enabled = !hasText && !sending && !actionsBlocked, modifier = Modifier.size(emojiSlot)) {
                    Icon(Icons.Outlined.AddReaction, "Thêm biểu cảm", tint = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(if (compactStyle) 25.dp else 24.dp))
                }
            }
        }
        if (showSend || sendVisible) {
            IconButton(onClick = onSend, enabled = hasText && !sending && !actionsBlocked,
                modifier = Modifier.wrapContentWidth(Alignment.End, unbounded = true)
                    .size(36.dp).graphicsLayer { alpha = sendAlpha.value }) {
                Box(Modifier.size(28.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.9f)),
                    contentAlignment = Alignment.Center) {
                    ChatSendGlyph(sending, Color.Black, Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
internal fun rememberUnseenChatMessage(
    conversation: Any,
    listState: LazyListState,
    headKey: String?,
    headTime: Long,
    ownMessage: Boolean,
    previousHeadStillPresent: (String) -> Boolean
): Boolean {
    val bottomSlop = with(LocalDensity.current) { 40.dp.roundToPx() }
    val anchor = remember(conversation, listState) { ChatMessageAnchor() }
    LaunchedEffect(anchor, bottomSlop) {
        snapshotFlow {
            !listState.isScrollInProgress && listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset <= bottomSlop
        }.collect { atBottom ->
            if (atBottom) anchor.hasUnseenMessage = false
        }
    }

    // Before the list remeasures, use its old viewport to decide whether to
    // pin the newly prepended row. Otherwise, let the lazy list keep its key.
    SideEffect {
        val previous = anchor.headKey
        if (headKey != previous) {
            val appended = previous != null &&
                (headTime > anchor.headTime || (headTime == anchor.headTime && previousHeadStillPresent(previous)))
            if (headKey == null) {
                anchor.hasUnseenMessage = false
            } else if (previous == null || appended) {
                val atBottom = listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset <= bottomSlop && !listState.isScrollInProgress
                if (previous == null || ownMessage || atBottom) {
                    listState.requestScrollToItem(0)
                    anchor.hasUnseenMessage = false
                } else {
                    anchor.hasUnseenMessage = true
                }
            }
            anchor.headKey = headKey
            anchor.headTime = headTime
        }
    }
    return anchor.hasUnseenMessage
}

private class ChatMessageAnchor {
    var headKey: String? = null
    var headTime: Long = 0L
    var hasUnseenMessage by mutableStateOf(false)
}

@Composable
internal fun NewChatMessagePill(listState: LazyListState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    Text(
        text = "Tin nhắn mới ↓",
        color = Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.clip(CircleShape).background(Color(0xFF29282D))
            .clickable { scope.launch { listState.animateScrollToItem(0) } }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}


private const val CHAT_TIME_GAP_MS = 15 * 60 * 1000L

internal fun startsChatTimeBlock(newer: Long, older: Long?, zone: java.time.ZoneId): Boolean {
    if (newer <= 0L) return false
    if (older == null || older <= 0L || newer - older >= CHAT_TIME_GAP_MS) return true
    return java.time.Instant.ofEpochMilli(newer).atZone(zone).toLocalDate() !=
        java.time.Instant.ofEpochMilli(older).atZone(zone).toLocalDate()
}

// Keep the sender's identity visible, and compact only consecutive text bubbles.
internal fun chatRowSpacing(sameSender: Boolean, startsTimeBlock: Boolean) =
    if (sameSender && !startsTimeBlock) 4.dp else 8.dp

// A single emoji (including skin tones, flags, keycaps and ZWJ sequences) is
// rendered as a large, unframed glyph. Ordinary text and multiple emoji stay
// in the normal bubble. Restrict the match to the whole message.
private const val EMOJI_BASE = "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2300}-\\x{23FF}\\x{2B00}-\\x{2BFF}\\x{00A9}\\x{00AE}\\x{203C}\\x{2049}\\x{2122}\\x{2139}\\x{3030}\\x{303D}\\x{3297}\\x{3299}]"
private const val EMOJI_PART = "$EMOJI_BASE\\x{FE0F}?[\\x{1F3FB}-\\x{1F3FF}]?"
private val singleChatEmoji = Regex(
    "(?:[0-9#*]\\x{FE0F}?\\x{20E3}|[\\x{1F1E6}-\\x{1F1FF}]{2}|$EMOJI_PART(?:\\x{200D}$EMOJI_PART)*(?:[\\x{E0020}-\\x{E007E}]+\\x{E007F})?)"
)

internal fun isSingleChatEmoji(text: String): Boolean = singleChatEmoji.matches(text.trim())

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatMessageContent(
    text: String,
    own: Boolean,
    background: Color,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    compactStyle: Boolean = false
) {
    val emojiOnly = isSingleChatEmoji(text)
    val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.72f).dp.coerceAtMost(300.dp)
    val shape = RoundedCornerShape(28.dp)
    val interaction = if (onLongClick != null) {
        Modifier.combinedClickable(interactionSource = null, indication = null, onClick = {}, onLongClick = onLongClick)
    } else Modifier
    val surface = if (emojiOnly) {
        Modifier.padding(horizontal = if (compactStyle) 2.dp else 4.dp)
    } else {
        Modifier.clip(shape).background(background)
            .then(if (own) Modifier else Modifier.border(0.5.dp, Color.White.copy(alpha = 0.06f), shape))
            .padding(horizontal = if (compactStyle) 12.dp else 18.dp, vertical = if (compactStyle) 10.dp else 12.dp)
    }
    Text(
        text = if (emojiOnly) text.trim() else text,
        color = if (own) Color.Black else Color.White,
        fontSize = if (emojiOnly) (if (compactStyle) 38.sp else 56.sp) else 16.sp,
        lineHeight = if (emojiOnly) (if (compactStyle) 48.sp else 60.sp) else 21.sp,
        fontWeight = if (compactStyle && !emojiOnly) FontWeight.SemiBold else FontWeight.Medium,
        softWrap = !emojiOnly,
        modifier = modifier.widthIn(max = maxWidth).then(interaction).then(surface)
    )
}
