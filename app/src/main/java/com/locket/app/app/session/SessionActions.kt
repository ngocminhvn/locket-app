package com.locket.app.app.session

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.core.model.User
import com.locket.app.core.network.ListenFailure
import com.locket.app.core.network.checkVerificationCode
import com.locket.app.core.network.clearUserNameCache
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.fetchUserProfile
import com.locket.app.core.network.listenChat
import com.locket.app.core.network.listenDiagnostic
import com.locket.app.core.network.seedUserNames
import com.locket.app.core.network.sendVerificationCode
import com.locket.app.core.network.signInWithEmail
import com.locket.app.core.network.slowListenRetry
import com.locket.app.feature.chat.applyChatDelta
import com.locket.app.feature.chat.closeChat
import com.locket.app.feature.chat.fetchChatMessagesAndMarkRead
import com.locket.app.feature.chat.recordDirectRead
import com.locket.app.feature.chat.refreshConversations
import com.locket.app.feature.chat.sendDirectReadReceipt
import com.locket.app.feature.feed.cancelPrefetch
import com.locket.app.feature.feed.loadOlderMoments
import com.locket.app.feature.feed.loadOwnHistory
import com.locket.app.feature.feed.prefetchAllFriendAvatars
import com.locket.app.feature.feed.refreshFeedNow
import com.locket.app.feature.feed.replaceMomentSnapshot
import com.locket.app.feature.feed.restoreDeletedMomentIds
import com.locket.app.feature.feed.startFeedListener
import com.locket.app.feature.friends.refreshFriendsNow
import com.locket.app.feature.friends.startSocialListeners
import com.locket.app.feature.profile.mergeFetchedProfile
import com.locket.app.feature.profile.refreshOwnAvatar
import com.locket.app.feature.streak.refreshDisplayStreak
import com.locket.app.integration.push.ActivePushChat
import com.locket.app.integration.push.FriendRequestPushJob
import com.locket.app.integration.push.PushBridge
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.app.LocketXViewModel.SocialLoad
import com.locket.app.app.LocketXViewModel.OutgoingRequests

internal fun <T> LocketXViewModel.readAuxList(owner: String, key: String, type: java.lang.reflect.Type): List<T> =
    runCatching { sessionManager.readAux(owner, key)?.let { auxGson.fromJson<List<T>>(it, type) } }.getOrNull().orEmpty()

internal fun LocketXViewModel.sendsReadReceipts(owner: String): Boolean = sessionManager.readAux(owner, "read-receipts-disabled") != "true"

internal fun LocketXViewModel.setSendsReadReceipts(owner: String, enabled: Boolean) {
    sessionManager.writeAux(owner, "read-receipts-disabled", if (enabled) null else "true")
}

internal fun LocketXViewModel.now() = android.os.SystemClock.elapsedRealtime()

internal fun LocketXViewModel.activeAccount(uid: String) = _isLoggedIn.value && uid == sessionManager.currentUser.uid

internal fun LocketXViewModel.setForeground(active: Boolean) {
    if (foreground == active) return
    foreground = active
    if (active) {
        prefetchAllFriendAvatars(_friends.value)
        startFeedListener()
        startSocialListeners()
        if (_isLoggedIn.value) {
            refreshOwnAvatar(sessionManager.currentUser)
            refreshDisplayStreak(sessionManager.currentUser.uid)
        }
        _activeConversationId.value?.let { startChatListener(it) }
    } else {
        com.locket.app.integration.push.ActivePushChat.clear()
        streakDisplayJob?.cancel(); streakDisplayJob = null
        feedListenJob?.cancel(); feedListenJob = null
        chatListenJob?.cancel(); chatListenJob = null
        friendsListenJob?.cancel(); friendsListenJob = null
        conversationsListenJob?.cancel(); conversationsListenJob = null
        inboxListenJob?.cancel(); inboxListenJob = null
        groupListenJob?.cancel(); groupListenJob = null
        friendsLive = false; conversationsLive = false
        _feedRealtime.value = false
        _chatRealtime.value = false
        cancelPrefetch()
    }
}

internal fun LocketXViewModel.hasRealtimeNetwork(): Boolean {
    val manager = LocketXApplication.instance.getSystemService(android.net.ConnectivityManager::class.java)
        ?: return true
    return manager.activeNetwork != null
}

