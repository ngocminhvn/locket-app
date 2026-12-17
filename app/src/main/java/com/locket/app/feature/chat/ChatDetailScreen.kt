package com.locket.app.feature.chat


import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.common.formatChatTimestamp
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.reportMessage
import com.locket.app.designsystem.ambient.LocalChatRouteColors
import com.locket.app.designsystem.ambient.chatComposerTintBrush
import com.locket.app.designsystem.ambient.chatRoutePalette
import com.locket.app.designsystem.ambient.chatTintChrome
import com.locket.app.designsystem.ambient.rememberChatAvatarTint
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.rememberLiveHeadMotion
import com.locket.app.designsystem.theme.LocketXChatSent
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.moment.MomentCaption
import com.locket.app.feature.moment.MomentEmojiSheet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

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
    viewModel: LocketXViewModel,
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
    val draftSession = remember(context) { com.locket.app.core.storage.SessionManager(context.applicationContext) }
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
            onError = { menuBusy = false; com.locket.app.designsystem.components.reportFailure("Lỗi: $it") }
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
    val sentColor = LocketXChatSent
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
                    com.locket.app.designsystem.components.reportFailure("Không gửi được: $err")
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
                            color = LocketXTextDim,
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
                                                    .background(LocketXSheetSurface)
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
                containerColor = LocketXModalBg,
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
                                com.locket.app.designsystem.components.reportFailure("Lỗi: $error")
                                dismissMessageMenu()
                            }
                            if (deleting) viewModel.deleteChatMessage(target.id, convId, success, failure)
                            else viewModel.reportChatMessage(target.id, convId, success, failure)
                        }) { Text(if (deleting) "Thu hồi" else "Báo cáo", color = LocketXRed) }
                },
                dismissButton = { TextButton(enabled = !menuBusy, onClick = { dismissMessageMenu() }) { Text("Hủy") } }
            )
        }
    }
}
