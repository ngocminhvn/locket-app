package com.locket.app.feature.chat

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Block
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.theme.LocketXAvatarBg
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.common.formatChatRelativeTime
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.MessageReaction
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.motion.locketXSmallEntrance
import com.locket.app.designsystem.motion.rememberLocketXEntrance
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXTextDim

/** Screen-fixed, anchored menu for received messages. The selected bubble stays undimmed. */
@Composable
internal fun ChatAnchoredMessageMenu(
    anchor: Rect?, isImage: Boolean, tint: Color, canCopy: Boolean, canReact: Boolean,
    selectedEmoji: String?, onDismiss: () -> Unit, onCopy: () -> Unit,
    destructiveLabel: String? = null,
    destructiveIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Default.Block,
    onDestructiveAction: (() -> Unit)? = null,
    onReact: (String) -> Unit = {},
    onMore: () -> Unit = {},
    alignEnd: Boolean = false
) {
    val entrance = rememberLocketXEntrance()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val gap = with(density) { 8.dp.toPx() }
        val barHeight = with(density) { 64.dp.toPx() }
        val hasDestructiveAction = destructiveLabel != null && onDestructiveAction != null
        val menuRows = (if (canCopy) 1 else 0) + (if (hasDestructiveAction) 1 else 0)
        val menuHeight = with(density) { (52.dp * menuRows).toPx() }
        val barWidth = (maxWidth - 24.dp).coerceIn(0.dp, 310.dp)
        val menuWidth = (maxWidth - 24.dp).coerceIn(0.dp, 202.dp)
        val barPx = with(density) { barWidth.toPx() }
        val menuPx = with(density) { menuWidth.toPx() }
        val top = anchor?.top ?: h * 0.42f
        val bottom = anchor?.bottom ?: h * 0.50f
        val left = anchor?.left ?: gap
        val safeTop = with(density) { 48.dp.toPx() }
        val menuBelow = bottom + gap + menuHeight <= h || top < menuHeight + safeTop + gap
        val menuY = (if (menuBelow) bottom + gap else top - gap - menuHeight)
            .coerceIn(0f, (h - menuHeight).coerceAtLeast(0f))
        val barTop = if (menuBelow) top - gap - barHeight else menuY - gap - barHeight
        val barBottom = if (menuBelow) menuY + menuHeight + gap else bottom + gap
        val barY = (if (barTop >= safeTop) barTop else barBottom)
            .coerceIn(safeTop.coerceAtMost((h - barHeight).coerceAtLeast(0f)), (h - barHeight).coerceAtLeast(0f))
        val barX = left.coerceIn(gap.coerceAtMost((w - barPx).coerceAtLeast(0f)), (w - barPx - gap).coerceAtLeast(gap.coerceAtMost((w - barPx).coerceAtLeast(0f))))
        val menuX = (if (alignEnd) anchor?.right?.minus(menuPx) ?: left else left)
            .coerceIn(0f, (w - menuPx).coerceAtLeast(0f))
        Box(Modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss
        ).drawWithCache {
            val scrim = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                anchor?.let {
                    val radius = (if (isImage) 42.dp else 28.dp).toPx().coerceAtMost(it.height / 2f)
                    if (it.width > 0f && it.height > 0f) addRoundRect(RoundRect(it, CornerRadius(radius, radius)))
                }
            }
            onDrawBehind { drawPath(scrim, Color.Black.copy(alpha = 0.48f)) }
        })
        val surface = tint.copy(alpha = 0.98f)
        if (canReact) Row(
            Modifier.offset { IntOffset(barX.roundToInt(), barY.roundToInt()) }
                .locketXSmallEntrance(entrance)
                .width(barWidth).height(64.dp).clip(CircleShape).background(surface)
                .border(0.5.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            val defaults = listOf("🫶", "💕", "😍", "🤣", "💛")
            val emojis = if (selectedEmoji != null && selectedEmoji !in defaults) defaults.dropLast(1) + selectedEmoji else defaults
            emojis.forEach { emoji ->
                Box(Modifier.weight(1f).height(48.dp).clip(CircleShape)
                    .background(if (emoji == selectedEmoji) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable { onReact(emoji) }, contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 27.sp, maxLines = 1)
                }
            }
            IconButton(onClick = onMore, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.AddReaction, "Thêm biểu cảm", tint = Color.White.copy(alpha = 0.60f), modifier = Modifier.size(29.dp))
            }
        }
        if (menuRows > 0) Column(
            Modifier.offset { IntOffset(menuX.roundToInt(), menuY.roundToInt()) }
                .locketXSmallEntrance(entrance)
                .width(menuWidth).clip(RoundedCornerShape(18.dp)).background(surface)
                .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
        ) {
            if (canCopy) {
                Row(Modifier.fillMaxWidth().height(52.dp).clickable(onClick = onCopy).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.ContentCopy, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Text("Sao chép", color = Color.White, fontSize = 16.sp)
                }
                if (hasDestructiveAction) HorizontalDivider(color = Color.White.copy(alpha = 0.10f),
                    modifier = Modifier.padding(horizontal = 12.dp))
            }
            if (destructiveLabel != null && onDestructiveAction != null) Row(
                Modifier.fillMaxWidth().height(52.dp).clickable(onClick = onDestructiveAction).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(destructiveIcon, null, tint = LocketXRed, modifier = Modifier.size(20.dp))
                Text(destructiveLabel, color = LocketXRed, fontSize = 15.sp, maxLines = 1)
            }
        }
    }
}

