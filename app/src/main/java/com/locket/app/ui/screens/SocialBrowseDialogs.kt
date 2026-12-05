package com.locket.app.ui.screens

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
import androidx.compose.material.icons.filled.Refresh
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
import com.locket.app.ui.components.GroupAvatar
import com.locket.app.ui.components.GroupInfoMemberRow
import com.locket.app.ui.components.GroupMemberPickerSheet
import com.locket.app.ui.components.SkeletonAsyncImage
import com.locket.app.ui.theme.LocketAvatarBg
import com.locket.app.ui.theme.locketTextStyle
import com.locket.app.ui.theme.LocketModalBg
import com.locket.app.ui.theme.LocketYellow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Date
import java.util.Locale

private fun JsonObject.string(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.rows(key: String): List<JsonObject> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
private fun JsonObject.long(key: String): Long? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asLong }.getOrNull() }
private fun JsonObject.bool(key: String): Boolean? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let { runCatching { it.asBoolean }.getOrNull() }

private fun normalizeGroupTimestampMs(raw: Long?): Long {
    val value = raw ?: return 0L
    if (value <= 0L) return 0L
    return if (value < 1_000_000_000_000L) value * 1000L else value
}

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
    if (loading) Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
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
    val names = remember(friends) { friends.associateBy { it.uid } }
    val currentUser by viewModel.currentUser.collectAsState()

    val sharedGroups by viewModel.groupRows.collectAsState()
    val groupEventVersion by viewModel.groupEventVersion.collectAsState()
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

    fun name(uid: String?): String = when {
        uid == owner -> currentUser.displayName.ifBlank { "Bạn" }
        else -> names[uid]?.let { it.displayName.ifBlank { it.username } }.orEmpty().ifBlank { uid.orEmpty() }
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
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        com.locket.app.ui.components.FailureHost(priority = 10)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            when (screen) {
                "list" -> {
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
                                    showRing = true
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
                    // Chat header ("chat", "draft", plus underlying backdrop for "info"/"add")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { back() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Quay lại",
                                tint = Color.White
                            )
                        }
                        if (screen == "draft") {
                            Text(
                                text = groupName.ifBlank { "Nhóm mới" },
                                color = Color.White,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(start = 6.dp, end = 12.dp)
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        groupName = group?.string("name").orEmpty()
                                        screen = "info"
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                GroupAvatar(
                                    imageUrl = group?.string("image_url"),
                                    memberUids = members,
                                    friendsByUid = names,
                                    ownerUid = owner,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = group?.let(::title) ?: "Nhóm",
                                    color = Color.White,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Thông tin nhóm",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }

                    if (screen == "draft") {
                        LocketInputField(
                            value = groupName,
                            onValueChange = { groupName = it },
                            placeholder = { Text("Tên nhóm") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                        reverseLayout = true,
                        contentPadding = PaddingValues(vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                        Text(
                                            text = text(m),
                                            color = Color.Black,
                                            fontSize = 18.sp,
                                            modifier = Modifier
                                                .widthIn(max = 260.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(Color(0xFFE5E5EA))
                                                .combinedClickable(
                                                    onClick = {},
                                                    onLongClick = { deleteCandidate = m.string("id") }
                                                )
                                                .padding(horizontal = 14.dp, vertical = 10.dp)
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
                                                .background(LocketAvatarBg),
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
                                            Text(
                                                text = text(m),
                                                color = Color.White,
                                                fontSize = 18.sp,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(20.dp))
                                                    .background(Color(0xFF262628))
                                                    .padding(horizontal = 14.dp, vertical = 10.dp)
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

                    if (screen == "draft") {
                        Text(
                            text = "Nhóm được tạo khi gửi tin nhắn đầu tiên.",
                            color = Color(0xFF8E8E93),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                        )
                    }

                    // Pill Input Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(28.dp))
                            .background(Color(0xFF1C1C1E))
                            .padding(horizontal = 18.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = message,
                            onValueChange = { message = it },
                            modifier = Modifier.weight(1f),
                            textStyle = locketTextStyle(16.sp, 21.sp, FontWeight.Medium).copy(color = Color.White),
                            cursorBrush = SolidColor(Color.White),
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { send(message) }),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (message.isEmpty()) {
                                        Text(
                                            text = "Gửi tin nhắn...",
                                            color = Color(0xFF8E8E93),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        if (message.isNotBlank()) {
                            IconButton(
                                onClick = { send(message) },
                                enabled = !busy,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = if (busy) 0.4f else 0.9f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ArrowUpward,
                                        contentDescription = "Gửi",
                                        tint = Color.Black,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else if (screen == "chat") {
                            for (emoji in listOf("🔥", "😍", "💛")) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = !busy) { send(emoji) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(emoji, fontSize = 23.sp)
                                }
                            }
                            IconButton(
                                onClick = {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    showEmojiSheet = true
                                },
                                enabled = !busy,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AddReaction,
                                    contentDescription = "Thêm biểu cảm",
                                    tint = Color(0xFF8E8E93),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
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

        ModalBottomSheet(
            onDismissRequest = { back() },
            sheetState = infoSheetState,
            containerColor = Color(0xFF0E0E10),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 10.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFF48484A))
                )
            }
        ) {
            com.locket.app.ui.components.FailureHost(priority = 20)
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.92f)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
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
                            modifier = Modifier.size(104.dp)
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
                                    color = Color(0xFF555558),
                                    style = Stroke(
                                        width = 1.5.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f), 0f)
                                    )
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Mời",
                                tint = Color.White,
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
                                color = Color(0xFF8E8E93),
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
                            .background(Color(0xFF1C1C1E))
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
                                    checkedTrackColor = Color(0xFF3A3A3C),
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = Color(0xFF2C2C2E),
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                        if (mutePending) {
                            Text("Đang cập nhật…", color = Color(0xFF8E8E93), fontSize = 12.sp,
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

@Composable
internal fun RollcallBrowseDialog(viewModel: LocketViewModel, owner: String, friends: List<Friend>,
    initialPostUid: String? = null, onDismiss: () -> Unit) {
    val today = LocalDate.now()
    var requestedDate by remember(owner) { mutableStateOf(today) }
    var displayDate by remember(owner) { mutableStateOf(today) }
    var initialLookup by remember(owner, initialPostUid) { mutableStateOf(true) }
    var pendingPost by remember(owner, initialPostUid) { mutableStateOf(initialPostUid) }
    var targetMissing by remember(owner, initialPostUid) { mutableStateOf(false) }
    val rollcallListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var refresh by remember(owner) { mutableIntStateOf(0) }
    var posts by remember(owner) { mutableStateOf<List<JsonObject>>(emptyList()) }
    var error by remember(owner) { mutableStateOf<String?>(null) }
    var loading by remember(owner) { mutableStateOf(true) }
    val names = remember(friends) { friends.associateBy { it.uid } }
    val week = displayDate.get(WeekFields.ISO.weekOfWeekBasedYear())
    val year = displayDate.get(WeekFields.ISO.weekBasedYear())
    LaunchedEffect(owner, requestedDate, refresh, initialPostUid) {
        loading = true
        error = null
        // Keep the current week's cards visible during a same-week refresh.
        // A different week must never display the previous week's posts.
        if (displayDate != requestedDate) posts = emptyList()
        displayDate = requestedDate
        // The server recorded Nov 30, 2026 as week 48, not ISO 49.
        // ISO is only a candidate request key; the server formula is unverified.
        // Probe the previous candidate once on initial empty success, never on
        // manual navigation, and display the actual requested server week.
        suspend fun fetch(candidate: LocalDate): List<JsonObject> {
            val candidateWeek = candidate.get(WeekFields.ISO.weekOfWeekBasedYear())
            val candidateYear = candidate.get(WeekFields.ISO.weekBasedYear())
            val args = JsonObject().apply {
                addProperty("week_of_year", candidateWeek)
                addProperty("year", candidateYear)
                addProperty("source", "feed")
            }
            val rows = viewModel.apiClient.fetchSocialData("getRollcallPosts", args, owner).getOrThrow().rows("posts")
            return rows.filter { row -> row.string("week_of_year")?.toIntOrNull()?.let { it == candidateWeek } != false }
        }
        try {
            var found = fetch(requestedDate)
            if (initialLookup && (found.isEmpty() || (pendingPost != null && found.none { it.string("uid") == pendingPost }))) {
                val previous = requestedDate.minusWeeks(1)
                val earlier = fetch(previous)
                if (earlier.isNotEmpty() && (found.isEmpty() || earlier.any { it.string("uid") == pendingPost })) {
                    displayDate = previous
                    found = earlier
                }
            }
            initialLookup = false
            posts = found
            targetMissing = pendingPost != null && found.none { it.string("uid") == pendingPost }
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
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).widthIn(max = 520.dp),
            shape = RoundedCornerShape(32.dp),
            color = LocketModalBg,
            tonalElevation = 4.dp
        ) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp).padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.KeyboardArrowDown, "Đóng Rollcall")
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Rollcall", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Tuần $week/$year", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(enabled = !loading, onClick = {
                        requestedDate = displayDate
                        refresh++
                    }) { Icon(Icons.Default.Refresh, "Tải lại") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !loading && displayDate.year >= 2024,
                        onClick = { requestedDate = displayDate.minusWeeks(1); refresh++ }) { Text("Tuần trước") }
                    TextButton(enabled = !loading && displayDate.plusWeeks(1) <= today,
                        onClick = { requestedDate = displayDate.plusWeeks(1); refresh++ }) { Text("Tuần sau") }
                }
                if (targetMissing && !loading) Text("Chưa tìm thấy bài từ thông báo trong tuần này hoặc tuần trước. Có thể chọn tuần khác.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                SocialStatus(loading && posts.isEmpty(), error, posts.isEmpty(), "Chưa có bài Rollcall trong tuần này")
                if (posts.isNotEmpty()) {
                    LazyColumn(Modifier.weight(1f, fill = false), state = rollcallListState, verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp)) {
                        items(posts, key = { it.string("uid") ?: it.toString() }) { post ->
                            val uid = post.string("user").orEmpty()
                            val friend = names[uid]
                            val name = if (uid == owner) "Bạn" else friend?.displayName?.ifBlank { friend.username }.orEmpty().ifBlank { "Bạn bè" }
                            RollcallFloatingCard(post, name, friend?.avatarUrl.orEmpty(), uid)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RollcallFloatingCard(post: JsonObject, name: String, avatarUrl: String, uid: String) {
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
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(1f).padding(top = 12.dp, bottom = 4.dp)) {
                if (photos.size > 1) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 10.dp)
                        .offset(y = (-8).dp).rotate(-3f)
                        .clip(shape).background(MaterialTheme.colorScheme.surfaceVariant))
                }
                HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().shadow(8.dp, shape).clip(shape)
                    .background(LocketAvatarBg), beyondViewportPageCount = 1) { page ->
                    SkeletonAsyncImage(photos[page], "Ảnh ${page + 1} của $name",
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
            val counts = listOfNotNull(comments?.let { "$it bình luận" }, reactions?.let { "$it cảm xúc" })
            if (counts.isNotEmpty()) Text(counts.joinToString(" · "), fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