// Only run while the foreground listener coroutine is alive. No radio
// requests, alarms or wake locks are needed while waiting for connectivity.
internal suspend fun LocketXViewModel.awaitRealtimeNetwork() {
    while (!hasRealtimeNetwork()) kotlinx.coroutines.delay(2_000L)
}

internal fun LocketXViewModel.startChatListener(convId: String) {
    val account = sessionManager.currentUser.uid
    if (!foreground || !activeAccount(account)) return
    chatListenJob?.cancel()
    val pushChat = com.locket.app.integration.push.ActivePushChat.Entry(account, convId)
    chatListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account) && _activeConversationId.value == convId) {
            awaitRealtimeNetwork()
            try {
                if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
                apiClient.listenChat(account, convId).collect { delta ->
                    if (!activeAccount(account) || _activeConversationId.value != convId) return@collect
                    chatSyncLock.withLock {
                        if (!activeAccount(account) || _activeConversationId.value != convId) return@withLock
                        applyChatDelta(account, convId, delta.upserts, delta.deletedIds)
                        val accepted = delta.upserts.filterNot { it.id in chatTombstones[convId].orEmpty() }
                        recordDirectRead(account, convId, accepted)
                        sendDirectReadReceipt(account, convId, accepted)
                    }
                    if (delta.ready) {
                        retry = 1_000L; _chatRealtime.value = true
                        if (foreground && activeAccount(account) && _activeConversationId.value == convId)
                            com.locket.app.integration.push.ActivePushChat.set(pushChat)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
            catch (e: Exception) { if (com.locket.app.core.network.slowListenRetry(e)) retry = 120_000L
                android.util.Log.w("LocketXListen", "Chat Listen disconnected: " + com.locket.app.core.network.listenDiagnostic(e)) }
            finally {
                com.locket.app.integration.push.ActivePushChat.clear(pushChat)
                _chatRealtime.value = false
            }
            if (foreground && activeAccount(account) && _activeConversationId.value == convId) {
                if (hasRealtimeNetwork()) fetchChatMessagesAndMarkRead(convId, incremental = true)
                kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1))
                retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
            }
        }
    }
}

internal fun LocketXViewModel.syncAllData() {
    if (syncJob?.isActive == true) {
        syncAgain = true
        return
    }
    val account = sessionManager.currentUser.uid
    if (account.isBlank() || !_isLoggedIn.value) return
    startFeedListener()
    startSocialListeners()
    _feedLoading.value = true
    syncJob = scope.launch {
        _isSyncing.value = true
        try {
            cacheReady.await()
            cacheClearJob?.join()
            if (!apiClient.ensureFreshToken() || !activeAccount(account)) return@launch
            apiClient.seedUserNames(_friends.value)
            supervisorScope {
                // Keep the normal feed's chronological order for media loading.
                // Own history is only a metadata fallback for streak/count here.
                launch {
                    refreshFeedNow(account)
                    if (activeAccount(account) && _historyHasMore.value && _historyProblem.value == null) {
                        val missing = 48 - _moments.value.size
                        if (missing > 0) loadOlderMoments(missing)
                        else if (historyCursor == null) loadOlderMoments()
                    }
                    if (activeAccount(account) && ownHistoryCursor == null && _ownHistoryCoveredThrough.value == null && serverOwnHasMore) {
                        loadOwnHistory(verifyRecent = true, countOnly = true)
                    }
                }
                launch {
                    val before = _currentUser.value
                    apiClient.fetchUserProfile(account).onSuccess { user ->
                        if (activeAccount(account)) {
                            val merged = mergeFetchedProfile(user, before)
                            _currentUser.value = merged
                            sessionManager.currentUser = merged
                            refreshOwnAvatar(merged)
                        }
                    }
                }
                launch { refreshFriendsNow(account) }
                launch { refreshConversations(force = false) }
            }
        } finally {
            _isSyncing.value = false
            if (activeAccount(account)) _feedLoading.value = false
            syncJob = null
            if (syncAgain && activeAccount(account)) {
                syncAgain = false
                syncAllData()
            }
        }
    }
}

