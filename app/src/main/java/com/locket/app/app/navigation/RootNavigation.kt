package com.locket.app.app.navigation
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.locket.app.designsystem.components.showNotice
import com.locket.app.designsystem.components.setOfflineIndicator
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import androidx.lifecycle.repeatOnLifecycle

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.AccountSwitcherDialog
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.ambient.ChatRouteColors
import com.locket.app.designsystem.ambient.HomeChromeMotion
import com.locket.app.designsystem.ambient.LocalChatRouteColors
import com.locket.app.designsystem.ambient.LocalMainAmbient
import com.locket.app.designsystem.ambient.ambientBackground
import com.locket.app.designsystem.ambient.cameraAmbient
import com.locket.app.designsystem.ambient.chatRouteBackground
import com.locket.app.designsystem.components.FailureBanner
import com.locket.app.designsystem.components.FailureHost
import com.locket.app.designsystem.components.FeedBottomBar
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.components.LocalTabMediaActive
import com.locket.app.designsystem.components.LocketXProfileAvatar
import com.locket.app.designsystem.components.headerActionSurface
import com.locket.app.designsystem.components.LocketXScaffold
import com.locket.app.designsystem.components.LocketXTopBar
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.clearReportedFailures
import com.locket.app.designsystem.components.locketXHeaderTransition
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.LocalMomentGridTransition
import com.locket.app.designsystem.motion.LocketXChatRouteEasing
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.motion.LocketXSprings
import com.locket.app.designsystem.motion.MomentGridTransition
import com.locket.app.designsystem.motion.MomentGridTransitionOverlay
import com.locket.app.designsystem.motion.MomentSurface
import com.locket.app.designsystem.motion.animateLocketXPage
import com.locket.app.designsystem.motion.locketXChatGestureFinishMs
import com.locket.app.designsystem.motion.locketXChatRouteDurationMs
import com.locket.app.designsystem.motion.locketXHorizontalRoute
import com.locket.app.designsystem.motion.locketXPagerFling
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXTheme
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.feature.auth.LoginScreen
import com.locket.app.feature.auth.WelcomeScreen
import com.locket.app.feature.chat.ChatDetailScreen
import com.locket.app.feature.chat.ConversationsScreen
import com.locket.app.feature.chat.GroupsBrowseDialog
import com.locket.app.feature.chat.closeChat
import com.locket.app.feature.chat.finishChatOpenMotion
import com.locket.app.feature.chat.openChat
import com.locket.app.feature.chat.refreshConversations
import com.locket.app.feature.chat.requestGroupRefresh
import com.locket.app.feature.chat.selectFriend
import com.locket.app.feature.chat.setReplyToFriend
import com.locket.app.feature.feed.HomeGridScreen
import com.locket.app.feature.feed.prepareWidgetOpen
import com.locket.app.feature.feed.refreshFeed
import com.locket.app.feature.friends.FriendsScreen
import com.locket.app.feature.friends.refreshIncomingFriendRequests
import com.locket.app.feature.history.HistoryScreen
import com.locket.app.feature.history.HistoryViewer
import com.locket.app.feature.history.HistoryViewerContent
import com.locket.app.feature.moment.FeedFriendPopup
import com.locket.app.feature.profile.ProfileScreen
import com.locket.app.feature.rollcall.RollcallBrowseDialog
import com.locket.app.integration.push.PushBridge
import com.locket.app.integration.push.PushRoute
import com.locket.app.integration.update.LocketXUpdateHost
import com.locket.app.integration.widget.LocketXWidgetUpdater
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal data class WidgetOpenRequest(val generation: Int, val owner: String,
    val momentId: String?, val snapshot: com.locket.app.core.model.Moment?)

@Composable
private fun StartupBrand(context: android.content.Context) {
    val logo by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, context) {
        value = withContext(Dispatchers.Default) {
            context.getDrawable(com.locket.app.R.mipmap.ic_launcher)?.toBitmap(192, 192)?.asImageBitmap()
        }
    }
    Box(Modifier.fillMaxSize().background(LocketXBlack), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp)) {
                logo?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize()) }
            }
            Text("LocketX", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 12.dp))
            Text("by ngocminhvn", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
        }
    }
}