internal data class ChatDisplayRow(
    val message: ChatMessage? = null,
    val pending: LocketXViewModel.PendingChat? = null
) {
    val timestamp: Long get() = pending?.createdAt ?: message?.createdAtMs ?: 0L
    val key: String get() = pending?.let { "pending:" + it.token } ?: "message:" + requireNotNull(message).id
    val isOwn: Boolean get() = pending != null || message?.isMe == true
    val anchorKey: String get() = (pending?.token ?: message?.clientToken)
        ?.takeIf { it.isNotBlank() }?.let { "token:" + it } ?: key
}

@Composable
internal fun ChatTimeHeader(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.40f),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(top = 6.dp, bottom = 10.dp)
    )
}

@Composable
internal fun ChatSendStatus(text: String, failed: Boolean = false, onRetry: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 8.dp, top = 3.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = if (failed) LocketXRed else LocketXTextDim, fontSize = 11.sp)
        if (failed) {
            IconButton(onClick = onRetry, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = "Gửi lại", tint = LocketXRed, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(
    msg: ChatMessage,
    bubbleColor: Color,
    sentColor: Color,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onBounds: (Rect) -> Unit = {},
    onLongClick: () -> Unit
) {
    Row(
        modifier = modifier,
        horizontalArrangement = if (msg.isMe) Arrangement.End else Arrangement.Start
    ) {
        ReactionAnchor(
            reactions = msg.reactions,
            badgeAtStart = msg.isMe,
            onReactionClick = onLongClick
        ) {
            ChatMessageContent(
                text = msg.text,
                own = msg.isMe,
                background = if (msg.isMe) sentColor else bubbleColor,
                modifier = Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) },
                onLongClick = onLongClick,
                compactStyle = true
            )
        }
    }
}

/** Keep the real reaction attached to its message, outside the bubble's clip. */
@Composable
internal fun ReactionAnchor(
    reactions: List<MessageReaction>,
    badgeAtStart: Boolean,
    onReactionClick: () -> Unit,
    modifier: Modifier = Modifier,
    insetBadge: Boolean = false,
    content: @Composable () -> Unit
) {
    val visible = reactions.filter { it.emoji.isNotBlank() }
    val hasReaction = visible.isNotEmpty()
    val sideSpace = if (hasReaction && !insetBadge) 8.dp else 0.dp
    Box(modifier.padding(
        start = if (badgeAtStart) sideSpace else 0.dp,
        end = if (badgeAtStart) 0.dp else sideSpace
    )) {
        Box(Modifier.padding(top = if (hasReaction) 18.dp else 0.dp)) {
            content()
        }
        if (hasReaction) {
            Row(
                modifier = Modifier
                    .align(if (badgeAtStart) Alignment.TopStart else Alignment.TopEnd)
                    .offset(x = if (insetBadge) (-8).dp else if (badgeAtStart) (-8).dp else 8.dp)
                    .defaultMinSize(minWidth = 32.dp, minHeight = 32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFF2F0EF))
                    .clickable(onClick = onReactionClick)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally)
            ) {
                visible.take(3).forEach { reaction ->
                    Text(reaction.emoji, fontSize = 17.sp, maxLines = 1)
                }
                if (visible.size > 3) Text("+${visible.size - 3}", color = Color.Black, fontSize = 11.sp)
            }
        }
    }
}

@Composable
internal fun ChatAvatar(url: String, uid: String, sizeDp: Int, name: String, surface: Color) {
    val background = LocalAvatarFallbackBackground.current ?: LocketXAvatarBg
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        AvatarAsyncImage(url, null, Modifier.fillMaxSize(), name = name, uid = uid, avatarSurface = surface)
    }
}

internal fun chatMomentDate(timestampSeconds: Long): String =
    if (timestampSeconds <= 0L) "" else formatChatRelativeTime(timestampSeconds * 1000L)
