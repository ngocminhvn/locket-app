package com.locket.app

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.locket.app.ui.components.LocketTopBar
import com.locket.app.ui.components.animateLocketPage
import com.locket.app.ui.components.locketPagerFling
import com.locket.app.ui.components.locketHeaderTransition
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.locket.app.api.LocketApiClient
import com.locket.app.model.Friend
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.components.FeedBottomBar
import com.locket.app.ui.components.LocketProfileAvatar
import com.locket.app.ui.components.LocalAvatarFallbackBackground
import com.locket.app.ui.screens.*
import com.locket.app.ui.components.LocketScaffold
import com.locket.app.ui.theme.LocketBlack
import com.locket.app.ui.theme.LocketTheme
import com.locket.app.ui.theme.compactLabelSize

class MainActivity : ComponentActivity() {
    private var initialPermissionsReady by mutableStateOf(false)
    private var sessionStartupReady = false
    private var accountChanging by mutableStateOf(false)
    private var addAccountOnStart = false
    private var accountRestartPending = false

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("add_account", addAccountOnStart)
        outState.putBoolean("account_restart", accountRestartPending)
        super.onSaveInstanceState(outState)
    }
    private var deferredStartupIntent = false
    private val initialPermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        getSharedPreferences("startup_permissions", MODE_PRIVATE).edit().putBoolean("requested", true).apply()
        initialPermissionsReady = true
    }

    private val chatNotificationRequest = kotlinx.coroutines.flow.MutableStateFlow(0)
    private data class WidgetOpenRequest(val generation: Int, val owner: String,
        val momentId: String?, val snapshot: com.locket.app.model.Moment?)
    private val widgetHomeRequest = kotlinx.coroutines.flow.MutableStateFlow<WidgetOpenRequest?>(null)
    private var widgetGeneration = 0

    private fun enqueueWidgetOpen(intent: android.content.Intent) {
        val session = (application as LocketApplication).sessionManager
        val owner = session.currentUser.uid
        val requestedOwner = intent.getStringExtra(com.locket.app.widget.LocketWidgetUpdater.EXTRA_WIDGET_OWNER)
        val target = intent.getStringExtra(com.locket.app.widget.LocketWidgetUpdater.EXTRA_WIDGET_MOMENT)
            ?.takeIf { requestedOwner == owner && owner.isNotBlank() }
        val widgetId = intent.getIntExtra(com.locket.app.widget.LocketWidgetUpdater.EXTRA_WIDGET_ID,
            android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID)
        val snapshot = com.locket.app.widget.LocketWidgetUpdater.displayedMoment(applicationContext, owner, widgetId, target)
        widgetHomeRequest.value = WidgetOpenRequest(++widgetGeneration, owner, target, snapshot)
    }
    private val pushRoute = kotlinx.coroutines.flow.MutableStateFlow<com.locket.app.push.PushRoute?>(null)
    private val sharedInvite = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    private fun readSharedInvite(intent: android.content.Intent) {
        if (intent.action != android.content.Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()?.trim()?.take(2048) ?: return
        if (com.locket.app.api.PublicLocketInvite.parse(text) != null &&
            (text.contains("locket.cam/") || text.contains("locket.camera/"))) sharedInvite.value = text
    }

    private fun notificationRoute(intent: android.content.Intent) =
        com.locket.app.push.PushRoute.parse(
            if (intent.getBooleanExtra("open_friends", false)) "friend-request" else intent.getStringExtra("type"),
            intent.getStringExtra("conversationId"), intent.getStringExtra("moment"), intent.getStringExtra("groupId"), intent.getStringExtra("post_uid")
        )

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!sessionStartupReady) {
            deferredStartupIntent = true
            return
        }
        readSharedInvite(intent)
        val route = notificationRoute(intent)
        if (route != null) pushRoute.value = route
        else if (intent.getBooleanExtra("open_chat", false)) chatNotificationRequest.value++
        else if (intent.getBooleanExtra("open_home", false)) enqueueWidgetOpen(intent)
    }

    private fun requestInitialPermissions() {
        val prefs = getSharedPreferences("startup_permissions", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) {
            initialPermissionsReady = true
            return
        }
        val permissions = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (permissions.isEmpty()) {
            prefs.edit().putBoolean("requested", true).apply()
            initialPermissionsReady = true
        } else {
            initialPermissions.launch(permissions.toTypedArray())
        }
    }

    // Start only provider initialization, not a hardware camera session.
    // CameraScreen still binds/unbinds use cases according to its lifecycle.
    private fun prewarmCameraProvider() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        // Explicit Camera2 selection needs no CameraX provider warm-up.
        val engine = getSharedPreferences("camera_settings", MODE_PRIVATE)
            .getString("camera_engine", null)
        if (engine == "camera2") return
        try {
            ProcessCameraProvider.getInstance(applicationContext)
        } catch (e: Exception) {
            Log.w("LocketCamera", "Camera provider warm-up unavailable", e)
        }
    }

    private fun onSessionStarted() {
        com.locket.app.push.PushBridge.schedule(applicationContext)
    }

    override fun onStart() {
        super.onStart()
        SpotifyNowPlaying.start(this)
        if (sessionStartupReady) onSessionStarted()
    }

    override fun onStop() {
        SpotifyNowPlaying.stop(this)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        addAccountOnStart = savedInstanceState?.getBoolean("add_account") == true
        if (savedInstanceState?.getBoolean("account_restart") == true) {
            setIntent(android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER))
        }
        enableEdgeToEdge()
        initialPermissionsReady = getSharedPreferences("startup_permissions", MODE_PRIVATE).getBoolean("requested", false)
        val sessionManager = (application as LocketApplication).sessionManager
        val apiClient = LocketApiClient(
            getToken = { sessionManager.idToken },
            getUid = { sessionManager.currentUser.uid },
            getRefreshToken = { sessionManager.refreshToken },
            isTokenStale = { sessionManager.isTokenStale },
            tokenRefreshLock = sessionManager.tokenRefreshLock,
            replaceTokens = sessionManager::replaceTokens
        )
        setContent {
            LocketTheme {
                Box(Modifier.fillMaxSize().background(LocketBlack), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            }
        }
        // A normal launcher start proves at least one alias is enabled. Only
        // check on a fresh Activity opened through another entry (widget/push/share).
        if (savedInstanceState == null && (intent.action != android.content.Intent.ACTION_MAIN ||
                !intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER))) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    AppearancePrefs.launcherIcon(applicationContext)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MainActivity", "Unable to reconcile launcher icon", e)
                }
            }
        }
        lifecycleScope.launch {
            val unreadable = withContext(Dispatchers.IO) {
                sessionManager.accountTransitionLock.withLock {
                    sessionManager.warmSessionTokens()
                    if (sessionManager.hasUnreadableIdToken() && !sessionManager.refreshToken.isNullOrBlank() &&
                        !sessionManager.roomCacheClearPending && sessionManager.currentUser.uid.isNotBlank()) {
                        kotlinx.coroutines.withTimeoutOrNull(8_000L) { apiClient.recoverMissingIdToken() }
                    }
                    sessionManager.hasUnreadableIdToken()
                }
            }
            if (savedInstanceState == null || deferredStartupIntent) {
                readSharedInvite(intent)
                pushRoute.value = notificationRoute(intent)
                if (pushRoute.value == null && intent.getBooleanExtra("open_home", false)) enqueueWidgetOpen(intent)
            }
            sessionStartupReady = true
            if (unreadable) android.widget.Toast.makeText(this@MainActivity,
                "Không đọc được phiên đăng nhập. Vui lòng đăng nhập lại.", android.widget.Toast.LENGTH_LONG).show()
            if (sessionManager.isLoggedIn) prewarmCameraProvider()
            initializeUi(sessionManager, apiClient)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) onSessionStarted()
        }
    }

    // Refresh an inactive credential without exposing it as the active
    // session. Failure leaves the current account untouched.
    private suspend fun checkSavedAccount(uid: String): Boolean = withContext(Dispatchers.IO) {
        val session = (application as LocketApplication).sessionManager
        var saved = session.savedSession(uid) ?: return@withContext false
        val detached = LocketApiClient(
            getToken = { saved.id }, getUid = { uid }, getRefreshToken = { saved.refresh },
            isTokenStale = { saved.obtainedAt <= 0 || System.currentTimeMillis() - saved.obtainedAt > 50 * 60 * 1000L },
            replaceTokens = { owner, previousId, previousRefresh, nextId, nextRefresh ->
                if (owner != uid || previousId != saved.id || previousRefresh != saved.refresh ||
                    !session.updateSavedTokens(saved, nextId, nextRefresh)) false
                else {
                    saved = com.locket.app.storage.SessionManager.SavedSession(
                        saved.user, nextId, nextRefresh, saved.email, System.currentTimeMillis())
                    true
                }
            }
        )
        detached.ensureFreshToken()
    }

    private fun changeAccount(viewModel: LocketViewModel, targetUid: String?) {
        if (accountChanging || targetUid != null && targetUid == viewModel.sessionManager.currentUser.uid && viewModel.sessionManager.isLoggedIn) return
        val session = viewModel.sessionManager
        val app = application as LocketApplication
        val store = viewModelStore
        fun notice(message: String) = android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        if (!viewModel.canChangeAccount()) {
            notice("Hãy hoàn tất việc gửi ảnh hoặc tin nhắn trước khi chuyển tài khoản.")
            return
        }
        if (session.currentUser.uid == "user_me") {
            notice("Vui lòng đăng nhập bằng email hoặc số điện thoại để sử dụng nhiều tài khoản.")
            return
        }
        accountChanging = true
        sessionStartupReady = false
        lifecycleScope.launch {
            var stopped = false
            var switched = false
            try {
                session.accountTransitionLock.withLock {
                    if (targetUid != null && !checkSavedAccount(targetUid)) {
                        notice("Không thể xác thực phiên đã lưu. Hãy kiểm tra mạng hoặc đăng nhập lại bằng Thêm tài khoản.")
                        return@withLock
                    }
                    if (!viewModel.canChangeAccount()) {
                        notice("Hãy hoàn tất thao tác đang gửi trước khi chuyển tài khoản.")
                        return@withLock
                    }
                    // Finish the credential/cache transaction even if the
                    // Activity rotates. Startup waits for this same mutex.
                    withContext(NonCancellable) {
                        stopped = true
                        val oldOwner = session.currentUser.uid
                        viewModel.stopForAccountChange()
                        try {
                            if (session.isLoggedIn) com.locket.app.push.PushBridge.beforeLogout(app, switchingAccount = true)
                            com.locket.app.widget.WidgetRefreshJob.cancel(app)
                            com.locket.app.push.ChatNotificationJob.cancel(app)
                            com.locket.app.push.FriendRequestPushJob.cancel(app)
                            val paused = withContext(Dispatchers.IO) { session.pauseActiveAccount() }
                            check(paused) { "Unable to preserve session" }
                            app.avatarProfiles.onLogout()
                            app.ownAvatarStore.hide(oldOwner)
                            app.clearMessageNotifications()
                            com.locket.app.widget.LocketWidgetUpdater.clearRenderedCache(app)
                            // The Room tables are shared; purge them before a
                            // different UID can become active, including after a crash.
                            com.locket.app.widget.LocketWidgetUpdater.updateAll(app).join()
                            withContext(Dispatchers.IO) {
                                if (session.roomCacheClearPending) app.cache.clearAll()
                            }
                            if (targetUid != null) {
                                val restored = withContext(Dispatchers.IO) { session.activateSavedAccount(targetUid) }
                                check(restored) { "Unable to activate saved session" }
                                // Room was purged for the switch, so a local
                                // render alone can only show the preserved
                                // snapshot or the empty state. Fetch the new
                                // account's latest moment over the network.
                                com.locket.app.widget.LocketWidgetUpdater.updateAll(app)
                                com.locket.app.widget.WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
                            }
                            switched = true
                        } finally {
                            com.locket.app.push.PushBridge.afterLogout()
                            store.clear()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice("Không thể chuyển tài khoản. Hãy chọn lại phiên đã lưu hoặc đăng nhập lại.")
            } finally {
                if (!isDestroyed && !isFinishing) {
                    if (stopped) {
                        accountRestartPending = true
                        addAccountOnStart = switched && targetUid == null
                        recreate()
                    } else {
                        accountChanging = false
                        sessionStartupReady = true
                        onSessionStarted()
                    }
                }
            }
        }
    }

    private fun initializeUi(sessionManager: com.locket.app.storage.SessionManager, apiClient: LocketApiClient) {
        val viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LocketViewModel(sessionManager, apiClient, (application as LocketApplication).cache) as T
        })[LocketViewModel::class.java]

        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> viewModel.setForeground(true)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> viewModel.setForeground(false)
                else -> Unit
            }
        })
        setContent {
            LocketTheme {
                if (!initialPermissionsReady) {
                    LaunchedEffect(Unit) { requestInitialPermissions() }
                    Box(Modifier.fillMaxSize().background(LocketBlack), contentAlignment = Alignment.Center) {
                        Text("Locket", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                    return@LocketTheme
                }
                if (accountChanging) {
                    Box(Modifier.fillMaxSize().background(LocketBlack), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            androidx.compose.material3.CircularProgressIndicator()
                            Text("Đang chuyển tài khoản…", color = Color.White, modifier = Modifier.padding(top = 16.dp))
                        }
                    }
                    return@LocketTheme
                }
                com.locket.app.ui.components.FailureHost()
                val isLoggedIn by viewModel.isLoggedInFlow.collectAsState()
                com.locket.app.ui.screens.LocketUpdateHost(loggedIn = isLoggedIn) {
                val uploadFailures by viewModel.momentUploadFailures.collectAsState()
                // Widget mo app dung man Home: intent extra "open_home" (LocketWidgetUpdater).
                val openHome = intent.getBooleanExtra("open_home", false)
                // Navigation3 typed back stack is the source of truth for
                // secondary destinations; home pager sub-routes stay in
                // homeRoute inside the Home entry. The delegated vars keep
                // every existing call site and route string unchanged.
                val navigation = remember {
                    LocketNavigationState(
                        initialHomeRoute = if (intent.getBooleanExtra("open_chat", false)) "chat"
                            else if (openHome) "feed" else "camera",
                        loggedIn = isLoggedIn
                    )
                }
                var currentScreen by navigation::currentScreen
                var showFriendsScreen by navigation::showFriends
                var showProfileScreen by navigation::showProfile
                var showAccountPicker by remember { mutableStateOf(false) }
                var hasSavedAccounts by remember(isLoggedIn) { mutableStateOf(false) }
                LaunchedEffect(isLoggedIn) {
                    hasSavedAccounts = withContext(Dispatchers.IO) { sessionManager.savedAccounts().isNotEmpty() }
                }
                var notificationRollcallOpen by remember(isLoggedIn) { mutableStateOf(false) }
                var notificationRollcallTarget by remember(isLoggedIn) { mutableStateOf<String?>(null) }
                var notificationGroupTarget by remember(isLoggedIn) { mutableStateOf<String?>(null) }
                var selectedGridIndex by remember { mutableStateOf(0) }
                var widgetHomeGeneration by remember { mutableIntStateOf(0) }
                var widgetTargetId by remember { mutableStateOf<String?>(null) }
                var activeChatFriend by remember { mutableStateOf<Friend?>(null) }
                var homeTabSwipeEnabled by remember { mutableStateOf(true) }
                val mainTab = when (currentScreen) {
                    "history" -> 0
                    "camera", "feed", "grid" -> 1
                    "chat" -> 2
                    else -> -1
                }
                // Keep saved tab state scoped to the active account.
                val gridOwner by viewModel.currentUser.collectAsState()
                val tabStateHolder = key(gridOwner.uid) { rememberSaveableStateHolder() }
                // Keep the photo grid's scroll position alive across route changes.
                // A different account or friend filter starts with a fresh position.
                // Retain the last Home/Moment palette across chat-detail navigation.
                var mainAmbient by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(cameraAmbient(this@MainActivity)) }
                val momentBadges = (application as LocketApplication).momentBadgeStore
                LaunchedEffect(isLoggedIn, gridOwner.uid) {
                    if (isLoggedIn) momentBadges.open(gridOwner.uid)
                }
                var hiddenUploadFailures by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(emptySet<Long>()) }
                val gridFilter by viewModel.selectedFriend.collectAsState()
                var lastViewedMomentId by remember(isLoggedIn, gridOwner.uid, gridFilter?.uid) { mutableStateOf<String?>(null) }
                val homeGridState = key(isLoggedIn, gridOwner.uid, gridFilter?.uid) {
                    rememberLazyGridState()
                }
                val tabRoutes = remember { listOf("history", "camera", "chat") }

                LaunchedEffect(isLoggedIn) {
                    if (isLoggedIn) com.locket.app.push.PushBridge.schedule(applicationContext)
                    if (!isLoggedIn) {
                        com.locket.app.ui.components.clearReportedFailures()
                        currentScreen = if (addAccountOnStart) "login" else "welcome"
                        addAccountOnStart = false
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
                        prewarmCameraProvider()
                    }
                }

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
                        "chat-message" -> {
                            currentScreen = "chat"
                            val target = route.target
                            if (target != null) {
                                kotlinx.coroutines.withTimeoutOrNull(5_000L) { viewModel.refreshConversations(force = true) }
                                viewModel.conversations.value.firstOrNull { it.id == target }?.friend?.let {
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
                    if (!isLoggedIn) { widgetHomeRequest.value = null; return@LaunchedEffect }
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
                    selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == target }.coerceAtLeast(0)
                    lastViewedMomentId = target
                    widgetTargetId = target
                    currentScreen = "feed"
                    widgetHomeGeneration++
                    widgetHomeRequest.value = null
                    if (request.momentId != null && target == null) {
                        com.locket.app.ui.components.reportFailure("Ảnh trên widget không còn khả dụng hoặc chưa tải được.",
                            "Không mở được ảnh từ widget", onRetry = { enqueueWidgetOpen(intent) })
                    }
                }

                // Android Back: Navigation3 handles pushed entries (Profile,
                // Friends, ChatDetail, Login) through NavDisplay.onBack with
                // predictive-back. This handler only covers Home pager
                // sub-routes, preserving the previous semantics exactly:
                // grid returns to the viewed feed, other tabs return to camera.
                fun handleNavigationBack() {
                    when (navigation.backStack.lastOrNull()) {
                        LocketDestination.Login -> currentScreen = "welcome"
                        LocketDestination.Profile -> showProfileScreen = false
                        LocketDestination.Friends -> showFriendsScreen = false
                        LocketDestination.ChatDetail -> {
                            showProfileScreen = false
                            showFriendsScreen = false
                            activeChatFriend = null
                            selectedGridIndex = 0
                            homeTabSwipeEnabled = true
                            viewModel.setReplyToFriend(null)
                            viewModel.selectFriend(null)
                            currentScreen = "camera"
                        }
                        else -> Unit
                    }
                }
                BackHandler(
                    enabled = (!isLoggedIn && currentScreen == "login") ||
                        (isLoggedIn && navigation.backStack.lastOrNull() == LocketDestination.Home &&
                            currentScreen in listOf("history", "grid", "chat"))
                ) {
                    if (!isLoggedIn) {
                        currentScreen = "welcome"
                    } else if (currentScreen == "grid") {
                        widgetTargetId = null
                        selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == lastViewedMomentId }.coerceAtLeast(0)
                        currentScreen = "feed"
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

                CompositionLocalProvider(
                    // Profile is an overlay on the main tabs, but its avatar
                    // keeps the fixed grey fallback, never the moment ambient.
                    LocalAvatarFallbackBackground provides mainAmbient.middle.takeIf {
                        isLoggedIn && !showProfileScreen && (mainTab >= 0 || currentScreen == "chat_detail")
                    }
                ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(LocketBlack)
                ) {
                    // Authentication takes precedence over any retained overlay or tab.
                    if (!isLoggedIn) {
                        if (currentScreen == "login") {
                            LoginScreen(
                                viewModel = viewModel,
                                onBack = { currentScreen = "welcome" },
                                onLoginSuccess = { currentScreen = "camera" }
                            )
                        } else {
                            WelcomeScreen(onNavigateToLogin = { currentScreen = "login" },
                                onSavedAccounts = if (hasSavedAccounts) ({ showAccountPicker = true }) else null)
                        }
                    } else {
                    // Navigation3 back stack: Home (pager tabs) is the base entry;
                    // Profile/Friends/ChatDetail are pushed entries with predictive back.
                    androidx.navigation3.ui.NavDisplay(
                        backStack = navigation.backStack,
                        modifier = Modifier.fillMaxSize(),
                        onBack = { handleNavigationBack() },
                        entryProvider = { destination ->
                            androidx.navigation3.runtime.NavEntry(destination) {
                                when (destination) {
                                    LocketDestination.Home -> {
                                        if (widgetRequest != null) {
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                androidx.compose.material3.CircularProgressIndicator(
                                                    color = com.locket.app.ui.theme.LocketYellow)
                                            }
                                        } else {
                            val isGrid = currentScreen == "grid"
                            val pager = rememberPagerState(initialPage = mainTab.coerceIn(0, 2)) { 3 }
                            val activeRoute by rememberUpdatedState(currentScreen)
                            var homeNavVisible by remember { mutableStateOf(true) }
                            var homeNavFeed by remember { mutableStateOf(currentScreen == "feed" || isGrid) }
                            var homeVerticalProgress by remember { mutableFloatStateOf(1f) }
                            val homeChromeReady by remember { derivedStateOf { homeVerticalProgress >= 0.999f } }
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
                            val profile by viewModel.currentUser.collectAsState()
                            val friends by viewModel.friends.collectAsState()
                            var rollcallOpen by remember(profile.uid) { mutableStateOf(false) }
                            LaunchedEffect(notificationRollcallOpen, profile.uid) {
                                if (notificationRollcallOpen && profile.uid.isNotBlank()) {
                                    rollcallOpen = true
                                    notificationRollcallOpen = false
                                }
                            }
                            if (rollcallOpen) RollcallBrowseDialog(viewModel, profile.uid, friends,
                                initialPostUid = notificationRollcallTarget) {
                                rollcallOpen = false
                                notificationRollcallTarget = null
                            }
                            val selectedFriend by viewModel.selectedFriend.collectAsState()
                            LaunchedEffect(pager.currentPage) {
                                if (pager.currentPage != 1) homeFilterOpen = false
                                if (pager.currentPage != 2) newChatOpen = false
                            }
                            // Programmatic taps and Android Back use the same pager motion.
                            LaunchedEffect(mainTab) {
                                if (pager.currentPage != mainTab || pager.currentPageOffsetFraction != 0f) {
                                    pager.animateLocketPage(mainTab)
                                }
                            }
                            // Do not write navigation state mid-drag; update once settled.
                            LaunchedEffect(pager) {
                                snapshotFlow { pager.settledPage }.drop(1).collect { page ->
                                    val route = activeRoute
                                    val routeTab = when (route) {
                                        "history" -> 0
                                        "camera", "feed", "grid" -> 1
                                        "chat" -> 2
                                        else -> -1
                                    }
                                    if (routeTab >= 0 && page != routeTab) {
                                        if (page == 1) {
                                            viewModel.setReplyToFriend(null)
                                            viewModel.selectFriend(null)
                                            selectedGridIndex = 0
                                            homeTabSwipeEnabled = true
                                        }
                                        currentScreen = tabRoutes[page]
                                    }
                                }
                            }
                            // Original clears the missed count as soon as the screen
                            // state becomes History (the moment feed), without waiting
                            // for the pager to settle, and clears again on every
                            // momentum-scroll end inside History (see onSettledMoment).
                            val badges by momentBadges.counts.collectAsState()
                            val newMoments = badges.total.takeIf { badges.owner == profile.uid } ?: 0
                            val feedActive = currentScreen == "feed" || isGrid ||
                                (homeNavFeed && pager.currentPage == 1)
                            val lifecycleState by lifecycle.currentStateFlow.collectAsState()
                            LaunchedEffect(feedActive, profile.uid, lifecycleState) {
                                if (feedActive && profile.uid.isNotBlank() &&
                                    lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                                    momentBadges.acknowledge(profile.uid)
                                    com.locket.app.widget.LocketWidgetUpdater.updateAll(applicationContext)
                                }
                            }
                            val homeSettled = pager.settledPage == 1
                            val headerPage = pager.currentPage
                            val feedChrome = isGrid || homeNavFeed
                            fun returnToViewedMoment() {
                                widgetTargetId = null
                                val id = lastViewedMomentId
                                selectedGridIndex = viewModel.filteredMoments.value.indexOfFirst { it.id == id }
                                    .takeIf { it >= 0 } ?: 0
                                homeNavFeed = true
                                homeNavVisible = true
                                homeVerticalProgress = 1f
                                homeFilterOpen = false
                                currentScreen = "feed"
                            }
                            fun openPhotoGrid() {
                                homeFilterOpen = false
                                currentScreen = "grid"
                            }
                            LocketScaffold(
                                topBar = {
                            if (isGrid || headerPage != 1 || homeNavVisible || homeFilterOpen) {
                                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                                    if (headerPage == 1) {
                                        LocketTopBar(
                                            title = if (!feedChrome) "${friends.size} Bạn bè"
                                                else if (selectedFriend?.uid == profile.uid) "Bạn"
                                                else selectedFriend?.displayName?.trim()?.substringAfterLast(' ')?.ifBlank { "Tất cả bạn bè" } ?: "Tất cả bạn bè",
                                            showDropdownArrow = feedChrome,
                                            showLeadingAction = true,
                                            onLeadingBack = if (isGrid) { {
                                                if (!pager.isScrollInProgress) returnToViewedMoment()
                                            } } else null,
                                            onSpeakerClick = {
                                                if (homeSettled && homeChromeReady && homeNavVisible &&
                                                    homeTabSwipeEnabled && !pager.isScrollInProgress && profile.uid.isNotBlank()) {
                                                    rollcallOpen = true
                                                }
                                            },
                                            onTitleClick = { if (!pager.isScrollInProgress) {
                                                if (isGrid || homeVerticalProgress >= 0.999f) {
                                                    if (feedChrome) homeFilterOpen = !homeFilterOpen else showFriendsScreen = true
                                                }
                                            } },
                                            dropdownExpanded = homeFilterOpen,
                                            adaptiveBackground = feedChrome,
                                            ambientBase = mainAmbient.top,
                                            showAvatar = false,
                                            transitionProgress = { headerProgress() * if (isGrid) 1f else homeVerticalProgress },
                                            leadingContainerProgress = headerProgress,
                                            leadingIconProgress = { 1f }
                                        )
                                    } else {
                                        Box(Modifier.fillMaxWidth().statusBarsPadding()
                                            .padding(horizontal = 24.dp, vertical = 10.dp).height(46.dp)) {
                                            Text(if (headerPage == 0) "Kỷ niệm" else "Trò chuyện",
                                                color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                                                autoSize = compactLabelSize(21.sp), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp).locketHeaderTransition(headerProgress))
                                        }
                                    }
                                    LocketProfileAvatar(profile.profilePictureUrl, { showProfileScreen = true },
                                        Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(end = 24.dp, top = 10.dp))
                                }
                            }
                                },
                                bottomBar = {
                            if (isGrid || !homeSettled || homeNavVisible) {
                                val conversations by viewModel.conversations.collectAsState()
                                val unreadGroups by viewModel.unreadGroupIds.collectAsState()
                                val unreadConversations = remember(conversations, unreadGroups) {
                                    conversations.count { it.unreadCount > 0 } + unreadGroups.size
                                }
                                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                                    FeedBottomBar(
                                        onGridClick = { if (!pager.isScrollInProgress) openPhotoGrid() },
                                        onHistoryClick = { currentScreen = "history" },
                                        onShutterClick = {
                                            if (isGrid) {
                                                returnToViewedMoment()
                                            } else if (homeSettled && mainTab == 1 && !pager.isScrollInProgress) {
                                                homeCameraRequest++
                                            } else {
                                                viewModel.setReplyToFriend(null)
                                                viewModel.selectFriend(null)
                                                homeCameraRequest++
                                                currentScreen = "camera"
                                            }
                                        },
                                        onChatClick = { currentScreen = "chat" },
                                        onShareClick = { if (homeSettled && !pager.isScrollInProgress) homeShareRequest++ },
                                        currentScreen = tabRoutes[mainTab],
                                        ambientBase = mainAmbient.bottom,
                                        showSideActions = !isGrid && headerPage == 1 && feedChrome,
                                        unreadConversations = unreadConversations,
                                        newMoments = newMoments,
                                        showNewChatAction = headerPage == 2,
                                        onNewChatClick = { newChatOpen = true },
                                        sideTransitionProgress = { headerProgress() * if (headerPage == 1 && !isGrid) homeVerticalProgress else 1f },
                                        sideActionsEnabled = !pager.isScrollInProgress && (isGrid || headerPage != 1 || homeChromeReady),
                                        trailingShapeDuringGesture = {
                                            // Share and compose occupy the same 54 dp slot.
                                            // Only scale when a slot appears/disappears.
                                            val position = pager.currentPage + pager.currentPageOffsetFraction
                                            !(position > 1f && feedChrome && !isGrid)
                                        }
                                    )
                                }
                            }
                                },
                                overlay = {
                            if (homeFilterOpen && headerPage == 1) {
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
                                        onSelectFriend = { viewModel.selectFriend(it); homeFilterOpen = false },
                                        onDismiss = { homeFilterOpen = false }
                                    )
                                }
                            }
                                }
                            ) {
                            HorizontalPager(
                                state = pager,
                                modifier = Modifier.fillMaxSize().background(mainAmbient.brush()),
                                beyondViewportPageCount = 1,
                                userScrollEnabled = !isGrid && (pager.settledPage != 1 || homeTabSwipeEnabled),
                                flingBehavior = locketPagerFling(pager),
                                overscrollEffect = null
                            ) { page ->
                                val tabActive = page == pager.settledPage
                                val tabVisible by remember(pager, page) {
                                    derivedStateOf {
                                        kotlin.math.abs(pager.currentPage + pager.currentPageOffsetFraction - page) < 1f
                                    }
                                }
                                val mediaActive = tabVisible && lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                                androidx.compose.runtime.CompositionLocalProvider(
                                    com.locket.app.ui.components.LocalTabMediaActive provides mediaActive,
                                    LocalMainAmbient provides mainAmbient
                                ) {
                                    when (page) {
                                        0 -> tabStateHolder.SaveableStateProvider("history") {
                                            HistoryScreen(viewModel = viewModel,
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
                                            if (isGrid) {
                                                HomeGridScreen(
                                                    viewModel = viewModel,
                                                    gridState = homeGridState,
                                                    onMomentClick = { index, id ->
                                                        lastViewedMomentId = id
                                                        widgetTargetId = null
                                                        selectedGridIndex = index
                                                        homeNavFeed = true
                                                        homeNavVisible = true
                                                        homeVerticalProgress = 1f
                                                        homeFilterOpen = false
                                                        currentScreen = "feed"
                                                    }
                                                )
                                            } else {
                                                key(widgetHomeGeneration) {
                                                    HomePagerScreen(
                                                        viewModel = viewModel,
                                                        startOnCamera = currentScreen != "feed",
                                                        initialMomentIndex = selectedGridIndex,
                                                        initialMomentId = widgetTargetId ?: lastViewedMomentId.takeIf { currentScreen == "feed" },
                                                        onNavigate = { destination ->
                                                            if (destination == "profile") showProfileScreen = true
                                                            else currentScreen = destination
                                                        },
                                                        onOpenFriends = { showFriendsScreen = true },
                                                        onOpenProfile = { showProfileScreen = true },
                                                        onTabSwipeEnabledChange = { enabled ->
                                                            if (pager.settledPage == 1 || pager.currentPage == 1) homeTabSwipeEnabled = enabled
                                                        },
                                                        tabActive = tabActive,
                                                        tabVisible = mediaActive,
                                                        onNavigationState = { visible, feed ->
                                                            homeNavVisible = visible
                                                            homeNavFeed = feed
                                                        },
                                                        cameraRequest = homeCameraRequest,
                                                        pauseCamera = rollcallOpen,
                                                        shareRequest = homeShareRequest,
                                                        sharedProfileAvatar = true,
                                                        sharedFriendFilterOpen = homeFilterOpen,
                                                        onSharedFriendFilterChange = { homeFilterOpen = it },
                                                        tabTransitionProgress = homeChromeProgress,
                                                        onVerticalChromeProgress = { homeVerticalProgress = it },
                                                        onAmbientChange = { mainAmbient = it },
                                                        onSettledMoment = {
                                                            lastViewedMomentId = it
                                                            if (it == widgetTargetId) widgetTargetId = null
                                                            // Original re-clears on every momentum-scroll
                                                            // end in History, so a missed clear or a moment
                                                            // arriving while viewing self-heals here.
                                                            if (newMoments > 0 && profile.uid.isNotBlank()) {
                                                                momentBadges.acknowledge(profile.uid)
                                                                com.locket.app.widget.LocketWidgetUpdater
                                                                    .updateAll(applicationContext)
                                                            }
                                                        },
                                                        newMoments = newMoments
                                                    )
                                                }
                                            }
                                        }
                                        2 -> tabStateHolder.SaveableStateProvider("chat") {
                                            ConversationsScreen(viewModel = viewModel,
                                                onNavigate = { currentScreen = it },
                                                onOpenChatDetail = { friend ->
                                                    activeChatFriend = friend
                                                    currentScreen = "chat_detail"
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
                            }
                                        }
                                    }
                                    LocketDestination.Profile -> {
                            ProfileScreen(
                                viewModel = viewModel,
                                onBack = { showProfileScreen = false },
                                onSwitchAccounts = { showAccountPicker = true }
                            )
                                    }
                                    LocketDestination.Friends -> {
                            FriendsScreen(
                                viewModel = viewModel,
                                onBack = { showFriendsScreen = false },
                                sharedInvite = inviteToOpen,
                                onSharedInviteConsumed = { sharedInvite.value = null }
                            )
                                    }
                                    LocketDestination.ChatDetail -> {
                                        activeChatFriend?.let { friend ->
                                            ChatDetailScreen(
                                                viewModel = viewModel,
                                                friend = friend,
                                                onBack = { currentScreen = "chat" }
                                            )
                                        } ?: SideEffect { currentScreen = "chat" }
                                    }
                                    LocketDestination.Welcome, LocketDestination.Login -> {
                                        // Logged-in stack never contains auth entries;
                                        // render nothing while the logout effect resets it.
                                    }
                                }
                            }
                        }
                    )
                    }
                    if (showAccountPicker) {
                        AccountSwitcherDialog(
                            session = sessionManager,
                            activeUser = gridOwner.takeIf { isLoggedIn },
                            onDismiss = { showAccountPicker = false },
                            onSelect = { uid ->
                                showAccountPicker = false
                                changeAccount(viewModel, uid)
                            },
                            onAdd = {
                                showAccountPicker = false
                                if (isLoggedIn) changeAccount(viewModel, null) else currentScreen = "login"
                            }
                        )
                    }
                    if (isLoggedIn) uploadFailures.firstOrNull { it.showBanner && it.id !in hiddenUploadFailures }?.let { failure ->
                        com.locket.app.ui.components.FailureBanner(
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
        }
    }
}

/** Typed Navigation3 destinations. Home contains the pager tabs. */
private sealed interface LocketDestination {
    data object Welcome : LocketDestination
    data object Login : LocketDestination
    data object Home : LocketDestination
    data object Profile : LocketDestination
    data object Friends : LocketDestination
    data object ChatDetail : LocketDestination
}

/**
 * Navigation3 back stack plus the Home pager sub-route, exposed through the
 * legacy route-string properties so call sites keep their exact semantics.
 * Invariants: at most one of Profile/Friends is on the stack; home routes
 * pop back to the Home entry; auth routes reset the stack.
 */
private class LocketNavigationState(initialHomeRoute: String, loggedIn: Boolean) {
    val backStack: androidx.compose.runtime.snapshots.SnapshotStateList<LocketDestination> =
        androidx.compose.runtime.mutableStateListOf(
            if (loggedIn) LocketDestination.Home else LocketDestination.Welcome
        )
    private val homeRoute = androidx.compose.runtime.mutableStateOf(initialHomeRoute)

    private fun reset(vararg destinations: LocketDestination) {
        backStack.clear()
        backStack.addAll(destinations)
    }

    private fun popToHome() {
        if (LocketDestination.Home in backStack) {
            while (backStack.lastOrNull() != LocketDestination.Home) {
                backStack.removeAt(backStack.lastIndex)
            }
        } else {
            reset(LocketDestination.Home)
        }
    }

    var currentScreen: String
        get() = when (backStack.lastOrNull()) {
            LocketDestination.Welcome -> "welcome"
            LocketDestination.Login -> "login"
            LocketDestination.ChatDetail -> "chat_detail"
            else -> homeRoute.value
        }
        set(value) {
            when (value) {
                "welcome" -> reset(LocketDestination.Welcome)
                "login" -> if (backStack.lastOrNull() != LocketDestination.Login) {
                    reset(LocketDestination.Welcome, LocketDestination.Login)
                }
                "chat_detail" -> {
                    if (LocketDestination.Home !in backStack) reset(LocketDestination.Home)
                    if (backStack.lastOrNull() != LocketDestination.ChatDetail) {
                        backStack.add(LocketDestination.ChatDetail)
                    }
                }
                "profile" -> showProfile = true
                "friends" -> showFriends = true
                else -> {
                    homeRoute.value = value
                    popToHome()
                }
            }
        }

    var showProfile: Boolean
        get() = LocketDestination.Profile in backStack
        set(value) {
            if (value) {
                backStack.remove(LocketDestination.Friends)
                if (LocketDestination.Profile !in backStack) backStack.add(LocketDestination.Profile)
            } else {
                backStack.remove(LocketDestination.Profile)
            }
        }

    var showFriends: Boolean
        get() = LocketDestination.Friends in backStack
        set(value) {
            if (value) {
                backStack.remove(LocketDestination.Profile)
                if (LocketDestination.Friends !in backStack) backStack.add(LocketDestination.Friends)
            } else {
                backStack.remove(LocketDestination.Friends)
            }
        }
}
