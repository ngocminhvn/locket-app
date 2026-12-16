package com.locket.app.ui.screens



import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.PhotoRequestPurpose
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.draw.clipToBounds
import coil3.request.ImageRequest
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.components.MediaAsyncImage
import com.locket.app.ui.components.AvatarAsyncImage
import com.locket.app.model.Friend
import com.locket.app.model.Moment
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.MomentVideo
import com.locket.app.ui.components.*
import com.locket.app.ui.theme.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collect

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeMomentScreen(
    viewModel: LocketViewModel,
    currentMoment: Moment?,
    onNavigate: (String) -> Unit,
    onOpenFriends: () -> Unit,
    onOpenProfile: () -> Unit,
    headerHeight: Dp,
    footerHeight: Dp,
    isActive: Boolean = true,
    onZoomChange: (Boolean) -> Unit = {},
    openActionsRequested: Boolean = false,
    onActionsRequestConsumed: () -> Unit = {},
    ambientBase: Color? = null
) {
    val context = LocalContext.current
    val gridTransition = LocalMomentGridTransition.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val momentViewCounts by viewModel.momentViewCounts.collectAsStateWithLifecycle()

    // Luot xem (Batch 7a): chi tai cho moment CUA MINH (server 401 cho
    // moment cua ban). Loi -> khong co so lieu -> an chip.
    LaunchedEffect(currentMoment?.id, currentUser.uid, isActive) {
        val moment = currentMoment
        if (isActive && moment != null && moment.userUid == currentUser.uid && momentViewCounts[moment.id] == null) {
            viewModel.refreshMomentViews(moment)
        }
    }

    // Menu tuy chon cua moment dang xem: null = dong; "menu" = danh sach
    // muc; "delete"/"report"/"hide"/"block" = hop thoai xac nhan muc do.
    // Mau theo ChatDetailScreen (AlertDialog nen 0xFF1E1E22, chu do cho
    // thao tac nguy hiem). Chi hien muc phu hop: moment cua minh thi chi
    // co "Xoa khoanh khac", moment cua nguoi khac thi Bao cao / An / Chan.
    var menuAction by remember(currentMoment?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(openActionsRequested, isActive, currentMoment?.id) {
        if (openActionsRequested && isActive && currentMoment != null) {
            menuAction = "menu"
            onActionsRequestConsumed()
        }
    }
    val photoZoom = rememberPhotoZoom(currentMoment?.id, isActive, onZoomChange)
    val pinching = photoZoom.active
    LaunchedEffect(isActive) { if (!isActive) menuAction = null }
    androidx.activity.compose.BackHandler(isActive && pinching) { photoZoom.release() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(headerHeight))

            Spacer(modifier = Modifier.weight(0.86f))

            // Main Moment Squircle Card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.0f)
                    .then(momentTransitionModifier(MomentSurface.Feed, currentMoment?.id, measure = isActive))
                    .clip(RoundedCornerShape(46.dp))
                    .background(Color(0xFF1E1E1E))
                    .then(if (currentMoment?.videoUrl.isNullOrBlank()) Modifier.combinedClickable(
                        onLongClick = { if (currentMoment != null && !pinching) menuAction = "menu" },
                        // A single photo tap must not navigate away from the Moment.
                        onClick = { if (pinching) photoZoom.release() }
                    ) else Modifier)
            ) {
                if (currentMoment != null) {
                    val videoUrl = currentMoment.videoUrl
                    var imageLoading by remember(currentMoment.thumbnailUrl) { mutableStateOf(true) }
                    val imagePx = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                    MediaAsyncImage(
                        model = remember(currentMoment.thumbnailUrl, imagePx) {
                            photoRequest(context, currentMoment.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build()
                        },
                        contentDescription = "Moment",
                        modifier = Modifier.fillMaxSize()
                            .then(photoZoom.gestureModifier(isActive && videoUrl.isNullOrBlank()))
                            .then(if (isActive && videoUrl.isNullOrBlank()) photoZoom.imageModifier() else Modifier),
                        contentScale = ContentScale.Crop,
                        onLoading = { imageLoading = true },
                        onSuccess = {
                            imageLoading = false
                            gridTransition?.painter(MomentSurface.Feed, currentMoment.id, it.painter)
                        },
                        onError = { imageLoading = false }
                    )
                    if (!videoUrl.isNullOrBlank() && isActive && !imageLoading) {
                        key(currentMoment.id) {
                            MomentVideo(videoUrl, Modifier.fillMaxSize(), captionBlur = currentMoment.overlay?.blur,
                                zoom = photoZoom, onLongPress = { if (!photoZoom.active) menuAction = "menu" })
                        }
                    }

                    if (!pinching) MomentCaption(currentMoment, Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 20.dp, vertical = 20.dp))
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Chưa có khoảnh khắc nào", color = LocketTextDim)
                    }
                }



            }

            // A fixed metadata slot prevents the square photo from moving
            // when switching between the compact byline and music attribution.
            Spacer(Modifier.height(15.dp))
            Box(Modifier.fillMaxWidth().height(44.dp).alpha(if (pinching) 0f else 1f),
                contentAlignment = Alignment.Center) {
                if (currentMoment != null) {
                    val own = currentMoment.userUid == currentUser.uid
                    val name = if (own) currentUser.displayName.ifBlank { currentUser.username }
                        else currentMoment.userName.trim()
                    val age = momentAge(currentMoment.timestampSeconds)
                    val overlay = currentMoment.overlay
                    if (overlay?.kind == "music") {
                        val provider = remember(overlay) {
                            if (SpotifyCaptionSource.canonicalTrack(overlay.spotifyUrl) != null) "Spotify"
                            else if (runCatching {
                                val uri = java.net.URI(overlay.linkUrl)
                                val host = uri.host.orEmpty()
                                uri.scheme == "https" && uri.userInfo == null &&
                                    (host == "music.apple.com" || host.endsWith(".music.apple.com"))
                            }.getOrDefault(false)) "Apple Music" else null
                        }
                        Row(Modifier.padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(44.dp).clip(CircleShape).background(LocketAvatarBg),
                                contentAlignment = Alignment.Center) {
                                AvatarAsyncImage(currentMoment.userAvatarUrl, null, Modifier.fillMaxSize(),
                                    name = name, uid = currentMoment.userUid)
                            }
                            Column(Modifier.weight(1f, fill = false)) {
                                Text(name.ifBlank { if (own) "Bạn" else currentMoment.userUid },
                                    color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (own) "Bạn • $age" else age,
                                    color = Color.White.copy(alpha = 0.44f), fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (provider != null) {
                                Box(Modifier.width(2.dp).height(16.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.44f)))
                                Text(provider, color = Color.White.copy(alpha = 0.55f), fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    } else {
                        Row(Modifier.padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!own) Box(Modifier.size(27.dp).clip(CircleShape).background(LocketAvatarBg),
                                contentAlignment = Alignment.Center) {
                                AvatarAsyncImage(currentMoment.userAvatarUrl, null, Modifier.fillMaxSize(),
                                    name = name, uid = currentMoment.userUid)
                            }
                            Text(if (own) "Bạn" else name.substringBefore(' ').ifBlank { currentMoment.userUid },
                                modifier = Modifier.weight(1f, fill = false),
                                color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(age, color = Color.White.copy(alpha = 0.44f),
                                fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Spacer(Modifier.height(footerHeight))
        }

        // Menu tuy chon cua moment + hop thoai xac nhan (pattern giong
        // ChatDetailScreen: 1 AlertDialog, text doi theo menuAction).
        if (menuAction == "menu" && currentMoment != null) {
            MomentActionsSheet(currentMoment, currentMoment.userUid == currentUser.uid,
                onDismiss = { menuAction = null }, onAction = { menuAction = it }, ambientBase = ambientBase)
        }
        if (menuAction == "delete" && currentMoment != null) {
            val moment = currentMoment
            var deleting by remember(moment.id) { mutableStateOf(false) }
            DeleteMomentDialog("Xóa khoảnh khắc?", deleting, onDismiss = { menuAction = null }) { globally ->
                deleting = true
                viewModel.deleteMoment(moment, globally,
                    onSuccess = {
                        deleting = false
                        menuAction = null
                    },
                    onError = { err ->
                        deleting = false
                        com.locket.app.ui.components.reportFailure("Lỗi: $err")
                    })
            }
        }
        if (menuAction != null && menuAction != "menu" && menuAction != "delete" && currentMoment != null) {
            val moment = currentMoment
            val isOwn = moment.userUid == currentUser.uid
            val firstName = moment.userName.trim().substringBefore(' ').ifBlank { moment.userUid }
            AlertDialog(
                onDismissRequest = { menuAction = null },
                containerColor = LocketModalBg,
                title = {
                    Text(
                        text = when (menuAction) {
                            "report" -> "Báo cáo khoảnh khắc?"
                            "hide" -> "Ẩn $firstName?"
                            "block" -> "Chặn $firstName?"
                            else -> "Tùy chọn"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    when (menuAction) {
                        "report" -> Text(
                            text = "Khoảnh khắc này sẽ được gửi đi để xem lại. Chủ sở hữu sẽ không được thông báo.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        "hide" -> Text(
                            text = "Bạn sẽ không xem Locket của người này nữa và họ sẽ không nhận Locket mới bạn gửi. Họ không được thông báo và hai bạn vẫn ở trong danh sách bạn bè của nhau.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        "block" -> Text(
                            text = "Họ sẽ không thể nhắn tin cho bạn, xem các Locket của bạn hoặc gửi lời mời kết bạn nữa. Locket sẽ không thông báo cho họ khi bạn chặn họ.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        else -> {}
                    }
                },
                confirmButton = {
                    when (menuAction) {
                        "report" -> TextButton(onClick = {
                            viewModel.reportMoment(
                                moment = moment,
                                onSuccess = {
                                    Toast.makeText(context, "Đã gửi báo cáo", Toast.LENGTH_SHORT).show()
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.ui.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Báo cáo", color = LocketRed, fontWeight = FontWeight.Bold)
                        }
                        "hide" -> TextButton(onClick = {
                            viewModel.hideFriend(
                                userUid = moment.userUid,
                                onSuccess = {
                                    Toast.makeText(context, "Đã ẩn $firstName", Toast.LENGTH_SHORT).show()
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.ui.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Ẩn", color = LocketRed, fontWeight = FontWeight.Bold)
                        }
                        "block" -> TextButton(onClick = {
                            viewModel.blockFriend(
                                userUid = moment.userUid,
                                onSuccess = {
                                    Toast.makeText(context, "Đã chặn $firstName", Toast.LENGTH_SHORT).show()
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.ui.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Chặn", color = LocketRed, fontWeight = FontWeight.Bold)
                        }
                        else -> {}
                    }
                },
                dismissButton = {
                    TextButton(onClick = { menuAction = null }) {
                        Text("Hủy", color = Color.White)
                    }
                }
            )
        }
    }
}

private fun momentAge(timestamp: Long): String {
    val seconds = ((System.currentTimeMillis() / 1000) - timestamp).coerceAtLeast(0)
    return when {
        seconds < 60 -> "vừa xong"
        seconds < 3600 -> "${seconds / 60}m"
        seconds < 86400 -> "${seconds / 3600}h"
        else -> "${seconds / 86400}d"
    }
}


/** A single shared reaction bar, outside the vertical pager. */
@Composable
internal fun MomentReactionBar(
    viewModel: LocketViewModel,
    currentMoment: Moment?,
    ambientBase: Color?,
    onReaction: (String) -> Unit
) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val sendingReplies by viewModel.sendingMomentReplies.collectAsStateWithLifecycle()
    // Defense in depth: never offer or submit a reply to the signed-in user's own moment.
    val canReply = currentUser.uid.isNotBlank() && currentMoment != null &&
        currentMoment.userUid.isNotBlank() && currentMoment.userUid != currentUser.uid
    val replyKey = currentMoment?.id?.let { currentUser.uid to it }
    val sending = replyKey != null && replyKey in sendingReplies
    var messageText by remember(currentMoment?.id, currentUser.uid) { mutableStateOf("") }
    var showEmoji by remember(currentMoment?.id) { mutableStateOf(false) }
    var showReply by remember(currentMoment?.id, currentUser.uid) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun sendReply() {
        val moment = currentMoment ?: return
        val text = messageText
        if (!canReply || text.isBlank() || (currentUser.uid to moment.id) in viewModel.sendingMomentReplies.value) return
        viewModel.sendChatMessage(
            receiverUid = moment.userUid,
            message = text,
            momentUid = moment.id,
            onSuccess = {
                if (messageText == text) {
                    messageText = ""
                    showReply = false
                }
            },
            onError = { err ->
                com.locket.app.ui.components.reportFailure("Lỗi: $err")
            }
        )
    }
    fun react(emoji: String) {
        if (!canReply) return
        currentMoment?.let {
            onReaction(emoji)
            viewModel.reactToMoment(it.id, it.userUid, emoji)
        }
    }
    if (showEmoji && canReply) MomentEmojiSheet(onDismiss = { showEmoji = false }, onPick = { react(it); showEmoji = false })
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .height(58.dp).clip(CircleShape).background(momentChromeTint(ambientBase, Color.White.copy(alpha = 0.12f)))
            .padding(start = 24.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.weight(1f).fillMaxHeight().clickable(enabled = canReply) { showReply = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Text(messageText.ifBlank { "Gửi tin nhắn..." },
                color = Color.White.copy(alpha = if (messageText.isBlank()) 0.72f else 0.9f),
                fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        for (emoji in listOf("💛", "😍", "🔥")) {
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = canReply) { react(emoji) },
                contentAlignment = Alignment.Center) {
                Text(emoji, fontSize = 28.sp)
            }
        }
        IconButton(onClick = { showEmoji = true }, enabled = canReply,
            modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.AddReaction, "Emoji", tint = Color.White.copy(alpha = 0.60f),
                modifier = Modifier.size(28.dp))
        }
    }

    if (showReply && canReply && currentMoment != null) {
        MomentReplyDialog(
            moment = currentMoment,
            ambientBase = ambientBase,
            message = messageText,
            sending = sending,
            onMessageChange = { messageText = it },
            onDismiss = { keyboard?.hide(); showReply = false },
            onSend = { sendReply() }
        )
    }
}

/** A separate window leaves the moment, caption and root navigation in place behind the IME. */
@Composable
private fun MomentReplyDialog(
    moment: Moment,
    ambientBase: Color?,
    message: String,
    sending: Boolean,
    onMessageChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSend: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0.74f)
            window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val focusRequester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
            withFrameNanos { }
            keyboard?.show()
        }
        val firstName = moment.userName.trim().substringBefore(' ').ifBlank { moment.userUid }
        val entrance = rememberLocketEntrance()
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null, onClick = onDismiss
            ))
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom))
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(bottom = 8.dp).locketSmallEntrance(entrance)) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(LocketAvatarBg),
                        contentAlignment = Alignment.Center) {
                        AvatarAsyncImage(moment.userAvatarUrl, null, Modifier.fillMaxSize(), name = moment.userName, uid = moment.userUid)
                    }
                    Column {
                        Text("Đang trả lời", color = Color.White.copy(alpha = 0.60f),
                            fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(firstName, color = Color.White, fontSize = 19.sp,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(30.dp))
                        .background(ambientOverlayColor(ambientBase, Color(0xFF242422), lift = 0.045f))
                        .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicTextField(
                        value = message,
                        onValueChange = onMessageChange,
                        readOnly = sending,
                        modifier = Modifier.weight(1f).focusRequester(focusRequester),
                        textStyle = profileTextStyle(17.sp, 22.sp, FontWeight.SemiBold).copy(color = Color.White),
                        cursorBrush = SolidColor(LocketYellow),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                        minLines = 1, maxLines = 4,
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth()) {
                                if (message.isEmpty()) Text("Trả lời $firstName...",
                                    color = Color.White.copy(alpha = 0.55f), fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                inner()
                            }
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    val canSend = message.isNotBlank() && !sending
                    val sendTint by rememberLocketStateColor(if (canSend) LocketYellow else Color.White.copy(alpha = 0.16f))
                    Box(Modifier.size(28.dp).clip(CircleShape)
                        .background(sendTint)
                        .clickable(enabled = canSend, onClick = onSend),
                        contentAlignment = Alignment.Center) {
                        if (sending) CircularProgressIndicator(Modifier.size(15.dp),
                            color = Color.White, strokeWidth = 2.dp)
                        else Icon(Icons.Default.ArrowUpward, "Gửi", tint = Color(0xFF242422),
                            modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OwnMomentActivityBar(
    viewModel: LocketViewModel,
    moment: Moment,
    ambientPalette: AmbientPalette? = null
) {
    val viewersByMoment by viewModel.momentViewers.collectAsStateWithLifecycle()
    val cursors by viewModel.momentViewCursors.collectAsStateWithLifecycle()
    val errors by viewModel.momentViewErrors.collectAsStateWithLifecycle()
    val loading by viewModel.momentViewsLoading.collectAsStateWithLifecycle()
    val showViews by viewModel.showViewCount.collectAsStateWithLifecycle()
    var open by remember(moment.id) { mutableStateOf(false) }
    val viewers = viewersByMoment[moment.id]
    val account by viewModel.currentUser.collectAsStateWithLifecycle()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var reactions by remember(account.uid, moment.id) { mutableStateOf<List<com.locket.app.api.LocketApiClient.MomentReaction>?>(null) }
    var reactionError by remember(account.uid, moment.id) { mutableStateOf(false) }
    var retryReaction by remember(account.uid, moment.id) { mutableStateOf(0) }
    LaunchedEffect(account.uid, moment.id, showViews, retryReaction, lifecycle) {
        if (showViews && !moment.isLocal && account.uid.isNotBlank() && moment.userUid == account.uid) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                reactions = null
                reactionError = false
                try {
                    viewModel.apiClient.listenOwnMomentReactions(account.uid, moment).collect { reactions = it }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { reactionError = true }
                catch (_: LinkageError) { reactionError = true }
            }
        }
    }
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val poll = remember(moment.id, moment.overlaysJson) { com.locket.app.model.CaptionOverlays.pollOptions(moment) }
    val pollVotes = remember(reactions, poll) {
        if (poll == null) emptyMap() else reactions.orEmpty().filter {
            it.intensity == 0.0 && it.emoji in listOf(poll.first, poll.second)
        }.distinctBy { it.uid }.associate { it.uid to it.emoji }
    }
    val reactionsByPerson = remember(reactions, poll) {
        reactions.orEmpty().filterNot { poll != null && it.intensity == 0.0 && it.emoji in listOf(poll.first, poll.second) }.groupBy { it.uid }
    }
    val people = remember(reactions, viewers, friends) {
        val known = (friends + viewers.orEmpty()).associateBy { it.uid }
        (reactions.orEmpty().map { it.uid } + viewers.orEmpty().map { it.uid }).distinct().map { uid ->
            known[uid] ?: Friend(uid = uid, username = "", displayName = "")
        }
    }
    val emojis = reactionsByPerson.values.flatten().sortedByDescending { it.createdAt }.map { it.emoji }.distinct().take(if (pollVotes.isEmpty()) 3 else 2)
    val knownEmpty = reactions?.isEmpty() == true && viewers?.isEmpty() == true &&
        !reactionError && errors[moment.id] == null && moment.id !in loading
    if (showViews && !moment.isLocal) {
        Box(Modifier.fillMaxWidth().height(58.dp), contentAlignment = Alignment.Center) {
            Row(Modifier.clip(CircleShape).background(momentChromeTint(ambientPalette?.bottom, Color.White.copy(alpha = 0.10f)))
                .clickable { open = true; viewModel.refreshMomentViews(moment) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("✦", color = Color.White.copy(alpha = 0.65f), fontSize = 18.sp)
                Text(if (knownEmpty) "Chưa có hoạt động nào!" else "Hoạt động", color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (emojis.isNotEmpty()) Text(emojis.joinToString(" "), fontSize = 16.sp)
                if (people.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-7).dp), verticalAlignment = Alignment.CenterVertically) {
                        people.take(3).forEach { ViewerAvatar(it, 32.dp) }
                        if (people.size > 3) Box(Modifier.size(32.dp).clip(CircleShape)
                            .background(Color(0xFF595350)), contentAlignment = Alignment.Center) {
                            Text("+${people.size - 3}", color = Color.White, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    } else {
        Spacer(Modifier.height(58.dp))
    }
    if (open && showViews) {
        val sheetPalette = ambientPalette ?: rememberAmbientPalette(moment.thumbnailUrl, AmbientMode.HOME)
        ModalBottomSheet(onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = sheetPalette.bottom,
            contentColor = Color.White,
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.55f)) },
            shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)) {
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Hoạt động", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 4.dp, bottom = 18.dp))
                    if (reactionError) TextButton(onClick = { retryReaction++ }) { Text("Không tải được biểu cảm · Thử lại") }
                    else if (reactions == null) Text("Đang tải biểu cảm…", color = Color.White.copy(alpha = 0.65f))
                    else if (emojis.isNotEmpty()) Text(emojis.joinToString(" "), fontSize = 24.sp, modifier = Modifier.padding(bottom = 12.dp))
                    if (poll != null && reactions != null && !reactionError) {
                        val prefix = if ((reactions?.size ?: 0) >= 100) "≥" else ""
                        Text("${poll.first} $prefix${pollVotes.values.count { it == poll.first }}   ${poll.second} $prefix${pollVotes.values.count { it == poll.second }}",
                            color = Color.White, fontSize = 18.sp, modifier = Modifier.padding(bottom = 12.dp))
                    }
                    if (viewers == null && moment.id in loading && people.isEmpty()) {
                        Spacer(Modifier.height(88.dp))
                    } else if (viewers == null && people.isEmpty()) {
                        com.locket.app.ui.components.FailureDetails(errors[moment.id] ?: "Chưa tải được hoạt động", color = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.padding(16.dp), onRetry = { viewModel.refreshMomentViews(moment) })
                    } else if (people.isEmpty()) {
                        Text(if (knownEmpty) "Chưa có hoạt động nào!" else "Chưa có lượt xem", color = Color.White.copy(alpha = 0.65f), modifier = Modifier.padding(24.dp))
                    } else {
                        if (viewers == null && moment.id !in loading) {
                            TextButton(onClick = { viewModel.refreshMomentViews(moment) }) { Text("Chưa tải được lượt xem · Thử lại") }
                        }
                        val listState = rememberLazyListState()
                        val nearEnd by remember(listState, people.size) {
                            derivedStateOf {
                                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                                lastVisible >= 0 && lastVisible >= people.size - 2
                            }
                        }
                        val nextCursor = cursors[moment.id]
                        val isLoading = moment.id in loading
                        val loadError = errors[moment.id]
                        LaunchedEffect(moment.id, nextCursor, nearEnd, isLoading, loadError) {
                            if (nextCursor != null && nearEnd && !isLoading && loadError == null) {
                                viewModel.refreshMomentViews(moment, loadMore = true)
                            }
                        }
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 550.dp),
                            state = listState,
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            items(people, key = { it.uid }) { viewer ->
                                Row(
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(150),
                                        placementSpec = null,
                                        fadeOutSpec = tween(120)
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    ViewerAvatar(viewer, 44.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(viewer.displayName.trim().substringBefore(' ').ifBlank { viewer.username.ifBlank { viewer.uid } },
                                            color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                        val sent = reactionsByPerson[viewer.uid].orEmpty().map { it.emoji }.distinct().take(3)
                                        val vote = pollVotes[viewer.uid]
                                        val detail = listOfNotNull(vote?.let { "Bình chọn $it" }, sent.takeIf { it.isNotEmpty() }?.joinToString(" "),
                                            "Đã xem! ✨".takeIf { viewers.orEmpty().any { it.uid == viewer.uid } }).joinToString(" · ")
                                        if (detail.isNotBlank()) Text(detail, color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp)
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

@Composable
private fun ViewerAvatar(viewer: Friend, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(LocketAvatarBg), contentAlignment = Alignment.Center) {
        AvatarAsyncImage(viewer.avatarUrl, null, Modifier.fillMaxSize(), name = viewer.displayName.ifBlank { viewer.username }, uid = viewer.uid)
    }
}
