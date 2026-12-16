package com.locket.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.layout.ContentScale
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
import com.locket.app.model.Friend
import com.locket.app.ui.theme.LocketAvatarBg
import com.locket.app.ui.theme.LocketSheetBg
import com.locket.app.ui.theme.LocketSearchFieldBg
import com.locket.app.ui.theme.LocketTextDim
import com.locket.app.ui.theme.LocketDisabledBg
import com.locket.app.ui.theme.LocketOnYellow
import com.locket.app.ui.theme.locketTextStyle
import com.locket.app.ui.theme.LocketSheetSurface
import com.locket.app.ui.theme.LocketYellow
import com.locket.app.ui.theme.ambientOverlayColor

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
    ringColor: Color = LocketSheetSurface,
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
internal fun LocketSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Tìm bạn bè",
    containerColor: Color = LocketSearchFieldBg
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
            tint = LocketTextDim,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = locketTextStyle(16.sp, 21.sp, FontWeight.Medium).copy(color = Color.White),
            cursorBrush = SolidColor(LocketYellow),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = LocketTextDim,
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
                    tint = LocketTextDim,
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
    selectionBorderColor: Color = LocketSheetBg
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
        val ringProgress = rememberLocketSelection(selected)
        // Match the original new-chat picker: a pronounced yellow ring and
        // a visible gap around the selected avatar. Keep other pickers intact.
        val avatarSize = if (ringOnly) 90.dp else 88.dp
        Box(modifier = Modifier.size(avatarSize).locketSelectionRing(
            ringProgress, LocketYellow, if (ringOnly) 4.25.dp else 3.dp
        )) {
            val avatarModifier = Modifier.fillMaxSize()
                .locketSelectionScale(ringProgress, 1f, if (ringOnly) 78f / 90f else 80f / 88f)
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
                        .locketSelectionPresence(ringProgress)
                        .border(2.dp, selectionBorderColor, CircleShape)
                        .background(LocketYellow, CircleShape),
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

/**
 * Reusable bottom sheet for picking friends/members in a 3-column grid.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupMemberPickerSheet(
    friends: List<Friend>,
    selectedUids: Set<String>,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggleFriend: (Friend) -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
    confirmLabel: String? = null,
    confirmEnabled: Boolean = false,
    composeChatStyle: Boolean = false,
    closeOnConfirm: Boolean = false,
    onConfirm: (() -> Unit)? = null,
    onConfirmWithExit: ((exit: (() -> Unit) -> Unit) -> Unit)? = null
) {
    val ambientBase = LocalAvatarFallbackBackground.current
    val sheetBackground = ambientOverlayColor(ambientBase, LocketSheetBg)
    val searchBackground = ambientOverlayColor(ambientBase, LocketSearchFieldBg, 0.12f)
    val avatarBackground = ambientOverlayColor(ambientBase, LocketAvatarBg, 0.12f)
    val handleColor = ambientOverlayColor(ambientBase, Color(0xFF48484A), 0.24f)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberLocketSheetExit(sheetState)
    LocketVerticalModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetBackground,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 10.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(handleColor)
            )
        }
    ) {
        FailureHost(priority = 20)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding()
        ) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 2.dp, bottom = 14.dp)
                )
            }
            LocketSearchField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "Tìm bạn bè",
                containerColor = searchBackground,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
            Spacer(modifier = Modifier.height(if (composeChatStyle) 20.dp else 10.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (friends.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Không tìm thấy bạn bè",
                            color = LocketTextDim,
                            fontSize = 15.sp
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (composeChatStyle) 24.dp else 18.dp),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 10.dp,
                            bottom = if (confirmLabel != null) 92.dp else 24.dp
                        )
                    ) {
                        items(friends.size, key = { friends[it].uid }) { index ->
                            val friend = friends[index]
                            val displayName = friend.displayName.ifBlank { friend.username.ifBlank { friend.uid } }
                            CompositionLocalProvider(LocalAvatarFallbackBackground provides (if (ambientBase != null) avatarBackground else null)) {
                            GroupMemberGridItem(
                                name = displayName,
                                avatarUrl = friend.avatarUrl,
                                uid = friend.uid,
                                selected = friend.uid in selectedUids,
                                onClick = { onToggleFriend(friend) },
                                ringOnly = composeChatStyle,
                                selectionBorderColor = sheetBackground
                            )
                            }
                        }
                    }
                }
                if (confirmLabel != null && (onConfirm != null || onConfirmWithExit != null)) {
                    val disabledBackground = ambientOverlayColor(ambientBase,
                        LocketDisabledBg, 0.10f)
                    val animatedBackground by animateColorAsState(
                        if (confirmEnabled) LocketYellow else disabledBackground,
                        tween(120), label = "picker-button-background"
                    )
                    val animatedContent by animateColorAsState(
                        if (confirmEnabled) LocketOnYellow else LocketTextDim,
                        tween(120), label = "picker-button-content"
                    )
                    Button(
                        onClick = {
                            if (onConfirmWithExit != null) onConfirmWithExit(close)
                            else if (onConfirm != null) {
                                if (closeOnConfirm) close(onConfirm) else onConfirm()
                            }
                        },
                        enabled = confirmEnabled,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .height(54.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = animatedBackground,
                            contentColor = animatedContent,
                            disabledContainerColor = animatedBackground,
                            disabledContentColor = animatedContent
                        )
                    ) {
                        if (composeChatStyle) {
                            ChatPickerActionLabel(confirmLabel)
                        } else {
                            Text(
                                text = confirmLabel,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Reveal the label progressively without moving or resizing the action button.
 * Grapheme boundaries keep Vietnamese diacritics and emoji intact. */
@Composable
private fun ChatPickerActionLabel(label: String) {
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
                .background(LocalAvatarFallbackBackground.current ?: LocketAvatarBg),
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
