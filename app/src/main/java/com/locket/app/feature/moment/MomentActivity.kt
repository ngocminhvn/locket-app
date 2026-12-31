package com.locket.app.feature.moment

import com.locket.app.designsystem.motion.LocketXVerticalModalBottomSheet
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collect
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.listenOwnMomentReactions
import com.locket.app.designsystem.ambient.AmbientMode
import com.locket.app.designsystem.ambient.AmbientPalette
import com.locket.app.designsystem.ambient.rememberAmbientPalette
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.locketXSmallEntrance
import com.locket.app.designsystem.motion.rememberLocketXEntrance
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.momentChromeTint
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.feature.chat.ChatSendGlyph
import com.locket.app.feature.profile.profileTextStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun ActivitySparkles(tint: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
        fun star(cx: Float, cy: Float, r: Float) {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(cx, cy-r); lineTo(cx+r*0.30f, cy-r*0.30f); lineTo(cx+r, cy)
                lineTo(cx+r*0.30f, cy+r*0.30f); lineTo(cx, cy+r); lineTo(cx-r*0.30f, cy+r*0.30f)
                lineTo(cx-r, cy); lineTo(cx-r*0.30f, cy-r*0.30f); close()
            }
            drawPath(path, tint)
        }
        star(size.width*0.64f, size.height*0.34f, size.width*0.32f)
        star(size.width*0.24f, size.height*0.77f, size.width*0.22f)
    }
}

