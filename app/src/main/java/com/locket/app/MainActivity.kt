package com.locket.app

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.*
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.navigation.RootNavigation
import com.locket.app.app.navigation.WidgetOpenRequest
import com.locket.app.core.storage.SessionManager
import com.locket.app.app.session.canChangeAccount
import com.locket.app.app.session.setForeground
import com.locket.app.app.session.stopForAccountChange
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.PublicLocketXInvite
import com.locket.app.core.network.InviteLink
import com.locket.app.feature.friends.InviteStore
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.recoverMissingIdToken
import com.locket.app.feature.camera.CameraScreen
import com.locket.app.feature.caption.SpotifyNowPlaying
import com.locket.app.feature.settings.AppearancePrefs
import com.locket.app.integration.push.ChatNotificationJob
import com.locket.app.integration.push.FriendRequestPushJob
import com.locket.app.integration.push.PushBridge
import com.locket.app.integration.push.PushRoute
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.integration.widget.WidgetRefreshJob

class MainActivity : ComponentActivity() {
    private var initialPermissionsReady by mutableStateOf(false)
    private var permissionRequestActive = false
    private var sessionStartupReady = false
    private var startupModel by mutableStateOf<LocketXViewModel?>(null)
    private var accountChanging by mutableStateOf(false)
    private var addAccountOnStart = false
    private var accountRestartPending = false

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissions_active", permissionRequestActive)
        outState.putBoolean("add_account", addAccountOnStart)
        outState.putBoolean("account_restart", accountRestartPending)
        super.onSaveInstanceState(outState)
    }
    private var deferredStartupIntent = false
    private val initialPermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRequestActive = false
        getSharedPreferences("startup_permissions", MODE_PRIVATE).edit().putBoolean("requested", true).apply()
        initialPermissionsReady = true
    }

    private val chatNotificationRequest = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val cameraShortcutRequest = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val widgetHomeRequest = kotlinx.coroutines.flow.MutableStateFlow<WidgetOpenRequest?>(null)
    private var widgetGeneration = 0

    private fun enqueueWidgetOpen(intent: android.content.Intent) {
        if (!LocketXWidgetUpdater.isWidgetTap(this, intent)) return
        val session = (application as LocketXApplication).sessionManager
        val owner = session.currentUser.uid
        if (owner.isBlank() || intent.getStringExtra(LocketXWidgetUpdater.EXTRA_WIDGET_OWNER) != owner) return
        val widgetId = intent.getIntExtra(LocketXWidgetUpdater.EXTRA_WIDGET_ID,
            android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID) return
        val target = intent.getStringExtra(LocketXWidgetUpdater.EXTRA_WIDGET_MOMENT)
        // Coalesce only taps still being resolved. A later tap on the same image is valid.
        val pending = widgetHomeRequest.value
        if (pending != null && pending.owner == owner && pending.momentId == target) return
        val snapshot = LocketXWidgetUpdater.displayedMoment(applicationContext, owner, widgetId, target)
        widgetHomeRequest.value = WidgetOpenRequest(++widgetGeneration, owner, target, snapshot)
    }
    private val pushRoute = kotlinx.coroutines.flow.MutableStateFlow<com.locket.app.integration.push.PushRoute?>(null)
    private val sharedInvite = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    private fun readSharedInvite(intent: android.content.Intent) {
        val view = intent.action == android.content.Intent.ACTION_VIEW
        val text = when {
            view -> intent.dataString
            intent.action == android.content.Intent.ACTION_SEND && intent.type == "text/plain" ->
                intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()?.trim()
            else -> null
        } ?: return
        if (text.length > 4096) return
        val link = if (view) InviteLink.parse(text) else InviteLink.fromShare(text)
        if (link != null) {
            val session = (application as LocketXApplication).sessionManager
            val owner = session.currentUser.uid.takeIf { !sessionStartupReady || session.isLoggedIn }.orEmpty()
            InviteStore.receive(this, link, owner, if (view) "view" else "share")
        } else if (!view && text.contains("locket.cam/") && PublicLocketXInvite.parse(text) != null) {
            sharedInvite.value = text
        }
    }

    private fun notificationRoute(intent: android.content.Intent) =
        com.locket.app.integration.push.PushRoute.parse(
            if (intent.getBooleanExtra("open_friends", false)) "friend-request" else intent.getStringExtra("type"),
            intent.getStringExtra("conversationId"), intent.getStringExtra("moment"), intent.getStringExtra("groupId"), intent.getStringExtra("post_uid")
        )

    /** Dynamic launcher shortcut: camera opens the camera tab, Rollcall
     *  reuses the existing rollcall-prompt push route (opens the picker). */
    private fun handleShortcut(intent: android.content.Intent): Boolean =
        when (intent.getStringExtra(com.locket.app.integration.shortcuts.AppShortcuts.EXTRA_SHORTCUT)) {
            com.locket.app.integration.shortcuts.AppShortcuts.SHORTCUT_CAMERA -> {
                cameraShortcutRequest.value++; true
            }
            com.locket.app.integration.shortcuts.AppShortcuts.SHORTCUT_ROLLCALL -> {
                pushRoute.value = com.locket.app.integration.push.PushRoute("rollcall-prompt"); true
            }
            else -> false
        }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readSharedInvite(intent)
        if (!sessionStartupReady) {
            deferredStartupIntent = true
            return
        }
        if (handleShortcut(intent)) return
        val route = notificationRoute(intent)
        if (route != null) pushRoute.value = route
        else if (intent.getBooleanExtra("open_chat", false)) chatNotificationRequest.value++
        else enqueueWidgetOpen(intent)
    }

    private fun requestInitialPermissions() {
        if (permissionRequestActive) return
        val prefs = getSharedPreferences("startup_permissions", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) {
            initialPermissionsReady = true
            return
        }
        val permissions = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.READ_MEDIA_IMAGES)
            else add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (android.os.Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (permissions.isEmpty()) {
            prefs.edit().putBoolean("requested", true).apply()
            initialPermissionsReady = true
        } else {
            getSharedPreferences("recent_photo_stack", MODE_PRIVATE).edit().putBoolean("permission_asked", true).apply()
            permissionRequestActive = true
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
            Log.w("LocketXCamera", "Camera provider warm-up unavailable", e)
        }
    }

    private fun onSessionStarted() {
        com.locket.app.integration.push.PushBridge.schedule(applicationContext)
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
        permissionRequestActive = savedInstanceState?.getBoolean("permissions_active") == true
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
        val sessionManager = (application as LocketXApplication).sessionManager
        InviteStore.restore(this, sessionManager.currentUser.uid)
        if (savedInstanceState == null) readSharedInvite(intent)
        val apiClient = LocketXApiClient(
            getToken = { sessionManager.idToken },
            getUid = { sessionManager.currentUser.uid },
            getRefreshToken = { sessionManager.refreshToken },
            isTokenStale = { sessionManager.isTokenStale },
            tokenRefreshLock = sessionManager.tokenRefreshLock,
            replaceTokens = sessionManager::replaceTokens
        )
        installUi(sessionManager)
        // Provider initialization does not bind a camera or read session tokens.
        if (sessionManager.currentUser.uid.isNotBlank()) {
            lifecycleScope.launch(Dispatchers.IO) { prewarmCameraProvider() }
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
                if (!handleShortcut(intent)) {
                    pushRoute.value = notificationRoute(intent)
                    if (pushRoute.value == null) enqueueWidgetOpen(intent)
                }
            }
            sessionStartupReady = true
            if (unreadable) android.widget.Toast.makeText(this@MainActivity,
                "Không đọc được phiên đăng nhập. Vui lòng đăng nhập lại.", android.widget.Toast.LENGTH_LONG).show()
            initializeUi(sessionManager, apiClient)
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) onSessionStarted()
        }
    }

    // Refresh an inactive credential without exposing it as the active
    // session. Failure leaves the current account untouched.
    private suspend fun checkSavedAccount(uid: String): Boolean = withContext(Dispatchers.IO) {
        val session = (application as LocketXApplication).sessionManager
        var saved = session.savedSession(uid) ?: return@withContext false
        val detached = LocketXApiClient(
            getToken = { saved.id }, getUid = { uid }, getRefreshToken = { saved.refresh },
            isTokenStale = { saved.obtainedAt <= 0 || System.currentTimeMillis() - saved.obtainedAt > 50 * 60 * 1000L },
            replaceTokens = { owner, previousId, previousRefresh, nextId, nextRefresh ->
                if (owner != uid || previousId != saved.id || previousRefresh != saved.refresh ||
                    !session.updateSavedTokens(saved, nextId, nextRefresh)) false
                else {
                    saved = com.locket.app.core.storage.SessionManager.SavedSession(
                        saved.user, nextId, nextRefresh, saved.email, System.currentTimeMillis())
                    true
                }
            }
        )
        detached.ensureFreshToken()
    }

    private fun changeAccount(viewModel: LocketXViewModel, targetUid: String?) {
        if (accountChanging || targetUid != null && targetUid == viewModel.sessionManager.currentUser.uid && viewModel.sessionManager.isLoggedIn) return
        val session = viewModel.sessionManager
        val app = application as LocketXApplication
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
                            if (session.isLoggedIn) com.locket.app.integration.push.PushBridge.beforeLogout(app, switchingAccount = true)
                            com.locket.app.integration.widget.WidgetRefreshJob.cancel(app)
                            com.locket.app.integration.push.ChatNotificationJob.cancel(app)
                            com.locket.app.integration.push.FriendRequestPushJob.cancel(app)
                            val paused = withContext(Dispatchers.IO) { session.pauseActiveAccount() }
                            check(paused) { "Unable to preserve session" }
                            app.avatarProfiles.onLogout()
                            app.ownAvatarStore.hide(oldOwner)
                            app.clearMessageNotifications()
                            com.locket.app.integration.widget.LocketXWidgetUpdater.clearRenderedCache(app)
                            // The Room tables are shared; purge them before a
                            // different UID can become active, including after a crash.
                            com.locket.app.integration.widget.LocketXWidgetUpdater.updateAll(app).join()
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
                                com.locket.app.integration.widget.LocketXWidgetUpdater.updateAll(app)
                                com.locket.app.integration.widget.WidgetRefreshJob.schedule(app, immediate = true, automatic = true)
                            }
                            switched = true
                        } finally {
                            com.locket.app.integration.push.PushBridge.afterLogout()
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

    private fun initializeUi(sessionManager: com.locket.app.core.storage.SessionManager, apiClient: LocketXApiClient) {
        val viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LocketXViewModel(sessionManager, apiClient, (application as LocketXApplication).cache) as T
        })[LocketXViewModel::class.java]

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

    private fun installUi(sessionManager: com.locket.app.core.storage.SessionManager) {
        setContent {
            // Each screen owns vertical bars and IME. Consume lateral cutouts once.
            Box(Modifier.fillMaxSize().windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            )) {
                com.locket.app.app.navigation.RootNavigation(
                    viewModel = startupModel,
                    sessionManager = sessionManager,
                    context = this@MainActivity,
                    initialPermissionsReady = initialPermissionsReady,
                    accountChanging = accountChanging,
                    intentProvider = { intent },
                    addAccountOnStart = { addAccountOnStart },
                    onAddAccountConsumed = { addAccountOnStart = false },
                    onRequestInitialPermissions = { requestInitialPermissions() },
                    onPrewarmCamera = { prewarmCameraProvider() },
                    onChangeAccount = { model, uid -> changeAccount(model, uid) },
                    chatNotificationRequest = chatNotificationRequest,
                    cameraShortcutRequest = cameraShortcutRequest,
                    widgetHomeRequest = widgetHomeRequest,
                    pushRoute = pushRoute,
                    sharedInvite = sharedInvite
                )
            }
        }
    }
}
