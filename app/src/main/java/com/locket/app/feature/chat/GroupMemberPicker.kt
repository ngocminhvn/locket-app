package com.locket.app.feature.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.core.model.Friend
import com.locket.app.designsystem.components.FailureHost
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import com.locket.app.designsystem.motion.rememberLocketXSheetExit
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXDisabledBg
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXSearchFieldBg
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.ambientOverlayColor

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
    val sheetBackground = ambientOverlayColor(ambientBase, LocketXSheetBg)
    val searchBackground = ambientOverlayColor(ambientBase, LocketXSearchFieldBg, 0.12f)
    val avatarBackground = ambientOverlayColor(ambientBase, LocketXAvatarBg, 0.12f)
    val handleColor = ambientOverlayColor(ambientBase, Color(0xFF48484A), 0.24f)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberLocketXSheetExit(sheetState)
    LocketXVerticalModalBottomSheet(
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
            LocketXSearchField(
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
                            color = LocketXTextDim,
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
                        LocketXDisabledBg, 0.10f)
                    val animatedBackground by animateColorAsState(
                        if (confirmEnabled) LocketXYellow else disabledBackground,
                        tween(120), label = "picker-button-background"
                    )
                    val animatedContent by animateColorAsState(
                        if (confirmEnabled) LocketXOnYellow else LocketXTextDim,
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
