package com.locket.app.ui.screens

import com.locket.app.ui.normalizeGroupTimestampMs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.locket.app.model.Friend
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.ui.components.LocalAvatarFallbackBackground
import androidx.compose.ui.graphics.lerp
import com.locket.app.ui.components.ChatHeader
import com.locket.app.ui.components.ChatComposer
import com.locket.app.ui.components.ChatMessageContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import com.locket.app.ui.components.chatBottomInsets
import androidx.compose.ui.draw.clipToBounds
import com.locket.app.ui.components.GroupAvatar
import com.locket.app.ui.components.GroupInfoMemberRow
import com.locket.app.ui.components.GroupMemberPickerSheet
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.ui.theme.LocketAvatarBg
import com.locket.app.ui.theme.locketTextStyle
import com.locket.app.ui.theme.LocketModalBg
import com.locket.app.ui.theme.ambientOverlayColor
import com.locket.app.ui.theme.LocketYellow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Date
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private fun JsonObject.string(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.rows(key: String): List<JsonObject> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
private fun JsonObject.long(key: String): Long? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asLong }.getOrNull() }
private fun JsonObject.bool(key: String): Boolean? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let { runCatching { it.asBoolean }.getOrNull() }

private fun formatGroupTimestamp(createdAtMs: Long): String {
    if (createdAtMs <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(createdAtMs).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(createdAtMs))
    return when (date) {
        today -> "Hôm nay, $time"
        today.minusDays(1) -> "Hôm qua, $time"
        else -> SimpleDateFormat("HH:mm d 'thg' M", Locale.getDefault()).format(Date(createdAtMs))
    }
}

