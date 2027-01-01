package com.locket.app.feature.chat

import com.locket.app.designsystem.components.LocketXEmptyState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.ChatBubbleOutline

import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction


import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.outlined.Delete
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.common.formatChatTimestamp
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.groupCall
import com.locket.app.designsystem.ambient.LocalChatRouteColors
import com.locket.app.designsystem.ambient.chatComposerTintBrush
import com.locket.app.designsystem.ambient.chatRoutePalette
import com.locket.app.designsystem.ambient.chatTintChrome
import com.locket.app.designsystem.ambient.rememberChatAvatarTint
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.FailureHost
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.rememberLiveHeadMotion
import com.locket.app.designsystem.motion.rememberLocketXContentEntrance
import com.locket.app.designsystem.motion.rememberLocketXSheetExit
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXChatSent
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.feature.moment.MomentEmojiSheet
import com.locket.app.integration.push.ActivePushGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.locket.app.core.common.bool
import com.locket.app.core.common.long
import com.locket.app.core.common.obj
import com.locket.app.core.common.rows
import com.locket.app.core.common.string

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GroupsBrowseDialog(
    viewModel: LocketXViewModel,
    owner: String,
    friends: List<Friend>,
    startCreate: Boolean = false,
    initialGroupId: String? = null,
    onOpenDirectChat: ((Friend) -> Unit)? = null,
    embedded: Boolean = false,
    routeActive: Boolean = true,
    routeSettled: Boolean = true,
    externalChatBack: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val api = viewModel.apiClient
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val yellow = LocketXYellow
    // Use the retained Home/Moment palette, just as direct chat does.
    val avatarAmbient = LocalAvatarFallbackBackground.current
    val avatarBackground = avatarAmbient ?: LocketXAvatarBg
    val groupAvatarBackground = avatarAmbient?.let { lerp(it, Color.White, 0.04f) } ?: Color(0xFF1F1F21)
    val groupAvatarRing = avatarAmbient?.let { lerp(it, Color.White, 0.18f) } ?: com.locket.app.designsystem.theme.LocketXSheetSurface
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    val groupStatus by viewModel.groupsLoad.collectAsStateWithLifecycle()
    val sharedGroups by viewModel.groupRows.collectAsStateWithLifecycle()
    val groupEventVersion by viewModel.groupEventVersion.collectAsStateWithLifecycle()
    var observedGroupVersion by remember(owner) { mutableLongStateOf(groupEventVersion) }
    var groups by remember(owner) { mutableStateOf(sharedGroups.orEmpty().sortedByDescending { it.long("last_updated_at") }) }
    var id by remember(owner, initialGroupId) { mutableStateOf(initialGroupId) }
    val cachedChat = remember(owner, id) { viewModel.cachedGroupChat(owner, id) }
    var records by remember(owner, id) { mutableStateOf(cachedChat?.records.orEmpty()) }
    var screen by remember(owner, startCreate, initialGroupId) {
        mutableStateOf(
            when {
                startCreate -> "pick"
                initialGroupId != null -> "chat"
                else -> "list"
            }
        )
    }
    var selected by remember(owner) { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    var groupName by remember { mutableStateOf("") }
    var message by remember(owner, id) { mutableStateOf("") }
    var revision by remember(owner) { mutableIntStateOf(0) }
    var busy by remember(owner) { mutableStateOf(false) }
    var sendingMessage by remember(owner) { mutableStateOf(false) }
    var groupMenu by remember(owner, id) { mutableStateOf<Pair<JsonObject, Rect?>?>(null) }
    var deleteCandidate by remember(owner, id) { mutableStateOf<String?>(null) }
    var sendRecovery by remember(owner, id) { mutableStateOf<LocketXViewModel.GroupSendRecovery?>(null) }
    var leaveConfirm by remember(owner, id) { mutableStateOf(false) }
    var editNameOpen by remember(owner, id) { mutableStateOf(false) }
    var memberMenuUid by remember(owner, id) { mutableStateOf<String?>(null) }
    var showEmojiSheet by remember { mutableStateOf(false) }
    var mutePending by remember(owner, id) { mutableStateOf(false) }
    var pendingMuted by remember(owner, id) { mutableStateOf<Boolean?>(null) }
    var cursor by remember(owner, id) { mutableStateOf(cachedChat?.cursor) }
    val messageLoadLock = remember(owner, id) { kotlinx.coroutines.sync.Mutex() }
    var messageLoad by remember(owner, id) {
        mutableStateOf(if (cachedChat != null) LocketXViewModel.SocialLoad.Ready else LocketXViewModel.SocialLoad.Loading)
    }
    val momentIndex by viewModel.momentIndex.collectAsStateWithLifecycle()

    val groupHead = records.firstOrNull()
    val messageListState = key(owner, id) { rememberLazyListState() }
    val hasUnseenMessage = rememberUnseenChatMessage(
        owner to id, messageListState, groupHead?.string("id"), normalizeGroupTimestampMs(groupHead?.long("created_at")),
        ownMessage = groupHead?.string("user_id") == owner,
        previousHeadStillPresent = { previous -> records.any { it.string("id") == previous } }
    )
    val groupHeadMotion = rememberLiveHeadMotion(
        scopeKey = owner to id,
        headKey = groupHead?.string("id"),
        headTimestamp = normalizeGroupTimestampMs(groupHead?.long("created_at")),
        eligible = groupHead?.obj("content")?.string("type") == "text",
        active = routeActive && routeSettled && screen == "chat" && id != null
    )
    val shownThrough = if (routeActive && screen == "chat") records.firstOrNull()?.let {
        normalizeGroupTimestampMs(it.long("created_at"))
    } ?: 0L else 0L
    LaunchedEffect(owner, id, shownThrough) {
        val active = id ?: return@LaunchedEffect
        if (shownThrough > 0) viewModel.recordGroupRead(owner, active, shownThrough)
    }

    DisposableEffect(owner, id, screen, routeActive) {
        val entry = id?.takeIf { routeActive && (screen == "chat" || screen == "info" || screen == "add") }?.let {
            com.locket.app.integration.push.ActivePushGroup.Entry(owner, it)
        }
        if (entry != null) com.locket.app.integration.push.ActivePushGroup.current = entry
        onDispose {
            if (entry != null && com.locket.app.integration.push.ActivePushGroup.current == entry) {
                com.locket.app.integration.push.ActivePushGroup.current = null
            }
        }
    }
    val group = groups.firstOrNull { it.string("id") == id }
    val members = group?.rows("users").orEmpty().mapNotNull { it.string("user_id") }
    val historicalUids = remember(records) {
        records.flatMap { row ->
            listOfNotNull(row.string("user_id"), row.obj("content")?.string("user_id"))
        }.toSet()
    }
    val names = rememberGroupMemberProfiles(viewModel, owner, friends, groups, historicalUids, active = routeActive && routeSettled)
    val groupImage = group?.string("image_url")?.takeIf { it.startsWith("https://") }
    val avatarMembers = if (screen == "draft") selected.toList() else members
    val tintMember = avatarMembers.firstOrNull { it != owner && !names[it]?.avatarUrl.isNullOrBlank() }
    val tintUrl = groupImage ?: tintMember?.let { names[it]?.avatarUrl }
    val groupTargetColor = if (screen == "chat" || screen == "draft" || screen == "info" || screen == "add") {
        key(owner, id) { rememberChatAvatarTint(if (groupImage != null) null else tintMember, tintUrl) }
    } else Color.Black
    val sharedRouteBackground = LocalChatRouteColors.current != null
    val groupAmbient = chatRoutePalette(groupTargetColor)
    val groupChatColor = groupAmbient.middle
    val groupChatAvatar = lerp(groupChatColor, Color.White, 0.10f)
    val groupChatBubble = lerp(groupChatColor, Color.White, 0.12f)
    val groupComposerBrush = remember(groupAmbient.bottom) { chatComposerTintBrush(groupAmbient.bottom) }

    fun name(uid: String?): String = when {
        uid == owner -> currentUser.displayName.ifBlank { "Bạn" }
        else -> groupMemberName(uid, names)
    }

    fun title(row: JsonObject): String =
        row.string("name")
            ?: row.rows("users").mapNotNull { it.string("user_id") }
                .filter { it != owner }
                .map { name(it) }
                .joinToString(", ")
                .ifBlank { "Nhóm" }

    fun text(row: JsonObject): String {
        val c = row.obj("content") ?: return ""
        return when (c.string("type")) {
            "text" -> c.string("content").orEmpty()
            "userAddedToGroup" -> "${name(c.string("user_id"))} đã tham gia nhóm"
            "userRemovedFromGroup" -> "${name(c.string("user_id"))} đã rời nhóm"
            "groupNameChanged" -> {
                val actor = row.string("user_id")
                val newName = c.string("name")
                if (newName == null) "Đã đổi tên nhóm"
                else if (actor == owner) "Bạn đã đổi tên nhóm thành $newName"
                else if (actor != null) "${name(actor)} đã đổi tên nhóm thành $newName"
                else "Đã đổi tên nhóm thành $newName"
            }
            "groupImageChanged" -> "Đã thay đổi ảnh nhóm"
            else -> if (c.string("moment_id") != null) "Khoảnh khắc" else ""
        }
    }

    fun groupFailure(reason: String?, retry: (() -> Unit)? = null) {
        com.locket.app.designsystem.components.reportFailure(reason ?: "Không thực hiện được thao tác nhóm",
            title = "Thao tác nhóm thất bại", onRetry = retry)
    }

    fun write(endpoint: String, args: JsonObject, messageSend: Boolean = false, done: (JsonObject) -> Unit = {}) {
        if (busy) return
        busy = true
        if (messageSend) sendingMessage = true
        scope.launch {
            try {
                api.groupCall(endpoint, args, owner).onSuccess { done(it) }
                    .onFailure { groupFailure(it.message) }
                // Reconcile even when the acknowledgement is ambiguous.
                revision++
            } finally {
                if (messageSend) sendingMessage = false
                busy = false
            }
        }
    }

    fun changeMute(active: String, next: Boolean) {
        if (busy || mutePending || id != active || screen != "info") return
        mutePending = true
        pendingMuted = next
        busy = true
        scope.launch {
            try {
                api.groupCall("groupChatOp", JsonObject().apply {
                    addProperty("type", "toggleMute")
                    addProperty("group_id", active)
                    addProperty("muted", next)
                }, owner).onSuccess {
                    if (id == active) {
                        groups = groups.map { row ->
                            if (row.string("id") == active) row.deepCopy().apply { addProperty("muted", next) } else row
                        }
                    }
                }.onFailure { failure ->
                    groupFailure(failure.message ?: "Không đổi được thông báo nhóm") {
                        if (id == active && screen == "info" &&
                            groups.firstOrNull { it.string("id") == active }?.bool("muted") != next) {
                            changeMute(active, next)
                        }
                    }
                }
                revision++
            } finally {
                pendingMuted = null
                mutePending = false
                busy = false
            }
        }
    }

    fun send(value: String, fromComposer: Boolean = false) {
        val content = value.trim()
        if (content.isBlank() || busy) return
        if (screen == "draft") {
            if (selected.size < 2) return
            write("createGroup", JsonObject().apply {
                addProperty("name", groupName.trim().ifBlank { selected.map { name(it) }.joinToString(", ") })
                add("image_url", com.google.gson.JsonNull.INSTANCE)
                add("users", JsonArray().apply { selected.filter { it != owner }.forEach { add(it) } })
                add("initial_message", JsonObject().apply {
                    addProperty("content", content); addProperty("client_token", java.util.UUID.randomUUID().toString())
                    add("intensity", com.google.gson.JsonNull.INSTANCE)
                })
            }, messageSend = true) { data ->
                val created = data.obj("group")
                val newId = created?.string("id")
                if (created == null || newId == null) groupFailure("Chưa xác nhận được nhóm mới; hãy tải lại")
                else { groups = listOf(created) + groups.filterNot { it.string("id") == newId }; id = newId; message = ""; screen = "chat" }
            }
        } else {
            val active = id ?: return
            busy = true
            sendingMessage = fromComposer
            scope.launch {
                try {
                    viewModel.sendGroupText(owner, active, content).onSuccess {
                        if (sendingMessage && id == active && message == value) message = ""
                    }.onFailure {
                        if (it is LocketXViewModel.GroupSendRecovery) sendRecovery = it
                        else groupFailure(it.message)
                    }
                    revision++
                } finally {
                    sendingMessage = false
                    busy = false
                }
            }
        }
    }

    suspend fun loadMessages(active: String, before: Long? = null) = messageLoadLock.withLock {
        if (!routeActive || id != active) return@withLock
        if (before == null && records.isEmpty()) messageLoad = LocketXViewModel.SocialLoad.Loading
        val args = JsonObject().apply {
            addProperty("group_id", active); addProperty("limit", 50)
            before?.let { addProperty("before_timestamp", it) }
            add("client_cache_options", JsonObject().apply {
                add("current_messages", JsonArray().apply { if (before == null) records.take(100).forEach { m ->
                    add(JsonObject().apply { addProperty("id", m.string("id")); addProperty("created_at", m.long("created_at")) })
                } })
            })
        }
        api.groupCall("getGroupMessages", args, owner).onSuccess { data ->
            if (id != active) return@onSuccess
            if (data.get("messages")?.isJsonArray != true) {
                if (before == null) messageLoad = LocketXViewModel.SocialLoad.Failed
                groupFailure("Phản hồi tin nhắn không hợp lệ") { revision++ }
                return@onSuccess
            }
            val incoming = data.rows("messages").mapNotNull { row ->
                val identifier = row.string("id") ?: row.string("message_id") ?: return@mapNotNull null
                if (row.string("id") == identifier) row
                else row.deepCopy().apply { addProperty("id", identifier) }
            }
            if (incoming.size != data.getAsJsonArray("messages").size()) {
                if (before == null) messageLoad = LocketXViewModel.SocialLoad.Failed
                groupFailure("Tin nhắn nhóm thiếu mã định danh") { revision++ }
                return@onSuccess
            }
            viewModel.reconcileGroupSends(owner, active, incoming)
            if (id != active || viewModel.currentUser.value.uid != owner) return@onSuccess
            val removed = data.get("removed_message_ids")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }?.toSet().orEmpty()
            records = (incoming + records).filter { it.string("id") != null && it.string("id") !in removed }
                .distinctBy { it.string("id") }.sortedByDescending { it.long("created_at") ?: 0L }
            if (before != null || cursor == null) cursor = data.long("before_timestamp")?.takeIf { before == null || it < before }
            viewModel.rememberGroupChat(owner, active, records, cursor)
            if (before == null) messageLoad = LocketXViewModel.SocialLoad.Ready
        }.onFailure {
            if (id == active) {
                if (before == null) messageLoad = LocketXViewModel.SocialLoad.Failed
                groupFailure(it.message) { revision++ }
            }
        }
    }

    val needsGroupUpdates = !startCreate || id != null
    LaunchedEffect(owner, id, revision, needsGroupUpdates, routeActive, routeSettled) {
        if (!needsGroupUpdates || !routeActive || !routeSettled) return@LaunchedEffect
        // The shared foreground listener owns the group list. On ordinary open,
        // use its existing membership snapshot and fetch only this group's messages.
        val opening = id
        if (revision == 0 && opening != null && groups.any { it.string("id") == opening }) {
            loadMessages(opening)
            return@LaunchedEffect
        }
        viewModel.refreshGroupRows(owner).onSuccess { rows ->
            groups = rows.sortedByDescending { it.long("last_updated_at") }
            val active = id
            if (active != null && groups.none { it.string("id") == active }) {
                if (initialGroupId != null) onDismiss() else { id = null; screen = "list" }
            } else if (active != null) loadMessages(active)
        }.onFailure {
            if (opening != null && id == opening) messageLoad = LocketXViewModel.SocialLoad.Failed
            groupFailure(it.message) { revision++ }
        }
    }

    // One foreground group socket is shared with the conversation list and camera.
    LaunchedEffect(owner, groupEventVersion, needsGroupUpdates, routeActive, routeSettled) {
        if (!needsGroupUpdates || !routeActive || !routeSettled || observedGroupVersion == groupEventVersion) return@LaunchedEffect
        observedGroupVersion = groupEventVersion
        val rows = sharedGroups ?: return@LaunchedEffect
        groups = rows.sortedByDescending { it.long("last_updated_at") }
        val active = id
        if (active != null && groups.none { it.string("id") == active }) {
            if (initialGroupId != null) onDismiss() else { id = null; screen = "list" }
        } else if (active != null) loadMessages(active)
    }

    fun back() {
        if (busy) return
        when (screen) {
            "list" -> onDismiss()
            "pick" -> if (startCreate) onDismiss() else screen = "list"
            "draft" -> screen = "pick"
            "info" -> screen = "chat"
            "add" -> screen = "info"
            "chat" -> if (initialGroupId != null || startCreate) onDismiss() else { id = null; screen = "list" }
            else -> onDismiss()
        }
    }

    if (screen == "pick") {
        val composeChat = startCreate && onOpenDirectChat != null
        val singleFriend = friends.firstOrNull { selected.size == 1 && it.uid in selected }
        val choices = friends.filter {
            it.uid != owner && (it.displayName.contains(query, true) || it.username.contains(query, true))
        }
        GroupMemberPickerSheet(
            friends = choices,
            selectedUids = selected,
            query = query,
            onQueryChange = { query = it },
            onToggleFriend = { f ->
                selected = if (f.uid in selected) selected - f.uid
                else if (selected.size < 15) selected + f.uid else selected
            },
            onDismiss = { back() },
            title = if (composeChat) "Trò chuyện mới" else null,
            confirmLabel = when {
                selected.isEmpty() -> if (composeChat) "Tiếp tục" else null
                composeChat && singleFriend != null -> "Trò chuyện với ${singleFriend.displayName.ifBlank { singleFriend.username }.ifBlank { "bạn bè" }}"
                composeChat -> "Nhóm mới"
                else -> "Nhóm mới (${selected.size})"
            },
            confirmEnabled = !busy && (selected.size >= 2 || (composeChat && singleFriend != null)),
            composeChatStyle = composeChat,
            closeOnConfirm = true,
            onConfirm = {
                if (composeChat && singleFriend != null) {
                    onOpenDirectChat?.invoke(singleFriend)
                } else if (selected.size >= 2) {
                    groupName = selected.joinToString(", ") { name(it) }
                    screen = "draft"
                }
            }
        )
        return
    }

    val groupContent: @Composable () -> Unit = {
        if (!embedded) com.locket.app.designsystem.components.FailureHost(priority = 10)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (sharedRouteBackground) Modifier else Modifier.background(groupChatColor))
                .chatBottomInsets()
        ) {
            when (screen) {
                "list" -> {
                    Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { back() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại", tint = Color.White)
                        }
                        Text(
                            text = "Trò chuyện nhóm",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp)
                    ) {
                        if (groups.isEmpty()) {
                            item {
                                when (groupStatus) {
                                    LocketXViewModel.SocialLoad.Loading -> com.locket.app.designsystem.components.LoadingRows()
                                    LocketXViewModel.SocialLoad.Failed -> TextButton(onClick = { revision++ }) { Text("Thử lại") }
                                    LocketXViewModel.SocialLoad.Ready -> LocketXEmptyState(Icons.Default.People, "Chưa có nhóm nào", compact = true)
                                }
                            }
                        }
                        items(groups, key = { it.string("id").orEmpty() }) { row ->
                            val rowMembers = row.rows("users").mapNotNull { it.string("user_id") }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { id = row.string("id"); screen = "chat" }
                                    .padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                GroupAvatar(
                                    imageUrl = row.string("image_url"),
                                    memberUids = rowMembers,
                                    friendsByUid = names,
                                    ownerUid = owner,
                                    modifier = Modifier.size(59.dp),
                                    containerColor = groupAvatarBackground,
                                    showRing = true,
                                    ringColor = groupAvatarRing
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title(row),
                                        color = Color.White,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = row.obj("latest_message")?.let(::text).orEmpty(),
                                        color = Color.White.copy(alpha = 0.50f),
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    Button(
                        onClick = { selected = emptySet(); query = ""; screen = "pick" },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .height(54.dp),
                        shape = RoundedCornerShape(28.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = yellow, contentColor = Color.Black)
                    ) {
                        Text("Nhóm mới", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    val density = LocalDensity.current
                    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                    var headerHeight by remember(id) { mutableStateOf(0.dp) }
                    val headerBrush = remember(groupAmbient.top) { chatTintChrome(groupAmbient.top, top = true) }
                    val header: @Composable (Modifier) -> Unit = { modifier ->
                    ChatHeader(
                        modifier = modifier,
                        background = headerBrush,
                        title = if (screen == "draft") groupName.ifBlank { "Nhóm mới" } else group?.let(::title) ?: "Nhóm",
                        onBack = { back() },
                        avatar = if (screen == "draft") null else ({
                            CompositionLocalProvider(LocalAvatarFallbackBackground provides groupChatColor) {
                                GroupAvatar(
                                    imageUrl = group?.string("image_url"),
                                    memberUids = members,
                                    friendsByUid = names,
                                    ownerUid = owner,
                                    modifier = Modifier.size(38.dp),
                                    containerColor = lerp(groupChatColor, Color.White, 0.07f)
                                )
                            }
                        }),
                        onInfo = if (screen == "draft") null else ({
                            groupName = group?.string("name").orEmpty()
                            screen = "info"
                        })
                    )
                    }

                    if (screen == "draft") {
                        header(Modifier)
                        LocketXInputField(
                            value = groupName,
                            onValueChange = { groupName = it },
                            placeholder = { Text("Tên nhóm") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    var messageViewportOrigin by remember(id) { mutableStateOf(Offset.Zero) }
                    val messageZone = ZoneId.systemDefault()
                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()
                        .onGloballyPositioned { messageViewportOrigin = it.boundsInRoot().topLeft }) {
                    LazyColumn(
                        state = messageListState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        reverseLayout = true,
                        contentPadding = PaddingValues(
                            top = if (screen == "draft") 10.dp else headerHeight.takeIf { it > 0.dp } ?: (statusInset + 84.dp),
                            bottom = 8.dp
                        )
                    ) {
                        itemsIndexed(records, key = { _, m -> m.string("id").orEmpty() },
                            contentType = { _, m ->
                                val content = m.obj("content")
                                when {
                                    content?.obj("moment") != null || content?.string("moment_id") != null ||
                                        content?.string("type") == "moment" -> "moment"
                                    content?.string("type") == "text" -> "text"
                                    else -> "system"
                                }
                            }) { index, m ->
                            val senderUid = m.string("user_id")
                            val own = senderUid == owner
                            val content = m.obj("content")
                            val embeddedMoment = content?.obj("moment")
                            val momentId = embeddedMoment?.string("canonical_uid") ?: content?.string("moment_id")
                            val momentDeleted = content?.get("moment_deleted")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true
                            val moment = if (momentDeleted) null else parseGroupMomentAttachment(embeddedMoment, id)
                                ?: momentId?.let { momentIndex[it] }?.takeIf { it.groupId == id }
                            val system = content?.string("type") !in listOf("text", "moment") && momentId == null
                            val body = content?.string("content").orEmpty()
                            val messageText = when {
                                momentDeleted -> listOf("Khoảnh khắc đã bị xóa", body).filter { it.isNotBlank() }.joinToString("\n")
                                content?.string("type") == "text" -> body
                                moment != null -> ""
                                momentId != null || content?.string("type") == "moment" -> "Khoảnh khắc"
                                else -> text(m)
                            }
                            val msgMs = normalizeGroupTimestampMs(m.long("created_at"))
                            val older = records.getOrNull(index + 1)
                            val showTimestamp = startsChatTimeBlock(msgMs,
                                older?.let { normalizeGroupTimestampMs(it.long("created_at")) }, messageZone)
                            fun isSameSender(row: JsonObject?): Boolean =
                                !system && senderUid != null && row?.string("user_id") == senderUid &&
                                    row?.obj("content")?.let { content ->
                                        content.string("type") in listOf("text", "moment") || !content.string("moment_id").isNullOrBlank() || content.obj("moment") != null
                                    } == true
                            val sameSender = isSameSender(older) && !showTimestamp
                            val newer = records.getOrNull(index - 1)
                            val endsSenderRun = !isSameSender(newer) || startsChatTimeBlock(
                                normalizeGroupTimestampMs(newer?.long("created_at")), msgMs, messageZone
                            )
                            var bubbleBounds by remember { mutableStateOf<Rect?>(null) }
                            val bubbleModifier = Modifier.onGloballyPositioned { bubbleBounds = it.boundsInRoot() }
                            val openMenu = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                groupMenu = m to bubbleBounds
                            }

                            Column(modifier = Modifier.fillMaxWidth().then(groupHeadMotion.modifierFor(m.string("id").orEmpty()))
                                .padding(top = if (older == null) 0.dp else if (sameSender && isSingleChatEmoji(messageText)) 10.dp
                                     else chatRowSpacing(sameSender, showTimestamp))) {
                                if (showTimestamp) {
                                    Text(
                                        text = formatChatTimestamp(msgMs, timeFirst = true),
                                        color = Color.White.copy(alpha = 0.65f),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 6.dp, bottom = 10.dp)
                                    )
                                }
                                if (system) {
                                    Text(
                                        text = text(m),
                                        color = Color.White.copy(alpha = 0.65f),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    )
                                } else if (own) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        GroupMessageBubble(
                                            moment, messageText, true,
                                            LocketXChatSent, bubbleModifier, openMenu
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Start,
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        val senderFriend = names[senderUid]
                                        val senderName = name(senderUid)
                                        if (endsSenderRun) Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(groupChatAvatar),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CompositionLocalProvider(LocalAvatarFallbackBackground provides groupChatColor) {
                                                AvatarAsyncImage(
                                                    model = senderFriend?.avatarUrl.orEmpty(),
                                                    contentDescription = null,
                                                    modifier = Modifier.fillMaxSize(),
                                                    name = senderName, uid = senderUid.orEmpty()
                                                )
                                            }
                                        } else Spacer(Modifier.size(32.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.widthIn(max = 260.dp)) {
                                            if (!sameSender) Text(
                                                text = senderName,
                                                color = Color.White.copy(alpha = 0.55f),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 4.dp, bottom = 3.dp)
                                            )
                                            GroupMessageBubble(
                                                moment, messageText, false,
                                                groupChatBubble, bubbleModifier, openMenu
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (cursor != null && id != null) {
                            item {
                                TextButton(
                                    onClick = {
                                        val active = id ?: return@TextButton
                                        val before = cursor ?: return@TextButton
                                        scope.launch { loadMessages(active, before) }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Tải tin cũ", color = LocketXTextDim)
                                }
                            }
                        }
                    }
                    if (screen == "chat" && records.isEmpty()) {
                        Box(Modifier.align(Alignment.Center).padding(horizontal = 16.dp)) {
                            when (messageLoad) {
                                LocketXViewModel.SocialLoad.Loading -> Unit
                                LocketXViewModel.SocialLoad.Failed -> TextButton(onClick = { revision++ }) {
                                    Text("Không tải được tin nhắn · Thử lại")
                                }
                                LocketXViewModel.SocialLoad.Ready -> LocketXEmptyState(Icons.Default.ChatBubbleOutline, "Chưa có tin nhắn", compact = true)
                            }
                        }
                    }
                    if (hasUnseenMessage) {
                        NewChatMessagePill(messageListState, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
                    }
                    if (screen != "draft") {
                        header(Modifier.align(Alignment.TopCenter)
                            .onSizeChanged { headerHeight = with(density) { it.height.toDp() } })
                    }
                    groupMenu?.let { (target, bounds) ->
                        val ownMessage = target.string("user_id") == owner
                        val messageId = target.string("id")
                        val value = target.obj("content")?.string("content").orEmpty()
                        if (records.any { it.string("id") == messageId }) {
                            ChatAnchoredMessageMenu(
                                anchor = bounds?.translate(-messageViewportOrigin),
                                isImage = target.obj("content")?.let { it.obj("moment") != null || it.string("moment_id")?.let { uid -> momentIndex[uid]?.groupId == id } == true } == true,
                                tint = lerp(groupChatColor, Color.White, 0.19f),
                                canCopy = value.isNotBlank(),
                                canReact = false,
                                selectedEmoji = null,
                                onDismiss = { groupMenu = null },
                                onCopy = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Tin nhắn", value))
                                    groupMenu = null
                                },
                                destructiveLabel = "Thu hồi",
                                destructiveIcon = Icons.Outlined.Delete,
                                onDestructiveAction = if (ownMessage && !messageId.isNullOrBlank()) {{
                                    groupMenu = null
                                    deleteCandidate = messageId
                                }} else null,
                                alignEnd = ownMessage
                            )
                        } else SideEffect { groupMenu = null }
                    }
                    }

                    if (screen == "draft") {
                        Text(
                            text = "Nhóm được tạo khi gửi tin nhắn đầu tiên.",
                            color = LocketXTextDim,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                        )
                    }

                    ChatComposer(
                        value = message,
                        onValueChange = {
                            if (it != message && screen != "draft") sendingMessage = false
                            message = it
                        },
                        onSendText = { send(it, fromComposer = true) },
                        onQuickEmoji = { send(it) },
                        onMoreEmojis = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            showEmojiSheet = true
                        },
                        sending = sendingMessage,
                        actionsBlocked = busy,
                        showQuickEmojis = screen != "draft",
                        sendOnIme = true,
                        background = groupComposerBrush,
                        compactStyle = true
                    )
                }
            }
            // Busy operations keep the existing layout; errors and confirmations are handled separately.
        }
    }

    if (embedded) {
        // Let the host drive predictive back only from the root conversation.
        // Busy operations and group subpages retain their original back behavior.
        androidx.activity.compose.BackHandler(
            enabled = routeActive && (!externalChatBack || screen != "chat" || busy)
        ) { back() }
        groupContent()
    } else {
        Dialog(
            onDismissRequest = { back() },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            val entry = com.locket.app.designsystem.motion.rememberLocketXContentEntrance(Unit)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = entry.value }) { groupContent() }
        }
    }

    if (showEmojiSheet) {
        MomentEmojiSheet(
            onDismiss = { showEmojiSheet = false },
            onPick = {
                showEmojiSheet = false
                if (!busy) send(it)
            }
        )
    }

    sendRecovery?.let { recovery ->
        LocketXDialog(
            onDismissRequest = { if (!busy) sendRecovery = null },
            title = { Text("Tin nhắn chưa xác nhận", color = Color.White) },
            text = {
                Text(if (recovery.allEntries)
                    "Nhật ký gửi nhóm đã đầy hoặc không đọc được. Hãy kiểm tra các cuộc trò chuyện trước. Bỏ toàn bộ nhật ký chưa xác nhận của tài khoản có thể khiến lần gửi sau bị trùng. Không có tin nào được tự gửi lại."
                else
                    "Lần gửi trước có thể đã thành công. Hãy kiểm tra lịch sử nhóm. Nếu bỏ theo dõi lệnh cũ, bạn có thể gửi lại thủ công, nhưng tin có thể bị trùng.")
            },
            stackActions = true,
            confirmButton = {
                DialogAction(destructive = true, enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            viewModel.retireGroupSends(recovery).onFailure { groupFailure(it.message) }
                            sendRecovery = null
                            revision++
                        } finally { busy = false }
                    }
                }) { Text(if (recovery.allEntries) "Bỏ toàn bộ nhật ký" else "Bỏ theo dõi lệnh") }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = !busy, onClick = { sendRecovery = null; revision++ }) { Text("Kiểm tra lại") }
            }
        )
    }

    // Group Info Bottom Sheet
    if (screen == "info" && group != null) {
        val infoSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val closeInfo = rememberLocketXSheetExit(infoSheetState)
        val serverMuted = group.bool("muted") ?: false
        val isMuted = pendingMuted ?: serverMuted
        // Use the very same resolved route tint as the group conversation,
        // not the retained Home/Moment avatar palette behind the chat route.
        val sheetBackground = groupChatColor.copy(alpha = 1f)
        // Keep all sheet surfaces in this chat's tonal family.
        val sheetSurface = lerp(sheetBackground, Color.White, 0.07f)
        val sheetRing = lerp(sheetBackground, Color.White, 0.17f)
        val sheetHandle = lerp(sheetBackground, Color.White, 0.24f)
        val sheetMuted = lerp(sheetBackground, Color.White, 0.50f)

        LocketXVerticalModalBottomSheet(
            onDismissRequest = { back() },
            sheetState = infoSheetState,
            containerColor = sheetBackground,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            handleColor = sheetHandle
        ) {
            CompositionLocalProvider(LocalAvatarFallbackBackground provides sheetBackground) {
            com.locket.app.designsystem.components.FailureHost(priority = 20)
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.95f)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Spacer(modifier = Modifier.height(6.dp))
                        GroupAvatar(
                            imageUrl = group.string("image_url"),
                            memberUids = members,
                            friendsByUid = names,
                            ownerUid = owner,
                            modifier = Modifier.size(104.dp),
                            containerColor = sheetSurface
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = title(group),
                                color = Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            IconButton(
                                onClick = {
                                    groupName = group.string("name") ?: title(group)
                                    editNameOpen = true
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "Đổi tên nhóm",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }

                // "Mời" section
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                closeInfo {
                                    selected = emptySet()
                                    query = ""
                                    screen = "add"
                                }
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.size(44.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawCircle(
                                    color = sheetHandle,
                                    style = Stroke(
                                        width = 1.5.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
                                    )
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Mời",
                                tint = sheetMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Mời",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Người mới có thể xem các tin nhắn trước đó",
                                color = sheetMuted,
                                fontSize = 13.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }

                // Member rows
                items(members, key = { it }) { uid ->
                    val memberFriend = names[uid]
                    val memberAvatar = if (uid == owner) currentUser.profilePictureUrl else memberFriend?.avatarUrl.orEmpty()
                    GroupInfoMemberRow(
                        name = name(uid),
                        avatarUrl = memberAvatar,
                        uid = uid,
                        ringColor = sheetRing,
                        actionColor = sheetSurface,
                        onMoreClick = { memberMenuUid = uid }
                    )
                }

                // Bottom settings card
                item {
                    Spacer(modifier = Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(sheetSurface)
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsOff,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                text = "Tắt thông báo nhóm",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = isMuted,
                                enabled = !busy && !mutePending && id != null,
                                onCheckedChange = { next ->
                                    val active = id ?: return@Switch
                                    if (busy || mutePending) return@Switch
                                    changeMute(active, next)
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = lerp(sheetBackground, Color.White, 0.35f),
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = sheetRing,
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = !busy && id != null) { leaveConfirm = true }
                                .padding(vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Undo,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(
                                text = "Rời nhóm",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
            }
        }
    }

    // Add-to-Group Bottom Sheet
    if (screen == "add") {
        val choices = friends.filter {
            it.uid != owner &&
                it.uid !in members &&
                (it.displayName.contains(query, true) || it.username.contains(query, true))
        }
        CompositionLocalProvider(LocalAvatarFallbackBackground provides groupChatColor) {
            GroupMemberPickerSheet(
                friends = choices,
                selectedUids = selected,
                query = query,
                onQueryChange = { query = it },
                onToggleFriend = { f ->
                    selected = if (f.uid in selected) selected - f.uid else selected + f.uid
                },
                onDismiss = { back() },
                title = "Thêm vào nhóm",
                confirmLabel = "Thêm vào nhóm",
                confirmEnabled = !busy && selected.isNotEmpty(),
                onConfirmWithExit = { exit ->
                    val active = id ?: return@GroupMemberPickerSheet
                    val targets = selected.toList()
                    if (targets.isEmpty() || busy) return@GroupMemberPickerSheet
                    busy = true
                    scope.launch {
                        try {
                            for (uid in targets) {
                                api.groupCall(
                                    "groupUserOp",
                                    JsonObject().apply {
                                        addProperty("type", "addUser")
                                        addProperty("group_id", active)
                                        addProperty("user_id", uid)
                                    },
                                    owner
                                ).onFailure { groupFailure(it.message) }
                            }
                            revision++
                            selected = emptySet()
                            exit { screen = "info" }
                        } finally {
                            busy = false
                        }
                    }
                }
            )
        }
    }

    if (editNameOpen && id != null) {
        LocketXDialog(
            onDismissRequest = { if (!busy) editNameOpen = false },
            title = { Text("Đổi tên nhóm", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                LocketXInputField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    placeholder = { Text("Tên nhóm") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                DialogAction(
                    enabled = !busy && groupName.isNotBlank(),
                    onClick = {
                        val active = id ?: return@DialogAction
                        editNameOpen = false
                        write("updateGroup", JsonObject().apply {
                            addProperty("group_id", active)
                            addProperty("name", groupName.trim())
                        })
                    }
                ) { Text("Lưu", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                DialogAction(secondary = true, onClick = { editNameOpen = false }) { Text("Hủy") }
            }
        )
    }

    memberMenuUid?.let { uid ->
        val isSelf = uid == owner
        LocketXDialog(
            onDismissRequest = { memberMenuUid = null },
            title = { Text(name(uid), color = Color.White, fontWeight = FontWeight.Bold) },
            confirmButton = {
                if (isSelf) {
                    DialogAction(destructive = true, onClick = { memberMenuUid = null; leaveConfirm = true }) {
                        Text("Rời nhóm")
                    }
                } else {
                    DialogAction(destructive = true,
                        enabled = !busy && id != null,
                        onClick = {
                            val active = id ?: return@DialogAction
                            memberMenuUid = null
                            write("groupUserOp", JsonObject().apply {
                                addProperty("type", "removeUser")
                                addProperty("group_id", active)
                                addProperty("user_id", uid)
                            })
                        }
                    ) { Text("Xóa khỏi nhóm") }
                }
            },
            dismissButton = {
                DialogAction(secondary = true, onClick = { memberMenuUid = null }) { Text("Đóng") }
            }
        )
    }

    androidx.activity.compose.BackHandler(enabled = groupMenu != null && screen == "chat") { groupMenu = null }

    deleteCandidate?.let { messageId ->
        LocketXDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("Thu hồi tin nhắn?", color = Color.White) },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = !busy,
                    onClick = {
                        val active = id ?: return@DialogAction
                        deleteCandidate = null
                        write("groupChatOp", JsonObject().apply {
                            addProperty("type", "deleteMessage")
                            addProperty("group_id", active)
                            addProperty("message_id", messageId)
                        }) {
                            records = records.filterNot { it.string("id") == messageId }
                            viewModel.forgetGroupChat(owner, active)
                        }
                    }
                ) { Text("Thu hồi") }
            },
            dismissButton = {
                DialogAction(secondary = true, onClick = { deleteCandidate = null }) { Text("Hủy") }
            }
        )
    }

    if (leaveConfirm) {
        LocketXDialog(
            onDismissRequest = { leaveConfirm = false },
            title = { Text("Rời nhóm?", color = Color.White) },
            text = { Text("Bạn sẽ không còn nhận tin nhắn từ nhóm này.", color = LocketXTextDim) },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = !busy,
                    onClick = {
                        val active = id ?: return@DialogAction
                        leaveConfirm = false
                        write("groupUserOp", JsonObject().apply {
                            addProperty("type", "removeUser")
                            addProperty("group_id", active)
                            addProperty("user_id", owner)
                            addProperty("timestamp", System.currentTimeMillis())
                            addProperty("fully_remove_self", true)
                        }) {
                            groups = groups.filterNot { it.string("id") == active }
                            viewModel.forgetGroupChat(owner, active)
                            if (initialGroupId != null) onDismiss() else { id = null; screen = "list" }
                        }
                    }
                ) { Text("Rời nhóm") }
            },
            dismissButton = {
                DialogAction(secondary = true, onClick = { leaveConfirm = false }) { Text("Hủy") }
            }
        )
    }
}