internal fun LocketXViewModel.loginWithEmail(email: String, pass: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
    scope.launch {
        _isSyncing.value = true
        val res = apiClient.signInWithEmail(email, pass)
        _isSyncing.value = false
        if (res.success && !res.idToken.isNullOrBlank() && !res.uid.isNullOrBlank()) {
            cacheReady.await()
            cacheClearJob?.join()
            val installed = withContext(Dispatchers.IO) {
                runCatching { sessionManager.installAuthenticatedAccount(User(uid = res.uid, email = email),
                    res.idToken, res.refreshToken, email) }.getOrDefault(false)
            }
            if (!installed) { onError("Không thể lưu phiên đăng nhập an toàn"); return@launch }
            _currentUser.value = sessionManager.currentUser
            restoreDeletedMomentIds(sessionManager.currentUser.uid)
            _isLoggedIn.value = true
            restoreMomentUploads()
            syncAllData()
            onSuccess()
        } else {
            onError(res.errorMessage ?: "Đăng nhập thất bại")
        }
    }
}

internal fun LocketXViewModel.sendPhoneOtp(phone: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
    scope.launch {
        _isSyncing.value = true
        val res = apiClient.sendVerificationCode(phone)
        _isSyncing.value = false
        if (res.isSuccess) {
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi gửi mã OTP")
        }
    }
}

internal fun LocketXViewModel.verifyPhoneOtp(phone: String, code: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
    scope.launch {
        _isSyncing.value = true
        val res = apiClient.checkVerificationCode(phone, code)
        _isSyncing.value = false
        if (res.success && !res.idToken.isNullOrBlank() && !res.uid.isNullOrBlank()) {
            cacheReady.await()
            cacheClearJob?.join()
            val installed = withContext(Dispatchers.IO) {
                runCatching { sessionManager.installAuthenticatedAccount(User(uid = res.uid),
                    res.idToken, res.refreshToken, null) }.getOrDefault(false)
            }
            if (!installed) { onError("Không thể lưu phiên đăng nhập an toàn"); return@launch }
            _currentUser.value = sessionManager.currentUser
            restoreDeletedMomentIds(sessionManager.currentUser.uid)
            _isLoggedIn.value = true
            restoreMomentUploads()
            syncAllData()
            onSuccess()
        } else {
            onError(res.errorMessage ?: "Mã xác nhận không hợp lệ")
        }
    }
}

internal fun LocketXViewModel.loginWithDirectToken(idToken: String, uid: String, onSuccess: () -> Unit) {
    sessionManager.idToken = idToken
    sessionManager.currentUser = sessionManager.currentUser.copy(uid = uid)
    _currentUser.value = sessionManager.currentUser
    restoreDeletedMomentIds(sessionManager.currentUser.uid)
    _isLoggedIn.value = true
    restoreMomentUploads()
    syncAllData()
    onSuccess()
}

internal fun LocketXViewModel.canChangeAccount(): Boolean =
    logoutJob?.isActive != true && !uploadCoordinator.isUploadActive() &&
        !chatSends.children.any { it.isActive } && _pendingChat.value.none { !it.acknowledged }

// Called from outside scope; drain every owned request before
// changing credentials. Durable unsent media is retained for its owner.
internal suspend fun LocketXViewModel.stopForAccountChange() {
    chatRamCache.clear()
    groupChatRam.clear()
    setForeground(false)
    _isLoggedIn.value = false
    apiClient.invalidateAccountSession()
    scope.coroutineContext[Job]?.cancelAndJoin()
}