@Composable
private fun SocialStatus(loading: Boolean, error: String?, empty: Boolean, emptyText: String) {
    if (loading) Spacer(Modifier.height(40.dp))
    else if (error != null) com.locket.app.ui.components.FailureDetails(error, color = MaterialTheme.colorScheme.error)
    else if (empty) Text(emptyText)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun GroupsBrowseDialog(
    viewModel: LocketViewModel,
    owner: String,
    friends: List<Friend>,
    startCreate: Boolean = false,
    initialGroupId: String? = null,
    onOpenDirectChat: ((Friend) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val api = viewModel.apiClient
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val yellow = LocketYellow
    // Use the retained Home/Moment palette, just as direct chat does.
    val avatarAmbient = LocalAvatarFallbackBackground.current
    val avatarBackground = avatarAmbient ?: LocketAvatarBg
    val groupAvatarBackground = avatarAmbient?.let { lerp(it, Color.White, 0.04f) } ?: Color(0xFF1F1F21)
    val groupAvatarRing = avatarAmbient?.let { lerp(it, Color.White, 0.18f) } ?: com.locket.app.ui.theme.LocketSheetSurface
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    val sharedGroups by viewModel.groupRows.collectAsStateWithLifecycle()
    val groupEventVersion by viewModel.groupEventVersion.collectAsStateWithLifecycle()
    var observedGroupVersion by remember(owner) { mutableLongStateOf(groupEventVersion) }
    var groups by remember(owner) { mutableStateOf(sharedGroups.orEmpty().sortedByDescending { it.long("last_updated_at") }) }
    var id by remember(owner, initialGroupId) { mutableStateOf(initialGroupId) }
    var records by remember(owner, id) { mutableStateOf<List<JsonObject>>(emptyList()) }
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
    var deleteCandidate by remember(owner, id) { mutableStateOf<String?>(null) }
    var leaveConfirm by remember(owner, id) { mutableStateOf(false) }
    var editNameOpen by remember(owner, id) { mutableStateOf(false) }
    var memberMenuUid by remember(owner, id) { mutableStateOf<String?>(null) }
    var showEmojiSheet by remember { mutableStateOf(false) }
    var mutePending by remember(owner, id) { mutableStateOf(false) }
    var cursor by remember(owner, id) { mutableStateOf<Long?>(null) }

    val shownThrough = if (screen == "chat") records.firstOrNull()?.let {
        normalizeGroupTimestampMs(it.long("created_at"))
    } ?: 0L else 0L
    LaunchedEffect(owner, id, shownThrough) {
        val active = id ?: return@LaunchedEffect
        if (shownThrough > 0) viewModel.recordGroupRead(owner, active, shownThrough)
    }

    DisposableEffect(owner, id, screen) {
        val entry = id?.takeIf { screen == "chat" || screen == "info" }?.let {
            com.locket.app.push.ActivePushGroup.Entry(owner, it)
        }
        if (entry != null) com.locket.app.push.ActivePushGroup.current = entry
        onDispose {
            if (entry != null && com.locket.app.push.ActivePushGroup.current == entry) {
                com.locket.app.push.ActivePushGroup.current = null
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
    val names = rememberGroupMemberProfiles(viewModel, owner, friends, groups, historicalUids)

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
            "groupNameChanged" -> "Đã đổi tên nhóm: ${c.string("name").orEmpty()}"
            "groupImageChanged" -> "Đã thay đổi ảnh nhóm"
            else -> if (c.string("moment_id") != null) "Khoảnh khắc" else ""
        }
    }

    fun groupFailure(reason: String?, retry: (() -> Unit)? = null) {
        com.locket.app.ui.components.reportFailure(reason ?: "Không thực hiện được thao tác nhóm",
            title = "Thao tác nhóm thất bại", onRetry = retry)
    }

    fun write(endpoint: String, args: JsonObject, done: (JsonObject) -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                api.groupCall(endpoint, args, owner).onSuccess { done(it) }
                    .onFailure { groupFailure(it.message) }
                // Reconcile even when the acknowledgement is ambiguous.
                revision++
            } finally { busy = false }
        }
    }

    fun changeMute(active: String, next: Boolean) {
        if (busy || mutePending || id != active || screen != "info") return
        mutePending = true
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
                mutePending = false
                busy = false
            }
        }
    }

    fun send(value: String) {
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
            }) { data ->
                val created = data.obj("group")
                val newId = created?.string("id")
                if (created == null || newId == null) groupFailure("Chưa xác nhận được nhóm mới; hãy tải lại")
                else { groups = listOf(created) + groups.filterNot { it.string("id") == newId }; id = newId; message = ""; screen = "chat" }
            }
        } else {
            val active = id ?: return
            write("groupChatOp", JsonObject().apply {
                addProperty("type", "sendMessage"); addProperty("group_id", active)
                addProperty("client_token", java.util.UUID.randomUUID().toString())
                add("intensity", com.google.gson.JsonNull.INSTANCE); addProperty("message", content)
            }) { message = "" }
        }
    }

    suspend fun loadMessages(active: String, before: Long? = null) {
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
            if (data.get("messages")?.isJsonArray != true) { groupFailure("Phản hồi tin nhắn không hợp lệ") { revision++ }; return@onSuccess }
            val removed = data.get("removed_message_ids")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }?.toSet().orEmpty()
            records = (data.rows("messages") + records).filter { it.string("id") != null && it.string("id") !in removed }
                .distinctBy { it.string("id") }.sortedByDescending { it.long("created_at") ?: 0L }
            if (before != null || cursor == null) cursor = data.long("before_timestamp")?.takeIf { before == null || it < before }
        }.onFailure { if (id == active) groupFailure(it.message) { revision++ } }
    }

    val needsGroupUpdates = !startCreate || id != null
    LaunchedEffect(owner, id, revision, needsGroupUpdates) {
        if (!needsGroupUpdates) return@LaunchedEffect
        viewModel.refreshGroupRows(owner).onSuccess { rows ->
            groups = rows.sortedByDescending { it.long("last_updated_at") }
            val active = id
            if (active != null && groups.none { it.string("id") == active }) {
                if (initialGroupId != null) onDismiss() else { id = null; screen = "list" }
            } else if (active != null) loadMessages(active)
        }.onFailure { groupFailure(it.message) { revision++ } }
    }

    // One foreground group socket is shared with the conversation list and camera.
    LaunchedEffect(owner, groupEventVersion, needsGroupUpdates) {
        if (!needsGroupUpdates || observedGroupVersion == groupEventVersion) return@LaunchedEffect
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
            title = null,
            confirmLabel = when {
                selected.isEmpty() -> null
                composeChat && singleFriend != null -> "Trò chuyện với ${singleFriend.displayName.ifBlank { singleFriend.username }.ifBlank { "bạn bè" }}"
                else -> "Nhóm mới (${selected.size})"
            },
            confirmEnabled = !busy && (selected.size >= 2 || (composeChat && singleFriend != null)),
            composeChatStyle = composeChat,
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

    Dialog(
        onDismissRequest = { back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        com.locket.app.ui.components.FailureHost(priority = 10)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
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
                                Text(
                                    text = "Giới thiệu nhóm!\nTạo nhóm cùng những người bạn.",
                                    color = Color(0xFF8E8E93),
                                    modifier = Modifier.padding(20.dp)
                                )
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
                    val headerBrush = remember {
                        Brush.verticalGradient(
                            0f to Color.Black,
                            0.2667f to Color.Black.copy(alpha = 0.823f),
                            0.4667f to Color.Black.copy(alpha = 0.676f),
                            0.6667f to Color.Black.copy(alpha = 0.52f),
                            0.8667f to Color.Black.copy(alpha = 0.18f),
                            1f to Color.Transparent
                        )
                    }
                    val header: @Composable (Modifier) -> Unit = { modifier ->
                    ChatHeader(
                        modifier = modifier,
                        background = headerBrush,
                        title = if (screen == "draft") groupName.ifBlank { "Nhóm mới" } else group?.let(::title) ?: "Nhóm",
                        onBack = { back() },
                        avatar = if (screen == "draft") null else ({
                            GroupAvatar(
                                imageUrl = group?.string("image_url"),
                                memberUids = members,
                                friendsByUid = names,
                                ownerUid = owner,
                                modifier = Modifier.size(42.dp),
                                containerColor = groupAvatarBackground
                            )
                        }),
                        onInfo = if (screen == "draft") null else ({
                            groupName = group?.string("name").orEmpty()
                            screen = "info"
                        })
                    )
                    }

                    if (screen == "draft") {
                        header(Modifier)
                        LocketInputField(
                            value = groupName,
                            onValueChange = { groupName = it },
                            placeholder = { Text("Tên nhóm") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        reverseLayout = true,
                        contentPadding = PaddingValues(
                            top = if (screen == "draft") 10.dp else headerHeight.takeIf { it > 0.dp } ?: (statusInset + 84.dp),
                            bottom = 8.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(records, key = { _, m -> m.string("id").orEmpty() }) { index, m ->
                            val senderUid = m.string("user_id")
                            val own = senderUid == owner
                            val system = m.obj("content")?.string("type") != "text"
                            val msgMs = normalizeGroupTimestampMs(m.long("created_at"))
                            val older = records.getOrNull(index + 1)
                            val olderMs = normalizeGroupTimestampMs(older?.long("created_at"))
                            val zone = ZoneId.systemDefault()
                            val showTimestamp = msgMs > 0L && (
                                older == null ||
                                    olderMs <= 0L ||
                                    (msgMs - olderMs) >= 15 * 60_000L ||
                                    Instant.ofEpochMilli(msgMs).atZone(zone).toLocalDate() !=
                                        Instant.ofEpochMilli(olderMs).atZone(zone).toLocalDate()
                                )

                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (showTimestamp) {
                                    Text(
                                        text = formatGroupTimestamp(msgMs),
                                        color = Color(0xFF8E8E93),
                                        fontSize = 12.sp,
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
                                        color = Color(0xFF8E8E93),
                                        fontSize = 12.sp,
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
                                        ChatMessageContent(
                                            text = text(m),
                                            own = true,
                                            background = Color(0xFFF2F0EF),
                                            onLongClick = { deleteCandidate = m.string("id") }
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
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(avatarBackground),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AvatarAsyncImage(
                                                model = senderFriend?.avatarUrl.orEmpty(),
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                name = senderName, uid = senderUid.orEmpty()
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.widthIn(max = 260.dp)) {
                                            Text(
                                                text = senderName,
                                                color = Color(0xFF9E9E9E),
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 4.dp, bottom = 3.dp)
                                            )
                                            ChatMessageContent(
                                                text = text(m),
                                                own = false,
                                                background = Color(0xFF262628)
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
                                    Text("Tải tin cũ", color = Color(0xFF8E8E93))
                                }
                            }
                        }
                    }
                    if (screen != "draft") {
                        header(Modifier.align(Alignment.TopCenter)
                            .onSizeChanged { headerHeight = with(density) { it.height.toDp() } })
                    }
                    }

                    if (screen == "draft") {
                        Text(
                            text = "Nhóm được tạo khi gửi tin nhắn đầu tiên.",
                            color = Color(0xFF8E8E93),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                        )
                    }

                    ChatComposer(
                        value = message,
                        onValueChange = { message = it },
                        onSendText = { send(it) },
                        onQuickEmoji = { send(it) },
                        onMoreEmojis = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            showEmojiSheet = true
                        },
                        sending = busy,
                        showQuickEmojis = screen == "chat",
                        sendOnIme = true
                    )
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = yellow)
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

    // Group Info Bottom Sheet
    if (screen == "info" && group != null) {
        val infoSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val serverMuted = group.bool("muted") ?: false
        val isMuted = serverMuted
        val sheetBackground = avatarAmbient ?: Color(0xFF0E0E10)
        // Opaque tonal surfaces derived from the existing Home/Moment color.
        val sheetSurface = lerp(sheetBackground, Color.White, 0.07f)
        val sheetAvatar = lerp(sheetBackground, Color.White, 0.13f)
        val sheetRing = lerp(sheetBackground, Color.White, 0.17f)
        val sheetHandle = lerp(sheetBackground, Color.White, 0.24f)
        val sheetMuted = lerp(sheetBackground, Color.White, 0.50f)

        ModalBottomSheet(
            onDismissRequest = { back() },
            sheetState = infoSheetState,
            containerColor = sheetBackground,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 10.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(sheetHandle)
                )
            }
        ) {
            CompositionLocalProvider(LocalAvatarFallbackBackground provides sheetAvatar) {
            com.locket.app.ui.components.FailureHost(priority = 20)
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
                                selected = emptySet()
                                query = ""
                                screen = "add"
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
                        if (mutePending) {
                            Text("Đang cập nhật…", color = sheetMuted, fontSize = 12.sp,
                                modifier = Modifier.padding(start = 38.dp, bottom = 6.dp))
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
            onConfirm = {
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
                        screen = "info"
                    } finally {
                        busy = false
                    }
                }
            }
        )
    }

    if (editNameOpen && id != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) editNameOpen = false },
            containerColor = LocketModalBg,
            title = { Text("Đổi tên nhóm", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                LocketInputField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    placeholder = { Text("Tên nhóm") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && groupName.isNotBlank(),
                    onClick = {
                        val active = id ?: return@TextButton
                        editNameOpen = false
                        write("updateGroup", JsonObject().apply {
                            addProperty("group_id", active)
                            addProperty("name", groupName.trim())
                        })
                    }
                ) { Text("Lưu", color = yellow, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { editNameOpen = false }) { Text("Hủy", color = Color.White) }
            }
        )
    }

    memberMenuUid?.let { uid ->
        val isSelf = uid == owner
        AlertDialog(
            onDismissRequest = { memberMenuUid = null },
            containerColor = LocketModalBg,
            title = { Text(name(uid), color = Color.White, fontWeight = FontWeight.Bold) },
            confirmButton = {
                if (isSelf) {
                    TextButton(onClick = { memberMenuUid = null; leaveConfirm = true }) {
                        Text("Rời nhóm", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(
                        enabled = !busy && id != null,
                        onClick = {
                            val active = id ?: return@TextButton
                            memberMenuUid = null
                            write("groupUserOp", JsonObject().apply {
                                addProperty("type", "removeUser")
                                addProperty("group_id", active)
                                addProperty("user_id", uid)
                            })
                        }
                    ) { Text("Xóa khỏi nhóm", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = {
                TextButton(onClick = { memberMenuUid = null }) { Text("Đóng", color = Color.White) }
            }
        )
    }

    deleteCandidate?.let { messageId ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = LocketModalBg,
            title = { Text("Thu hồi tin nhắn?", color = Color.White) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val active = id ?: return@TextButton
                        deleteCandidate = null
                        write("groupChatOp", JsonObject().apply {
                            addProperty("type", "deleteMessage")
                            addProperty("group_id", active)
                            addProperty("message_id", messageId)
                        }) { records = records.filterNot { it.string("id") == messageId } }
                    }
                ) { Text("Thu hồi", color = yellow) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("Hủy", color = Color.White) }
            }
        )
    }

    if (leaveConfirm) {
        AlertDialog(
            onDismissRequest = { leaveConfirm = false },
            containerColor = LocketModalBg,
            title = { Text("Rời nhóm?", color = Color.White) },
            text = { Text("Bạn sẽ không còn nhận tin nhắn từ nhóm này.", color = Color(0xFF8E8E93)) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val active = id ?: return@TextButton
                        leaveConfirm = false
                        write("groupUserOp", JsonObject().apply {
                            addProperty("type", "removeUser")
                            addProperty("group_id", active)
                            addProperty("user_id", owner)
                            addProperty("timestamp", System.currentTimeMillis())
                            addProperty("fully_remove_self", true)
                        }) {
                            groups = groups.filterNot { it.string("id") == active }
                            if (initialGroupId != null) onDismiss() else { id = null; screen = "list" }
                        }
                    }
                ) { Text("Rời nhóm", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { leaveConfirm = false }) { Text("Hủy", color = Color.White) }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RollcallBrowseDialog(viewModel: LocketViewModel, owner: String, friends: List<Friend>,
    initialPostUid: String? = null, ambientBase: Color? = null, onDismiss: () -> Unit) {
    val dialogBackground = ambientOverlayColor(ambientBase ?: LocalAvatarFallbackBackground.current, Color(0xFF202023), 0.05f)
    val (today, _) = rememberHistoryDate()
    val weekStart = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    val week = weekStart.get(WeekFields.ISO.weekOfWeekBasedYear())
    val year = weekStart.get(WeekFields.ISO.weekBasedYear())
    val weekLabel = remember(weekStart) {
        val format = java.time.format.DateTimeFormatter.ofPattern("dd/MM")
        "Tuần này · ${weekStart.format(format)} – ${weekStart.plusDays(6).format(format)}"
    }
    var pendingPost by remember(owner, initialPostUid, weekStart) { mutableStateOf(initialPostUid) }
    var targetMissing by remember(owner, initialPostUid, weekStart) { mutableStateOf(false) }
    val rollcallListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var refresh by remember(owner, weekStart) { mutableIntStateOf(0) }
    var posts by remember(owner, weekStart) { mutableStateOf<List<JsonObject>>(emptyList()) }
    var error by remember(owner, weekStart) { mutableStateOf<String?>(null) }
    var loading by remember(owner, weekStart) { mutableStateOf(true) }
    val names = remember(friends) { friends.associateBy { it.uid } }
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    var selectedPhotos by remember(owner, weekStart) { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var selectionError by remember(owner, weekStart) { mutableStateOf<String?>(null) }
    var commentPost by remember(owner, weekStart) { mutableStateOf<JsonObject?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { result ->
        if (result.isNotEmpty()) {
            val distinct = result.distinct()
            if (result.size == 2 && distinct.size == 2) {
                selectedPhotos = distinct
                selectionError = null
            } else {
                selectedPhotos = emptyList()
                selectionError = "Vui lòng chọn đúng 2 ảnh."
            }
        }
    }
    fun pickPhotos() {
        selectionError = null
        try {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            selectionError = "Không mở được thư viện ảnh."
        }
    }

    LaunchedEffect(owner, weekStart, refresh, initialPostUid) {
        loading = true
        error = null
        try {
            // Only request the current calendar week. Never probe or display previous weeks.
            val args = JsonObject().apply {
                addProperty("week_of_year", week)
                addProperty("year", year)
                addProperty("source", "feed")
            }
            val rows = viewModel.apiClient.fetchSocialData("getRollcallPosts", args, owner)
                .getOrThrow().rows("posts")
            posts = rows.filter { row ->
                val rowWeek = row.long("week_of_year") ?: row.string("week_of_year")?.toLongOrNull()
                val rowYear = row.long("year") ?: row.string("year")?.toLongOrNull()
                (rowWeek == null || rowWeek == week.toLong()) &&
                    (rowYear == null || rowYear == year.toLong())
            }
            targetMissing = pendingPost != null && posts.none { it.string("uid") == pendingPost }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Không tải được Rollcall" }
        finally { loading = false }
    }
    LaunchedEffect(posts, pendingPost) {
        val target = pendingPost ?: return@LaunchedEffect
        val index = posts.indexOfFirst { it.string("uid") == target }
        if (index >= 0) {
            rollcallListState.scrollToItem(index)
            pendingPost = null
            targetMissing = false
        }
    }

    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
            val dialogHeight = minOf(maxHeight * 0.86f, 680.dp)
            Surface(
                modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = dialogBackground,
                contentColor = Color.White
            ) {
                Column(Modifier.fillMaxWidth().heightIn(max = dialogHeight).padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Box(Modifier.fillMaxWidth().height(54.dp)) {
                        IconButton(enabled = owner.isNotBlank(), onClick = { pickPhotos() },
                            modifier = Modifier.align(Alignment.CenterStart).size(44.dp)) {
                            Icon(Icons.Default.FileUpload, "Đăng Rollcall",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp))
                        }
                        Column(Modifier.align(Alignment.Center).padding(horizontal = 46.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Rollcall", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                            Text(weekLabel, color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterEnd).size(44.dp)) {
                            Icon(Icons.Default.Close, "Đóng Rollcall",
                                tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    selectionError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    if (targetMissing && !loading && posts.isNotEmpty()) {
                        Text("Bài từ thông báo không có trong tuần này.", color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            textAlign = TextAlign.Center)
                    }
                    if (posts.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center) {
                            when {
                                loading -> CircularProgressIndicator(Modifier.size(28.dp), color = LocketYellow)
                                error != null -> com.locket.app.ui.components.FailureDetails(error.orEmpty(), color = MaterialTheme.colorScheme.error,
                                    onRetry = { refresh++ })
                                else -> Text("Chưa có Rollcall trong tuần này",
                                    color = Color.White.copy(alpha = 0.62f), fontSize = 15.sp,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    } else {
                         if (error != null) com.locket.app.ui.components.FailureDetails(error.orEmpty(), color = MaterialTheme.colorScheme.error,
                            onRetry = { refresh++ })
                        LazyColumn(Modifier.weight(1f, fill = false), state = rollcallListState,
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp)) {
                            items(posts, key = { it.string("uid") ?: it.toString() }) { post ->
                                val uid = post.string("user_id") ?: post.string("user").orEmpty()
                                val friend = names[uid]
                                val name = if (uid == owner) "Bạn" else friend?.displayName?.ifBlank { friend.username }.orEmpty().ifBlank { "Bạn bè" }
                                Box(Modifier.animateItem(
                                    fadeInSpec = androidx.compose.animation.core.tween(150),
                                    placementSpec = null,
                                    fadeOutSpec = androidx.compose.animation.core.tween(120)
                                )) {
                                    RollcallFloatingCard(post, name,
                                        if (uid == owner) currentUser.profilePictureUrl else friend?.avatarUrl.orEmpty(),
                                        uid, onComments = { commentPost = post })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (selectedPhotos.size == 2) {
        RollcallUploadPreview(selectedPhotos, onPickAgain = {
            selectedPhotos = emptyList()
            pickPhotos()
        }, onDismiss = { selectedPhotos = emptyList() })
    }
    commentPost?.let { initial ->
        val post = initial.string("uid")?.let { id -> posts.firstOrNull { it.string("uid") == id } } ?: initial
        RollcallCommentsSheet(post, owner, friends, currentUser.displayName, currentUser.profilePictureUrl,
            onDismiss = { commentPost = null })
    }
}

@Composable
private fun RollcallFloatingCard(post: JsonObject, name: String, avatarUrl: String, uid: String,
    onComments: () -> Unit) {
    val photos = remember(post) {
        post.rows("items").mapNotNull { item ->
            sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                .mapNotNull { item.string(it) }.firstOrNull { it.startsWith("https://") }
        }
    }
    val comments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray?.size()
    val reactions = post.get("reactions")?.takeIf { it.isJsonArray }?.asJsonArray?.size()
    val date = remember(post) {
        val seconds = post.get("created_at")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.string("_seconds")?.toLongOrNull()
        seconds?.let { runCatching {
            Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
        }.getOrNull() }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (photos.isNotEmpty()) {
            val pager = rememberPagerState(pageCount = { photos.size })
            val scope = rememberCoroutineScope()
            val shape = RoundedCornerShape(28.dp)
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(top = 20.dp, bottom = 4.dp).aspectRatio(1f)) {
                if (photos.size > 1) {
                    val behind = (pager.currentPage + 1) % photos.size
                    MediaAsyncImage(photos[behind], null,
                        Modifier.fillMaxSize().padding(horizontal = 8.dp)
                            .offset(y = (-15).dp).rotate(-4f)
                            .clip(shape).background(LocketAvatarBg),
                        contentScale = ContentScale.Crop)
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().shadow(8.dp, shape).clip(shape)
                    .background(LocketAvatarBg), beyondViewportPageCount = 1) { page ->
                    MediaAsyncImage(photos[page], "Ảnh ${page + 1} của $name",
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Text("${pager.currentPage + 1} / ${photos.size}", color = Color.White,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .42f)).padding(horizontal = 10.dp, vertical = 5.dp))
                if (photos.size > 1) {
                    Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .38f)).padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val first = (pager.currentPage - 2).coerceIn(0, (photos.size - 5).coerceAtLeast(0))
                        for (index in first until minOf(first + 5, photos.size)) {
                            Box(Modifier.size(if (index == pager.currentPage) 8.dp else 6.dp)
                                .clip(CircleShape).background(Color.White.copy(alpha = if (index == pager.currentPage) 1f else .48f))
                                .clickable { scope.launch { pager.animateScrollToPage(index) } })
                        }
                    }
                }
            }
        } else Text("Không có ảnh hiển thị", color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(LocketAvatarBg)) {
                AvatarAsyncImage(avatarUrl, null, Modifier.fillMaxSize(), name = name, uid = uid)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                date?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
            }
            if (reactions != null && reactions > 0) Text("$reactions cảm xúc · ", fontSize = 12.sp,
                color = Color.White.copy(alpha = .64f))
            TextButton(onClick = onComments, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(comments?.let { "$it bình luận" } ?: "Bình luận", fontSize = 12.sp,
                    color = Color.White.copy(alpha = .72f))
            }
        }
    }
}

/** The picker enforces exactly two distinct images before entering this preview.
 * Publishing remains unavailable until the Rollcall upload contract is verified. */
@Composable
private fun RollcallUploadPreview(photos: List<android.net.Uri>, onPickAgain: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Đăng Rollcall") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    photos.forEachIndexed { index, uri ->
                        MediaAsyncImage(uri, "Ảnh ${index + 1}",
                            Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(18.dp)),
                            contentScale = ContentScale.Crop)
                    }
                }
                Text("Đã chọn 2 ảnh. Chưa hỗ trợ đăng Rollcall.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        },
        confirmButton = { Button(onClick = {}, enabled = false) { Text("Đăng") } },
        dismissButton = { TextButton(onClick = onPickAgain) { Text("Chọn lại") } }
    )
}

/** Read the server-provided comments only. Writes are deliberately disabled until verified. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RollcallCommentsSheet(post: JsonObject, owner: String, friends: List<Friend>,
    ownName: String, ownAvatar: String, onDismiss: () -> Unit) {
    val rawComments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray
    val comments = post.rows("comments")
    val names = remember(friends) { friends.associateBy { it.uid } }
    val sheetColor = Color(0xFF242424)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetColor,
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.72f)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(rawComments?.size()?.let { "$it bình luận" } ?: "Bình luận",
                fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            if (comments.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (rawComments?.size() == 0) "Chưa có bình luận" else "Chưa tải được nội dung bình luận",
                        color = Color.White.copy(alpha = .6f), fontSize = 14.sp)
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
                    contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(comments) { comment ->
                        val uid = comment.string("user_id") ?: comment.string("user_uid") ?: comment.string("user")
                        val friend = uid?.let(names::get)
                        val name = if (uid == owner) ownName.ifBlank { "Bạn" }
                            else friend?.displayName?.ifBlank { friend.username }
                                ?: "Không rõ người gửi"
                        val avatar = if (uid == owner) ownAvatar else friend?.avatarUrl.orEmpty()
                        val body = comment.string("body")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(40.dp).clip(CircleShape).background(LocketAvatarBg)) {
                                AvatarAsyncImage(avatar, null, Modifier.fillMaxSize(), name = name, uid = uid.orEmpty())
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
                                Text(body ?: "Không đọc được bình luận", fontSize = 15.sp,
                                    color = Color.White, modifier = Modifier.clip(RoundedCornerShape(20.dp))
                                        .background(Color(0xFF3D3D3D)).padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                            IconButton(onClick = {}, enabled = false) {
                                Icon(Icons.Outlined.FavoriteBorder, "Thích bình luận")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(Color(0xFF333333))
                .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("Thêm bình luận...", color = Color.White.copy(alpha = .45f), modifier = Modifier.weight(1f))
                IconButton(onClick = {}, enabled = false) { Icon(Icons.Default.ArrowUpward, "Gửi bình luận") }
            }
            Text("Chưa hỗ trợ gửi hoặc thích bình luận", color = Color.White.copy(alpha = .5f),
                fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
