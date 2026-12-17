package com.locket.app.ui.screens

import com.locket.app.ui.components.rememberLiveHeadMotion
import com.locket.app.ui.components.rememberLocketEntrance
import com.locket.app.ui.components.locketSmallEntrance

import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.components.ChatHeader
import com.locket.app.ui.components.ChatComposer
import com.locket.app.ui.components.NewChatMessagePill
import com.locket.app.ui.components.rememberUnseenChatMessage
import com.locket.app.ui.components.startsChatTimeBlock
import com.locket.app.ui.components.formatChatTimestamp
import com.locket.app.ui.components.chatRowSpacing
import com.locket.app.ui.components.isSingleChatEmoji
import com.locket.app.ui.components.ChatMessageContent
import com.locket.app.ui.components.chatBottomInsets
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.PhotoRequestPurpose
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.ui.components.LocalAvatarFallbackBackground
import com.locket.app.model.ChatMessage
import com.locket.app.model.Friend
import com.locket.app.model.MessageReaction
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.theme.*
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Chat that 2 chieu: tin nhan doc tu Firestore conversations/{id}/messages
 * (Room cache-first, sync REST — tuong duong polling cua onSnapshot goc),
 * gui qua sendChatMessageV2, danh dau da doc qua markAsRead.
 * Khong dung tin nhan dung tu moment, khong them tin local khi gui.
 * Cuon len dau danh sach thi tai them tin cu (nextPageToken); khi dang mo
 * chat thi polling nhe moi ~12s de tin moi ve gan realtime hon — chua phai
 * realtime that (Firestore :listen streaming chua lam).
 * Nhan giu 1 tin: reaction (bam dung emoji da react thi go), thu hoi tin
 * cua minh (deleteChatMessage — goc goi la "unsend"), bao cao tin nguoi
 * khac (reportMessage).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    viewModel: LocketViewModel,
    friend: Friend,
    onBack: () -> Unit,
    routeSettled: Boolean = true
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showQuickEmojis by remember { mutableStateOf(false) }
    var sending by remember(friend.uid) { mutableStateOf(false) }
    var reactingTo by remember(friend.uid) { mutableStateOf<ChatMessage?>(null) }
    var menuAnchor by remember(friend.uid) { mutableStateOf<Rect?>(null) }
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var showReactionPicker by remember { mutableStateOf(false) }
    var menuBusy by remember { mutableStateOf(false) }
    val messageBounds = remember(friend.uid) { mutableMapOf<String, Rect>() }
    // Buoc xac nhan trong menu tin nhan: null = chon emoji/menu,
    // "delete" = xac nhan thu hoi, "report" = xac nhan bao cao.
    var menuConfirm by remember { mutableStateOf<String?>(null) }
    // Da cuon xuong duoi 1 lan sau khi mo chat chua (chan tu tai tin cu
    // ngay khi vua mo).
    var chatSettled by remember(friend.uid) { mutableStateOf(false) }
    var chatOpened by remember(friend.uid) { mutableStateOf(false) }

    val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val pending by viewModel.pendingChat.collectAsStateWithLifecycle()
    // Unconfirmed sends remain in the outbox, not in the conversation UI.
    val pendingHere = remember(pending, messages, friend.uid) {
        val confirmedTokens = messages.mapNotNullTo(HashSet()) { it.clientToken }
        pending.filter { it.receiver == friend.uid && it.acknowledged && !it.failed && it.token !in confirmedTokens }
    }
    val isChatLoading by viewModel.isChatLoading.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val myUid = currentUser.uid
    val draftSession = remember(context) { com.locket.app.storage.SessionManager(context.applicationContext) }
    val draftKey = "chat_draft:" + friend.uid
    var inputMessage by remember(myUid, friend.uid) {
        mutableStateOf(draftSession.readAux(myUid, draftKey).orEmpty())
    }
    fun updateDraft(value: String) {
        inputMessage = value
        draftSession.writeAux(myUid, draftKey, value.takeIf { it.isNotEmpty() })
    }
    fun openMessageMenu(msg: ChatMessage) {
        if (menuBusy) return
        focusManager.clearFocus()
        keyboardController?.hide()
        menuAnchor = messageBounds[msg.id]
        reactingTo = msg
        menuConfirm = null
    }
    fun dismissMessageMenu() {
        reactingTo = null
        menuConfirm = null
        showReactionPicker = false
        menuAnchor = null
    }
    fun copyMessage(msg: ChatMessage) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Tin nhắn", msg.text))
        dismissMessageMenu()
    }
    fun reactToMessage(msg: ChatMessage, emoji: String) {
        val convId = activeConversationId ?: return
        if (msg.isMe || menuBusy) return
        menuBusy = true
        dismissMessageMenu()
        viewModel.reactToChatMessage(
            conversationId = convId, messageId = msg.id, emoji = emoji,
            onSuccess = { menuBusy = false },
            onRemoved = { menuBusy = false },
            onError = { menuBusy = false; com.locket.app.ui.components.reportFailure("Lỗi: $it") }
        )
    }
    val listState = key(myUid, friend.uid) { rememberLazyListState() }
    val chatRows = remember(messages, pendingHere) {
        (messages.asReversed().map { ChatDisplayRow(message = it) } +
            pendingHere.asReversed().map { ChatDisplayRow(pending = it) })
            .sortedByDescending { it.timestamp }
    }
    // Animate only genuinely new live rows, never fade the entire cached chat on opening.
    val head = chatRows.firstOrNull()
    val hasUnseenMessage = rememberUnseenChatMessage(
        myUid to friend.uid, listState, head?.anchorKey, head?.timestamp ?: 0L,
        ownMessage = head?.pending != null || head?.message?.isMe == true,
        previousHeadStillPresent = { previous -> chatRows.any { it.anchorKey == previous } }
    )
    val headMotion = rememberLiveHeadMotion(
        scopeKey = myUid to friend.uid,
        headKey = head?.key,
        headTimestamp = head?.timestamp ?: 0L,
        // A confirmed own message replaces its pending row without replay.
        // Large attached moment cards keep their existing media transition.
        eligible = head?.pending != null || (head?.message?.let {
            !it.isMe && it.thumbnailUrl.isNullOrBlank()
        } == true),
        active = routeSettled && chatOpened && chatSettled && !isChatLoading
    )
    val hasChatRows = chatRows.isNotEmpty()
    val zone = java.time.ZoneId.systemDefault()
    val lastOutgoingKey = chatRows.firstOrNull()?.takeIf { it.pending != null || it.message?.isMe == true }?.key
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val receipt = conversations.firstOrNull { it.id == activeConversationId && it.friend.uid == friend.uid }
    val repeatedMomentCards = remember(messages) { repeatedChatMomentCards(messages) }
    val currentMessages by rememberUpdatedState(messages)
    val currentRowCount by rememberUpdatedState(chatRows.size)

    val displayName = friend.displayName.ifBlank { friend.username.ifBlank { friend.uid } }
    val headerName = displayName.trim().substringBefore(' ').ifBlank { displayName }
    val attachmentIndex by viewModel.momentIndex.collectAsStateWithLifecycle()
    val cachedAttachments by viewModel.cachedChatAttachments.collectAsStateWithLifecycle()
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val friendsByUid = remember(friends, friend) { (listOf(friend) + friends).associateBy { it.uid } }
    val density = LocalDensity.current
    // Reference: the direct-chat Moment occupies about 75% of screen width.
    val momentCardWidth = (LocalConfiguration.current.screenWidthDp * 0.75f).dp.coerceAtMost(340.dp)
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var headerHeight by remember(friend.uid) { mutableStateOf(0.dp) }
    var composerHeight by remember(friend.uid) { mutableStateOf(0.dp) }
    val topPadding = headerHeight.takeIf { it > 0.dp } ?: (statusInset + 84.dp)
    val bottomPadding = (composerHeight.takeIf { it > 0.dp } ?: 92.dp) + 8.dp

    // Stable conversation tint follows the peer's current avatar, not the scroll position.
    val peerAvatar = friendsByUid[friend.uid]?.avatarUrl ?: friend.avatarUrl
    val chatColor = key(myUid, friend.uid) { rememberChatAvatarTint(friend.uid, peerAvatar) }
    val sharedRouteBackground = LocalChatRouteColors.current != null
    val ambient = chatRoutePalette(chatColor)
    val bubbleColor = lerp(ambient.middle, Color.White, 0.12f)
    val sentColor = LocketChatSent
    val composerBrush = remember(ambient.bottom) { chatComposerTintBrush(ambient.bottom) }
    val topChrome = remember(ambient.top) { chatTintChrome(ambient.top, top = true) }
    val bottomChrome = remember(ambient.bottom) { chatTintChrome(ambient.bottom, top = false) }

    fun sendText(text: String, clearInput: Boolean = false) {
        if (text.isBlank() || sending) return
        sending = true
        if (clearInput && inputMessage == text) updateDraft("")
        viewModel.sendChatMessage(friend.uid, text,
            onSuccess = {
                sending = false
            },
            onError = { err ->
                sending = false
                // The failed outbox row owns its text; do not duplicate it in the composer.
                if (!viewModel.sessionManager.isLoggedIn) {
                    if (clearInput && inputMessage.isBlank()) updateDraft(text)
                    com.locket.app.ui.components.reportFailure("Không gửi được: $err")
                }
            })
    }

    // Mo man chat: tim cuoc tro chuyen that theo uid ban, tai tin that.
    DisposableEffect(friend.uid) {
        viewModel.openChat(friend.uid)
        chatOpened = true
        onDispose { viewModel.closeChatIfActive(friend.uid) }
    }

    LaunchedEffect(hasChatRows) {
        if (hasChatRows) chatSettled = true
    }

    // Live deltas are primary. The ViewModel reconnects and fetches missed messages on failure.

    // Older messages append at the far end of the reversed list. Stable
    // message keys preserve the current scroll position without index math.
    LaunchedEffect(activeConversationId, chatSettled, routeSettled) {
        if (!chatSettled || !routeSettled) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val count = currentRowCount
            currentMessages.isNotEmpty() && count > 0 && info.visibleItemsInfo.any { it.index >= count - 2 } &&
                info.visibleItemsInfo.size < count
        }.collect { nearOldest ->
            val convId = viewModel.activeConversationId.value ?: return@collect
            if (nearOldest && viewModel.chatHasMoreOlder.value && !viewModel.isLoadingOlderChat.value) {
                viewModel.loadOlderChatMessages(convId)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (sharedRouteBackground) Modifier else Modifier.background(chatColor))
            // Apply the larger bottom inset exactly once. The window resizes rather than pans.
            .chatBottomInsets()
    ) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { rootOrigin = it.boundsInRoot().topLeft }) {
            // The list fills the entire IME-safe viewport; only its end
            // padding reserves the floating chrome at the scroll boundaries.
            // Message Stream: tin nhan that tu server (cache Room + sync)
            if (!hasChatRows) {
                if (chatOpened && !isChatLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Chưa có tin nhắn nào",
                            color = LocketTextDim,
                            fontSize = 15.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp),
                    reverseLayout = true,
                    contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding)
                ) {
                    itemsIndexed(chatRows, key = { _, row -> row.key }, contentType = { _, row ->
                        if (!row.message?.thumbnailUrl.isNullOrBlank()) "moment" else "message"
                    }) { index, row ->
                        val older = chatRows.getOrNull(index + 1)
                        val showTime = startsChatTimeBlock(row.timestamp, older?.timestamp, zone)
                        val sameSender = older != null && row.isOwn == older.isOwn &&
                            row.message?.thumbnailUrl.isNullOrBlank() && older.message?.thumbnailUrl.isNullOrBlank()
                        val rowText = row.pending?.text ?: row.message?.text.orEmpty()
                        val rowModifier = Modifier.fillMaxWidth().then(headMotion.modifierFor(row.key))
                            .padding(top = if (older == null) 0.dp else if (sameSender && !showTime && isSingleChatEmoji(rowText)) 10.dp
                                else chatRowSpacing(sameSender, showTime))
                        val draft = row.pending
                        if (draft != null) {
                            Column(rowModifier, horizontalAlignment = Alignment.End) {
                                if (showTime) {
                                    ChatTimeHeader(
                                        formatChatTimestamp(row.timestamp, timeFirst = true),
                                        Modifier.align(Alignment.CenterHorizontally)
                                    )
                                }
                                ChatMessageContent(text = draft.text, own = true, background = sentColor, compactStyle = true)
                                if (row.key == lastOutgoingKey) ChatSendStatus("Đã gửi")
                            }
                        } else {
                            val msg = requireNotNull(row.message)
                            Column(rowModifier) {
                                if (showTime) {
                                    ChatTimeHeader(
                                        formatChatTimestamp(msg.createdAtMs, timeFirst = true),
                                        Modifier.align(Alignment.CenterHorizontally)
                                    )
                                }
                                if (!msg.thumbnailUrl.isNullOrBlank() && msg.id !in repeatedMomentCards) {
                                    // Shared Moment Card in Chat (tin kem moment that)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp),
                                        horizontalAlignment = if (msg.isMe) Alignment.End else Alignment.Start
                                    ) {
                                        ReactionAnchor(
                                            reactions = if (msg.text.isBlank()) msg.reactions else emptyList(),
                                            badgeAtStart = false,
                                            insetBadge = true,
                                            modifier = Modifier.widthIn(max = momentCardWidth).fillMaxWidth(),
                                            onReactionClick = { openMessageMenu(msg) }
                                        ) {
                                            BoxWithConstraints(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1.0f)
                                                    .onGloballyPositioned { if (msg.text.isBlank()) messageBounds[msg.id] = it.boundsInRoot() }
                                                    .clip(RoundedCornerShape(38.dp))
                                                    .background(LocketSheetSurface)
                                                    .combinedClickable(
                                                        onClick = {},
                                                        onLongClick = { openMessageMenu(msg) }
                                                    )
                                            ) {
                                                val url = msg.thumbnailUrl
                                                val imagePx = constraints.maxWidth.takeIf { constraints.hasBoundedWidth }
                                                    ?: context.resources.displayMetrics.widthPixels
                                                val request = remember(context, url, imagePx) {
                                                    photoRequest(context, url, imagePx, PhotoRequestPurpose.Ui).build()
                                                }
                                                MediaAsyncImage(
                                                    model = request,
                                                    contentDescription = null,
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentScale = ContentScale.Crop
                                                )

                                                val cold = msg.replyMomentUid?.let { cachedAttachments[it] }
                                                val attachment = remember(attachmentIndex, msg.replyMomentUid, msg.thumbnailUrl, cold) {
                                                    attachmentIndex.resolve(msg.replyMomentUid, msg.thumbnailUrl, cold)
                                                }
                                                val linkedMoment = attachment.moment
                                                val ownerUid = attachment.ownerUid
                                                val ownerFriend = ownerUid?.let { friendsByUid[it] }
                                                val ownerName = when {
                                                    ownerUid != null && ownerUid == myUid -> "Bạn"
                                                    ownerFriend != null -> ownerFriend.displayName.ifBlank { ownerFriend.username }
                                                        .ifBlank { linkedMoment?.userName.orEmpty() }
                                                        .ifBlank { "Không rõ tên" }
                                                    else -> linkedMoment?.userName.orEmpty().ifBlank { "Không rõ người đăng" }
                                                }
                                                val ownerAvatar = when {
                                                    ownerUid != null && ownerUid == myUid -> currentUser.profilePictureUrl
                                                        .ifBlank { linkedMoment?.userAvatarUrl.orEmpty() }
                                                    ownerFriend != null -> ownerFriend.avatarUrl.ifBlank { linkedMoment?.userAvatarUrl.orEmpty() }
                                                    else -> linkedMoment?.userAvatarUrl.orEmpty()
                                                }
                                                // The sender of a reply and the author of its attached photo are different roles.
                                                Row(
                                                    modifier = Modifier
                                                        .padding(20.dp)
                                                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.46f))
                                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                                        .align(Alignment.TopStart),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    ChatAvatar(ownerAvatar, ownerUid.orEmpty(), 24, if (ownerUid == myUid) currentUser.displayName.ifBlank { currentUser.username } else ownerName)
                                                    Text(
                                                        text = ownerName,
                                                        color = Color.White,
                                                        fontSize = 16.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.weight(1f, fill = false),
                                                        maxLines = 1,
                                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                    )
                                                    // Do not pass the reply timestamp off as the photo's creation date.
                                                    val dateLabel = linkedMoment?.timestampSeconds?.let(::chatMomentDate).orEmpty()
                                                    if (dateLabel.isNotBlank()) {
                                                        Text(dateLabel, color = Color.White.copy(alpha = 0.62f), fontSize = 14.sp,
                                                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis)
                                                    }
                                                }
                                                linkedMoment?.let {
                                                    MomentCaption(it, Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 20.dp))
                                                }
                                            }
                                        }
                                        // Text kem theo moment (neu co)
                                        if (msg.text.isNotBlank()) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            MessageBubble(msg = msg, bubbleColor = bubbleColor, sentColor = sentColor, onBounds = { messageBounds[msg.id] = it }, onLongClick = { openMessageMenu(msg) })
                                        }
                                    }
                                } else if (msg.isMe) {
                                    MessageBubble(msg = msg, bubbleColor = bubbleColor, sentColor = sentColor,
                                        onBounds = { messageBounds[msg.id] = it }, onLongClick = { openMessageMenu(msg) })
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.Bottom,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        ChatAvatar(friend.avatarUrl, friend.uid, 32, friend.displayName.ifBlank { friend.username })
                                        MessageBubble(msg = msg, bubbleColor = bubbleColor, sentColor = sentColor,
                                            modifier = Modifier.weight(1f), onBounds = { messageBounds[msg.id] = it }, onLongClick = { openMessageMenu(msg) })
                                    }
                                }
                                if (msg.isMe && row.key == lastOutgoingKey) {
                                    val state = if (receipt?.sendReadReceipt == false) 0 else chatReceiptStatus(msg.createdAtMs, receipt?.otherLastReadAtMs, receipt?.otherLastDeliveredAtMs)
                                    ChatSendStatus(when (state) { 2 -> "Đã xem"; 1 -> "Đã nhận"; else -> "Đã gửi" })
                                }
                            }
                        }
                    }
                }
            }

                    // Header and composer are siblings of the full-height list.
                    ChatHeader(
                        title = headerName,
                        onBack = onBack,
                        background = topChrome,
                        modifier = Modifier.align(Alignment.TopCenter)
                            .onSizeChanged { headerHeight = with(density) { it.height.toDp() } },
                        avatar = {
                            ChatAvatar(friend.avatarUrl, friend.uid, 38, displayName)
                        }
                    )
                if (hasUnseenMessage) {
                    NewChatMessagePill(listState, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPadding))
                }
                ChatComposer(
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .onSizeChanged { composerHeight = with(density) { it.height.toDp() } },
                    value = inputMessage,
                    onValueChange = { updateDraft(it) },
                    onSendText = { sendText(it, true) },
                    onQuickEmoji = { sendText(it) },
                    onMoreEmojis = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        showQuickEmojis = true
                    },
                    sending = sending,
                    background = composerBrush,
                    chrome = bottomChrome,
                    compactStyle = true,
                    quickEmojis = listOf("💛", "🫶", "😍")
                )

            val incomingTarget = reactingTo
            if (incomingTarget != null && menuConfirm == null && !showReactionPicker) {
                val currentTarget = messages.firstOrNull { it.id == incomingTarget.id } ?: incomingTarget
                val anchor = menuAnchor?.let {
                    Rect(it.left - rootOrigin.x, it.top - rootOrigin.y, it.right - rootOrigin.x, it.bottom - rootOrigin.y)
                }
                val menuTint = lerp(ambient.middle, Color.White, 0.19f)
                ChatAnchoredMessageMenu(
                    anchor = anchor,
                    isImage = currentTarget.text.isBlank() && currentTarget.thumbnailUrl != null,
                    tint = menuTint,
                    canCopy = currentTarget.text.isNotBlank(),
                    canReact = !currentTarget.isMe && !activeConversationId.isNullOrBlank() && !menuBusy,
                    selectedEmoji = currentTarget.reactions.firstOrNull { it.senderUid == myUid }?.emoji,
                    onDismiss = { dismissMessageMenu() },
                    onCopy = { copyMessage(currentTarget) },
                    destructiveLabel = if (currentTarget.isMe) "Thu hồi" else "Báo cáo tin nhắn",
                    destructiveIcon = if (currentTarget.isMe) Icons.Outlined.Delete else Icons.Default.Block,
                    onDestructiveAction = if (activeConversationId.isNullOrBlank()) null else {{
                        menuConfirm = if (currentTarget.isMe) "delete" else "report"
                    }},
                    onReact = { reactToMessage(currentTarget, it) },
                    onMore = { showReactionPicker = true },
                    alignEnd = currentTarget.isMe
                )
            }
        }

    }

    if (showQuickEmojis) {
        MomentEmojiSheet(onDismiss = { showQuickEmojis = false }, onPick = {
            showQuickEmojis = false
            if (!sending) sendText(it)
        })
    }

    BackHandler(enabled = reactingTo != null && menuConfirm == null && !showReactionPicker) {
        dismissMessageMenu()
    }

    val target = reactingTo
    if (target != null) {
        if (showReactionPicker && !target.isMe) {
            MomentEmojiSheet(onDismiss = { showReactionPicker = false }, onPick = {
                showReactionPicker = false
                reactToMessage(target, it)
            })
        } else if (menuConfirm != null) {
            val deleting = menuConfirm == "delete"
            AlertDialog(
                onDismissRequest = { if (!menuBusy) dismissMessageMenu() },
                containerColor = LocketModalBg,
                title = { Text(if (deleting) "Thu hồi tin nhắn?" else "Báo cáo tin nhắn?", color = Color.White) },
                text = { Text(if (deleting) "Tin nhắn này sẽ bị thu hồi." else "Tin nhắn này sẽ được gửi báo cáo.", color = Color.White) },
                confirmButton = {
                    TextButton(enabled = !menuBusy && !activeConversationId.isNullOrBlank(),
                        onClick = {
                            val convId = activeConversationId ?: return@TextButton
                            if (deleting != target.isMe) return@TextButton
                            menuBusy = true
                            val success: () -> Unit = {
                                menuBusy = false
                                Toast.makeText(context, if (deleting) "Đã thu hồi tin nhắn" else "Đã gửi báo cáo", Toast.LENGTH_SHORT).show()
                                dismissMessageMenu()
                            }
                            val failure: (String) -> Unit = { error ->
                                menuBusy = false
                                com.locket.app.ui.components.reportFailure("Lỗi: $error")
                                dismissMessageMenu()
                            }
                            if (deleting) viewModel.deleteChatMessage(target.id, convId, success, failure)
                            else viewModel.reportChatMessage(target.id, convId, success, failure)
                        }) { Text(if (deleting) "Thu hồi" else "Báo cáo", color = LocketRed) }
                },
                dismissButton = { TextButton(enabled = !menuBusy, onClick = { dismissMessageMenu() }) { Text("Hủy") } }
            )
        }
    }
}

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
    val entrance = rememberLocketEntrance()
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
                .locketSmallEntrance(entrance)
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
                .locketSmallEntrance(entrance)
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
                Icon(destructiveIcon, null, tint = LocketRed, modifier = Modifier.size(20.dp))
                Text(destructiveLabel, color = LocketRed, fontSize = 15.sp, maxLines = 1)
            }
        }
    }
}