internal fun LocketXViewModel.logout(onDone: () -> Unit = {}) {
    if (logoutJob?.isActive == true) return
    val owner = sessionManager.currentUser.uid
    logoutJob = scope.launch {
        try {
            try {
                com.locket.app.integration.push.PushBridge.beforeLogout(LocketXApplication.instance)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { android.util.Log.w("LocketXPush", "Push cleanup failed; continuing logout") }
            if (sessionManager.currentUser.uid == owner) {
                finishLogout()
                onDone()
            }
        } finally {
            com.locket.app.integration.push.PushBridge.afterLogout()
        }
    }
}

internal fun LocketXViewModel.finishLogout() {
    val oldOwner = sessionManager.currentUser.uid
    val oldUploadJob = uploadCoordinator.currentUploadJob()
    clearMomentUploads()
    // Logout explicitly discards private unsent media for that account.
    scope.launch {
        oldUploadJob?.join()
        uploadCoordinator.clearStoredUploads(oldOwner)
    }
    syncAgain = false
    syncJob?.cancel()
    feedRefreshJob?.cancel()
    feedRefreshJob = null
    feedListenJob?.cancel(); feedListenJob = null
    friendsListenJob?.cancel(); friendsListenJob = null
    conversationsListenJob?.cancel(); conversationsListenJob = null
    inboxListenJob?.cancel(); inboxListenJob = null
    groupListenJob?.cancel(); groupListenJob = null
    _groupRows.value = null
    _groupsLoad.value = SocialLoad.Loading
    _conversationsLoad.value = SocialLoad.Loading
    _friendsLoad.value = SocialLoad.Loading
    groupChatRam.clear()
    _unreadGroupIds.value = emptySet()
    _groupMemberProfiles.value = emptyMap()
    groupProfileAttempts.clear()
    _groupEventVersion.value = 0L
    friendsLive = false; conversationsLive = false
    _feedRealtime.value = false
    _feedLoading.value = false
    _feedError.value = null
    lastFeedRefreshAt = 0L
    streakDisplayJob?.cancel(); streakDisplayJob = null
    displayStreak.value = null
    lastStreakReadOwner = null
    lastStreakReadAt = 0L
    closeChat()
    chatSends.cancel()
    chatSends = kotlinx.coroutines.SupervisorJob(scope.coroutineContext[Job])
    apiClient.clearUserNameCache()
    cancelPrefetch()
    viewedMomentUids.clear()
    momentViewsInFlight.clear()
    receiptAccount = null
    _pollVotes.value = emptyMap()
    seenReactionVersions.clear()
    pendingReactionVersions.clear()
    _seenReactionKeys.value = emptySet()
    _momentViewCounts.value = emptyMap()
    _momentReactionSnapshots.value = emptyMap()
    _momentViewers.value = emptyMap()
    _activityProfiles.value = emptyMap()
    activityProfileAttempts.clear()
    _momentViewErrors.value = emptyMap()
    _momentViewsLoading.value = emptySet()
    lastConversationSync = 0L
    chatRamCache.clear()
    chatRefreshedAt.clear()
    chatPagination.clear()
    chatReceiptsSentThrough.clear()
    chatTombstones.clear()
    ownHistoryJob?.cancel()
    ownHistoryCursor = null
    _ownHistoryLoading.value = false
    cachedOwn.reset()
    ownHistoryHasCountOnlyPages = false
    serverOwnHasMore = true
    _ownHistoryHasMore.value = true
    _ownHistoryError.value = null
    _ownHistoryCoveredThrough.value = null
    _displayOwnCoveredThrough.value = null
    cachedFeed.reset()
    serverFeedHasMore = true
    historyJob?.cancel()
    historyCursor = null
    friendHistory.clear()
    _friendHistoryExhausted.value = emptySet()
    _historyHasMore.value = true
    _historyProblem.value = null
    _historyLoading.value = false
    com.locket.app.integration.push.FriendRequestPushJob.cancel(LocketXApplication.instance)
    ownAvatarJob?.cancel(); ownAvatarJob = null; ownAvatarJobSource = null
    sessionManager.logout()
    LocketXWidgetUpdater.clearRenderedCache(LocketXApplication.instance)
    LocketXApplication.instance.avatarProfiles.onLogout()
    LocketXApplication.instance.clearMessageNotifications()
    LocketXApplication.instance.ownAvatarStore.hide(oldOwner)
    scope.launch { LocketXApplication.instance.ownAvatarStore.clear(oldOwner) }
    cacheClearJob = scope.launch { momentWriteLock.withLock { cache.clearAll() } }
    LocketXWidgetUpdater.updateAll(LocketXApplication.instance)
    chatMessagesJob?.cancel()
    chatOlderJob?.cancel()
    chatNextPageToken = null
    _chatHasMoreOlder.value = true
    _isLoadingOlderChat.value = false
    _chatMessages.value = emptyList()
    _pendingChat.value = emptyList()
    _activeConversationId.value = null
    _isChatLoading.value = false
    _currentUser.value = sessionManager.currentUser
    _isLoggedIn.value = false
    _friends.value = emptyList()
    inboxRefreshJob?.cancel()
    recommendationsJob?.cancel()
    recommendationsFetchedAt = 0L
    _incomingFriendRequests.value = emptyList()
    _outgoingRequests.value = OutgoingRequests()
    _friendRecommendations.value = emptyList()
    _inviteLink.value = null
    _inviteLinkLoading.value = false
    _blockedUsers.value = emptyList()
    deletedMomentIds.clear()
    deletedMediaUrls.clear()
    deletingMomentIds.clear()
    hiddenFriendUids.clear()
    replaceMomentSnapshot(emptyList())
    _conversations.value = emptyList()
}
