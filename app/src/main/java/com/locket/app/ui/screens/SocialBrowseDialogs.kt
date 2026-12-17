package com.locket.app.ui.screens

import com.locket.app.ui.components.rememberLocketSheetExit
import com.locket.app.ui.components.LocketSprings
import com.locket.app.ui.components.rememberLiveHeadMotion
import com.locket.app.ui.components.rememberLocketStateColor
import com.locket.app.ui.components.rememberLocketPopupEntrance
import com.locket.app.ui.components.locketCenterPopupEntrance

import com.locket.app.ui.normalizeGroupTimestampMs
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.locket.app.ui.components.LocketMicroMotion
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.saveable.rememberSaveable
import com.locket.app.ui.components.locketPagerFling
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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MoreHoriz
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import kotlin.math.sqrt
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.locket.app.model.Moment
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.RollcallUploadJob
import com.locket.app.ui.rollcallDiskPrefetchUrls
import kotlinx.coroutines.flow.collectLatest
import com.locket.app.ui.prepareRollcallPhotos
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.ui.components.LocalAvatarFallbackBackground
import androidx.compose.ui.graphics.lerp
import com.locket.app.ui.components.ChatHeader
import com.locket.app.ui.components.ChatComposer
import com.locket.app.ui.components.NewChatMessagePill
import com.locket.app.ui.components.rememberUnseenChatMessage
import com.locket.app.ui.components.startsChatTimeBlock
import com.locket.app.ui.components.formatChatTimestamp
import com.locket.app.ui.components.chatRowSpacing
import com.locket.app.ui.components.isSingleChatEmoji
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.outlined.Delete
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.locket.app.ui.components.ChatMessageContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import com.locket.app.ui.components.chatBottomInsets
import androidx.compose.ui.draw.clipToBounds
import com.locket.app.ui.components.GroupAvatar
import com.locket.app.ui.components.GroupInfoMemberRow
import com.locket.app.ui.components.GroupMemberPickerSheet
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.PhotoRequestPurpose
import com.locket.app.ui.theme.LocketAvatarBg
import com.locket.app.ui.theme.LocketChatSent
import com.locket.app.ui.theme.LocketTextDim
import com.locket.app.ui.theme.locketTextStyle
import com.locket.app.ui.theme.LocketModalBg
import com.locket.app.ui.theme.ambientOverlayColor
import com.locket.app.ui.theme.LocketYellow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private fun parseGroupMomentAttachment(row: JsonObject?, groupId: String?): Moment? {
    if (row == null || groupId.isNullOrBlank()) return null
    val id = row.string("canonical_uid")?.takeIf { it.isNotBlank() } ?: return null
    val user = row.string("user")?.takeIf { it.isNotBlank() } ?: return null
    val thumb = row.string("thumbnail_url")?.takeIf { it.startsWith("https://") } ?: return null
    val date = row.obj("date")
    val time = date?.get("_seconds")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: return null
    return Moment(id, user, "", thumbnailUrl = thumb,
        videoUrl = row.string("video_url")?.takeIf { it.startsWith("https://") },
        caption = row.string("caption").orEmpty(), timestampSeconds = time,
        overlaysJson = row.get("overlays")?.takeIf { it.isJsonArray }?.toString() ?: "[]",
        groupId = groupId, groupMetadataKnown = true,
        groupConversationOnly = row.get("group_conversation_only")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true)
}

private fun JsonObject.string(key: String): String? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }
private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.rows(key: String): List<JsonObject> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
private fun JsonObject.long(key: String): Long? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asLong }.getOrNull() }
private fun JsonObject.bool(key: String): Boolean? =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.let { runCatching { it.asBoolean }.getOrNull() }
private fun JsonObject.stringList(key: String): List<String> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray
        ?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive && e.asJsonPrimitive.isString }?.asString }
        ?.filter { it.isNotBlank() }.orEmpty()

/**
 * Rollcall week anchor: the most recent Sunday. The original client derives
 * isoWeek/isoYear and the picking window from getMostRecentSunday(now), so
 * Monday-Saturday still belong to the Rollcall week that ended on Sunday and
 * only Sunday itself starts the new week.
 */
private fun rollcallAnchorDate(today: LocalDate): LocalDate =
    today.minusDays((today.dayOfWeek.value % 7).toLong())

private fun rollcallPostUser(post: JsonObject): String =
    post.string("user") ?: post.string("user_id") ?: post.string("user_uid").orEmpty()

private fun rollcallCommentUser(comment: JsonObject): String =
    comment.string("user") ?: comment.string("user_id") ?: comment.string("user_uid").orEmpty()

private fun rollcallCommentItemUid(comment: JsonObject): String? =
    comment.string("post_item_uid") ?: comment.string("postItemUid") ?: comment.string("item_uid")

/** Firestore timestamps arrive as {_seconds,_nanoseconds} in the wire model;
 * accept the other shapes defensively without inventing a time. */
private fun JsonObject.rollcallTimestampMs(vararg keys: String): Long? {
    for (key in keys) {
        val element = get(key) ?: continue
        val parsed = when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val seconds = obj.long("_seconds") ?: obj.long("seconds")
                    ?: obj.string("_seconds")?.toLongOrNull() ?: obj.string("seconds")?.toLongOrNull()
                val nanos = obj.long("_nanoseconds") ?: obj.long("nanoseconds") ?: obj.long("nanos") ?: 0L
                seconds?.let { it * 1000 + nanos / 1_000_000 }
            }
            element.isJsonPrimitive && element.asJsonPrimitive.isNumber -> {
                val value = runCatching { element.asLong }.getOrNull()
                when {
                    value == null || value <= 0 -> null
                    value > 100_000_000_000L -> value
                    value > 100_000_000L -> value * 1000
                    else -> null
                }
            }
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                val text = element.asString.trim()
                text.toLongOrNull()?.let { value ->
                    if (value > 100_000_000_000L) value else value * 1000
                } ?: runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            }
            else -> null
        }
        if (parsed != null && parsed > 0) return parsed
    }
    return null
}

