package com.locket.app.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.core.model.Friend
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.CachedGroupAvatarImage
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.motion.locketXSelectionPresence
import com.locket.app.designsystem.motion.locketXSelectionRing
import com.locket.app.designsystem.motion.locketXSelectionScale
import com.locket.app.designsystem.motion.rememberLocketXSelection
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXSearchFieldBg
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.locketXTextStyle

/**
 * Composite circular group avatar: shows [imageUrl] when present, otherwise overlays
 * up to 2 member avatars diagonally inside a dark circular container.
 */
@Composable
internal fun GroupAvatar(
    imageUrl: String?,
    memberUids: List<String>,
    friendsByUid: Map<String, Friend>,
    ownerUid: String,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xFF1F1F21),
    showRing: Boolean = false,
    ringColor: Color = LocketXSheetSurface,
    ringWidth: Dp = 2.5.dp,
    feedSenderUid: String? = null
) {
    val ringModifier = if (showRing) {
        modifier
            .border(ringWidth, ringColor, CircleShape)
            .padding(4.dp)
    } else {
        modifier
    }

    Box(
        modifier = ringModifier
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center
    ) {
        if (feedSenderUid != null) {
            val ordered = remember(memberUids, ownerUid, feedSenderUid) {
                (listOf(feedSenderUid) + memberUids.filter { it != ownerUid && it != feedSenderUid }.sorted())
                    .filter { it.isNotBlank() }.distinct().take(4)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val side = minOf(maxWidth, maxHeight)
                if (ordered.isEmpty()) Icon(Icons.Default.GroupAdd, null, Modifier.align(Alignment.Center).size(side * 0.4f), tint = Color.White.copy(alpha = 0.5f))
                else ordered.forEachIndexed { index, uid ->
                    val friend = friendsByUid[uid]
                    val cell = if (ordered.size == 1) side * 0.62f else side * 0.43f
                    val pos = when (index) { 0 -> Alignment.TopStart; 1 -> Alignment.BottomEnd; 2 -> Alignment.TopEnd; else -> Alignment.BottomStart }
                    AvatarAsyncImage(friend?.avatarUrl.orEmpty(), null,
                        Modifier.align(if (ordered.size == 1) Alignment.Center else pos).padding(if (ordered.size == 1) 0.dp else side * 0.10f)
                            .size(cell).clip(CircleShape), name = friend?.displayName.orEmpty(), uid = uid, displayDp = cell.value)
                }
            }
            if (imageUrl?.startsWith("https://") == true) CachedGroupAvatarImage(imageUrl, Modifier.fillMaxSize())
        } else if (imageUrl?.startsWith("https://") == true) {
            CachedGroupAvatarImage(imageUrl, Modifier.fillMaxSize())
        } else {
            val others = memberUids.filter { it != ownerUid }
            val displayUids = (others.ifEmpty { memberUids }).take(2)
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val side = minOf(maxWidth, maxHeight)
                when (displayUids.size) {
                    0 -> Unit
                    1 -> {
                        val uid = displayUids.first()
                        val friend = friendsByUid[uid]
                        val displayName = friend?.let { it.displayName.ifBlank { it.username } }.orEmpty()
                        AvatarAsyncImage(
                            model = friend?.avatarUrl.orEmpty(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(side * 0.62f)
                                .align(Alignment.Center)
                                .clip(CircleShape),
                            name = displayName, uid = uid, displayDp = (side * 0.62f).value
                        )
                    }
                    else -> {
                        val subSize = side * 0.46f
                        val inset = side * 0.14f
                        val firstFriend = friendsByUid[displayUids[0]]
                        val secondFriend = friendsByUid[displayUids[1]]
                        val firstName = firstFriend?.let { it.displayName.ifBlank { it.username } }.orEmpty()
                        val secondName = secondFriend?.let { it.displayName.ifBlank { it.username } }.orEmpty()

                        AvatarAsyncImage(
                            model = firstFriend?.avatarUrl.orEmpty(),
                            contentDescription = null,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(start = inset, top = inset)
                                .size(subSize)
                                .clip(CircleShape),
                            name = firstName, uid = displayUids[0], displayDp = subSize.value
                        )
                        AvatarAsyncImage(
                            model = secondFriend?.avatarUrl.orEmpty(),
                            contentDescription = null,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = inset, bottom = inset)
                                .size(subSize)
                                .border(1.5.dp, containerColor, CircleShape)
                                .clip(CircleShape),
                            name = secondName, uid = displayUids[1], displayDp = subSize.value
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pill-shaped dark search field used in friend/member picker sheets.
 */
@Composable
internal fun LocketXSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Tìm bạn bè",
    containerColor: Color = LocketXSearchFieldBg
) {
    Row(
        modifier = modifier
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(containerColor)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = LocketXTextDim,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = locketXTextStyle(16.sp, 21.sp, FontWeight.Medium).copy(color = Color.White),
            cursorBrush = SolidColor(LocketXYellow),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = LocketXTextDim,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    innerTextField()
                }
            }
        )
        if (value.isNotEmpty()) {
            IconButton(
                onClick = { onValueChange("") },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Xóa",
                    tint = LocketXTextDim,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Grid cell for a friend/member with a large circular avatar and centered ellipsized name.
 */
@Composable
internal fun GroupMemberGridItem(
    name: String,
    avatarUrl: String,
    uid: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    ringOnly: Boolean = false,
    selectionBorderColor: Color = LocketXSheetBg
) {
    Column(
        modifier = modifier
            .semantics { stateDescription = if (selected) "Đã chọn" else "Chưa chọn" }
            .then(
                if (ringOnly) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onClick
                ) else Modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick)
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val ringProgress = rememberLocketXSelection(selected)
        // Match the original new-chat picker: a pronounced yellow ring and
        // a visible gap around the selected avatar. Keep other pickers intact.
        val avatarSize = if (ringOnly) 90.dp else 88.dp
        Box(modifier = Modifier.size(avatarSize).locketXSelectionRing(
            ringProgress, LocketXYellow, if (ringOnly) 4.25.dp else 3.dp
        )) {
            val avatarModifier = Modifier.fillMaxSize()
                .locketXSelectionScale(ringProgress, 1f, if (ringOnly) 78f / 90f else 80f / 88f)
                .clip(CircleShape)
            AvatarAsyncImage(
                model = avatarUrl,
                contentDescription = null,
                modifier = avatarModifier,
                name = name, uid = uid, displayDp = avatarSize.value
            )
            if (!ringOnly) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(24.dp)
                        .locketXSelectionPresence(ringProgress)
                        .border(2.dp, selectionBorderColor, CircleShape)
                        .background(LocketXYellow, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = name,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        )
    }
}

/** Reveal the label progressively without moving or resizing the action button.
 * Grapheme boundaries keep Vietnamese diacritics and emoji intact. */
@Composable
internal fun ChatPickerActionLabel(label: String) {
    var displayed by remember { mutableStateOf(label) }
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(label) {
        // Keep the complete group action visible as soon as the selection
        // reaches two people. Only the single-recipient label reveals its
        // characters; never rewind the outgoing label or show partial "Nhóm".
        if (label == "Tiếp tục" || label == "Nhóm mới") {
            displayed = label
            reveal.snapTo(1f)
        } else if (displayed != label) {
            reveal.snapTo(0.30f)
            displayed = label
            reveal.animateTo(1f, tween(200))
        } else {
            reveal.animateTo(1f, tween(120))
        }
    }
    val boundaries = remember(displayed) {
        val iterator = android.icu.text.BreakIterator.getCharacterInstance()
        iterator.setText(displayed)
        buildList {
            var end = iterator.first()
            while (end != android.icu.text.BreakIterator.DONE) {
                add(end)
                end = iterator.next()
            }
        }
    }
    val count = ((boundaries.lastIndex * reveal.value).toInt()).coerceIn(0, boundaries.lastIndex)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.clearAndSetSemantics { contentDescription = label }
    ) {
        if (displayed == "Nhóm mới") {
            Icon(Icons.Default.GroupAdd, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Text(displayed.substring(0, boundaries[count]), fontSize = 16.sp,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false))
    }
}

/**
 * Member row in the Group Info screen: circular avatar + name + three-dots action button.
 */
@Composable
internal fun GroupInfoMemberRow(
    name: String,
    avatarUrl: String,
    uid: String,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    ringColor: Color = Color(0xFF2C2C2E),
    actionColor: Color = Color(0xFF242426)
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .border(1.5.dp, ringColor, CircleShape)
                .padding(2.dp)
                .clip(CircleShape)
                .background(LocalAvatarFallbackBackground.current ?: LocketXAvatarBg),
            contentAlignment = Alignment.Center
        ) {
            AvatarAsyncImage(
                model = avatarUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                name = name, uid = uid
            )
        }
        Text(
            text = name,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 14.dp)
        )
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(actionColor)
                .clickable(onClick = onMoreClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.MoreHoriz,
                contentDescription = "Tùy chọn",
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
