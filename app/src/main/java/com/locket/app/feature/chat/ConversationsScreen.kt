package com.locket.app.feature.chat


import androidx.compose.animation.core.tween

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.common.formatChatRelativeTime
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.ambient.AmbientMode
import com.locket.app.designsystem.ambient.LocalMainAmbient
import com.locket.app.designsystem.ambient.ambientBackground
import com.locket.app.designsystem.ambient.rememberAmbientPalette
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.LocketXEmptyState
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.feed.prefetchVisibleAvatars
import com.locket.app.feature.friends.refreshFriendsScreen
import com.locket.app.feature.history.ScrollUnderTabHeader
import com.locket.app.feature.history.ScrollUnderTabHeaderTopPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
fun ConversationsScreen(
    viewModel: LocketXViewModel,
    onNavigate: (String) -> Unit,
    onOpenChatDetail: (Friend) -> Unit,
    onOpenProfile: () -> Unit,
    sharedProfileAvatar: Boolean = false,
    sharedNewChatOpen: Boolean? = null,
    onSharedNewChatChange: (Boolean) -> Unit = {},
    notificationGroupId: String? = null,
    tabActive: Boolean = true,
    onNotificationGroupConsumed: () -> Unit = {},
    onOpenGroupChat: ((String) -> Unit)? = null
) {
    val canLoad = tabActive && com.locket.app.designsystem.components.LocalTabMediaActive.current
    val liveConversations by viewModel.conversations.collectAsStateWithLifecycle()
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var localNewChatOpen by remember { mutableStateOf(false) }
    var selectedGroupId by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    val cachedGroupRows by viewModel.groupRows.collectAsStateWithLifecycle()
    val unreadGroups by viewModel.unreadGroupIds.collectAsStateWithLifecycle()
    val groupRows = cachedGroupRows.orEmpty()
    val friendsLoad by viewModel.friendsLoad.collectAsStateWithLifecycle()
    val conversationsLoad by viewModel.conversationsLoad.collectAsStateWithLifecycle()
    val groupsLoad by viewModel.groupsLoad.collectAsStateWithLifecycle()
    val refreshScope = rememberCoroutineScope()
    val groupProfiles = rememberGroupMemberProfiles(viewModel, currentUser.uid, friends, groupRows, active = canLoad)
    val showNewChatDialog = sharedNewChatOpen ?: localNewChatOpen
    fun setNewChatOpen(open: Boolean) {
        if (sharedNewChatOpen != null) onSharedNewChatChange(open) else localNewChatOpen = open
    }

    LaunchedEffect(notificationGroupId, currentUser.uid, canLoad) {
        if (canLoad && !notificationGroupId.isNullOrBlank() && currentUser.uid.isNotBlank()) {
            setNewChatOpen(false)
            if (onOpenGroupChat != null) onOpenGroupChat(notificationGroupId) else selectedGroupId = notificationGroupId
            onNotificationGroupConsumed()
        }
    }

    LaunchedEffect(currentUser.uid, canLoad) {
        if (canLoad && cachedGroupRows == null) viewModel.requestGroupRefresh()
    }

    // Render the shared conversation cache. Message history is loaded only on open.

    // Conversations strictly from live server data or friends list (No demo data)
    val conversations = remember(liveConversations, friends) {
        if (liveConversations.isNotEmpty()) {
            liveConversations.sortedWith(compareByDescending<Conversation> { it.lastMessageAtMs }.thenBy { it.id })
        } else {
            friends.map { friend ->
                Conversation(
                    id = friend.uid,
                    friend = friend,
                    // Chua co cuoc tro chuyen that: preview de trong that,
                    // khong bia chuoi "Bat dau cuoc tro chuyen" lam tin cuoi.
                    lastMessage = "",
                    timeAgo = ""
                )
            }
        }
    }

    // Share the pager's current Moment palette and let its backdrop show
    // through, so horizontal swipes never expose a second independent color.
    val sharedAmbient = LocalMainAmbient.current
    val ambient = sharedAmbient ?: rememberAmbientPalette(null, AmbientMode.CONVERSATION)
    val avatarBackground = lerp(ambient.middle, Color.White, 0.10f)
    val groupBackground = lerp(ambient.middle, Color.White, 0.07f)
    val avatarRing = lerp(ambient.middle, Color.White, 0.18f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (sharedAmbient == null) Modifier.ambientBackground { ambient } else Modifier)
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Conversation List
            val conversationListState = rememberLazyListState()
            val unifiedEntries = remember(conversations, groupRows, groupProfiles, currentUser.uid) {
                val directEntries = conversations.map { conv ->
                    ConversationListEntry.Direct(
                        conv = conv,
                        sortTimestampMs = conv.lastMessageAtMs ?: 0L
                    )
                }
                val groupEntries = groupRows.mapNotNull { row ->
                    val gid = row.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val memberUids = row.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject?.get("user_id")?.takeIf { p -> p.isJsonPrimitive }?.asString }
                        .orEmpty()
                    val groupName = row.get("name")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
                        ?: memberUids.filter { it != currentUser.uid }.joinToString(", ") { uid ->
                            groupMemberName(uid, groupProfiles)
                        }.ifBlank { "Nhóm" }
                    val imageUrl = row.get("image_url")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                    val latest = row.get("latest_message")?.takeIf { it.isJsonObject }?.asJsonObject
                    val latestContent = latest?.get("content")?.takeIf { it.isJsonObject }?.asJsonObject
                    val preview = when (latestContent?.get("type")?.takeIf { it.isJsonPrimitive }?.asString) {
                        "text" -> latestContent.get("content")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        "userAddedToGroup" -> "Đã thêm thành viên vào nhóm"
                        "userRemovedFromGroup" -> "Thành viên đã rời nhóm"
                        "groupNameChanged" -> "Đã đổi tên nhóm"
                        "groupImageChanged" -> "Đã thay đổi ảnh nhóm"
                        else -> if (latestContent?.get("moment_id") != null) "Khoảnh khắc" else ""
                    }
                    val rawMessageTs = latest?.get("created_at")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.let { runCatching { it.asLong }.getOrNull() }
                    val messageTs = normalizeGroupTimestampMs(rawMessageTs)
                    val rawUpdatedTs = row.get("last_updated_at")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                        ?.let { runCatching { it.asLong }.getOrNull() }
                    val tsMs = messageTs.takeIf { it > 0L } ?: normalizeGroupTimestampMs(rawUpdatedTs)
                    ConversationListEntry.Group(
                        id = gid,
                        title = groupName,
                        imageUrl = imageUrl,
                        memberUids = memberUids,
                        lastMessage = preview,
                        messageTimestampMs = messageTs,
                        sortTimestampMs = tsMs
                    )
                }
                (directEntries + groupEntries).sortedWith(
                    compareByDescending<ConversationListEntry> { it.sortTimestampMs }.thenBy { it.key }
                )
            }

            val avatarPx = with(LocalDensity.current) { AvatarImages.bucketPx(49f, density) }
            LaunchedEffect(conversationListState, unifiedEntries, avatarPx, canLoad) {
                if (!canLoad) return@LaunchedEffect
                snapshotFlow { conversationListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
                    .collectLatest { last ->
                        if (last != null) viewModel.prefetchVisibleAvatars(
                            unifiedEntries.drop(last + 1).take(4)
                                .mapNotNull { (it as? ConversationListEntry.Direct)?.conv?.friend }, avatarPx
                        )
                    }
            }
            if (unifiedEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = ScrollUnderTabHeaderTopPadding, bottom = 88.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val states = listOf(friendsLoad, conversationsLoad, groupsLoad)
                    when {
                        LocketXViewModel.SocialLoad.Failed in states -> TextButton(onClick = {
                            if (friendsLoad == LocketXViewModel.SocialLoad.Failed) viewModel.refreshFriendsScreen(force = true)
                            if (groupsLoad == LocketXViewModel.SocialLoad.Failed) viewModel.requestGroupRefresh()
                            if (conversationsLoad == LocketXViewModel.SocialLoad.Failed) {
                                refreshScope.launch { viewModel.refreshConversations() }
                            }
                        }) { Text("Không tải được cuộc trò chuyện · Thử lại") }
                        LocketXViewModel.SocialLoad.Loading in states -> Unit
                        else -> LocketXEmptyState(
                            icon = Icons.Default.ChatBubbleOutline,
                            title = "Chưa có cuộc trò chuyện",
                            subtitle = "Thêm bạn bè để bắt đầu nhắn tin trên LocketX."
                        )
                    }
                }
            } else {
            LazyColumn(
                state = conversationListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(top = ScrollUnderTabHeaderTopPadding, bottom = 88.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            ) {
                items(unifiedEntries, key = { it.key }) { entry ->
                    CompositionLocalProvider(LocalAvatarFallbackBackground provides avatarBackground) {
                        when (entry) {
                            is ConversationListEntry.Group -> {
                                Row(
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = null,
                                            placementSpec = tween(LocketXMicroMotion.PLACEMENT_MS),
                                            fadeOutSpec = null
                                        )
                                        .fillMaxWidth()
                                        .clickable { if (onOpenGroupChat != null) onOpenGroupChat(entry.id) else selectedGroupId = entry.id }
                                        .heightIn(min = 84.dp)
                                        .padding(horizontal = 13.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    GroupAvatar(
                                        imageUrl = entry.imageUrl,
                                        memberUids = entry.memberUids,
                                        friendsByUid = groupProfiles,
                                        ownerUid = currentUser.uid,
                                        modifier = Modifier.size(59.dp),
                                        containerColor = groupBackground,
                                        showRing = true,
                                        ringColor = if (entry.id in unreadGroups) LocketXYellow else avatarRing
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = entry.title,
                                                color = Color.White,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = formatRelativeTimestamp(entry.messageTimestampMs.takeIf { it > 0L }, ""),
                                                color = Color.White.copy(alpha = 0.50f),
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = entry.lastMessage,
                                            color = Color.White.copy(alpha = 0.50f),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            is ConversationListEntry.Direct -> {
                                val conv = entry.conv
                                val unread = conv.unreadCount > 0
                                Row(
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = null,
                                            placementSpec = tween(LocketXMicroMotion.PLACEMENT_MS),
                                            fadeOutSpec = null
                                        )
                                        .fillMaxWidth()
                                        .clickable { onOpenChatDetail(conv.friend) }
                                        .heightIn(min = 84.dp)
                                        .padding(horizontal = 13.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(59.dp)
                                            .border(2.5.dp, if (unread) LocketXYellow else avatarRing, CircleShape)
                                            .padding(5.dp)
                                            .clip(CircleShape)
                                            .background(avatarBackground),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AvatarAsyncImage(conv.friend.avatarUrl, null, Modifier.fillMaxSize(), name = conv.friend.displayName.ifBlank { conv.friend.username }, uid = conv.friend.uid, hasOuterRing = true)
                                    }
    
                                    Spacer(modifier = Modifier.width(14.dp))
    
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = conv.friend.displayName.ifBlank { conv.friend.username.ifBlank { conv.friend.uid } },
                                                color = Color.White,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(conversationDate(conv), color = if (unread) Color.White.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.50f), fontSize = 15.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium)
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = conv.lastMessage,
                                                color = Color.White.copy(alpha = if (unread) 0.90f else 0.50f),
                                                fontSize = 16.sp,
                                                fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (unread) {
                                                Spacer(Modifier.width(10.dp))
                                                Box(Modifier.size(14.dp).background(LocketXYellow, CircleShape))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        }

        ScrollUnderTabHeader("Trò chuyện", ambient.top, currentUser.profilePictureUrl, onOpenProfile, sharedProfileAvatar)

        // Floating Yellow Pen Button (Matches 03-tro-chuyen.jpg)
        if (sharedNewChatOpen == null) FloatingActionButton(
            onClick = { setNewChatOpen(true) },
            containerColor = LocketXYellow,
            contentColor = LocketXOnYellow,
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 20.dp, bottom = 11.dp)
                .size(54.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = "Tin nhắn mới",
                tint = Color.Black,
                modifier = Modifier.size(24.dp)
            )
        }

        if (tabActive && (selectedGroupId != null || showNewChatDialog)) {
            GroupsBrowseDialog(
                viewModel = viewModel,
                owner = currentUser.uid,
                friends = friends,
                startCreate = showNewChatDialog,
                initialGroupId = selectedGroupId,
                onOpenDirectChat = { friend ->
                    setNewChatOpen(false)
                    onOpenChatDetail(friend)
                }
            ) {
                selectedGroupId = null
                setNewChatOpen(false)
                viewModel.requestGroupRefresh()
            }
        }
    }
}

private sealed interface ConversationListEntry {
    val key: String
    val sortTimestampMs: Long

    data class Direct(
        val conv: Conversation,
        override val sortTimestampMs: Long
    ) : ConversationListEntry {
        override val key: String = "dm_${conv.id}"
    }

    data class Group(
        val id: String,
        val title: String,
        val imageUrl: String?,
        val memberUids: List<String>,
        val lastMessage: String,
        val messageTimestampMs: Long,
        override val sortTimestampMs: Long
    ) : ConversationListEntry {
        override val key: String = "grp_$id"
    }
}

private fun conversationDate(conv: Conversation): String =
    formatRelativeTimestamp(conv.lastMessageAtMs, conv.timeAgo)

private fun formatRelativeTimestamp(timestamp: Long?, fallback: String): String =
    timestamp?.takeIf { it > 0L }?.let { formatChatRelativeTime(it) }
        ?: if (fallback.equals("vừa xong", ignoreCase = true)) "now" else fallback
