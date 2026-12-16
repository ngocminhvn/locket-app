package com.locket.app

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.input.pointer.pointerInput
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
import com.locket.app.ui.components.LocketTopBar
import com.locket.app.ui.components.animateLocketPage
import com.locket.app.ui.components.locketPagerFling
import com.locket.app.ui.components.locketHorizontalRoute
import com.locket.app.ui.components.locketChatGestureFinishMs
import com.locket.app.ui.components.locketChatRouteDurationMs
import com.locket.app.ui.components.LocketChatRouteEasing
import com.locket.app.ui.components.LocketMicroMotion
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
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private var initialPermissionsReady by mutableStateOf(false)
    private var sessionStartupReady = false
    private var startupModel by mutableStateOf<LocketViewModel?>(null)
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
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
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
        installUi(sessionManager)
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
        startupModel = viewModel
    }

    // A single composition keeps the theme and root owner alive during session
    // recovery. Authenticated content is still gated on the original checks.
    private fun installUi(sessionManager: com.locket.app.storage.SessionManager) {
        setContent {
            LocketTheme {
                val viewModel = startupModel
                if (viewModel == null) {
                    Box(Modifier.fillMaxSize().background(LocketBlack), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.CircularProgressIndicator()
                    }
                    return@LocketTheme
                }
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
                val uploadFailures by viewModel.momentUploadFailures.collectAsStateWithLifecycle()
                // Widget mo app dung man Home: intent extra "open_home" (LocketWidgetUpdater).
                val openHome = intent.getBooleanExtra("open_home", false)
                var currentScreen by remember { mutableStateOf(if (isLoggedIn) (if (intent.getBooleanExtra("open_chat", false)) "chat" else if (openHome) "feed" else "camera") else "welcome") }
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
                var mainAmbient by remember(isLoggedIn, gridOwner.uid) { mutableStateOf(cameraAmbient(this@MainActivity)) }
                val momentBadges = (application as LocketApplication).momentBadgeStore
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
                        .background(LocketBlack)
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
                            val duration = LocketMicroMotion.ROUTE_VERTICAL_MS
                            when {
                                targetState == "profile" ->
                                    (slideInVertically(tween(duration, easing = FastOutSlowInEasing)) { it } togetherWith
                                        fadeOut(tween(1, delayMillis = duration))).apply { targetContentZIndex = 1f }
                                initialState == "profile" ->
                                    (EnterTransition.None togetherWith
                                        slideOutVertically(tween(duration, easing = FastOutSlowInEasing)) { it }).apply {
                                        targetContentZIndex = -1f
                                    }
                                else -> locketHorizontalRoute(targetState in listOf("friends", "login"))
                            }
                        }
                    ) { surfaceRoute ->
                    CompositionLocalProvider(
                        LocalAvatarFallbackBackground provides mainAmbient.middle.takeIf {
                            isLoggedIn && surfaceRoute != "profile" && mainTab >= 0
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
                                color = com.locket.app.ui.theme.LocketYellow)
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
                            val chatDisplayMetrics = this@MainActivity.resources.displayMetrics
                            val chatRouteDurationMs = locketChatRouteDurationMs(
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
                                targetSurface == "base" && chatRoute == "none" && !chatMoving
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
                                                    locketChatGestureFinishMs(
                                                        1f - chatProgress.value,
                                                        chatRouteDurationMs,
                                                        cancelled = true
                                                    ),
                                                    easing = LocketChatRouteEasing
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
                                            tween(chatRouteDurationMs, easing = LocketChatRouteEasing)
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
                                    if (chatProgress.value < 1f) {
                                        chatProgress.animateTo(
                                            0f,
                                            tween(
                                                locketChatGestureFinishMs(
                                                    chatProgress.value,
                                                    chatRouteDurationMs,
                                                    cancelled = false
                                                ),
                                                easing = LocketChatRouteEasing
                                            )
                                        )
                                    } else {
                                        chatProgress.animateTo(
                                            0f,
                                            tween(chatRouteDurationMs, easing = LocketChatRouteEasing)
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
                                if (pager.currentPage != mainTab || pager.currentPageOffsetFraction != 0f) {
                                    // A notification may open chat from another tab. Do not
                                    // animate the pager at the same time as the detail overlay.
                                    if (chatRoute != "none") pager.scrollToPage(mainTab)
                                    else pager.animateLocketPage(mainTab)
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
                                    if (baseRouteActive && routeTab >= 0 && page != routeTab) {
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
                            val lifecycleState by lifecycle.currentStateFlow.collectAsState()
                            LaunchedEffect(feedActive, profile.uid, lifecycleState) {
                                if (feedActive && profile.uid.isNotBlank() &&
                                    lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                                    momentBadges.acknowledge(profile.uid)
                                    com.locket.app.widget.LocketWidgetUpdater.updateAll(applicationContext)
                                }
                            }
                            val homeSettled = pager.settledPage == 1
                            // The glass API accepts a whole index. Move its lens at
                            // the same page midpoint used by the header and side actions.
                            val headerPage = pager.currentPage
                            val feedChrome = homeGridShown || homeNavFeed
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
                                .then(if (baseCovered) Modifier.clearAndSetSemantics { } else Modifier)
                                .graphicsLayer {
                                    val fraction = chatProgress.value
                                    translationX = -size.width * fraction
                                    alpha = if (fraction >= 1f) 0f else 1f
                                }) {
                            LocketScaffold(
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
                                    if (headerPage == 1) {
                                        LocketTopBar(
                                            title = if (!feedChrome) "${friends.size} Bạn bè"
                                                else if (selectedFriend?.uid == profile.uid) "Bạn"
                                                else selectedFriend?.displayName?.trim()?.substringAfterLast(' ')?.ifBlank { "Tất cả bạn bè" } ?: "Tất cả bạn bè",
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
                                            homeFeedFraction = if (homeGridShown) null else { { homeChromeMotion.feedFraction?.invoke() ?: if (feedChrome) 1f else 0f } },
                                            homeAmbientColor = { homeChromeMotion.palette?.invoke()?.top ?: mainAmbient.top },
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
                                )) {
                                    FeedBottomBar(
                                        onGridClick = { if (!homeFilterOpen && !pager.isScrollInProgress) openPhotoGrid() },
                                        onHistoryClick = {
                                            if (!homeFilterOpen && !pager.isScrollInProgress) currentScreen = "history"
                                        },
                                        onShutterClick = {
                                            if (homeFilterOpen || pager.isScrollInProgress) return@FeedBottomBar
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
                                                currentScreen = when {
                                                    retainedHomeGrid -> "grid"
                                                    homeNavFeed -> "feed"
                                                    else -> "camera"
                                                }
                                            }
                                        },
                                        onChatClick = {
                                            if (!homeFilterOpen && !pager.isScrollInProgress) currentScreen = "chat"
                                        },
                                        onShareClick = { if (!homeFilterOpen && homeSettled && !pager.isScrollInProgress) homeShareRequest++ },
                                        currentScreen = tabRoutes[headerPage],
                                        ambientBase = chatRouteColors.palette().bottom,
                                        strongAmbientTint = headerPage == 1 && feedChrome,
                                        showSideActions = !homeGridShown && headerPage == 1 && feedChrome,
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
                            if (gridTransition.running) {
                                Box(Modifier.fillMaxSize().pointerInput(gridTransition) {
                                    awaitPointerEventScope {
                                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                })
                            }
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
                                userScrollEnabled = baseInteractive && !gridTransition.running && !homeFilterOpen &&
                                    (pager.settledPage != 1 || homeGridShown || homeTabSwipeEnabled),
                                flingBehavior = locketPagerFling(pager),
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
                                    com.locket.app.ui.components.LocalTabMediaActive provides
                                        (mediaActive && !baseCovered),
                                    LocalMainAmbient provides mainAmbient,
                                    LocalMomentGridTransition provides gridTransition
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
                                                                    com.locket.app.widget.LocketWidgetUpdater
                                                                        .updateAll(applicationContext)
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
                            // Prevent a second Back or tap from jumping to camera during a pop.
                            BackHandler(enabled = chatMoving) { }
                            if (chatMoving) {
                                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                            .changes.forEach { it.consume() }
                                    }
                                })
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
                    // Block rapid taps on either route while the transition is running.
                    if (surfaceRoute != targetSurface || surfaceTransition.currentState != surfaceTransition.targetState) {
                        Box(Modifier.fillMaxSize().pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                    .changes.forEach { it.consume() }
                            }
                        })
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