@Composable
private fun SocialStatus(loading: Boolean, error: String?, empty: Boolean, emptyText: String) {
    if (loading) Spacer(Modifier.height(40.dp))
    else if (error != null) com.locket.app.ui.components.FailureDetails(error, color = MaterialTheme.colorScheme.error)
    else if (empty) Text(emptyText)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupMessageBubble(
    moment: Moment?,
    text: String,
    own: Boolean,
    background: Color,
    modifier: Modifier,
    onLongClick: () -> Unit
) {
    if (moment == null || moment.thumbnailUrl.isBlank()) {
        ChatMessageContent(text, own, if (own) Color.White else background, modifier, onLongClick, compactStyle = true)
        return
    }
    // The original group attachment is half the viewport, not a full-size
    // direct-chat reply. Keep its square shape and allow narrow screens to fit it.
    val cardWidth = (LocalConfiguration.current.screenWidthDp * 0.50f).dp.coerceAtMost(240.dp)
    val context = LocalContext.current
    Column(modifier.widthIn(max = 260.dp), horizontalAlignment = if (own) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.widthIn(max = cardWidth).fillMaxWidth().aspectRatio(1f)
            .clip(RoundedCornerShape(28.dp)).background(background)
            .combinedClickable(interactionSource = null, indication = null, onClick = {}, onLongClick = onLongClick)) {
            val imagePx = constraints.maxWidth.takeIf { constraints.hasBoundedWidth }
                ?: context.resources.displayMetrics.widthPixels
            val request = remember(context, moment.thumbnailUrl, imagePx) {
                photoRequest(context, moment.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build()
            }
            MediaAsyncImage(
                request,
                moment.userName.takeIf { it.isNotBlank() }?.let { "Khoảnh khắc của $it" } ?: "Khoảnh khắc",
                Modifier.matchParentSize(), contentScale = ContentScale.Crop, fadeFirstLoad = false
            )
            MomentCaption(moment, Modifier.align(Alignment.BottomCenter).padding(10.dp), compactGroupCard = true)
        }
        if (text.isNotBlank()) ChatMessageContent(text, own, if (own) Color.White else background,
            Modifier, onLongClick, compactStyle = true)
    }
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
    var sendRecovery by remember(owner, id) { mutableStateOf<LocketViewModel.GroupSendRecovery?>(null) }
    var leaveConfirm by remember(owner, id) { mutableStateOf(false) }
    var editNameOpen by remember(owner, id) { mutableStateOf(false) }
    var memberMenuUid by remember(owner, id) { mutableStateOf<String?>(null) }
    var showEmojiSheet by remember { mutableStateOf(false) }
    var mutePending by remember(owner, id) { mutableStateOf(false) }
    var pendingMuted by remember(owner, id) { mutableStateOf<Boolean?>(null) }
    var cursor by remember(owner, id) { mutableStateOf(cachedChat?.cursor) }
    val messageLoadLock = remember(owner, id) { kotlinx.coroutines.sync.Mutex() }
    var messageLoad by remember(owner, id) {
        mutableStateOf(if (cachedChat != null) LocketViewModel.SocialLoad.Ready else LocketViewModel.SocialLoad.Loading)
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
        com.locket.app.ui.components.reportFailure(reason ?: "Không thực hiện được thao tác nhóm",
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
            }, messageSend = true) { data ->
                val created = data.obj("group")
                val newId = created?.string("id")
                if (created == null || newId == null) groupFailure("Chưa xác nhận được nhóm mới; hãy tải lại")
                else { groups = listOf(created) + groups.filterNot { it.string("id") == newId }; id = newId; message = ""; screen = "chat" }
            }
        } else {
            val active = id ?: return
            busy = true
            sendingMessage = true
            scope.launch {
                try {
                    viewModel.sendGroupText(owner, active, content).onSuccess {
                        if (id == active && message.trim() == content) message = ""
                    }.onFailure {
                        if (it is LocketViewModel.GroupSendRecovery) sendRecovery = it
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
        if (before == null && records.isEmpty()) messageLoad = LocketViewModel.SocialLoad.Loading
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
                if (before == null) messageLoad = LocketViewModel.SocialLoad.Failed
                groupFailure("Phản hồi tin nhắn không hợp lệ") { revision++ }
                return@onSuccess
            }
            val incoming = data.rows("messages").mapNotNull { row ->
                val identifier = row.string("id") ?: row.string("message_id") ?: return@mapNotNull null
                if (row.string("id") == identifier) row
                else row.deepCopy().apply { addProperty("id", identifier) }
            }
            if (incoming.size != data.getAsJsonArray("messages").size()) {
                if (before == null) messageLoad = LocketViewModel.SocialLoad.Failed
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
            if (before == null) messageLoad = LocketViewModel.SocialLoad.Ready
        }.onFailure {
            if (id == active) {
                if (before == null) messageLoad = LocketViewModel.SocialLoad.Failed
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
            if (opening != null && id == opening) messageLoad = LocketViewModel.SocialLoad.Failed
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
        if (!embedded) com.locket.app.ui.components.FailureHost(priority = 10)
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
                                Text(
                                    text = "Giới thiệu nhóm!\nTạo nhóm cùng những người bạn.",
                                    color = LocketTextDim,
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
                    val headerBrush = remember(groupAmbient.top) { chatTintChrome(groupAmbient.top, top = true) }
                    val header: @Composable (Modifier) -> Unit = { modifier ->
                    ChatHeader(
                        modifier = modifier,
                        background = headerBrush,
                        title = if (screen == "draft") groupName.ifBlank { "Nhóm mới" } else group?.let(::title) ?: "Nhóm",
                        onBack = { back() },
                        avatar = if (screen == "draft") null else ({
                            CompositionLocalProvider(LocalAvatarFallbackBackground provides groupChatAvatar) {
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
                        LocketInputField(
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
                                        color = Color.White.copy(alpha = 0.40f),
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
                                        color = Color.White.copy(alpha = 0.40f),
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
                                            LocketChatSent, bubbleModifier, openMenu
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
                                            CompositionLocalProvider(LocalAvatarFallbackBackground provides groupChatAvatar) {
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
                                    Text("Tải tin cũ", color = LocketTextDim)
                                }
                            }
                        }
                    }
                    if (screen == "chat" && records.isEmpty()) {
                        Box(Modifier.align(Alignment.Center).padding(horizontal = 16.dp)) {
                            when (messageLoad) {
                                LocketViewModel.SocialLoad.Loading -> Unit
                                LocketViewModel.SocialLoad.Failed -> TextButton(onClick = { revision++ }) {
                                    Text("Không tải được tin nhắn · Thử lại")
                                }
                                LocketViewModel.SocialLoad.Ready -> Text("Chưa có tin nhắn", color = LocketTextDim)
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
                            color = LocketTextDim,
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
            val entry = com.locket.app.ui.components.rememberLocketContentEntrance(Unit)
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
        AlertDialog(
            onDismissRequest = { if (!busy) sendRecovery = null },
            containerColor = LocketModalBg,
            title = { Text("Tin nhắn chưa xác nhận", color = Color.White) },
            text = {
                Text(if (recovery.allEntries)
                    "Nhật ký gửi nhóm đã đầy hoặc không đọc được. Hãy kiểm tra các cuộc trò chuyện trước. Bỏ toàn bộ nhật ký chưa xác nhận của tài khoản có thể khiến lần gửi sau bị trùng. Không có tin nào được tự gửi lại."
                else
                    "Lần gửi trước có thể đã thành công. Hãy kiểm tra lịch sử nhóm. Nếu bỏ theo dõi lệnh cũ, bạn có thể gửi lại thủ công, nhưng tin có thể bị trùng.")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            viewModel.retireGroupSends(recovery).onFailure { groupFailure(it.message) }
                            sendRecovery = null
                            revision++
                        } finally { busy = false }
                    }
                }) { Text(if (recovery.allEntries) "Bỏ toàn bộ nhật ký" else "Bỏ theo dõi lệnh", color = yellow) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { sendRecovery = null; revision++ }) { Text("Kiểm tra lại") }
            }
        )
    }

    // Group Info Bottom Sheet
    if (screen == "info" && group != null) {
        val infoSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val closeInfo = rememberLocketSheetExit(infoSheetState)
        val serverMuted = group.bool("muted") ?: false
        val isMuted = pendingMuted ?: serverMuted
        // Use the very same resolved route tint as the group conversation,
        // not the retained Home/Moment avatar palette behind the chat route.
        val sheetBackground = groupChatColor.copy(alpha = 1f)
        // Keep all sheet surfaces in this chat's tonal family.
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
        AlertDialog(
            onDismissRequest = { if (!busy) editNameOpen = false },
            containerColor = lerp(groupChatColor, Color.White, 0.07f),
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
            containerColor = lerp(groupChatColor, Color.White, 0.07f),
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

    androidx.activity.compose.BackHandler(enabled = groupMenu != null && screen == "chat") { groupMenu = null }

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
                        }) {
                            records = records.filterNot { it.string("id") == messageId }
                            viewModel.forgetGroupChat(owner, active)
                        }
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
            containerColor = lerp(groupChatColor, Color.White, 0.07f),
            title = { Text("Rời nhóm?", color = Color.White) },
            text = { Text("Bạn sẽ không còn nhận tin nhắn từ nhóm này.", color = LocketTextDim) },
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
                            viewModel.forgetGroupChat(owner, active)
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
    initialPostUid: String? = null, initialOpenComments: Boolean = false,
    initialOpenPicker: Boolean = false, ambientBase: Color? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dialogBackground = ambientOverlayColor(ambientBase ?: LocalAvatarFallbackBackground.current, Color(0xFF202023), 0.05f)
    val (today, _) = rememberHistoryDate()
    // Rollcall weeks anchor on the most recent Sunday (see rollcallAnchorDate).
    val anchor = rollcallAnchorDate(today)
    val weekStart = anchor.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    val week = anchor.get(WeekFields.ISO.weekOfWeekBasedYear())
    val year = anchor.get(WeekFields.ISO.weekBasedYear())
    val weekLabel = remember(weekStart) {
        val format = java.time.format.DateTimeFormatter.ofPattern("dd/MM")
        "${weekStart.format(format)} – ${weekStart.plusDays(6).format(format)}"
    }
    var pendingPost by remember(owner, initialPostUid, anchor) { mutableStateOf(initialPostUid) }
    var targetMissing by remember(owner, initialPostUid, anchor) { mutableStateOf(false) }
    var commentsOpenedForTarget by remember(owner, initialPostUid, anchor) { mutableStateOf(false) }
    var pickerOpenedForPrompt by remember(owner, initialOpenPicker, anchor) { mutableStateOf(false) }
    var refresh by remember(owner, anchor) { mutableIntStateOf(0) }
    var posts by remember(owner, anchor) { mutableStateOf<List<JsonObject>>(emptyList()) }
    val rollcallPager = key(owner, anchor) { rememberPagerState { posts.size } }
    var error by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var loading by remember(owner, anchor) { mutableStateOf(true) }
    var ownPosted by remember(owner, anchor) { mutableStateOf(false) }
    var currentWeekOwnPostId by remember(owner, anchor) { mutableStateOf<String?>(null) }
    val names = remember(friends) { friends.associateBy { it.uid } }
    var resolvedNames by remember(owner, anchor) {
        mutableStateOf<Map<String, Pair<String, String>>>(emptyMap())
    }
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    var selectedPhotos by remember(owner, anchor) { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var selectionError by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var uploadMessage by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var commentPost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var commentItemUid by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var uploadJob by remember(owner, anchor) { mutableStateOf<RollcallUploadJob?>(null) }
    var uploadTask by remember(owner, anchor) { mutableStateOf<Job?>(null) }
    var uploading by remember(owner, anchor) { mutableStateOf(false) }
    var uploadStage by remember(owner, anchor) { mutableStateOf("") }
    var uploadProgress by remember(owner, anchor) { mutableFloatStateOf(0f) }
    var uploadError by remember(owner, anchor) { mutableStateOf<String?>(null) }
    var confirmDeletePost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var confirmReportPost by remember(owner, anchor) { mutableStateOf<JsonObject?>(null) }
    var postActionInFlight by remember(owner, anchor) { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { result ->
        if (result.isNotEmpty() && !uploading) {
            val distinct = result.distinct()
            if (result.size == 2 && distinct.size == 2) {
                selectedPhotos = distinct
                selectionError = null
                uploadError = null
                uploadProgress = 0f
                uploadStage = ""
            } else {
                selectedPhotos = emptyList()
                selectionError = "Vui lòng chọn đúng 2 ảnh."
            }
        }
    }
    fun pickPhotos() {
        if (uploading) return
        selectionError = null
        try {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Exception) {
            selectionError = "Không mở được thư viện ảnh."
        }
    }

    suspend fun fetchWeek(anchorDate: LocalDate): List<JsonObject> {
        val args = JsonObject().apply {
            addProperty("week_of_year", anchorDate.get(WeekFields.ISO.weekOfWeekBasedYear()))
            addProperty("year", anchorDate.get(WeekFields.ISO.weekBasedYear()))
            addProperty("source", "feed")
        }
        return viewModel.apiClient.fetchSocialData("getRollcallPosts", args, owner)
            .getOrThrow().rows("posts")
    }

    fun updatePost(updated: JsonObject) {
        val uid = updated.string("uid") ?: return
        posts = posts.map { if (it.string("uid") == uid) updated else it }
        if (commentPost?.string("uid") == uid) commentPost = updated
    }

    LaunchedEffect(owner, anchor, refresh, initialPostUid) {
        loading = true
        error = null
        try {
            var rows = fetchWeek(anchor)
            ownPosted = rows.any { rollcallPostUser(it) == owner }
            currentWeekOwnPostId = rows.firstOrNull { rollcallPostUser(it) == owner }?.string("uid")
            val target = pendingPost
            if (target != null && rows.none { it.string("uid") == target }) {
                // A notification only carries post_uid, not its week. Search a
                // bounded number of earlier Rollcall weeks, only for this
                // deep link, and append the found post to the current list.
                for (weeksAgo in 1..4) {
                    val older = try {
                        fetchWeek(anchor.minusWeeks(weeksAgo.toLong()))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { emptyList() }
                    val found = older.firstOrNull { it.string("uid") == target }
                    if (found != null) {
                        rows = rows + found
                        break
                    }
                }
            }
            posts = rows
            targetMissing = pendingPost != null && rows.none { it.string("uid") == pendingPost }
            if (initialOpenComments && !commentsOpenedForTarget && pendingPost != null) {
                rows.firstOrNull { it.string("uid") == pendingPost }?.let { post ->
                    commentsOpenedForTarget = true
                    commentItemUid = post.rows("items").firstOrNull()?.string("uid")
                    commentPost = post
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Không tải được Rollcall" }
        finally { loading = false }
    }
    val rollcallMedia = remember(posts) {
        posts.map { post -> post.rows("items").mapNotNull { item ->
            sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                .mapNotNull { item.string(it) }.firstOrNull { it.startsWith("https://") }
        } }
    }
    // The current week's own post is an independent candidate, not an
    // alias for the first visible list item. Never warm an older deep-link post as current.
    val currentRollcallMedia = remember(posts, rollcallMedia, currentWeekOwnPostId) {
        val id = currentWeekOwnPostId
        if (id == null) emptyList() else rollcallMedia.getOrNull(
            posts.indexOfFirst { it.string("uid") == id }
        ).orEmpty()
    }
    LaunchedEffect(owner, rollcallMedia, currentRollcallMedia, uploading, commentPost != null) {
        if (uploading || commentPost != null || rollcallMedia.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val index = rollcallPager.currentPage
            rollcallDiskPrefetchUrls(rollcallMedia, index, index, currentRollcallMedia)
        }.collectLatest { urls -> viewModel.prefetchDiskWindow(urls) }
    }
    LaunchedEffect(posts, pendingPost) {
        val target = pendingPost ?: return@LaunchedEffect
        val index = posts.indexOfFirst { it.string("uid") == target }
        if (index >= 0) {
            rollcallPager.scrollToPage(index)
            pendingPost = null
            targetMissing = false
        }
    }
    LaunchedEffect(owner, posts) {
        val unknown = posts.flatMap { post ->
            listOf(rollcallPostUser(post)) + post.rows("comments").map(::rollcallCommentUser)
        }.filter {
            it.isNotBlank() && it != owner && names[it] == null && resolvedNames[it] == null
        }.distinct()
        if (unknown.isNotEmpty()) {
            val resolved = viewModel.apiClient.resolveUserNames(unknown)
            if (resolved.isNotEmpty()) resolvedNames = resolvedNames + resolved
        }
    }
    LaunchedEffect(initialOpenPicker, loading) {
        if (initialOpenPicker && !pickerOpenedForPrompt && !loading && owner.isNotBlank()) {
            pickerOpenedForPrompt = true
            pickPhotos()
        }
    }

    // Keep a write-ahead guard even if the dialog or process is closed.
    // The marker contains no media URL or authentication material.
    val rollcallPostGuard = remember(context) {
        context.getSharedPreferences("rollcall_post_guard", android.content.Context.MODE_PRIVATE)
    }
    val rollcallGuardKey = "$owner:$year:$week"
    suspend fun clearRollcallGuard() = withContext(Dispatchers.IO) {
        rollcallPostGuard.edit().remove(rollcallGuardKey).commit()
    }

    fun discardUpload(then: () -> Unit = {}) {
        val job = uploadJob
        uploadJob = null
        selectedPhotos = emptyList()
        uploadError = null
        uploadStage = ""
        uploadProgress = 0f
        scope.launch {
            job?.discard(viewModel.apiClient, owner)
            withContext(Dispatchers.Main) { then() }
        }
    }

    fun finishUploadSuccess(current: List<JsonObject>?) {
        uploadJob?.deleteFiles()
        uploadJob = null
        selectedPhotos = emptyList()
        uploadError = null
        uploadMessage = "Đã đăng Rollcall tuần này."
        ownPosted = true
        if (current != null) {
            posts = current
            ownPosted = true
        } else {
            refresh++
        }
    }

    suspend fun reconcileOwnPost(): List<JsonObject>? {
        val current = try {
            fetchWeek(anchor)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { return null }
        return current.takeIf { rows -> rows.any { rollcallPostUser(it) == owner } }
    }

    fun startUpload() {
        if (uploading || ownPosted || selectedPhotos.size != 2) return
        uploading = true
        uploadError = null
        uploadMessage = null
        uploadTask = scope.launch {
            try {
                if (rollcallPostGuard.getBoolean(rollcallGuardKey, false)) {
                    val current = reconcileOwnPost()
                    if (current != null) {
                        clearRollcallGuard()
                        finishUploadSuccess(current)
                    } else {
                        uploadError = "Chưa xác nhận lần đăng trước; không đăng lại để tránh trùng."
                    }
                    return@launch
                }
                val job = uploadJob ?: run {
                    val prepared = prepareRollcallPhotos(context, selectedPhotos) { label, fraction ->
                        uploadStage = label
                        uploadProgress = fraction * 0.25f
                    }
                    RollcallUploadJob(prepared).also { uploadJob = it }
                }
                // A previous attempt may have reached the server even though
                // its acknowledgement was lost. Reconcile before posting again
                // so a retry cannot create a duplicate Rollcall.
                if (job.postAttempted && !job.posted) {
                    reconcileOwnPost()?.let { current ->
                        finishUploadSuccess(current)
                        return@launch
                    }
                    uploadError = "Chưa xác nhận lần đăng trước; không đăng lại để tránh trùng."
                    return@launch
                }
                val result = job.upload(viewModel.apiClient, owner, week, year, beforePost = {
                    withContext(Dispatchers.IO) {
                        check(rollcallPostGuard.edit().putBoolean(rollcallGuardKey, true).commit()) {
                            "Không lưu được trạng thái đăng Rollcall"
                        }
                    }
                }) { label, fraction ->
                    uploadStage = label
                    uploadProgress = 0.25f + fraction * 0.75f
                }
                result.onSuccess {
                    clearRollcallGuard()
                    finishUploadSuccess(null)
                }.onFailure { failure ->
                    if (failure is com.locket.app.api.LocketApiClient.RollcallPostRejected) {
                        if (clearRollcallGuard()) {
                            job.allowRetryAfterRejection(failure)
                            uploadError = failure.message ?: "Máy chủ từ chối Rollcall"
                        } else {
                            uploadError = "Không lưu được trạng thái từ chối. Hãy kiểm tra lại Rollcall."
                        }
                        return@launch
                    }
                    if (job.postAttempted) {
                        reconcileOwnPost()?.let { current ->
                            clearRollcallGuard()
                            finishUploadSuccess(current)
                            return@launch
                        }
                    }
                    uploadError = failure.message ?: "Không đăng được Rollcall"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                uploadError = null
                uploadStage = ""
            } catch (e: Exception) {
                uploadError = e.message ?: "Không đăng được Rollcall"
            } finally {
                uploading = false
                uploadTask = null
            }
        }
    }

    fun cancelUpload() {
        val task = uploadTask
        scope.launch {
            task?.cancel()
            task?.join()
            uploading = false
            discardUpload()
        }
    }

    val dismissAlpha = remember { Animatable(1f) }
    var closingCard by remember { mutableStateOf(false) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    fun closeCard() {
        if (uploading || closingCard) return
        closingCard = true
        scope.launch {
            dismissAlpha.animateTo(0f, tween(LocketMicroMotion.POPUP_EXIT_MS))
            latestDismiss()
        }
    }
    val closeRequest by rememberUpdatedState<() -> Unit>({ closeCard() })
    Dialog(
        onDismissRequest = closeRequest,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)
    ) {
        val entrance = rememberLocketPopupEntrance()
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            onDispose { }
        }
        val allowed by rememberUpdatedState(!uploading && !closingCard)
        val dismiss by rememberUpdatedState(onDismiss)
        val dragScope = rememberCoroutineScope()
        var dragOffset by remember { mutableFloatStateOf(0f) }
        var settleJob by remember { mutableStateOf<Job?>(null) }
        var settling by remember { mutableStateOf(false) }
        LaunchedEffect(uploading) {
            if (uploading) {
                settleJob?.cancelAndJoin()
                dragOffset = 0f
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // Match the ordinary one-post card: square photo plus fixed header/footer.
            val cardWidth = (maxWidth - 40.dp).coerceIn(0.dp, 480.dp)
            val dialogHeight = minOf(cardWidth + 140.dp, maxHeight * 0.86f, 680.dp)
            val density = LocalDensity.current
            val cardHeight = with(density) { dialogHeight.toPx() }.coerceAtLeast(1f)
            val closeDistance = (with(density) { maxHeight.toPx() } + cardHeight) / 2f
            val resistance = with(density) { 1.dp.toPx() }
            val drag = rememberDraggableState { delta ->
                dragOffset = (dragOffset + delta).coerceIn(-cardHeight, closeDistance)
            }
            Canvas(Modifier.matchParentSize().pointerInput(Unit) {
                detectTapGestures { closeRequest() }
            }) {
                val progress = (dragOffset / closeDistance).coerceIn(0f, 1f)
                drawRect(Color.Black, alpha = 0.50f * (1f - progress) * dismissAlpha.value)
            }
            Surface(
                modifier = Modifier.width(cardWidth).height(dialogHeight)
                    .draggable(
                        state = drag,
                        orientation = Orientation.Vertical,
                        enabled = !uploading && !closingCard,
                        startDragImmediately = settling,
                        onDragStarted = { settleJob?.cancelAndJoin() },
                        onDragStopped = { velocity ->
                            if (allowed) {
                                val close = dragOffset + 0.2f * velocity >= cardHeight / 2f
                                settleJob?.cancelAndJoin()
                                settling = true
                                settleJob = dragScope.launch {
                                    try {
                                        animate(
                                            initialValue = dragOffset,
                                            targetValue = if (close) closeDistance else 0f,
                                            initialVelocity = velocity,
                                            animationSpec = LocketSprings.SheetSettle
                                        ) { value, _ -> dragOffset = value }
                                        if (close && allowed) dismiss()
                                    } finally {
                                        settling = false
                                    }
                                }
                            } else dragOffset = 0f
                        }
                    )
                    .graphicsLayer {
                        translationY = if (dragOffset >= 0f) dragOffset else -2.5f * sqrt(-dragOffset * resistance)
                        alpha = dismissAlpha.value
                    }
                    .locketCenterPopupEntrance(entrance),
                shape = RoundedCornerShape(28.dp),
                color = dialogBackground,
                contentColor = Color.White
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    val actionTint by rememberLocketStateColor(Color.White.copy(alpha = if (uploading) 0.35f else 1f))
                    Box(Modifier.fillMaxWidth().height(54.dp)) {
                        IconButton(enabled = owner.isNotBlank() && !uploading, onClick = { pickPhotos() },
                            modifier = Modifier.align(Alignment.CenterStart).size(44.dp)) {
                            Icon(Icons.Default.FileUpload, "Đăng Rollcall",
                                tint = actionTint,
                                modifier = Modifier.size(24.dp))
                        }
                        Column(Modifier.align(Alignment.Center).padding(horizontal = 46.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Rollcall", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                            Text(weekLabel, color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(enabled = !uploading && !closingCard, onClick = closeRequest,
                            modifier = Modifier.align(Alignment.CenterEnd).size(44.dp)) {
                            Icon(Icons.Default.Close, "Đóng Rollcall",
                                tint = actionTint,
                                modifier = Modifier.size(24.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    selectionError?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    uploadMessage?.let { message ->
                        Text(message, color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    if (ownPosted && uploadMessage == null) {
                        Text("Bạn đã đăng Rollcall tuần này.", color = Color.White.copy(alpha = 0.55f),
                            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    }
                    if (targetMissing && !loading && posts.isNotEmpty()) {
                        Text("Bài từ thông báo không còn trong các tuần gần đây.", color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            textAlign = TextAlign.Center)
                    }
                    if (posts.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center) {
                            when {
                                loading -> CircularProgressIndicator(Modifier.size(28.dp), color = LocketYellow)
                                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Try again after a few minutes.",
                                        color = Color.White.copy(alpha = 0.75f), fontSize = 15.sp,
                                        textAlign = TextAlign.Center)
                                    TextButton(onClick = { refresh++ }) {
                                        Text("Thử lại", color = LocketYellow)
                                    }
                                }
                                else -> Text("Chưa có Rollcall trong tuần này",
                                    color = Color.White.copy(alpha = 0.62f), fontSize = 15.sp,
                                    textAlign = TextAlign.Center)
                            }
                        }
                    } else {
                        if (error != null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Try again after a few minutes.",
                                    modifier = Modifier.weight(1f), color = Color.White.copy(alpha = 0.75f),
                                    fontSize = 13.sp)
                                TextButton(onClick = { refresh++ }) { Text("Thử lại", color = LocketYellow) }
                            }
                        }
                        HorizontalPager(
                            state = rollcallPager,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            key = { index -> posts[index].string("uid") ?: "rollcall-$index" },
                            flingBehavior = locketPagerFling(rollcallPager),
                            beyondViewportPageCount = 0,
                            overscrollEffect = null
                        ) { index ->
                            val post = posts.getOrNull(index)
                            if (post != null) {
                                val uid = rollcallPostUser(post)
                                val friend = names[uid]
                                val resolved = resolvedNames[uid]
                                val name = if (uid == owner) "Bạn"
                                    else friend?.displayName?.ifBlank { friend.username }
                                        ?: resolved?.first ?: "Bạn bè"
                                val avatar = if (uid == owner) currentUser.profilePictureUrl
                                    else friend?.avatarUrl?.takeIf { it.isNotBlank() }
                                        ?: resolved?.second.orEmpty()
                                RollcallFloatingCard(
                                        post = post,
                                        name = name,
                                        avatarUrl = avatar,
                                        uid = uid,
                                        owner = owner,
                                        actionInFlight = postActionInFlight == post.string("uid"),
                                        onComments = { itemUid ->
                                            commentItemUid = itemUid
                                            commentPost = post
                                        },
                                        onReaction = { itemUid, emoji ->
                                            val postUid = post.string("uid").orEmpty()
                                            if (postActionInFlight == null && itemUid.isNotBlank()) {
                                                postActionInFlight = postUid
                                                scope.launch {
                                                    val result = viewModel.apiClient.postRollcallReaction(
                                                        owner, itemUid, postUid, uid, emoji)
                                                    postActionInFlight = null
                                                    result.onSuccess { refresh++ }
                                                        .onFailure {
                                                            selectionError = it.message ?: "Không gửi được cảm xúc"
                                                        }
                                                }
                                            }
                                        },
                                        onDelete = { confirmDeletePost = post },
                                        onReport = { confirmReportPost = post }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (selectedPhotos.size == 2 && !closingCard) {
        RollcallUploadPreview(
            photos = selectedPhotos,
            uploading = uploading,
            stage = uploadStage,
            progress = uploadProgress,
            error = uploadError,
            alreadyPosted = ownPosted,
            retry = uploadJob != null,
            onConfirm = { startUpload() },
            onPickAgain = { discardUpload { pickPhotos() } },
            onDismiss = { if (uploading) cancelUpload() else discardUpload() }
        )
    }
    commentPost?.let { initial ->
        val post = initial.string("uid")?.let { id -> posts.firstOrNull { it.string("uid") == id } } ?: initial
        RollcallCommentsSheet(
            viewModel = viewModel,
            post = post,
            owner = owner,
            friends = friends,
            resolvedNames = resolvedNames,
            ownName = currentUser.displayName,
            ownAvatar = currentUser.profilePictureUrl,
            initialItemUid = commentItemUid,
            sheetColor = dialogBackground,
            onPostUpdated = { updated -> updatePost(updated) },
            onDismiss = { commentPost = null }
        )
    }
    confirmDeletePost?.let { post ->
        AlertDialog(
            onDismissRequest = { if (postActionInFlight == null) confirmDeletePost = null },
            title = { Text("Xóa Rollcall?") },
            text = { Text("Bài Rollcall tuần này của bạn sẽ bị xóa khỏi máy chủ.") },
            confirmButton = {
                Button(
                    enabled = postActionInFlight == null,
                    onClick = {
                        val postUid = post.string("uid").orEmpty()
                        postActionInFlight = postUid
                        scope.launch {
                            val result = viewModel.apiClient.deleteRollcallPost(owner, postUid)
                            postActionInFlight = null
                            confirmDeletePost = null
                            result.onSuccess {
                                posts = posts.filterNot { it.string("uid") == postUid }
                                uploadMessage = "Đã xóa Rollcall của bạn."
                                refresh++
                            }.onFailure {
                                selectionError = it.message ?: "Không xóa được Rollcall"
                            }
                        }
                    }
                ) { Text("Xóa") }
            },
            dismissButton = {
                TextButton(enabled = postActionInFlight == null,
                    onClick = { confirmDeletePost = null }) { Text("Hủy") }
            }
        )
    }
    confirmReportPost?.let { post ->
        AlertDialog(
            onDismissRequest = { if (postActionInFlight == null) confirmReportPost = null },
            title = { Text("Báo cáo Rollcall?") },
            text = { Text("Bài này sẽ được gửi tới Locket để kiểm tra.") },
            confirmButton = {
                Button(
                    enabled = postActionInFlight == null,
                    onClick = {
                        val postUid = post.string("uid").orEmpty()
                        postActionInFlight = postUid
                        scope.launch {
                            val result = viewModel.apiClient.reportRollcallPost(
                                owner, postUid, rollcallPostUser(post))
                            postActionInFlight = null
                            confirmReportPost = null
                            result.onSuccess { uploadMessage = "Đã báo cáo Rollcall." }
                                .onFailure {
                                    selectionError = it.message ?: "Không báo cáo được Rollcall"
                                }
                        }
                    }
                ) { Text("Báo cáo") }
            },
            dismissButton = {
                TextButton(enabled = postActionInFlight == null,
                    onClick = { confirmReportPost = null }) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun RollcallFloatingCard(
    post: JsonObject, name: String, avatarUrl: String, uid: String, owner: String,
    actionInFlight: Boolean,
    onComments: (String?) -> Unit,
    onReaction: (String, String) -> Unit,
    onDelete: () -> Unit,
    onReport: () -> Unit
) {
    val items = remember(post) { post.rows("items") }
    val photos = remember(post) {
        items.mapNotNull { item ->
            val url = sequenceOf("main_url", "mainUrl", "thumbnail_url", "thumbnailUrl")
                .mapNotNull { item.string(it) }.firstOrNull { it.startsWith("https://") }
            url?.let { item to it }
        }
    }
    val comments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray?.size()
        ?: post.long("comment_count")?.toInt() ?: post.long("comments_count")?.toInt()
    val reactions = remember(post) {
        items.sumOf { item ->
            item.get("reactions")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0
        }
    }
    val date = remember(post) {
        post.rollcallTimestampMs("created_at", "createdAt")?.let { ms ->
            runCatching {
                Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
            }.getOrNull()
        }
    }
    var selectedPhoto by rememberSaveable(post.string("uid")) { mutableIntStateOf(0) }
    val photoIndex = selectedPhoto.coerceIn(0, (photos.size - 1).coerceAtLeast(0))
    var reactionPickerOpen by remember(post.string("uid")) { mutableStateOf(false) }
    val photoInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (photos.isNotEmpty()) {
            val shape = RoundedCornerShape(28.dp)
            val currentItem = photos[photoIndex].first
            val currentReactions = remember(post, photoIndex) {
                currentItem.rows("reactions")
                    .mapNotNull { it.string("reaction") }
                    .groupingBy { it }.eachCount().entries.toList()
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp)
                .padding(top = 20.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                val photoSide = minOf(maxWidth, maxHeight)
                val imageContext = LocalContext.current
                val imagePx = with(LocalDensity.current) { photoSide.roundToPx().coerceAtLeast(1) }
                val frontUrl = photos[photoIndex].second
                val frontRequest = remember(imageContext, frontUrl, imagePx) {
                    photoRequest(imageContext, frontUrl, imagePx, PhotoRequestPurpose.Ui).build()
                }
                Box(Modifier.size(photoSide)) {
                if (photos.size > 1) {
                    val behind = (photoIndex + 1) % photos.size
                    val behindUrl = photos[behind].second
                    val behindRequest = remember(imageContext, behindUrl, imagePx) {
                        photoRequest(imageContext, behindUrl, imagePx, PhotoRequestPurpose.Ui).build()
                    }
                    MediaAsyncImage(behindRequest, null,
                        Modifier.fillMaxSize().padding(horizontal = 8.dp)
                            .offset(y = (-15).dp).rotate(-4f)
                            .clip(shape).background(LocketAvatarBg),
                        contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().shadow(8.dp, shape).clip(shape)
                    .background(LocketAvatarBg).clickable(
                        enabled = photos.size > 1,
                        interactionSource = photoInteraction,
                        indication = null,
                        onClickLabel = "Xem ảnh tiếp theo"
                    ) {
                        reactionPickerOpen = false
                        selectedPhoto = (photoIndex + 1) % photos.size
                    }) {
                    MediaAsyncImage(frontRequest, "Ảnh ${photoIndex + 1} của $name",
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Text("${photoIndex + 1} / ${photos.size}", color = Color.White,
                    fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .42f)).padding(horizontal = 10.dp, vertical = 5.dp))
                if (currentReactions.isNotEmpty()) {
                    Row(
                        Modifier.align(Alignment.BottomStart).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        currentReactions.take(4).forEach { (emoji, count) ->
                            Text(if (count > 1) "$emoji $count" else emoji, color = Color.White,
                                fontSize = 14.sp,
                                modifier = Modifier.clip(CircleShape)
                                    .background(Color.Black.copy(alpha = .42f))
                                    .padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                    }
                }
                if (reactionPickerOpen) {
                    Row(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 52.dp)
                            .clip(CircleShape).background(Color.Black.copy(alpha = .72f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        listOf("❤️", "😂", "😮", "😢", "🔥", "👍").forEach { emoji ->
                            TextButton(
                                enabled = !actionInFlight,
                                onClick = {
                                    reactionPickerOpen = false
                                    onReaction(currentItem.string("uid").orEmpty(), emoji)
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) { Text(emoji, fontSize = 20.sp) }
                        }
                    }
                }
                IconButton(
                    enabled = !actionInFlight,
                    onClick = { reactionPickerOpen = !reactionPickerOpen },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).size(42.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .42f))
                ) {
                    Icon(Icons.Outlined.AddReaction, "Thả cảm xúc vào ảnh này",
                        tint = Color.White, modifier = Modifier.size(22.dp))
                }
                if (photos.size > 1) {
                    Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .38f)).padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val first = (photoIndex - 2).coerceIn(0, (photos.size - 5).coerceAtLeast(0))
                        for (index in first until minOf(first + 5, photos.size)) {
                            Box(Modifier.size(if (index == photoIndex) 8.dp else 6.dp)
                                .clip(CircleShape).background(Color.White.copy(alpha = if (index == photoIndex) 1f else .48f)))
                        }
                    }
                }
                }
            }
        } else Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Text("Không có ảnh hiển thị", color = Color.White.copy(alpha = .62f))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(LocketAvatarBg)) {
                AvatarAsyncImage(avatarUrl, null, Modifier.fillMaxSize(), name = name, uid = uid)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                date?.let { Text(it, color = Color.White.copy(alpha = .55f), fontSize = 12.sp, maxLines = 1) }
            }
            if (reactions > 0) Text("$reactions cảm xúc · ", fontSize = 12.sp,
                color = Color.White.copy(alpha = .64f))
            val actionsEnabled = !actionInFlight && uid.isNotBlank()
            val actionTint = Color.White.copy(alpha = .88f)
            RollcallFooterAction(
                description = if (uid == owner) "Xóa Rollcall" else "Báo cáo Rollcall",
                enabled = actionsEnabled,
                onClick = { if (uid == owner) onDelete() else onReport() }
            ) {
                Icon(Icons.Default.MoreHoriz, null,
                    tint = if (actionsEnabled) actionTint else actionTint.copy(alpha = .38f),
                    modifier = Modifier.size(28.dp))
            }
            RollcallFooterAction(
                description = comments?.let { "$it bình luận" } ?: "Bình luận",
                onClick = {
                    // Keep the comment target tied to the currently displayed photo.
                    onComments(photos.getOrNull(photoIndex)?.first?.string("uid")
                        ?: items.firstOrNull()?.string("uid"))
                }
            ) {
                val tint = actionTint
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val outline = Path().apply {
                            moveTo(w * .15f, h * .65f)
                            cubicTo(w * -.01f, h * .38f, w * .20f, h * .07f, w * .51f, h * .07f)
                            cubicTo(w * .78f, h * .07f, w * .93f, h * .24f, w * .93f, h * .49f)
                            cubicTo(w * .93f, h * .75f, w * .73f, h * .89f, w * .49f, h * .87f)
                            lineTo(w * .34f, h * .84f)
                            quadraticTo(w * .17f, h * .95f, w * .08f, h * .92f)
                            close()
                        }
                        drawPath(outline, tint, style = Stroke(width = 1.9.dp.toPx(),
                            cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    comments?.let { count ->
                        Text(if (count > 99) "99+" else count.toString(),
                            color = tint, fontWeight = FontWeight.Bold,
                            fontSize = if (count > 99) 8.sp else if (count > 9) 11.sp else 13.sp,
                            maxLines = 1, modifier = Modifier.offset(y = (-1).dp).clearAndSetSemantics {})
                    }
                }
            }
        }
    }
}

/** Keep both footer actions on the same 48 dp touch grid; only the glyph scales. */
@Composable
private fun RollcallFooterAction(
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled) .92f else 1f,
        animationSpec = tween(LocketMicroMotion.STATE_MS),
        label = "rollcall-footer-press"
    )
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = Modifier.size(48.dp).semantics { contentDescription = description }
    ) {
        Box(Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }, contentAlignment = Alignment.Center) {
            content()
        }
    }
}

/** The picker enforces exactly two distinct images before entering this preview. */
@Composable
private fun RollcallUploadPreview(
    photos: List<android.net.Uri>,
    uploading: Boolean,
    stage: String,
    progress: Float,
    error: String?,
    alreadyPosted: Boolean,
    retry: Boolean,
    onConfirm: () -> Unit,
    onPickAgain: () -> Unit,
    onDismiss: () -> Unit
) {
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
                when {
                    uploading -> {
                        Text(stage.ifBlank { "Đang đăng Rollcall…" },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    error != null -> Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    alreadyPosted -> Text(
                        "Bạn đã đăng Rollcall tuần này. Đăng lại có thể bị máy chủ từ chối; " +
                            "hãy xóa bài cũ trước nếu muốn thay ảnh.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    else -> Text("Đã chọn đúng 2 ảnh. Bấm Đăng để tải lên Rollcall tuần này.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(if (uploading) "Hủy tải lên" else "Đóng")
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !uploading) {
                Text(if (retry && error != null) "Thử lại" else "Đăng")
            }
        },
        dismissButton = {
            TextButton(onClick = onPickAgain, enabled = !uploading) { Text("Chọn lại") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RollcallCommentsSheet(
    viewModel: LocketViewModel,
    post: JsonObject,
    owner: String,
    friends: List<Friend>,
    resolvedNames: Map<String, Pair<String, String>>,
    ownName: String,
    ownAvatar: String,
    initialItemUid: String?,
    sheetColor: Color,
    onPostUpdated: (JsonObject) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val postUid = post.string("uid").orEmpty()
    val postUserUid = rollcallPostUser(post)
    val rawComments = post.get("comments")?.takeIf { it.isJsonArray }?.asJsonArray
    var comments by remember(postUid) {
        mutableStateOf(
            post.rows("comments").sortedWith(
                compareBy { it.rollcallTimestampMs("created_at", "createdAt") ?: Long.MAX_VALUE }
            )
        )
    }
    val names = remember(friends) { friends.associateBy { it.uid } }
    var input by remember(postUid) { mutableStateOf("") }
    var sending by remember(postUid) { mutableStateOf(false) }
    var sheetError by remember(postUid) { mutableStateOf<String?>(null) }
    var sheetMessage by remember(postUid) { mutableStateOf<String?>(null) }
    var replyTo by remember(postUid) { mutableStateOf<JsonObject?>(null) }
    var likeInFlight by remember(postUid) { mutableStateOf<Set<String>>(emptySet()) }
    var menuCommentUid by remember(postUid) { mutableStateOf<String?>(null) }
    var expandedTimestampKey by remember(postUid) { mutableStateOf<String?>(null) }
    var confirmAction by remember(postUid) { mutableStateOf<Pair<JsonObject, String>?>(null) }
    var actionInFlight by remember(postUid) { mutableStateOf(false) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val composerColor = ambientOverlayColor(sheetColor, Color(0xFF333333), 0.075f)
    val commentAvatarColor = ambientOverlayColor(sheetColor, LocketAvatarBg, 0.12f)
    val ownBubbleColor = lerp(sheetColor, LocketYellow, 0.24f)
    val otherBubbleColor = lerp(sheetColor, Color.White, 0.13f)

    fun publishUpdated(newComments: List<JsonObject>) {
        comments = newComments
        val updated = post.deepCopy()
        updated.add("comments", JsonArray().apply {
            newComments.forEach { add(it.deepCopy()) }
        })
        onPostUpdated(updated)
    }

    fun displayName(uid: String): String = when {
        uid == owner -> ownName.ifBlank { "Bạn" }
        else -> names[uid]?.displayName?.ifBlank { names[uid]?.username }
            ?: resolvedNames[uid]?.first ?: "Không rõ người gửi"
    }

    fun sendComment() {
        val text = input.trim()
        if (text.isEmpty() || sending) return
        val itemUid = replyTo?.let(::rollcallCommentItemUid)
            ?: initialItemUid
            ?: post.rows("items").firstOrNull()?.string("uid")
        if (itemUid.isNullOrBlank() || postUid.isBlank() || postUserUid.isBlank()) {
            sheetError = "Bài này thiếu thông tin để bình luận."
            return
        }
        sending = true
        sheetError = null
        sheetMessage = null
        val replyUserUid = replyTo?.let(::rollcallCommentUser)?.takeIf { it.isNotBlank() }
        scope.launch {
            val result = viewModel.apiClient.postRollcallComment(
                owner = owner,
                body = text,
                postItemUid = itemUid,
                postUid = postUid,
                postUserUid = postUserUid,
                replyUserUid = replyUserUid
            )
            sending = false
            result.onSuccess { created ->
                val createdUid = created.string("uid")
                val merged = if (createdUid != null && comments.any { it.string("uid") == createdUid }) {
                    comments.map { if (it.string("uid") == createdUid) created else it }
                } else {
                    comments + created
                }
                publishUpdated(merged.sortedWith(
                    compareBy { it.rollcallTimestampMs("created_at", "createdAt") ?: Long.MAX_VALUE }
                ))
                input = ""
                replyTo = null
                scope.launch {
                    if (merged.isNotEmpty()) listState.animateScrollToItem(merged.lastIndex)
                }
            }.onFailure {
                sheetError = it.message ?: "Không gửi được bình luận"
            }
        }
    }

    LaunchedEffect(postUid) {
        if (comments.isNotEmpty()) listState.scrollToItem(comments.lastIndex)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetColor,
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        dragHandle = {
            Box(Modifier.padding(vertical = 10.dp).size(width = 32.dp, height = 4.dp)
                .clip(CircleShape).background(Color.White.copy(alpha = .32f)))
        }
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.60f)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${comments.size} bình luận",
                fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(vertical = 4.dp))
            Spacer(Modifier.height(8.dp))
            if (comments.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (rawComments?.size() == 0 || rawComments == null) "Chưa có bình luận"
                        else "Chưa tải được nội dung bình luận",
                        color = Color.White.copy(alpha = .6f), fontSize = 14.sp)
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
                    contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(comments, key = { it.string("uid") ?: it.toString() }) { comment ->
                        val uid = rollcallCommentUser(comment)
                        val friend = names[uid]
                        val name = displayName(uid)
                        val avatar = if (uid == owner) ownAvatar
                            else friend?.avatarUrl?.takeIf { it.isNotBlank() }
                                ?: resolvedNames[uid]?.second.orEmpty()
                        val body = comment.string("body")
                        val commentUid = comment.string("uid").orEmpty()
                        val likes = comment.stringList("likes")
                        val liked = owner in likes
                        val timestamp = comment.rollcallTimestampMs("created_at", "createdAt")
                        val timestampKey = comment.string("uid") ?: comment.toString()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 19.dp).size(36.dp).clip(CircleShape).background(commentAvatarColor)) {
                                CompositionLocalProvider(LocalAvatarFallbackBackground provides commentAvatarColor) {
                                    AvatarAsyncImage(avatar, null, Modifier.fillMaxSize(), name = name, uid = uid)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 10.dp))
                                Spacer(Modifier.height(4.dp))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                        val bubble = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp,
                                            bottomStart = 6.dp, bottomEnd = 22.dp)
                                        Text(
                                            body ?: "Không đọc được bình luận",
                                            fontSize = 15.sp, lineHeight = 20.sp,
                                            color = Color.White.copy(alpha = .96f),
                                            modifier = Modifier.weight(1f, fill = false)
                                                .clip(bubble)
                                                .background(if (uid == owner) ownBubbleColor else otherBubbleColor)
                                                .clickable(enabled = timestamp != null, onClickLabel = "Hiện hoặc ẩn thời gian") {
                                                    expandedTimestampKey = if (expandedTimestampKey == timestampKey) null else timestampKey
                                                }
                                                .padding(horizontal = 12.dp, vertical = 9.dp)
                                        )
                                        Box {
                                            IconButton(
                                                enabled = commentUid.isNotBlank() && !actionInFlight,
                                                onClick = { menuCommentUid = commentUid },
                                                modifier = Modifier.size(40.dp)
                                            ) {
                                                Icon(Icons.Default.MoreHoriz, "Tùy chọn bình luận",
                                                    tint = Color.White.copy(alpha = .44f), modifier = Modifier.size(19.dp))
                                            }
                                            DropdownMenu(
                                                expanded = menuCommentUid == commentUid,
                                                onDismissRequest = { menuCommentUid = null }
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("Trả lời") },
                                                    onClick = {
                                                        menuCommentUid = null
                                                        replyTo = comment
                                                    }
                                                )
                                                if (uid == owner) {
                                                    DropdownMenuItem(
                                                        text = { Text("Xóa bình luận") },
                                                        onClick = {
                                                            menuCommentUid = null
                                                            confirmAction = comment to "delete"
                                                        }
                                                    )
                                                } else {
                                                    DropdownMenuItem(
                                                        text = { Text("Báo cáo bình luận") },
                                                        onClick = {
                                                            menuCommentUid = null
                                                            confirmAction = comment to "report"
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            enabled = commentUid.isNotBlank() && commentUid !in likeInFlight,
                                            onClick = {
                                                likeInFlight = likeInFlight + commentUid
                                                sheetError = null
                                                scope.launch {
                                                    val result = viewModel.apiClient.likeRollcallComment(
                                                        owner, postUid, postUserUid, commentUid, !liked)
                                                    likeInFlight = likeInFlight - commentUid
                                                    result.onSuccess {
                                                        val updated = comment.deepCopy()
                                                        val newLikes = if (liked) likes - owner
                                                            else (likes + owner).distinct()
                                                        updated.add("likes", JsonArray().apply {
                                                            newLikes.forEach { add(it) }
                                                        })
                                                        publishUpdated(comments.map {
                                                            if (it.string("uid") == commentUid) updated else it
                                                        })
                                                    }.onFailure {
                                                        sheetError = it.message ?: "Không thích được bình luận"
                                                    }
                                                }
                                            },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(
                                                if (liked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                                                if (liked) "Bỏ thích bình luận" else "Thích bình luận",
                                                tint = if (liked) Color(0xFFFF4D67) else Color.White.copy(alpha = .58f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        if (likes.isNotEmpty()) {
                                            Text("${likes.size}", fontSize = 12.sp,
                                                color = Color.White.copy(alpha = .6f))
                                        }
                                    }
                                }
                                if (timestamp != null) {
                                    val shown = expandedTimestampKey == timestampKey
                                    val timestampAlpha = animateFloatAsState(
                                        targetValue = if (shown) 1f else 0f,
                                        animationSpec = tween(if (shown) 140 else 0),
                                        label = "rollcall-comment-timestamp"
                                    )
                                    // Keep identical measured bounds in both states; animate only drawing.
                                    Text(formatChatTimestamp(timestamp), fontSize = 11.sp,
                                        color = Color.White.copy(alpha = .48f),
                                        modifier = Modifier.padding(start = 10.dp, top = 4.dp)
                                            .graphicsLayer { alpha = timestampAlpha.value }
                                            .then(if (shown) Modifier else Modifier.clearAndSetSemantics {}),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            sheetError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            sheetMessage?.let { message ->
                Text(message, color = Color.White.copy(alpha = .72f), fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            replyTo?.let { target ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Đang trả lời ${displayName(rollcallCommentUser(target))}",
                        color = Color.White.copy(alpha = .65f), fontSize = 12.sp,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { replyTo = null }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, "Hủy trả lời", tint = Color.White,
                            modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(composerColor)
                .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it.take(2000) },
                    enabled = !sending,
                    modifier = Modifier.weight(1f).padding(vertical = 11.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(LocketYellow),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendComment() }),
                    maxLines = 4,
                    decorationBox = { inner ->
                        Box {
                            if (input.isEmpty()) {
                                Text("Thêm bình luận...", color = Color.White.copy(alpha = .45f),
                                    fontSize = 15.sp)
                            }
                            inner()
                        }
                    }
                )
                IconButton(onClick = { sendComment() },
                    enabled = input.isNotBlank() && !sending,
                    modifier = Modifier.size(44.dp)) {
                    if (sending) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = LocketYellow,
                            strokeWidth = 2.dp)
                    } else {
                        Box(Modifier.size(32.dp).clip(CircleShape).background(
                            if (input.isNotBlank()) LocketYellow else Color.White.copy(alpha = .10f)
                        ), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.ArrowUpward, "Gửi bình luận",
                                tint = if (input.isNotBlank()) Color.Black else Color.White.copy(alpha = .4f),
                                modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    confirmAction?.let { (comment, action) ->
        val isDelete = action == "delete"
        AlertDialog(
            onDismissRequest = { if (!actionInFlight) confirmAction = null },
            title = { Text(if (isDelete) "Xóa bình luận?" else "Báo cáo bình luận?") },
            text = {
                Text(if (isDelete) "Bình luận của bạn sẽ bị xóa khỏi máy chủ."
                    else "Bình luận này sẽ được gửi tới Locket để kiểm tra.")
            },
            confirmButton = {
                Button(
                    enabled = !actionInFlight,
                    onClick = {
                        val commentUid = comment.string("uid").orEmpty()
                        actionInFlight = true
                        sheetError = null
                        scope.launch {
                            val result = if (isDelete) {
                                viewModel.apiClient.deleteRollcallComment(
                                    owner, postUid, postUserUid, commentUid)
                            } else {
                                viewModel.apiClient.reportRollcallComment(
                                    owner, postUid, postUserUid, commentUid)
                            }
                            actionInFlight = false
                            confirmAction = null
                            result.onSuccess {
                                if (isDelete) {
                                    publishUpdated(comments.filterNot {
                                        it.string("uid") == commentUid
                                    })
                                    sheetMessage = "Đã xóa bình luận."
                                } else {
                                    sheetMessage = "Đã báo cáo bình luận."
                                }
                            }.onFailure {
                                sheetError = it.message
                                    ?: if (isDelete) "Không xóa được bình luận"
                                    else "Không báo cáo được bình luận"
                            }
                        }
                    }
                ) { Text(if (isDelete) "Xóa" else "Báo cáo") }
            },
            dismissButton = {
                TextButton(enabled = !actionInFlight,
                    onClick = { confirmAction = null }) { Text("Hủy") }
            }
        )
    }
}