internal fun momentAge(timestamp: Long): String {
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
    viewModel: LocketXViewModel,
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
        currentMoment.userUid.isNotBlank() && currentMoment.userUid != currentUser.uid &&
        !currentMoment.groupConversationOnly && !currentMoment.isLocal
    val replyKey = currentMoment?.id?.let { currentUser.uid to it }
    val sending = replyKey != null && replyKey in sendingReplies
    var messageText by remember(currentMoment?.id, currentUser.uid) { mutableStateOf("") }
    var showEmoji by remember(currentMoment?.id) { mutableStateOf(false) }
    var showReply by remember(currentMoment?.id, currentUser.uid, currentMoment?.groupId) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun sendReply() {
        val moment = currentMoment ?: return
        val text = messageText
        if (!canReply || text.isBlank() || (currentUser.uid to moment.id) in viewModel.sendingMomentReplies.value) return
        viewModel.sendMomentReply(
            moment = moment,
            message = text,
            onSuccess = {
                if (messageText == text) {
                    messageText = ""
                    showReply = false
                }
            },
            onError = { err ->
                com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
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
            .height(58.dp).clip(CircleShape).background(momentChromeTint(ambientBase, Color.White.copy(alpha = 0.12f), chromaticLift = 0.13f))
            .padding(start = 24.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.weight(1f).fillMaxHeight().clickable(enabled = canReply) { showReply = true },
            contentAlignment = Alignment.CenterStart
        ) {
            Text(messageText.ifBlank { if (currentMoment?.groupId != null) "Nhắn vào nhóm..." else "Gửi tin nhắn..." },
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
internal fun MomentReplyDialog(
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
        val firstName = if (moment.groupId != null) "nhóm" else moment.userName.trim().substringBefore(' ').ifBlank { moment.userUid }
        val entrance = rememberLocketXEntrance()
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
                    modifier = Modifier.padding(bottom = 8.dp).locketXSmallEntrance(entrance)) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(LocketXAvatarBg),
                        contentAlignment = Alignment.Center) {
                        AvatarAsyncImage(moment.userAvatarUrl, null, Modifier.fillMaxSize(), name = moment.userName, uid = moment.userUid, avatarSurface = ambientBase)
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
                        cursorBrush = SolidColor(LocketXYellow),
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
                    Box(Modifier.size(28.dp).clip(CircleShape)
                        .background(LocketXYellow)
                        .clickable(enabled = canSend, onClick = onSend),
                        contentAlignment = Alignment.Center) {
                        ChatSendGlyph(sending, Color(0xFF242422), Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

internal val MomentActivityBarHeight = 58.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OwnMomentActivityBar(
    viewModel: LocketXViewModel,
    moment: Moment,
    ambientPalette: AmbientPalette? = null,
    visible: Boolean = true,
    interactionEnabled: Boolean = visible
) {
    val visibility = animateFloatAsState(if (visible) 1f else 0f,
        animationSpec = tween(120), label = "moment activity visibility")
    val viewersByMoment by viewModel.momentViewers.collectAsStateWithLifecycle()
    val errors by viewModel.momentViewErrors.collectAsStateWithLifecycle()
    val loading by viewModel.momentViewsLoading.collectAsStateWithLifecycle()
    val showViews by viewModel.showViewCount.collectAsStateWithLifecycle()
    var open by remember(moment.id) { mutableStateOf(false) }
    val viewers = viewersByMoment[moment.id]
    val account by viewModel.currentUser.collectAsStateWithLifecycle()
    val mediaActive = LocalTabMediaActive.current
    val seenKeys by viewModel.seenReactionKeys.collectAsStateWithLifecycle()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val snapshots by viewModel.momentReactionSnapshots.collectAsStateWithLifecycle()
    val reactions = snapshots[moment.id]
    var reactionCurrent by remember(account.uid, moment.id) { mutableStateOf(false) }
    var reactionError by remember(account.uid, moment.id) { mutableStateOf(false) }
    var retryReaction by remember(account.uid, moment.id) { mutableStateOf(0) }
    LaunchedEffect(account.uid, moment.id, showViews, retryReaction, lifecycle, mediaActive) {
        if (showViews && mediaActive && !moment.isLocal && account.uid.isNotBlank() && moment.userUid == account.uid) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                reactionCurrent = false
                reactionError = false
                val generation = viewModel.sessionManager.avatarGeneration
                try {
                    viewModel.apiClient.listenOwnMomentReactions(account.uid, moment).collect {
                        viewModel.cacheMomentReactions(account.uid, generation, moment, it)
                        reactionCurrent = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { reactionError = true }
                catch (_: LinkageError) { reactionError = true }
            }
        }
    }
    LaunchedEffect(open, reactions, mediaActive, account.uid, reactionCurrent) {
        if (open && mediaActive && reactionCurrent) viewModel.markActivityReactionsViewed(moment, reactions.orEmpty())
    }
    val unseen = reactions.orEmpty().any { !it.viewed && viewModel.reactionVersion(moment.id, it) !in seenKeys }
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val activityProfiles by viewModel.activityProfiles.collectAsStateWithLifecycle()
    val poll = remember(moment.id, moment.overlaysJson) { com.locket.app.core.model.CaptionOverlays.pollOptions(moment) }
    val pollVotes = remember(reactions, poll) {
        if (poll == null) emptyMap() else reactions.orEmpty().filter {
            it.emoji in listOf(poll.first, poll.second)
        }.distinctBy { it.uid }.associate { it.uid to it.emoji }
    }
    val reactionsByPerson = remember(reactions, poll) {
        reactions.orEmpty().filterNot { poll != null && it.emoji in listOf(poll.first, poll.second) }.groupBy { it.uid }
    }
    val people = remember(reactions, viewers, friends, activityProfiles) {
        activityPeople(reactions.orEmpty().map { it.uid }, viewers.orEmpty(), friends, activityProfiles)
    }
    val emojis = reactionsByPerson.values.flatten().sortedByDescending { it.createdAt }.map { it.emoji }.distinct().take(if (pollVotes.isEmpty()) 3 else 2)
    val knownEmpty = reactionCurrent && reactions?.isEmpty() == true && viewers?.isEmpty() == true &&
        !reactionError && errors[moment.id] == null && moment.id !in loading
    // The chip can reuse a previously confirmed empty snapshot while realtime reconnects.
    val chipEmpty = reactions?.isEmpty() == true && viewers?.isEmpty() == true &&
        !reactionError && errors[moment.id] == null
    if (showViews && !moment.isLocal) {
        Box(Modifier.fillMaxWidth().height(MomentActivityBarHeight)
            .graphicsLayer { alpha = visibility.value }, contentAlignment = Alignment.Center) {
            Row(Modifier.animateContentSize(animationSpec = tween(180), alignment = Alignment.Center)
                .clip(CircleShape).background(momentChromeTint(ambientPalette?.bottom, Color.White.copy(alpha = 0.10f)))
                .clickable(enabled = visible && interactionEnabled) { open = true; viewModel.refreshMomentViews(moment) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ActivitySparkles(if (unseen) LocketXYellow else Color.White.copy(alpha = 0.8f))
                Text(if (chipEmpty) "Chưa có hoạt động nào!" else "Hoạt động", color = Color.White.copy(alpha = 0.78f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (emojis.isNotEmpty()) Text(emojis.joinToString(" "), fontSize = 16.sp)
                if (people.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-7).dp), verticalAlignment = Alignment.CenterVertically) {
                        people.take(3).forEach { ViewerAvatar(it, 32.dp, ambientPalette?.bottom) }
                        if (people.size > 3) Box(Modifier.size(32.dp).clip(CircleShape)
                            .background(Color(0xFF595350)), contentAlignment = Alignment.Center) {
                            Text("+${people.size - 3}", color = Color.White, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    } else {
        Spacer(Modifier.height(MomentActivityBarHeight))
    }
    if (open && showViews && visible) {
        val sheetPalette = ambientPalette ?: rememberAmbientPalette(moment.thumbnailUrl, AmbientMode.HOME)
        LocketXVerticalModalBottomSheet(onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = sheetPalette.bottom,
            contentColor = Color.White,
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
                        com.locket.app.designsystem.components.FailureDetails(errors[moment.id] ?: "Chưa tải được hoạt động", color = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.padding(16.dp), onRetry = { viewModel.refreshMomentViews(moment) })
                    } else if (people.isEmpty()) {
                        Text(if (knownEmpty) "Chưa có hoạt động nào!" else "Chưa có lượt xem", color = Color.White.copy(alpha = 0.65f), modifier = Modifier.padding(24.dp))
                    } else {
                        if (viewers == null && moment.id !in loading) {
                            TextButton(onClick = { viewModel.refreshMomentViews(moment) }) { Text("Chưa tải được lượt xem · Thử lại") }
                        }
                        val listState = rememberLazyListState()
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
                                    ViewerAvatar(viewer, 44.dp, sheetPalette.bottom)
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

/**
 * Danh sach nguoi trong sheet Hoat dong: nguoi tha bieu cam truoc, roi
 * viewers. Ten/avatar lay tu ban be hien tai, viewers, roi ho so da
 * resolve rieng (nguoi khong con ket ban) — ban ghi trang ten khong
 * duoc de len ban ghi co ten that. Chi khi khong nguon nao co ten moi
 * fallback UID tho.
 */
internal fun activityPeople(
    reactionUids: List<String>,
    viewers: List<Friend>,
    friends: List<Friend>,
    resolvedProfiles: Map<String, Friend>
): List<Friend> {
    val known = mutableMapOf<String, Friend>()
    for (person in resolvedProfiles.values + viewers + friends) {
        if (person.uid.isBlank()) continue
        val current = known[person.uid]
        val personNamed = person.displayName.isNotBlank() || person.username.isNotBlank()
        val currentNamed = current != null &&
            (current.displayName.isNotBlank() || current.username.isNotBlank())
        if (current == null || personNamed || !currentNamed) known[person.uid] = person
    }
    return (reactionUids + viewers.map { it.uid }).filter { it.isNotBlank() }.distinct()
        .map { uid -> known[uid] ?: Friend(uid = uid, username = "", displayName = "") }
}

@Composable
internal fun ViewerAvatar(viewer: Friend, size: Dp, surface: Color?) {
    Box(Modifier.size(size).clip(CircleShape).background(LocketXAvatarBg), contentAlignment = Alignment.Center) {
        AvatarAsyncImage(viewer.avatarUrl, null, Modifier.fillMaxSize(), name = viewer.displayName.ifBlank { viewer.username }, uid = viewer.uid, avatarSurface = surface)
    }
}
