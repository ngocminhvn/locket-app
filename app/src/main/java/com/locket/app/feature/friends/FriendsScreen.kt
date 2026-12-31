package com.locket.app.feature.friends

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction


import androidx.compose.foundation.interaction.MutableInteractionSource

import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.media.AvatarImages
import com.locket.app.core.model.Friend
import com.locket.app.core.model.User
import com.locket.app.core.network.PublicLocketXInvite
import com.locket.app.core.network.searchUserByUsername
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.LocketXBackButton
import com.locket.app.designsystem.components.LocketXEmptyState
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.glass.liquidGlassEffect
import com.locket.app.designsystem.motion.locketXPressScale
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXRed
import com.locket.app.designsystem.theme.LocketXSearchBg
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.feed.prefetchVisibleAvatars
import com.locket.app.feature.profile.QrShareBottomSheet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
fun FriendsScreen(
    viewModel: LocketXViewModel,
    onBack: () -> Unit,
    sharedInvite: String? = null,
    onSharedInviteConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val friends by viewModel.friends.collectAsStateWithLifecycle()
    val friendsLoad by viewModel.friendsLoad.collectAsStateWithLifecycle()
    val incomingRequests by viewModel.incomingFriendRequests.collectAsStateWithLifecycle()
    val recommendations by viewModel.friendRecommendations.collectAsStateWithLifecycle()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    LaunchedEffect(currentUser.uid) { viewModel.refreshFriendsScreen() }
    val owner = LocalLifecycleOwner.current
    val outboxState by viewModel.outgoingRequests.collectAsStateWithLifecycle()
    val outbox = outboxState.takeIf { it.account == currentUser.uid }
    val pendingSent = outbox?.requests.orEmpty()
    val pendingIds = remember(pendingSent) { pendingSent.mapTo(hashSetOf()) { it.uid } }
    var outboxRefresh by remember(currentUser.uid) { mutableIntStateOf(0) }
    val cancelling = remember(currentUser.uid) { mutableStateMapOf<String, Boolean>() }
    val removing = remember(currentUser.uid) { mutableStateMapOf<String, Boolean>() }
    var removeCandidate by remember(currentUser.uid) { mutableStateOf<Friend?>(null) }
    removeCandidate?.let { friend ->
        val busy = removing[friend.uid] == true
        val name = friend.displayName.ifBlank { friend.username.ifBlank { "người bạn này" } }
        LocketXDialog(
            onDismissRequest = { if (!busy) removeCandidate = null },
            title = { Text("Xóa bạn bè?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = { Text("Bạn có chắc muốn xóa $name khỏi danh sách bạn bè?", color = Color.White) },
            confirmButton = {
                DialogAction(destructive = true,
                    enabled = !busy,
                    onClick = {
                        removing[friend.uid] = true
                        viewModel.removeFriend(friend.uid, onError = { error ->
                            removing.remove(friend.uid)
                            removeCandidate = null
                            com.locket.app.designsystem.components.reportFailure(error)
                        }) {
                            removing.remove(friend.uid)
                            removeCandidate = null
                            Toast.makeText(context, "Đã xóa $name", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.Black)
                    else Text("Xóa", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                DialogAction(secondary = true, enabled = !busy, onClick = { removeCandidate = null }) {
                    Text("Hủy")
                }
            }
        )
    }
    LaunchedEffect(owner, currentUser.uid, outboxRefresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.observeOutgoingFriendRequests(currentUser.uid)
        }
    }

    var showQr by remember { mutableStateOf(false) }
    if (showQr) QrShareBottomSheet(currentUser, viewModel, onDismiss = { showQr = false })

    var searchQuery by remember(currentUser.uid) { mutableStateOf("") }
    var searchedUser by remember(currentUser.uid) { mutableStateOf<User?>(null) }
    var isSearching by remember(currentUser.uid) { mutableStateOf(false) }
    var searchError by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    var sendError by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    val sending = remember(currentUser.uid) { mutableStateMapOf<String, Boolean>() }
    val responding = remember(currentUser.uid) { mutableStateMapOf<String, Boolean>() }
    val locallySent = remember(currentUser.uid) { mutableStateMapOf<String, Boolean>() }
    // Local pending state bridges the acknowledgement and the live outbox.
    LaunchedEffect(pendingIds) {
        pendingIds.forEach { locallySent.remove(it) }
    }
    val searchCache = remember(currentUser.uid) { linkedMapOf<String, Pair<Long, User?>>() }
    LaunchedEffect(sharedInvite, currentUser.uid) {
        if (!sharedInvite.isNullOrBlank() && currentUser.uid.isNotBlank()) {
            searchQuery = sharedInvite
            onSharedInviteConsumed()
        }
    }
    LaunchedEffect(searchQuery, currentUser.uid) {
        val query = searchQuery.trim()
        searchedUser = null
        searchError = null
        sendError = null
        isSearching = false
        if (query.isBlank() || currentUser.uid.isBlank()) return@LaunchedEffect
        val invite = com.locket.app.core.network.InviteLink.fromShare(query)
        if (invite != null) {
            kotlinx.coroutines.delay(350)
            if (searchQuery.trim() == query && currentUser.uid == viewModel.sessionManager.currentUser.uid) {
                InviteStore.receive(context, invite, currentUser.uid, "paste")
                searchQuery = ""
            }
            return@LaunchedEffect
        }
        if (com.locket.app.core.network.PublicLocketXInvite.parse(query) == null) {
            return@LaunchedEffect
        }
        val cached = searchCache[query]
        if (cached != null && android.os.SystemClock.elapsedRealtime() - cached.first < 300_000L) {
            searchedUser = cached.second
            return@LaunchedEffect
        }
        isSearching = true
        try {
            kotlinx.coroutines.delay(350)
            val result = viewModel.apiClient.searchUserByUsername(query)
            if (searchQuery.trim() == query) result.onSuccess { user ->
                searchedUser = user
                searchCache[query] = android.os.SystemClock.elapsedRealtime() to user
                while (searchCache.size > 50) searchCache.remove(searchCache.keys.first())
            }.onFailure { if (searchQuery.trim() == query) searchError = it.message ?: "Không tìm được người dùng" }
        } finally { if (searchQuery.trim() == query) isSearching = false }
    }

    // Public username lookup and the existing friends list are independent.
    val friendsListState = key(currentUser.uid) { rememberLazyListState() }
    val discoveryListState = key(currentUser.uid) { rememberLazyListState() }
    val avatarPx = with(LocalDensity.current) { AvatarImages.bucketPx(48f, density) }
    val friendIndexes = remember(friends) {
        friends.mapIndexed { index, friend -> "friend:${friend.uid}" to index }.toMap()
    }
    LaunchedEffect(friendsListState, friends, friendIndexes, avatarPx) {
        snapshotFlow {
            friendsListState.layoutInfo.visibleItemsInfo.mapNotNull { friendIndexes[it.key as? String] }.lastOrNull()
        }.collectLatest { last ->
            if (last != null) viewModel.prefetchVisibleAvatars(
                friends.drop(last + 1).take(4), avatarPx
            )
        }
    }

    // Keep both scroll viewports at their normal size while the IME overlays
    // the bottom of this screen. The search field stays at the top.
    Column(
        modifier = Modifier.fillMaxSize().background(LocketXBlack)
            .statusBarsPadding().navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LocketXBackButton(onClick = onBack)
            Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = "Bạn bè",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.size(46.dp))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Keep a dedicated, independently scrollable viewport for friends.
            // Discovery can also scroll when requests exceed its normal viewport.
            val discoveryMaxHeight = maxHeight * 0.65f
            Column(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = discoveryListState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = discoveryMaxHeight),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    item(key = "intro") {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(modifier = Modifier.height(4.dp))

                            // Exact username or explicit public invite link
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { value ->
                                    if (value.trim() != searchQuery.trim()) {
                                        searchedUser = null
                                        searchError = null
                                        sendError = null
                                        isSearching = false
                                    }
                                    searchQuery = value
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        tint = LocketXTextDim
                                    )
                                },
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (searchQuery.isNotEmpty()) {
                                            IconButton(onClick = {
                                                searchQuery = ""
                                                searchedUser = null
                                                searchError = null
                                                sendError = null
                                                isSearching = false
                                            }) {
                                                Icon(Icons.Default.Close, contentDescription = "Xóa tìm kiếm", tint = LocketXTextDim)
                                            }
                                        }
                                    }
                                },
                                placeholder = { Text("Username hoặc link Locket", color = LocketXTextDim) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp),
                                shape = RoundedCornerShape(26.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = Color(0x33FFFFFF),
                                    unfocusedBorderColor = Color(0x22FFFFFF),
                                    focusedContainerColor = LocketXSearchBg,
                                    unfocusedContainerColor = LocketXSearchBg
                                ),
                                singleLine = true
                            )

                            Column(
                                modifier = Modifier.fillMaxWidth().animateContentSize(animationSpec = tween(180)),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                searchError?.let { com.locket.app.designsystem.components.FailureDetails(it, color = LocketXRed, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)) }
                                // Searched User Result Card
                                searchedUser?.let { sUser ->
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .liquidGlassEffect(RoundedCornerShape(16.dp), backgroundColor = LocketXSheetSurface)
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(LocketXAvatarBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AvatarAsyncImage(sUser.profilePictureUrl, null, Modifier.fillMaxSize(), name = sUser.displayName.ifBlank { sUser.username }, uid = sUser.uid)
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(sUser.displayName, color = Color.White, fontWeight = FontWeight.Bold,
                                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                            Text("@${sUser.username}", color = LocketXTextDim, fontSize = 12.sp,
                                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                        val self = sUser.uid == currentUser.uid
                                        val alreadyFriend = friends.any { it.uid == sUser.uid }
                                        val pending = sUser.uid in pendingIds || locallySent[sUser.uid] == true
                                        val incoming = incomingRequests.any { it.uid == sUser.uid }
                                        val busy = sending[sUser.uid] == true
                                        Button(
                                            onClick = {
                                                val queryAtSend = searchQuery.trim()
                                                sending[sUser.uid] = true
                                                sendError = null
                                                scope.launch {
                                                    try {
                                                        val res = viewModel.sendTrackedFriendRequest(sUser.uid)
                                                        if (res.getOrNull() == true) {
                                                            locallySent[sUser.uid] = true
                                                            if (viewModel.outgoingRequests.value.requests.any { it.uid == sUser.uid }) {
                                                                locallySent.remove(sUser.uid)
                                                            }
                                                            Toast.makeText(context, "Đã gửi lời mời kết bạn!", Toast.LENGTH_SHORT).show()
                                                        } else if (searchQuery.trim() == queryAtSend) {
                                                            val reason = res.exceptionOrNull()?.message.orEmpty()
                                                            sendError = if (reason.contains("401") || reason.contains("Unauthenticated", ignoreCase = true))
                                                                "Máy chủ yêu cầu xác thực ứng dụng (401). Mở Locket gốc để gửi lời mời."
                                                            else reason.ifBlank { "Chưa xác nhận được lời mời kết bạn" }
                                                        }
                                                    } finally { sending.remove(sUser.uid) }
                                                }
                                            },
                                            enabled = !self && !alreadyFriend && !pending && !incoming && !busy,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = LocketXYellow,
                                                contentColor = Color.Black,
                                                disabledContainerColor = LocketXSheetSurface,
                                                disabledContentColor = LocketXTextDim
                                            ),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(when {
                                                self -> "Bạn"
                                                alreadyFriend -> "Đã là bạn"
                                                incoming -> "Đã mời bạn"
                                                else -> "Kết bạn"
                                            }, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        }
                                    }
                                    sendError?.let { reason ->
                                        Text(reason, color = LocketXRed, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                                        val officialUrl = com.locket.app.core.network.PublicLocketXInvite.officialUrl(searchQuery)
                                        if (officialUrl != null) TextButton(onClick = {
                                            val uri = android.net.Uri.parse(officialUrl)
                                            val direct = Intent(Intent.ACTION_VIEW, uri).setPackage("com.locket.Locket")
                                            try {
                                                context.startActivity(direct)
                                            } catch (_: android.content.ActivityNotFoundException) {
                                                try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                                catch (_: android.content.ActivityNotFoundException) {
                                                    Toast.makeText(context, "Không có ứng dụng mở link Locket", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }) { Text("Mở trong Locket gốc") }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(20.dp))

                            // Subtitle: "Tìm bạn bè từ các ứng dụng khác"
                            Text(
                                text = "Tìm bạn bè từ các ứng dụng khác",
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.Start)
                            )

                            Spacer(modifier = Modifier.height(14.dp))

                            // Social Buttons Row: QR Code, Messenger, Zalo, Insta, Khác
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceAround
                            ) {
                                SocialShareButton(
                                    label = "QR Code",
                                    backgroundColor = LocketXYellow,
                                    icon = { Icon(Icons.Default.QrCode, null, tint = Color.Black) },
                                    onClick = { showQr = true }
                                )
                                SocialShareButton(
                                    label = "Messenger",
                                    backgroundColor = Color(0xFF0078FF),
                                    icon = { Icon(Icons.Default.Chat, null, tint = Color.White) },
                                    onClick = {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            putExtra(Intent.EXTRA_TEXT, "Kết bạn với tôi trên Locket! https://locket.cam/${currentUser.username}")
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Chia sẻ"))
                                    }
                                )
                                SocialShareButton(
                                    label = "Zalo",
                                    backgroundColor = Color.White,
                                    icon = { Text("Zalo", color = Color(0xFF0068FF), fontWeight = FontWeight.Bold, fontSize = 12.sp) },
                                    onClick = {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            putExtra(Intent.EXTRA_TEXT, "Kết bạn với tôi trên Locket! https://locket.cam/${currentUser.username}")
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Chia sẻ Zalo"))
                                    }
                                )
                                SocialShareButton(
                                    label = "Insta",
                                    backgroundColor = Color(0xFFE1306C),
                                    icon = { Icon(Icons.Default.CameraAlt, null, tint = Color.White) },
                                    onClick = { Toast.makeText(context, "Instagram", Toast.LENGTH_SHORT).show() }
                                )
                                SocialShareButton(
                                    label = "Khác",
                                    backgroundColor = LocketXSheetSurface,
                                    icon = { Icon(Icons.Default.Share, null, tint = Color.White) },
                                    onClick = {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            putExtra(Intent.EXTRA_TEXT, "Kết bạn với tôi trên Locket! https://locket.cam/${currentUser.username}")
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, "Chia sẻ link"))
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(18.dp))

                            // "Tip! Add by username" Card
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .liquidGlassEffect(RoundedCornerShape(20.dp), backgroundColor = LocketXSheetSurface)
                                    .padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PersonAdd,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Tip! Add by username",
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Friends can search @${currentUser.username}",
                                        color = LocketXTextDim,
                                        fontSize = 13.sp
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    tint = LocketXTextDim,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(20.dp))
                        }
                    }
                    if (incomingRequests.isNotEmpty()) {
                        item(key = "incoming-header") {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Lời mời kết bạn (${incomingRequests.size})",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.Start)
                                )

                                Spacer(modifier = Modifier.height(10.dp))
                            }
                        }
                        items(incomingRequests, key = { "incoming:${it.uid}" }) { request ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .border(2.dp, LocketXAvatarBg, CircleShape)
                                        .padding(4.dp)
                                        .clip(CircleShape)
                                        .background(LocketXAvatarBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    AvatarAsyncImage(request.avatarUrl, null, Modifier.fillMaxSize(), name = request.displayName.ifBlank { request.username }, uid = request.uid)
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = request.displayName.ifBlank { request.username.ifBlank { request.uid } },
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    if (request.username.isNotBlank() && request.username != request.displayName) {
                                        Text(
                                            text = "@${request.username}",
                                            color = LocketXTextDim,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                val respondingRequest = responding.containsKey(request.uid)
                                Button(
                                    enabled = !respondingRequest,
                                    onClick = {
                                        responding[request.uid] = true
                                        viewModel.acceptFriendRequest(request.uid,
                                            onDone = {
                                                responding.remove(request.uid)
                                                Toast.makeText(context, "Đã kết bạn với ${request.displayName.ifBlank { request.uid }}", Toast.LENGTH_SHORT).show()
                                            },
                                            onError = { err ->
                                                responding.remove(request.uid)
                                                com.locket.app.designsystem.components.reportFailure("Lỗi chấp nhận: $err")
                                            }
                                        )
                                    },
                                    modifier = Modifier.height(40.dp),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                                ) {
                                    Text("Chấp nhận", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                                        autoSize = compactLabelSize(16.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                IconButton(
                                    enabled = !respondingRequest,
                                    onClick = {
                                        responding[request.uid] = true
                                        viewModel.declineFriendRequest(request.uid,
                                            onDone = {
                                                responding.remove(request.uid)
                                                Toast.makeText(context, "Đã từ chối lời mời kết bạn", Toast.LENGTH_SHORT).show()
                                            },
                                            onError = { err ->
                                                responding.remove(request.uid)
                                                com.locket.app.designsystem.components.reportFailure("Lỗi từ chối: $err")
                                            }
                                        )
                                    },
                                    modifier = Modifier.size(40.dp).background(LocketXAvatarBg, CircleShape)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Từ chối lời mời", tint = Color.White, modifier = Modifier.size(24.dp))
                                }
                            }
                        }
                        item(key = "incoming-gap") { Spacer(Modifier.height(20.dp)) }
                    }
                    if (pendingSent.isNotEmpty()) {
                        item(key = "outgoing-header") {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Lời mời đã gửi", color = Color.White, fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Start))
                                Spacer(Modifier.height(10.dp))
                                if (outbox?.stale == true && !outbox.loading) {
                                    TextButton(onClick = { outboxRefresh++ }) {
                                        Text("Chưa thể đồng bộ · Thử lại")
                                    }
                                }
                            }
                        }
                        items(pendingSent, key = { "outgoing:${it.uid}" }) { request ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(44.dp).clip(CircleShape).background(LocketXAvatarBg),
                                    contentAlignment = Alignment.Center) {
                                    AvatarAsyncImage(request.avatarUrl, null, Modifier.fillMaxSize(),
                                        name = request.displayName.ifBlank { request.username }, uid = request.uid)
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(request.displayName, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                                    val status = if (outbox?.stale == true) "Chưa đồng bộ" else "Đang chờ"
                                    val subtitle = listOfNotNull(request.username.takeIf { it.isNotBlank() }?.let { "@$it" }, status)
                                    Text(subtitle.joinToString(" · "), color = LocketXTextDim, fontSize = 12.sp, maxLines = 1)
                                }
                                TextButton(
                                    enabled = outbox?.stale == false && !cancelling.containsKey(request.uid),
                                    onClick = {
                                        val account = currentUser.uid
                                        cancelling[request.uid] = true
                                        scope.launch {
                                            try {
                                                if (viewModel.cancelOutgoingFriendRequest(account, request.uid)) {
                                                    locallySent.remove(request.uid)
                                                    if (searchedUser?.uid == request.uid) sendError = null
                                                } else {
                                                    com.locket.app.designsystem.components.reportFailure("Chưa xác nhận được việc hủy lời mời")
                                                }
                                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                            catch (e: Exception) {
                                                com.locket.app.designsystem.components.reportFailure(e.message ?: "Không hủy được lời mời", "Hủy lời mời thất bại")
                                            } finally {
                                                cancelling.remove(request.uid)
                                            }
                                        }
                                    }
                                ) { Text(if (cancelling.containsKey(request.uid)) "Đang hủy…" else "Hủy") }
                            }
                        }
                        item(key = "outgoing-gap") { Spacer(Modifier.height(20.dp)) }
                    }
                    if (recommendations.isNotEmpty()) {
                        item(key = "recommendations-header") {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Gợi ý kết bạn",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.Start)
                                )

                                Spacer(modifier = Modifier.height(10.dp))
                            }
                        }
                        items(recommendations, key = { "recommendation:${it.uid}" }) { rec ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(LocketXAvatarBg)
                                        .then(if (rec.avatarUrl.isBlank()) Modifier else Modifier.border(2.dp, LocketXYellow, CircleShape)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    AvatarAsyncImage(rec.avatarUrl, null, Modifier.fillMaxSize(), name = rec.displayName.ifBlank { rec.username }, uid = rec.uid, showMissingAvatarRing = rec.avatarUrl.isBlank())
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rec.displayName.ifBlank { rec.username.ifBlank { rec.uid } },
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                    val subtitle = buildString {
                                        if (rec.username.isNotBlank()) append("@${rec.username}")
                                        if (rec.mutualFriendCount > 0) {
                                            if (isNotEmpty()) append(" · ")
                                            append("${rec.mutualFriendCount} bạn chung")
                                        }
                                    }
                                    if (subtitle.isNotBlank()) {
                                        Text(
                                            text = subtitle,
                                            color = LocketXTextDim,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                val sendingRec = sending.containsKey(rec.uid)
                                Button(
                                    onClick = {
                                        sending[rec.uid] = true
                                        scope.launch {
                                            try {
                                                val res = viewModel.sendTrackedFriendRequest(rec.uid)
                                                if (res.isSuccess) {
                                                    viewModel.dismissRecommendation(rec.uid)
                                                    if (outbox?.stale == true) outboxRefresh++
                                                    Toast.makeText(context, "Đã gửi lời mời kết bạn!", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    com.locket.app.designsystem.components.reportFailure("Lỗi kết bạn: ${res.exceptionOrNull()?.message}")
                                                }
                                            } finally {
                                                sending.remove(rec.uid)
                                            }
                                        }
                                    },
                                    enabled = rec.uid !in pendingIds && !sendingRec,
                                    colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("Kết bạn", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                                        autoSize = compactLabelSize(12.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                IconButton(
                                    onClick = { viewModel.dismissRecommendation(rec.uid) },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .background(LocketXSheetSurface, CircleShape)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Ẩn gợi ý",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        item(key = "recommendations-gap") { Spacer(Modifier.height(20.dp)) }
                    }
                }
                Text(
                    text = if (friends.isEmpty() && friendsLoad != LocketXViewModel.SocialLoad.Ready) "Bạn bè" else "Bạn bè (${friends.size})",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                )
                if (friends.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        when (friendsLoad) {
                            LocketXViewModel.SocialLoad.Loading -> CircularProgressIndicator(Modifier.size(28.dp))
                            LocketXViewModel.SocialLoad.Failed -> TextButton(
                                onClick = { viewModel.refreshFriendsScreen(force = true) }
                            ) { Text("Không tải được bạn bè · Thử lại") }
                            LocketXViewModel.SocialLoad.Ready -> LocketXEmptyState(
                                icon = Icons.Default.PeopleOutline,
                                title = "Chưa có bạn bè",
                                subtitle = "Tìm bạn bè bằng tên hoặc chia sẻ liên kết mời."
                            )
                        }
                    }
                } else {
                LazyColumn(
                    state = friendsListState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    items(friends, key = { "friend:${it.uid}" }, contentType = { "friend" }) { friend ->
                        Row(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(150),
                                placementSpec = tween(180),
                                fadeOutSpec = tween(120)
                            ).fillMaxWidth().padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier.size(48.dp),
                                contentAlignment = Alignment.BottomEnd
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(LocketXAvatarBg)
                                        .then(if (friend.avatarUrl.isBlank()) Modifier else Modifier.border(2.dp, LocketXYellow, CircleShape)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    AvatarAsyncImage(friend.avatarUrl, null, Modifier.fillMaxSize(), name = friend.displayName.ifBlank { friend.username }, uid = friend.uid, showMissingAvatarRing = friend.avatarUrl.isBlank())
                                }
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .background(LocketXYellow, CircleShape)
                                        .border(1.5.dp, Color.Black, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("💛", fontSize = 8.sp)
                                }
                            }

                            Spacer(modifier = Modifier.width(14.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = friend.displayName.ifBlank { friend.username.ifBlank { friend.uid } },
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                if (friend.username.isNotBlank() && friend.username != friend.displayName) {
                                    Text(
                                        text = "@${friend.username}",
                                        color = LocketXTextDim,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Remove friend button ('X') calling removeFriend callable
                            IconButton(
                                onClick = { removeCandidate = friend },
                                enabled = removing[friend.uid] != true,
                                modifier = Modifier
                                    .size(34.dp)
                                    .background(LocketXSheetSurface, CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Xóa",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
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
private fun SocialShareButton(
    label: String,
    backgroundColor: Color,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(interactionSource = press, indication = null, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .locketXPressScale(press)
                .clip(CircleShape)
                .background(backgroundColor),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp
        )
    }
}