private data class ChatDisplayRow(
    val message: ChatMessage? = null,
    val pending: LocketViewModel.PendingChat? = null
) {
    val timestamp: Long get() = pending?.createdAt ?: message?.createdAtMs ?: 0L
    val key: String get() = pending?.let { "pending:" + it.token } ?: "message:" + requireNotNull(message).id
    val isOwn: Boolean get() = pending != null || message?.isMe == true
    val anchorKey: String get() = (pending?.token ?: message?.clientToken)
        ?.takeIf { it.isNotBlank() }?.let { "token:" + it } ?: key
}

@Composable
private fun ChatTimeHeader(text: String, modifier: Modifier = Modifier) {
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
private fun ChatSendStatus(text: String, failed: Boolean = false, onRetry: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(end = 8.dp, top = 3.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = if (failed) LocketRed else LocketTextDim, fontSize = 11.sp)
        if (failed) {
            IconButton(onClick = onRetry, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = "Gửi lại", tint = LocketRed, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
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
private fun ReactionAnchor(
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
private fun ChatAvatar(url: String, uid: String, sizeDp: Int, name: String) {
    val background = LocalAvatarFallbackBackground.current ?: LocketAvatarBg
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        AvatarAsyncImage(url, null, Modifier.fillMaxSize(), name = name, uid = uid)
    }
}

private fun chatMomentDate(timestampSeconds: Long): String =
    if (timestampSeconds <= 0L) "" else chatRelativeTime(timestampSeconds * 1000L)

private fun chatRelativeTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    val now = System.currentTimeMillis()
    val minutes = (now - timestampMs).coerceAtLeast(0L) / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    if (minutes < 1L) return "Vừa xong"
    if (hours < 1L) return "${minutes} phút"
    if (days < 1L) return "${hours} giờ"
    val zone = java.time.ZoneId.systemDefault()
    val start = java.time.Instant.ofEpochMilli(timestampMs).atZone(zone)
    val end = java.time.Instant.ofEpochMilli(now).atZone(zone)
    // Use complete calendar months, including short months and leap years.
    var months = java.time.temporal.ChronoUnit.MONTHS.between(start.toLocalDate().withDayOfMonth(1), end.toLocalDate().withDayOfMonth(1))
    if (start.plusMonths(months).isAfter(end)) months--
    if (months < 1L) return if (days < 7L) "${days} ngày" else "${days / 7L} tuần"
    if (months < 12L) return "${months} tháng"
    val years = months / 12L
    val remainingMonths = months % 12L
    return if (remainingMonths == 0L) "${years} năm" else "${years} năm ${remainingMonths} tháng"
}