@Composable
internal fun RootNavigation(
    viewModel: LocketXViewModel?,
    sessionManager: com.locket.app.core.storage.SessionManager,
    context: android.content.Context,
    initialPermissionsReady: Boolean,
    accountChanging: Boolean,
    intentProvider: () -> android.content.Intent,
    addAccountOnStart: () -> Boolean,
    onAddAccountConsumed: () -> Unit,
    onRequestInitialPermissions: () -> Unit,
    onPrewarmCamera: () -> Unit,
    onChangeAccount: (LocketXViewModel, String?) -> Unit,
    chatNotificationRequest: kotlinx.coroutines.flow.MutableStateFlow<Int>,
    cameraShortcutRequest: kotlinx.coroutines.flow.MutableStateFlow<Int>,
    widgetHomeRequest: kotlinx.coroutines.flow.MutableStateFlow<WidgetOpenRequest?>,
    pushRoute: kotlinx.coroutines.flow.MutableStateFlow<com.locket.app.integration.push.PushRoute?>,
    sharedInvite: kotlinx.coroutines.flow.MutableStateFlow<String?>
) {
LocketXTheme {
    if (viewModel == null || !initialPermissionsReady) {
        if (viewModel != null) LaunchedEffect(Unit) { onRequestInitialPermissions() }
        StartupBrand(context.applicationContext)
        return@LocketXTheme
    }
    if (accountChanging) {
        Box(Modifier.fillMaxSize().background(LocketXBlack), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                androidx.compose.material3.CircularProgressIndicator()
                Text("Đang chuyển tài khoản…", color = Color.White, modifier = Modifier.padding(top = 16.dp))
            }
        }
        return@LocketXTheme
    }
    com.locket.app.designsystem.components.FailureHost()
    val isLoggedIn by viewModel.isLoggedInFlow.collectAsState()
    com.locket.app.integration.update.LocketXUpdateHost(loggedIn = isLoggedIn) {
    val uploadFailures by viewModel.momentUploadFailures.collectAsStateWithLifecycle()
    var currentScreen by remember { mutableStateOf(if (isLoggedIn) (if (intentProvider().getBooleanExtra("open_chat", false)) "chat" else "camera") else "welcome") }
    var showFriendsScreen by remember { mutableStateOf(false) }
    var showProfileScreen by remember { mutableStateOf(false) }
    var showAccountPicker by remember { mutableStateOf(false) }
    var hasSavedAccounts by remember(isLoggedIn) { mutableStateOf(false) }
    LaunchedEffect(isLoggedIn) {
        hasSavedAccounts = withContext(Dispatchers.IO) { sessionManager.savedAccounts().isNotEmpty() }
    }
    var notificationRollcallOpen by remember(isLoggedIn) { mutableStateOf(false) }
    var notificationRollcallTarget by remember(isLoggedIn) { mutableStateOf<String?>(null) }
    var notificationRollcallOpenComments by remember(isLoggedIn) { mutableStateOf(false) }
    var notificationRollcallOpenPicker by remember(isLoggedIn) { mutableStateOf(false) }
    var notificationGroupTarget by remember(isLoggedIn) { mutableStateOf<String?>(null) }
    var selectedGridIndex by remember { mutableStateOf(0) }
    var widgetHomeGeneration by remember { mutableIntStateOf(0) }
    var widgetTargetId by remember { mutableStateOf<String?>(null) }
    var activeChatFriend by remember { mutableStateOf<Friend?>(null) }
    var activeGroupId by remember { mutableStateOf<String?>(null) }
    var homeTabSwipeEnabled by remember { mutableStateOf(true) }
    val mainTab = when (currentScreen) {
        "history" -> 0
        "camera", "feed", "grid" -> 1
        "chat", "chat_detail", "group_detail" -> 2
        else -> -1
    }
    // Keep saved tab state scoped to the active account.
    val gridOwner by viewModel.currentUser.collectAsStateWithLifecycle()
    if (isLoggedIn && gridOwner.uid.isNotBlank()) {
        val owner = gridOwner.uid
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(viewModel, owner, lifecycle) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                var showedOffline = false
                try {
                    viewModel.networkStatus.online.filterNotNull().collectLatest { online ->
                        if (!online) {
                            kotlinx.coroutines.delay(1500)
                            showedOffline = true
                            setOfflineIndicator(true)
                        } else if (showedOffline) {
                            showedOffline = false
                            setOfflineIndicator(false)
                            if (viewModel.currentUser.value.uid == owner && viewModel.isLoggedIn) {
                                showNotice("Đã kết nối lại")
                                if (!viewModel.feedLoading.value) viewModel.refreshFeed()
                            }
                        }
                    }
                } finally {
                    setOfflineIndicator(false)
                }
            }
        }
    }
    // Grid is a retained Home surface, not a fourth horizontal tab.
    var retainedHomeGrid by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(false) }
    SideEffect {
        if (mainTab == 1) retainedHomeGrid = currentScreen == "grid"
    }
    val tabStateHolder = key(gridOwner.uid) { rememberSaveableStateHolder() }
    // Keep the photo grid's scroll position alive across route changes.
    // A different account or friend filter starts with a fresh position.
    // Retain the last Home/Moment palette across chat-detail navigation.
    val homeChromeMotion = remember(isLoggedIn, gridOwner.uid) { HomeChromeMotion() }
    var mainAmbient by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(cameraAmbient(context)) }
    val momentBadges = (context.applicationContext as LocketXApplication).momentBadgeStore
    LaunchedEffect(isLoggedIn, gridOwner.uid) {
        if (isLoggedIn) momentBadges.open(gridOwner.uid)
    }
    var hiddenUploadFailures by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(emptySet<Long>()) }
    val gridFilter by viewModel.selectedFriend.collectAsStateWithLifecycle()
    val homePagerBookmark = remember(isLoggedIn, gridOwner.uid, gridFilter?.uid) { HomePagerBookmark() }
    var lastViewedMomentId by remember(isLoggedIn, gridOwner.uid, gridFilter?.uid) { mutableStateOf<String?>(null) }
    val homeGridState = key(isLoggedIn, gridOwner.uid, gridFilter?.uid) {
        rememberLazyGridState()
    }
    val gridTransition = remember(isLoggedIn, gridOwner.uid, gridFilter?.uid) { MomentGridTransition() }
    LaunchedEffect(currentScreen, gridTransition) {
        val flight = gridTransition.flight ?: return@LaunchedEffect
        val expected = if (flight.destination == MomentSurface.Grid) "grid" else "feed"
        if (currentScreen != expected) gridTransition.finish()
    }
    val tabRoutes = remember { listOf("history", "camera", "chat") }

    LaunchedEffect(isLoggedIn) {
        if (isLoggedIn) com.locket.app.integration.push.PushBridge.schedule(context.applicationContext)
        if (!isLoggedIn) {
            com.locket.app.designsystem.components.clearReportedFailures()
            currentScreen = if (addAccountOnStart()) "login" else "welcome"
            onAddAccountConsumed()
            showProfileScreen = false
            showFriendsScreen = false
            activeChatFriend = null
            selectedGridIndex = 0
            widgetHomeGeneration = 0
            widgetTargetId = null
            homeTabSwipeEnabled = true
            tabStateHolder.removeState("history")
            tabStateHolder.removeState("chat")
        } else {
            onPrewarmCamera()
        }
    }

    com.locket.app.feature.friends.InviteHost(viewModel, if (isLoggedIn) gridOwner.uid else "")
    val inviteToOpen by sharedInvite.collectAsState()
    LaunchedEffect(inviteToOpen, isLoggedIn) {
        if (inviteToOpen != null && isLoggedIn) {
            showProfileScreen = false
            showFriendsScreen = true
            activeChatFriend = null
            viewModel.closeChat()
        }
    }

    val pendingPush by pushRoute.collectAsState()
    LaunchedEffect(pendingPush, isLoggedIn) {
        val route = pendingPush ?: return@LaunchedEffect
        if (!isLoggedIn) {
            pushRoute.value = null
            return@LaunchedEffect
        }
        showProfileScreen = false
        showFriendsScreen = false
        activeChatFriend = null
        viewModel.closeChat()
        when (route.type) {
            "friend-request" -> {
                showFriendsScreen = true
                viewModel.refreshIncomingFriendRequests()
            }
            "chat-message", "chat-reaction" -> {
                currentScreen = "chat"
                val target = route.target
                if (target != null) {
                    kotlinx.coroutines.withTimeoutOrNull(5_000L) { viewModel.refreshConversations(force = true) }
                    viewModel.conversations.value.firstOrNull { it.id == target }?.friend?.let {
                        viewModel.openChat(it.uid)
                        activeChatFriend = it
                        currentScreen = "chat_detail"
                    }
                }
            }
            "group-chat-message", "group-chat-reaction", "group-user-added", "group-user-removed",
            "group-moment", "group-moment-reaction" -> {
                currentScreen = "chat"
                notificationGroupTarget = route.target
                viewModel.requestGroupRefresh()
            }
            "rollcall-post", "rollcall-prompt", "rollcall-comment", "rollcall-comment-like", "rollcall-reaction" -> {
                currentScreen = "camera"
                notificationRollcallTarget = route.target
                notificationRollcallOpenComments =
                    route.type == "rollcall-comment" || route.type == "rollcall-comment-like"
                notificationRollcallOpenPicker = route.type == "rollcall-prompt"
                notificationRollcallOpen = true
            }
            "monthly-rewind", "upload-failure" -> currentScreen = "history"
            "paywall", "rewarded-referral" -> showProfileScreen = true
            "moment", "moment-reaction" -> {
                viewModel.setReplyToFriend(null)
                viewModel.selectFriend(null)
                viewModel.refreshFeed()
                widgetTargetId = null
                val target = route.target
                if (target != null && viewModel.moments.value.none { it.id == target }) {
                    kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                        viewModel.moments.first { items -> items.any { it.id == target } }
                    }
                }
                selectedGridIndex = viewModel.moments.value.indexOfFirst { it.id == target }.coerceAtLeast(0)
                lastViewedMomentId = viewModel.moments.value.getOrNull(selectedGridIndex)?.id
                homeTabSwipeEnabled = true
                currentScreen = "feed"
                widgetHomeGeneration++
            }
        }
        pushRoute.value = null
    }

    // Dynamic launcher shortcuts exist only while signed in; refresh on
    // login, logout and account switch (uid change) so they always attach
    // to the currently enabled launcher alias.
    LaunchedEffect(isLoggedIn, gridOwner.uid) {
        withContext(Dispatchers.IO) {
            com.locket.app.integration.shortcuts.AppShortcuts.refresh(context, isLoggedIn)
        }
    }

    val cameraRequest by cameraShortcutRequest.collectAsState()
    LaunchedEffect(cameraRequest) {
        if (cameraRequest > 0 && isLoggedIn) {
            showProfileScreen = false
            showFriendsScreen = false
            activeChatFriend = null
            viewModel.closeChat()
            currentScreen = "camera"
        }
    }

    val notificationRequest by chatNotificationRequest.collectAsState()
    LaunchedEffect(notificationRequest) {
        if (notificationRequest > 0 && isLoggedIn) {
            showProfileScreen = false
            showFriendsScreen = false
            activeChatFriend = null
            viewModel.closeChat()
            currentScreen = "chat"
        }
    }

    val widgetRequest by widgetHomeRequest.collectAsState()
    LaunchedEffect(widgetRequest, isLoggedIn) {
        val request = widgetRequest ?: return@LaunchedEffect
        if (!isLoggedIn || sessionManager.currentUser.uid != request.owner) {
            widgetHomeRequest.compareAndSet(request, null)
            return@LaunchedEffect
        }
        showProfileScreen = false
        showFriendsScreen = false
        activeChatFriend = null
        homeTabSwipeEnabled = true
        viewModel.closeChat()
        viewModel.setReplyToFriend(null)
        viewModel.selectFriend(null)
        val target = try {
            kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                viewModel.prepareWidgetOpen(request.owner, request.momentId, request.snapshot)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        if (widgetHomeRequest.value != request) return@LaunchedEffect
        if (target != null) {
            kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                viewModel.filteredMoments.first { rows -> rows.any { it.id == target } }
            }
        }
        if (!widgetHomeRequest.compareAndSet(request, null) ||
            sessionManager.currentUser.uid != request.owner) return@LaunchedEffect
        selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == target }.coerceAtLeast(0)
        lastViewedMomentId = target
        widgetTargetId = target
        currentScreen = if (request.momentId == null) "camera" else "feed"
        widgetHomeGeneration++
        if (request.momentId != null && target == null) {
            com.locket.app.designsystem.components.reportFailure("Ảnh trên widget không còn khả dụng hoặc chưa tải được.",
                "Không mở được ảnh từ widget", onRetry = {
                    if (sessionManager.currentUser.uid == request.owner) {
                        widgetHomeRequest.compareAndSet(null, request)
                    }
                })
        }
    }

    // Android Back (button or system edge gesture): secondary screens
    // return to the main camera. At the camera let Android handle
    // Back normally. HomePagerScreen handles feed pages itself;
    // child dialogs and camera review keep their own Back priority.
    BackHandler(
        enabled = showProfileScreen || showFriendsScreen ||
            currentScreen == "login" ||
            (isLoggedIn && currentScreen !in listOf("camera", "feed", "welcome"))
    ) {
        if (!isLoggedIn) {
            showProfileScreen = false
            showFriendsScreen = false
            currentScreen = "welcome"
        } else if (showProfileScreen) {
            showProfileScreen = false
        } else if (showFriendsScreen) {
            showFriendsScreen = false
        } else if (currentScreen == "chat_detail" || currentScreen == "group_detail") {
            currentScreen = "chat"
        } else if (currentScreen == "grid" && !showProfileScreen && !showFriendsScreen) {
            if (gridTransition.running) gridTransition.finish()
            else {
                gridTransition.begin(lastViewedMomentId, MomentSurface.Feed)
                widgetTargetId = null
                selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == lastViewedMomentId }.coerceAtLeast(0)
                currentScreen = "feed"
            }
        } else {
            showProfileScreen = false
            showFriendsScreen = false
            activeChatFriend = null
            selectedGridIndex = 0
            homeTabSwipeEnabled = true
            viewModel.setReplyToFriend(null)
            viewModel.selectFriend(null)
            currentScreen = "camera"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LocketXBlack)
    ) {
        // Retain the outgoing screen only during this route transition.
        // Reset immediately on account changes and widget navigation.
        val targetSurface = when {
            !isLoggedIn -> if (currentScreen == "login") "login" else "welcome"
            widgetRequest != null -> "base"
            showProfileScreen -> "profile"
            showFriendsScreen -> "friends"
            // Detail chats are an overlay inside the persistent base pager.
            else -> "base"
        }
        key(isLoggedIn, gridOwner.uid, widgetRequest != null) {
        val surfaceState = remember { SeekableTransitionState(targetSurface) }
        val surfaceTransition = rememberTransition(surfaceState, label = "main-overlay-route")
        LaunchedEffect(targetSurface, surfaceState) { surfaceState.animateTo(targetSurface) }
        val overlaySettled = surfaceState.currentState == targetSurface &&
            surfaceState.targetState == targetSurface
        // Child settings and dialogs register after this handler, so
        // they continue to consume Back before the outer overlay.
        PredictiveBackHandler(enabled = targetSurface == "profile" || targetSurface == "friends") { events ->
            val closingProfile = targetSurface == "profile"
            try {
                events.collect { event ->
                    if (surfaceState.currentState == targetSurface) {
                        surfaceState.seekTo(event.progress.coerceIn(0f, 1f), "base")
                    }
                }
                if (closingProfile) showProfileScreen = false else showFriendsScreen = false
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    if (if (closingProfile) showProfileScreen else showFriendsScreen) {
                        surfaceState.animateTo(targetSurface)
                    }
                }
                throw cancelled
            }
        }
        surfaceTransition.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState == "profile" || initialState == "profile") {
                    // Move both opaque pages together, including while seeking predictive Back.
                    val direction = if (targetState == "profile") 1 else -1
                    val duration = LocketXMicroMotion.ROUTE_HORIZONTAL_MS
                    slideInHorizontally(tween(duration, easing = LocketXChatRouteEasing)) {
                        direction * it
                    } togetherWith slideOutHorizontally(tween(duration, easing = LocketXChatRouteEasing)) {
                        -direction * it
                    }
                } else {
                    locketXHorizontalRoute(targetState in listOf("friends", "login"))
                }
            }
        ) { surfaceRoute ->
        CompositionLocalProvider(
            LocalAvatarFallbackBackground provides mainAmbient.middle.takeIf {
                isLoggedIn && surfaceRoute == "base" && mainTab >= 0
            }
        ) {
        Box(Modifier.fillMaxSize()) {
        when {
            // Authentication takes precedence over any retained overlay or tab.
            !isLoggedIn -> {
                if (surfaceRoute == "login") {
                    LoginScreen(
                        viewModel = viewModel,
                        onBack = { currentScreen = "welcome" },
                        onLoginSuccess = { currentScreen = "camera" }
                    )
                } else {
                    WelcomeScreen(onNavigateToLogin = { currentScreen = "login" },
                        onSavedAccounts = if (hasSavedAccounts) ({ showAccountPicker = true }) else null)
                }
            }
            widgetRequest != null && isLoggedIn -> {
                androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = com.locket.app.designsystem.theme.LocketXYellow)
            }
            surfaceRoute == "profile" -> {
                ProfileScreen(
                    viewModel = viewModel,
                    onBack = { showProfileScreen = false },
                    onSwitchAccounts = { showAccountPicker = true }
                )
            }
            surfaceRoute == "friends" -> {
                FriendsScreen(
                    viewModel = viewModel,
                    onBack = { showFriendsScreen = false },
                    sharedInvite = inviteToOpen,
                    onSharedInviteConsumed = { sharedInvite.value = null }
                )
            }
            currentScreen in listOf("history", "camera", "feed", "grid", "chat", "chat_detail", "group_detail") -> {
                val isGrid = currentScreen == "grid"
                val homeGridShown = isGrid || (mainTab != 1 && retainedHomeGrid)
                val chatRoute = when {
                    targetSurface != "base" -> "none"
                    currentScreen == "chat_detail" && activeChatFriend != null -> "direct"
                    currentScreen == "group_detail" && activeGroupId != null -> "group"
                    else -> "none"
                }
                // One progress drives push, pop and system back gestures.
                // Adjacent full-width pages slide together with no parallax;
                // frame updates stay in graphicsLayer. Keep both trees retained,
                // and defer opening until the first frame.
                val chatDisplayMetrics = context.resources.displayMetrics
                val chatRouteDurationMs = locketXChatRouteDurationMs(
                    chatDisplayMetrics.widthPixels, chatDisplayMetrics.densityDpi
                )
                val chatProgress = remember {
                    Animatable(if (chatRoute == "none") 0f else 1f)
                }
                var retainedChatRoute by remember { mutableStateOf(chatRoute) }
                var chatAnimating by remember { mutableStateOf(false) }
                var chatSettled by remember { mutableStateOf(chatRoute != "none") }
                // The base pager keeps its tab/media/camera state for the
                // whole transition and only flips once settled. Flipping
                // it at tap time recomposes every pager page, the list
                // and the chrome in the animation's first frame.
                var baseCovered by remember { mutableStateOf(chatRoute != "none") }
                val shownChatRoute =
                    if (chatRoute != "none") chatRoute else retainedChatRoute
                val chatColorKey = when (shownChatRoute) {
                    "direct" -> activeChatFriend?.uid
                    "group" -> activeGroupId
                    else -> null
                }
                val sourceChatAmbient = rememberUpdatedState(mainAmbient)
                val chatRouteColors = remember(shownChatRoute, chatColorKey) {
                    ChatRouteColors(
                        source = { sourceChatAmbient.value },
                        progress = { chatProgress.value }
                    )
                }
                // Synchronous from the tap frame, before the effect runs.
                val chatMoving = chatAnimating || chatRoute != retainedChatRoute
                val baseInteractive =
                    targetSurface == "base" && chatRoute == "none"
                // Register before the detail's own handlers so message
                // menus and group subpages still have back priority.
                PredictiveBackHandler(enabled = chatRoute != "none" && chatSettled && !chatMoving) { events ->
                    val routeAtStart = chatRoute
                    val friendAtStart = activeChatFriend?.uid
                    val groupAtStart = activeGroupId
                    fun stillSameChat(): Boolean =
                        when (routeAtStart) {
                            "direct" -> currentScreen == "chat_detail" && activeChatFriend?.uid == friendAtStart
                            "group" -> currentScreen == "group_detail" && activeGroupId == groupAtStart
                            else -> false
                        }
                    try {
                        events.collect { event ->
                            chatProgress.snapTo(1f - event.progress.coerceIn(0f, 1f))
                        }
                        if (stillSameChat()) {
                            chatSettled = false
                            currentScreen = "chat"
                            if (routeAtStart == "group") viewModel.requestGroupRefresh()
                        }
                    } catch (cancelled: CancellationException) {
                        // Android cancels the collection when the user
                        // releases short of the back threshold.
                        withContext(NonCancellable) {
                            if (stillSameChat()) {
                                chatProgress.animateTo(
                                    1f,
                                    tween(
                                        locketXChatGestureFinishMs(
                                            1f - chatProgress.value,
                                            chatRouteDurationMs,
                                            cancelled = true
                                        ),
                                        easing = LocketXChatRouteEasing
                                    )
                                )
                            }
                        }
                        throw cancelled
                    }
                }
                LaunchedEffect(chatRoute, activeChatFriend?.uid, activeGroupId) {
                    if (chatRoute != "none") {
                        retainedChatRoute = chatRoute
                        if (chatProgress.value < 1f) {
                            chatAnimating = true
                            chatSettled = false
                            if (chatProgress.value == 0f) withFrameNanos { }
                            chatProgress.animateTo(
                                1f,
                                tween(chatRouteDurationMs, easing = LocketXChatRouteEasing)
                            )
                        }
                        chatAnimating = false
                        chatSettled = true
                        baseCovered = true
                        if (chatRoute == "direct") {
                            activeChatFriend?.let {
                                viewModel.finishChatOpenMotion(it.uid)
                            }
                        }
                    } else if (retainedChatRoute != "none" || chatProgress.value > 0f) {
                        chatAnimating = true
                        chatSettled = false
                        // Finish a committed gesture from its current position;
                        // button/legacy Back retains the normal route timing.
                        if (!baseCovered) {
                            chatProgress.animateTo(0f, LocketXSprings.RouteSettle)
                        } else if (chatProgress.value < 1f) {
                            chatProgress.animateTo(
                                0f,
                                tween(
                                    locketXChatGestureFinishMs(
                                        chatProgress.value,
                                        chatRouteDurationMs,
                                        cancelled = false
                                    ),
                                    easing = LocketXChatRouteEasing
                                )
                            )
                        } else {
                            chatProgress.animateTo(
                                0f,
                                tween(chatRouteDurationMs, easing = LocketXChatRouteEasing)
                            )
                        }
                        retainedChatRoute = "none"
                        chatAnimating = false
                        baseCovered = false
                    } else {
                        chatSettled = false
                        baseCovered = false
                    }
                }
                val pager = rememberPagerState(initialPage = mainTab.coerceIn(0, 2)) { 3 }
                val pageDragging by pager.interactionSource.collectIsDraggedAsState()
                var pendingNav by remember(pager) { mutableStateOf<Int?>(null) }
                LaunchedEffect(pageDragging) { if (pageDragging) pendingNav = null }
                fun selectRoute(tab: Int, route: String) {
                    pendingNav = tab.takeIf { it != mainTab }
                    currentScreen = route
                }
                val activeRoute by rememberUpdatedState(currentScreen)
                val baseRouteActive by rememberUpdatedState(baseInteractive)
                var homeNavVisible by remember { mutableStateOf(true) }
                val returningFromOverlay = surfaceState.currentState == "profile" ||
                    surfaceState.currentState == "friends"
                val restoredHomeMoment = if (returningFromOverlay) homePagerBookmark.momentId else null
                var homeNavFeed by remember {
                    mutableStateOf(currentScreen == "feed" || isGrid || restoredHomeMoment != null)
                }
                val homeVerticalProgress = remember(homeChromeMotion) {
                    { homeChromeMotion.progress?.invoke() ?: 1f }
                }
                val homeChromeReady by remember { derivedStateOf { homeVerticalProgress() >= 0.999f } }
                var homeCameraRequest by remember { mutableIntStateOf(0) }
                var homeShareRequest by remember { mutableIntStateOf(0) }
                var homeFilterOpen by remember { mutableStateOf(false) }
                var newChatOpen by remember { mutableStateOf(false) }
                val headerProgress = remember(pager) {
                    { (1f - 2f * kotlin.math.abs(pager.currentPageOffsetFraction)).coerceIn(0f, 1f) }
                }
                val homeChromeProgress = remember(pager) {
                    { (1f - 2f * kotlin.math.abs(pager.currentPage + pager.currentPageOffsetFraction - 1f)).coerceIn(0f, 1f) }
                }
                val profile by viewModel.currentUser.collectAsStateWithLifecycle()
                val friends by viewModel.friends.collectAsStateWithLifecycle()
                var rollcallOpen by remember(profile.uid) { mutableStateOf(false) }
                LaunchedEffect(notificationRollcallOpen, profile.uid) {
                    if (notificationRollcallOpen && profile.uid.isNotBlank()) {
                        rollcallOpen = true
                        notificationRollcallOpen = false
                    }
                }
                if (rollcallOpen) RollcallBrowseDialog(viewModel, profile.uid, friends,
                    initialPostUid = notificationRollcallTarget,
                    initialOpenComments = notificationRollcallOpenComments,
                    initialOpenPicker = notificationRollcallOpenPicker) {
                    rollcallOpen = false
                    notificationRollcallTarget = null
                    notificationRollcallOpenComments = false
                    notificationRollcallOpenPicker = false
                }
                val selectedFriend by viewModel.selectedFriend.collectAsStateWithLifecycle()
                LaunchedEffect(pager.currentPage) {
                    if (pager.currentPage != 1) homeFilterOpen = false
                    if (pager.currentPage != 2) newChatOpen = false
                }
                // Programmatic taps and Android Back use the same pager motion.
                LaunchedEffect(mainTab, chatRoute) {
                    try {
                        if (pager.currentPage != mainTab || pager.currentPageOffsetFraction != 0f) {
                            if (chatRoute != "none") pager.scrollToPage(mainTab)
                            else pager.animateLocketXPage(mainTab)
                        }
                    } finally {
                        if (pendingNav == mainTab) pendingNav = null
                    }
                }
                // Do not write navigation state mid-drag; update once settled.
                LaunchedEffect(pager) {
                    snapshotFlow { pager.settledPage }.drop(1).collect { page ->
                        val route = activeRoute
                        val routeTab = when (route) {
                            "history" -> 0
                            "camera", "feed", "grid" -> 1
                            "chat", "chat_detail", "group_detail" -> 2
                            else -> -1
                        }
                        if ((pendingNav == null || pendingNav == page) && !pager.isScrollInProgress && baseRouteActive && routeTab >= 0 && page != routeTab) {
                            // Returning horizontally restores the retained Home page.
                            // Do not clear its filter or reset the vertical Moment pager.
                            currentScreen = when {
                                page == 1 && retainedHomeGrid -> "grid"
                                page == 1 && homeNavFeed -> "feed"
                                else -> tabRoutes[page]
                            }
                        }
                    }
                }
                // Original clears the missed count as soon as the screen
                // state becomes History (the moment feed), without waiting
                // for the pager to settle, and clears again on every
                // momentum-scroll end inside History (see onSettledMoment).
                val badges by momentBadges.counts.collectAsStateWithLifecycle()
                val newMoments = badges.total.takeIf { badges.owner == profile.uid } ?: 0
                val feedActive = currentScreen == "feed" || isGrid ||
                    (homeNavFeed && pager.currentPage == 1)
                val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
                LaunchedEffect(feedActive, profile.uid, lifecycleState) {
                    if (feedActive && profile.uid.isNotBlank() &&
                        lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        momentBadges.acknowledge(profile.uid)
                        com.locket.app.integration.widget.LocketXWidgetUpdater.updateAll(context.applicationContext)
                    }
                }
                val homeSettled = pager.settledPage == 1
                // Header and side actions still follow the actual page midpoint.
                var historyViewer by remember(profile.uid, currentScreen, targetSurface) {
                    mutableStateOf<HistoryViewer?>(null)
                }
                val headerPage = pager.currentPage
                val feedChrome = homeGridShown || homeNavFeed
                val emptyFriend = if (selectedFriend != null && selectedFriend?.uid != profile.uid) {
                    val rows = viewModel.filteredMoments.collectAsStateWithLifecycle()
                    remember(rows) { derivedStateOf { rows.value.isEmpty() } }.value
                } else false
                fun returnToViewedMoment() {
                    if (gridTransition.running) return
                    gridTransition.begin(lastViewedMomentId, MomentSurface.Feed)
                    widgetTargetId = null
                    val id = lastViewedMomentId
                    selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == id }
                        .takeIf { it >= 0 } ?: 0
                    homeNavFeed = true
                    homeNavVisible = true
                    homeFilterOpen = false
                    currentScreen = "feed"
                }
                fun openPhotoGrid() {
                    if (gridTransition.running) return
                    if (homeNavFeed && homeSettled && homeTabSwipeEnabled) {
                        gridTransition.begin(lastViewedMomentId, MomentSurface.Grid)
                    }
                    homeFilterOpen = false
                    retainedHomeGrid = true
                    currentScreen = "grid"
                }
                // Shared chrome fades on the same 150 ms clock as
                // the camera review chrome instead of popping out
                // in one frame when review opens or closes.
                val topChromeVisible = homeGridShown || headerPage != 1 || homeNavVisible || homeFilterOpen
                val bottomChromeVisible = homeGridShown || !homeSettled || homeNavVisible
                // Hide the retained layer via its render properties, not
                // by omitting drawContent (which can invalidate child
                // display lists). Reveal it on the very first back frame.
                Box(Modifier.fillMaxSize()
                    .then(if (baseCovered || historyViewer != null) Modifier.clearAndSetSemantics { } else Modifier)
                    .graphicsLayer {
                        val fraction = chatProgress.value
                        translationX = -size.width * fraction
                        alpha = if (fraction >= 1f) 0f else 1f
                    }) {
                LocketXScaffold(
                    topBar = {
                AnimatedVisibility(
                    visible = topChromeVisible,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(0)),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Box(Modifier.fillMaxWidth().then(
                        if (!topChromeVisible) Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        } else Modifier
                    )) {
                        val headerFraction: (() -> Float)? = if (homeGridShown) null else {
                            { homeChromeMotion.feedFraction?.invoke() ?: if (feedChrome) 1f else 0f }
                        }
                        val headerAmbient = { homeChromeMotion.palette?.invoke()?.top ?: mainAmbient.top }
                        if (headerPage == 1) {
                            LocketXTopBar(
                                title = if (!feedChrome) "${friends.size} Bạn bè"
                                    else if (selectedFriend?.uid == profile.uid) "Bạn"
                                    else selectedFriend?.displayName?.trim()?.ifBlank { "Tất cả bạn bè" } ?: "Tất cả bạn bè",
                                showDropdownArrow = feedChrome,
                                showLeadingAction = true,
                                onLeadingBack = if (homeGridShown) { {
                                    if (!pager.isScrollInProgress) returnToViewedMoment()
                                } } else null,
                                onSpeakerClick = {
                                    if (homeSettled && homeChromeReady && homeNavVisible &&
                                        homeTabSwipeEnabled && !pager.isScrollInProgress && profile.uid.isNotBlank()) {
                                        rollcallOpen = true
                                    }
                                },
                                onTitleClick = { if (!pager.isScrollInProgress) {
                                    if (homeGridShown || homeVerticalProgress() >= 0.999f) {
                                        if (feedChrome) homeFilterOpen = !homeFilterOpen else showFriendsScreen = true
                                    }
                                } },
                                dropdownExpanded = homeFilterOpen,
                                adaptiveBackground = feedChrome,
                                ambientBase = mainAmbient.top,
                                showAvatar = false,
                                transitionProgress = headerProgress,
                                titleContentProgress = { if (homeGridShown) 1f else 0.65f + 0.35f * homeVerticalProgress() },
                                homeFeedFraction = headerFraction,
                                homeAmbientColor = headerAmbient,
                                leadingContainerProgress = headerProgress,
                                leadingIconProgress = { 1f }
                            )
                        } else {
                            Box(Modifier.fillMaxWidth().statusBarsPadding()
                                .padding(horizontal = 24.dp, vertical = 10.dp).height(46.dp)) {
                                Text(if (headerPage == 0) "Kỷ niệm" else "Trò chuyện",
                                    color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                                    autoSize = compactLabelSize(21.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp).locketXHeaderTransition(headerProgress))
                            }
                        }
                        LocketXProfileAvatar(profile.profilePictureUrl, { showProfileScreen = true },
                            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 24.dp, top = 10.dp),
                            emptySurface = headerActionSurface(feedChrome, mainAmbient.top, headerFraction, headerAmbient, drawRim = false))
                    }
                }
                    },
                    bottomBar = {
                AnimatedVisibility(
                    visible = bottomChromeVisible,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(0)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
                    val unreadGroups by viewModel.unreadGroupIds.collectAsStateWithLifecycle()
                    val unreadConversations = remember(conversations, unreadGroups) {
                        conversations.count { it.unreadCount > 0 } + unreadGroups.size
                    }
                    Box(Modifier.fillMaxWidth().then(
                        if (!bottomChromeVisible) Modifier.pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        } else Modifier
                    ), contentAlignment = Alignment.Center) {
                        FeedBottomBar(
                            onGridClick = { if (!homeFilterOpen && !pager.isScrollInProgress) openPhotoGrid() },
                            onHistoryClick = {
                                if (!homeFilterOpen && !pageDragging) selectRoute(0, "history")
                            },
                            onShutterClick = {
                                if (homeFilterOpen || pageDragging || (mainTab == 1 && pager.isScrollInProgress)) return@FeedBottomBar
                                if (isGrid && homeSettled) {
                                    // Explicit Home reselect leaves the grid for the camera.
                                    retainedHomeGrid = false
                                    homeNavFeed = false
                                    homeNavVisible = true
                                    homeTabSwipeEnabled = true
                                    viewModel.setReplyToFriend(null)
                                    viewModel.selectFriend(null)
                                    currentScreen = "camera"
                                } else if (homeSettled && mainTab == 1) {
                                    // Only a second tap on the already active Home tab
                                    // requests the camera from the retained Moment.
                                    homeCameraRequest++
                                } else {
                                    // First tap only selects Home, preserving its
                                    // current Moment, friend filter and scroll anchor.
                                    selectRoute(1, when {
                                        retainedHomeGrid -> "grid"
                                        homeNavFeed -> "feed"
                                        else -> "camera"
                                    })
                                }
                            },
                            onChatClick = {
                                if (!homeFilterOpen && !pageDragging) selectRoute(2, "chat")
                            },
                            onShareClick = { if (!homeFilterOpen && homeSettled && !pager.isScrollInProgress) homeShareRequest++ },
                            currentScreen = tabRoutes.getOrElse(mainTab) { tabRoutes[headerPage] },
                            // Follow the same live Moment palette as the background, including during a swipe.
                            liveBase = { chatRouteColors.palette(homeChromeMotion.palette?.invoke() ?: mainAmbient).bottom },
                            strongAmbientTint = headerPage == 1 && feedChrome,
                            showSideActions = !homeGridShown && headerPage == 1 && feedChrome && !emptyFriend,
                            unreadConversations = unreadConversations,
                            newMoments = newMoments,
                            showNewChatAction = headerPage == 2,
                            onNewChatClick = { newChatOpen = true },
                            // Each action follows its own page. An outgoing
                            // Home action must never inherit Chat's fade-in.
                            sideTransitionProgress = {
                                headerProgress() * if (homeGridShown) 1f else homeVerticalProgress()
                            },
                            chatSideTransitionProgress = headerProgress,
                            sideActionsEnabled = !homeFilterOpen && !pager.isScrollInProgress && (homeGridShown || headerPage != 1 || homeChromeReady),
                            sideActionsFollowingPager = pager.isScrollInProgress
                        )
                    }
                }
                    },
                    overlay = {
                if (headerPage == 1) {
                    val filterFriends = remember(friends, profile) {
                        val own = profile.takeIf { it.uid.isNotBlank() }?.let {
                            Friend(uid = it.uid, username = it.username, displayName = "Bạn", avatarUrl = it.profilePictureUrl)
                        }
                        listOfNotNull(own) + friends.filter { it.uid != profile.uid }.distinctBy { it.uid }
                    }
                    Box(Modifier.fillMaxSize()) {
                        FeedFriendPopup(
                            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 74.dp),
                            friends = filterFriends, selectedFriend = selectedFriend,
                            visible = homeFilterOpen,
                            onSelectFriend = { viewModel.selectFriend(it); homeFilterOpen = false },
                            onDismiss = { homeFilterOpen = false }
                        )
                    }
                }
                    }
                ) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize().ambientBackground {
                        val home = homeChromeMotion.palette?.invoke() ?: mainAmbient
                        chatRouteColors.palette(home)
                    },
                    beyondViewportPageCount = 1,
                    userScrollEnabled = baseInteractive && historyViewer == null && !gridTransition.running && !homeFilterOpen &&
                        (pager.settledPage != 1 || homeGridShown || homeTabSwipeEnabled),
                    flingBehavior = locketXPagerFling(pager),
                    overscrollEffect = null
                ) { page ->
                    val baseVisible = targetSurface == "base" && overlaySettled
                    val tabActive = page == pager.settledPage && !baseCovered && baseVisible
                    val tabVisible by remember(pager, page) {
                        derivedStateOf {
                            kotlin.math.abs(pager.currentPage + pager.currentPageOffsetFraction - page) < 1f
                        }
                    }
                    val mediaActive = tabVisible && baseVisible &&
                        lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                    androidx.compose.runtime.CompositionLocalProvider(
                        // MediaAsyncImage now keeps successful painters attached
                        // independently of permission to start new requests.
                        com.locket.app.designsystem.components.LocalTabMediaActive provides
                            (mediaActive && !baseCovered),
                        LocalMainAmbient provides mainAmbient,
                        LocalMomentGridTransition provides gridTransition
                    ) {
                        when (page) {
                            0 -> tabStateHolder.SaveableStateProvider("history") {
                                HistoryScreen(viewModel = viewModel,
                                    onOpenViewer = { historyViewer = it },
                                    onNavigate = {
                                        if (it == "camera") homeCameraRequest++
                                        currentScreen = it
                                    },
                                    onOpenProfile = { showProfileScreen = true }, sharedProfileAvatar = true,
                                    tabActive = tabActive)
                            }
                            1 -> {
                                // Only bind the camera when its page is actually being displayed.
                                // Prefetched but invisible pages must not keep the hardware open.
                                Box(Modifier.fillMaxSize()) {
                                    if (!homeGridShown || gridTransition.collapsing) {
                                        key(widgetHomeGeneration) {
                                            HomePagerScreen(
                                                viewModel = viewModel,
                                                startOnCamera = restoredHomeMoment == null &&
                                                    (currentScreen == "camera" || (mainTab != 1 && !homeNavFeed)),
                                                initialMomentIndex = selectedGridIndex,
                                                bookmark = homePagerBookmark,
                                                initialMomentId = widgetTargetId ?: restoredHomeMoment ?:
                                                    lastViewedMomentId.takeIf { currentScreen == "feed" || homeNavFeed },
                                                onNavigate = { destination ->
                                                    if (destination == "profile") showProfileScreen = true
                                                    else currentScreen = destination
                                                },
                                                onOpenFriends = { showFriendsScreen = true },
                                                onOpenProfile = { showProfileScreen = true },
                                                onTabSwipeEnabledChange = { enabled ->
                                                    if (pager.settledPage == 1 || pager.currentPage == 1) homeTabSwipeEnabled = enabled
                                                },
                                                tabActive = tabActive && !homeGridShown,
                                                tabVisible = mediaActive && !baseCovered && !homeGridShown,
                                                onNavigationState = { visible, feed ->
                                                    homeNavVisible = visible
                                                    homeNavFeed = feed
                                                },
                                                cameraRequest = homeCameraRequest,
                                                pauseCamera = rollcallOpen || baseCovered,
                                                shareRequest = homeShareRequest,
                                                sharedProfileAvatar = true,
                                                sharedFriendFilterOpen = homeFilterOpen,
                                                onSharedFriendFilterChange = { homeFilterOpen = it },
                                                tabTransitionProgress = homeChromeProgress,
                                                sharedChromeMotion = homeChromeMotion,
                                                onAmbientChange = { mainAmbient = it },
                                                onSettledMoment = {
                                                    lastViewedMomentId = it
                                                    if (it == widgetTargetId) widgetTargetId = null
                                                    // Original re-clears on every momentum-scroll
                                                    // end in History, so a missed clear or a moment
                                                    // arriving while viewing self-heals here.
                                                    if (newMoments > 0 && profile.uid.isNotBlank()) {
                                                        momentBadges.acknowledge(profile.uid)
                                                        com.locket.app.integration.widget.LocketXWidgetUpdater
                                                            .updateAll(context.applicationContext)
                                                    }
                                                },
                                                newMoments = newMoments
                                            )
                                        }
                                    }
                                    if (homeGridShown || gridTransition.expanding) {
                                        Box(Modifier.fillMaxSize().graphicsLayer {
                                            val t = gridTransition.progress.coerceIn(0f, 1f)
                                            alpha = when {
                                                gridTransition.expanding -> 1f - (t / 0.82f).coerceIn(0f, 1f)
                                                gridTransition.collapsing -> (t / 0.72f).coerceIn(0f, 1f)
                                                else -> 1f
                                            }
                                        }.ambientBackground { mainAmbient }) {
                                            HomeGridScreen(
                                                viewModel = viewModel,
                                                gridState = homeGridState,
                                                onMomentClick = { index, id ->
                                                    gridTransition.finish()
                                                    gridTransition.begin(id, MomentSurface.Feed)
                                                    lastViewedMomentId = id
                                                    widgetTargetId = null
                                                    selectedGridIndex = index
                                                    homeNavFeed = true
                                                    homeNavVisible = true
                                                    homeFilterOpen = false
                                                    currentScreen = "feed"
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            2 -> tabStateHolder.SaveableStateProvider("chat") {
                                ConversationsScreen(viewModel = viewModel,
                                    onNavigate = { currentScreen = it },
                                    onOpenChatDetail = { friend ->
                                        // Start loading (RAM copy publishes
                                        // synchronously) before the route
                                        // transition, not after it.
                                        viewModel.openChat(friend.uid, deferNetworkUntilSettled = true)
                                        activeChatFriend = friend
                                        currentScreen = "chat_detail"
                                    },
                                    onOpenGroupChat = { id ->
                                        activeGroupId = id
                                        currentScreen = "group_detail"
                                    },
                                    onOpenProfile = { showProfileScreen = true }, sharedProfileAvatar = true,
                                    sharedNewChatOpen = newChatOpen,
                                    onSharedNewChatChange = { newChatOpen = it },
                                    notificationGroupId = notificationGroupTarget,
                                    tabActive = tabActive,
                                    onNotificationGroupConsumed = { notificationGroupTarget = null })
                            }
                        }
                    }
                }
                MomentGridTransitionOverlay(gridTransition)
                }
                }
                historyViewer?.let { viewer ->
                    CompositionLocalProvider(LocalTabMediaActive provides
                        lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                        HistoryViewerContent(viewer, profile.uid, viewModel) { historyViewer = null }
                    }
                }
                if (shownChatRoute == "direct") {
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val fraction = chatProgress.value
                        translationX = size.width * (1f - fraction)
                        alpha = if (fraction <= 0f) 0f else 1f
                    }.chatRouteBackground(chatRouteColors)
                        .pointerInput(Unit) {
                            // Own the full overlay hit area, without consuming child gestures.
                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                        }) {
                        activeChatFriend?.let { friend ->
                            key(friend.uid) {
                                CompositionLocalProvider(LocalChatRouteColors provides chatRouteColors) {
                                ChatDetailScreen(
                                    viewModel = viewModel,
                                    friend = friend,
                                    onBack = { if (currentScreen == "chat_detail") currentScreen = "chat" },
                                    routeSettled = chatSettled
                                )
                                }
                            }
                        }
                    }
                }
                if (shownChatRoute == "group") {
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val fraction = chatProgress.value
                        translationX = size.width * (1f - fraction)
                        alpha = if (fraction <= 0f) 0f else 1f
                    }.chatRouteBackground(chatRouteColors)
                        .pointerInput(Unit) {
                            // Own the full overlay hit area, without consuming child gestures.
                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                        }) {
                        activeGroupId?.let { id ->
                            key(id) {
                                CompositionLocalProvider(LocalChatRouteColors provides chatRouteColors) {
                                GroupsBrowseDialog(
                                    viewModel = viewModel,
                                    owner = gridOwner.uid,
                                    friends = friends,
                                    initialGroupId = id,
                                    embedded = true,
                                    routeActive = chatRoute == "group",
                                    routeSettled = chatSettled,
                                    externalChatBack = true,
                                    onDismiss = {
                                        if (currentScreen == "group_detail") {
                                            currentScreen = "chat"
                                            viewModel.requestGroupRefresh()
                                        }
                                    }
                                )
                                }
                            }
                        }
                    }
                }
                BackHandler(enabled = gridTransition.running && baseInteractive) { gridTransition.finish() }
                LaunchedEffect(lifecycleState, gridTransition) {
                    if (!lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) gridTransition.finish()
                }
            }
            else -> {
                when (currentScreen) {
                    "welcome" -> {
                        WelcomeScreen(
                            onNavigateToLogin = { currentScreen = "login" }
                        )
                    }
                    "login" -> {
                        LoginScreen(
                            viewModel = viewModel,
                            onBack = { currentScreen = "welcome" },
                            onLoginSuccess = { currentScreen = "camera" }
                        )
                    }

                }
            }
        }
        }
        }
        }
        }
        if (showAccountPicker) {
            AccountSwitcherDialog(
                session = sessionManager,
                activeUser = gridOwner.takeIf { isLoggedIn },
                onDismiss = { showAccountPicker = false },
                onSelect = { uid ->
                    showAccountPicker = false
                    onChangeAccount(viewModel, uid)
                },
                onAdd = {
                    showAccountPicker = false
                    if (isLoggedIn) onChangeAccount(viewModel, null) else currentScreen = "login"
                }
            )
        }
        if (isLoggedIn) uploadFailures.firstOrNull { it.showBanner && it.id !in hiddenUploadFailures }?.let { failure ->
            com.locket.app.designsystem.components.FailureBanner(
                title = "Gửi khoảnh khắc thất bại",
                message = failure.message,
                onDismiss = { hiddenUploadFailures = hiddenUploadFailures + failure.id },
                onDiscard = { viewModel.discardMomentUpload(failure.id) },
                onRetry = { viewModel.retryMomentUpload(failure.id) },
                warning = if (failure.mayHavePosted) "Kiểm tra lịch sử để tránh đăng trùng." else null,
                retryLabel = if (failure.mayHavePosted) "Kiểm tra" else "Thử lại",
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
    }
}
}
