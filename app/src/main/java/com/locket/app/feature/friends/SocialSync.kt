package com.locket.app.feature.friends

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.app.session.awaitRealtimeNetwork
import com.locket.app.app.session.hasRealtimeNetwork
import com.locket.app.app.session.now
import com.locket.app.app.session.readAuxList
import com.locket.app.app.session.syncAllData
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.FriendRequest
import com.locket.app.core.network.ListenFailure
import com.locket.app.core.network.deleteFriendRequest
import com.locket.app.core.network.fetchBlockedUsers
import com.locket.app.core.network.fetchFriends
import com.locket.app.core.network.fetchIncomingFriendRequests
import com.locket.app.core.network.fetchOutgoingFriendRequestIds
import com.locket.app.core.network.getFriendSuggestions
import com.locket.app.core.network.listenConversations
import com.locket.app.core.network.listenDiagnostic
import com.locket.app.core.network.listenFriends
import com.locket.app.core.network.listenInbox
import com.locket.app.core.network.listenOutgoingFriendRequests
import com.locket.app.core.network.refreshFriendAvatars
import com.locket.app.core.network.rememberGroupMemberNames
import com.locket.app.core.network.resolveOutgoingFriendRequests
import com.locket.app.core.network.resolveUserNames
import com.locket.app.core.network.seedUserNames
import com.locket.app.core.network.sendFriendRequest
import com.locket.app.core.network.slowListenRetry
import com.locket.app.core.network.toggleFriendHidden
import com.locket.app.feature.chat.applyDirectReadWatermark
import com.locket.app.feature.chat.mergeConversationFriend
import com.locket.app.feature.chat.refreshConversations
import com.locket.app.feature.chat.startGroupListener
import com.locket.app.feature.feed.knownMomentNames
import com.locket.app.feature.feed.persistMoments
import com.locket.app.feature.feed.prefetchRecentAvatars
import com.locket.app.feature.feed.removeMomentsFromCache
import com.locket.app.integration.push.FriendRequestPushJob
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.app.LocketXViewModel.SocialLoad
import com.locket.app.app.LocketXViewModel.OutgoingRequests
import com.locket.app.core.network.acceptFriendRequest
import com.locket.app.core.network.blockFriend
import com.locket.app.core.network.removeFriend
import com.locket.app.core.network.unblockUser
import com.locket.app.core.network.cancelOutgoingFriendRequest
import com.locket.app.core.network.declineFriendRequest

internal suspend fun LocketXViewModel.publishFriends(account: String, records: List<Friend>) {
    if (!activeAccount(account)) return
    val app = LocketXApplication.instance
    val avatarAccount = app.avatarProfiles.account()?.takeIf { it.uid == account } ?: return
    val friends = records.map { friend ->
        val url = app.avatarProfiles.source(avatarAccount, friend.uid, friend.avatarUrl).url
        if (url == friend.avatarUrl) friend else friend.copy(avatarUrl = url)
    }
    apiClient.seedUserNames(friends)
    com.locket.app.integration.push.FriendRequestPushJob.reconcileAccepted(app, account, friends)
    val previous = _friends.value
    val previousAvatars = previous.associate { it.uid to it.avatarUrl }
    val avatarChanged = friends.any {
        previousAvatars.containsKey(it.uid) && previousAvatars[it.uid] != it.avatarUrl
    }
    if (friends != previous) {
        cache.saveFriends(friends)
        if (!activeAccount(account)) return
        _friends.value = friends
    }
    momentWriteLock.withLock {
        if (!activeAccount(account)) return@withLock
        val updated = knownMomentNames(_moments.value)
        if (activeAccount(account) && updated != _moments.value) {
            persistMoments(account, updated)
        }
    }
    if (avatarChanged && activeAccount(account)) LocketXWidgetUpdater.updateAll(app, avatarNetwork = foreground)
    if (friends != previous && activeAccount(account)) prefetchRecentAvatars(friends)
}

internal suspend fun LocketXViewModel.refreshFriendsNow(account: String, refreshAvatars: Boolean = false) = friendsSyncLock.withLock {
    if (!activeAccount(account)) return@withLock
    if (friendsLive) {
        if (refreshAvatars) {
            val friends = _friends.value
            val resolved = apiClient.refreshFriendAvatars(friends.map { it.uid })
            publishFriends(account, friends.map { friend ->
                resolved[friend.uid]?.let { friend.copy(avatarUrl = it.second) } ?: friend
            })
        }
    } else {
        if (_friendsLoad.value == SocialLoad.Failed && _friends.value.isEmpty()) {
            _friendsLoad.value = SocialLoad.Loading
        }
        apiClient.fetchFriends(account, _friends.value).onSuccess {
            publishFriends(account, it)
            if (activeAccount(account)) _friendsLoad.value = SocialLoad.Ready
        }.onFailure {
            if (activeAccount(account)) _friendsLoad.value = SocialLoad.Failed
        }
    }
}

internal fun LocketXViewModel.startSocialListeners() {
    val account = sessionManager.currentUser.uid
    if (!foreground || !cacheHydrated || account.isBlank() || !activeAccount(account)) return
    startGroupListener(account)
    if (friendsListenJob?.isActive != true) friendsListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account)) {
            awaitRealtimeNetwork()
            try {
                if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
                apiClient.listenFriends(account).collect { delta ->
                    if (!activeAccount(account)) return@collect
                    friendsSyncLock.withLock {
                        if (!activeAccount(account)) return@withLock
                        val existing = _friends.value.associateBy { it.uid }
                        val updated = if (delta.ready) linkedMapOf<String, Friend>() else LinkedHashMap(existing)
                        delta.deletedIds.forEach { updated.remove(it) }
                        // This target contains relationship documents, not users/{uid} profiles.
                        val names = apiClient.refreshFriendAvatars(delta.upserts, force = !delta.ready)
                        delta.upserts.forEach { uid ->
                            updated[uid] = names[uid]?.let { name ->
                                existing[uid]?.copy(displayName = name.first, avatarUrl = name.second)
                                    ?: Friend(uid, uid, name.first, name.second)
                            } ?: existing[uid] ?: Friend(uid, uid, uid)
                        }
                        publishFriends(account, updated.values.toList())
                        if (delta.ready && activeAccount(account)) {
                            retry = 1_000L
                            friendsLive = true
                            _friendsLoad.value = SocialLoad.Ready
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
            catch (e: Exception) { if (com.locket.app.core.network.slowListenRetry(e)) retry = 120_000L
                android.util.Log.w("LocketXListen", "Friends disconnected: " + com.locket.app.core.network.listenDiagnostic(e)) }
            finally { friendsLive = false }
            if (foreground && activeAccount(account)) {
                if (hasRealtimeNetwork()) refreshFriendsNow(account)
                kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1)); retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
            }
        }
    }
    if (inboxListenJob?.isActive != true) inboxListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account)) {
            awaitRealtimeNetwork()
            try {
                if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
                apiClient.listenInbox(account).collect { delta ->
                    if (!activeAccount(account)) return@collect
                    val known = _incomingFriendRequests.value.associateBy { it.uid }
                    val updated = if (delta.ready) linkedMapOf<String, FriendRequest>() else LinkedHashMap(known)
                    delta.deletedIds.forEach { updated.remove(it) }
                    val missing = delta.upserts.filter { known[it]?.displayName.isNullOrBlank() || known[it]?.displayName == it }
                    val names = if (missing.isEmpty()) emptyMap() else apiClient.resolveUserNames(missing)
                    if (!activeAccount(account)) return@collect
                    delta.upserts.forEach { uid ->
                        updated[uid] = names[uid]?.let { FriendRequest(uid, displayName = it.first, avatarUrl = it.second) }
                            ?: known[uid] ?: FriendRequest(uid, displayName = uid)
                    }
                    publishInbox(account, updated.values.toList())
                    if (delta.ready) {
                        retry = 1_000L
                        android.util.Log.i("LocketXPush", "Friend request realtime snapshot ready")
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
            catch (e: Exception) { if (com.locket.app.core.network.slowListenRetry(e)) retry = 120_000L
                android.util.Log.w("LocketXListen", "Inbox disconnected: " + com.locket.app.core.network.listenDiagnostic(e)) }
            if (foreground && activeAccount(account)) {
                if (hasRealtimeNetwork()) refreshIncomingFriendRequests()
                kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1))
                retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
            }
        }
    }
    if (conversationsListenJob?.isActive != true) conversationsListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account)) {
            awaitRealtimeNetwork()
            try {
                if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
                apiClient.listenConversations(account).collect { delta ->
                    if (!activeAccount(account)) return@collect
                    conversationSyncLock.withLock {
                        if (!activeAccount(account)) return@withLock
                        val old = _conversations.value
                        val known = (old.map { it.friend } + _friends.value).associateBy { it.uid }
                        val updated = if (delta.ready) linkedMapOf<String, Conversation>() else LinkedHashMap(old.associateBy { it.id })
                        delta.deletedIds.forEach { updated.remove(it) }
                        delta.upserts.forEach { conv ->
                            updated[conv.id] = conv.copy(friend = mergeConversationFriend(conv.friend, known[conv.friend.uid]))
                        }
                        val missing = updated.values.map { it.friend }.filter { it.uid.isNotBlank() && (it.displayName.isBlank() || it.displayName == it.uid) }.map { it.uid }.distinct()
                        val names = if (missing.isEmpty()) emptyMap() else apiClient.resolveUserNames(missing)
                        val resolved = updated.values.map { conv ->
                            names[conv.friend.uid]?.let { name ->
                                conv.copy(friend = conv.friend.copy(displayName = name.first, avatarUrl = name.second.ifBlank { conv.friend.avatarUrl }))
                            } ?: conv
                        }.map { applyDirectReadWatermark(account, it) }
                            .sortedWith(compareByDescending<Conversation> { it.lastMessageAtMs }.thenBy { it.id })
                        if (resolved != old) {
                            cache.saveConversations(resolved)
                            if (activeAccount(account)) {
                                val visible = resolved.map { applyDirectReadWatermark(account, it) }
                                _conversations.value = visible
                                // Initial Listen snapshots and reconnects establish a baseline,
                                // not new notifications. Only a newer incoming unread update
                                // in an established live stream can alert.
                                if (foreground && conversationsLive) {
                                    val previous = old.associateBy { it.id }
                                    visible.forEach { conv ->
                                        val before = previous[conv.id]
                                        val timestamp = conv.lastMessageAtMs
                                        if (conv.id != _activeConversationId.value &&
                                            timestamp != null &&
                                            timestamp > (before?.lastMessageAtMs ?: 0L) &&
                                            conv.unreadCount > (before?.unreadCount ?: 0)) {
                                            LocketXApplication.instance.notifyNewMessage(conv)
                                        }
                                    }
                                }
                            }
                        }
                        if (delta.ready && activeAccount(account)) {
                            retry = 1_000L
                            conversationsLive = true
                            _conversationsLoad.value = SocialLoad.Ready
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
            catch (e: Exception) { if (com.locket.app.core.network.slowListenRetry(e)) retry = 120_000L
                android.util.Log.w("LocketXListen", "Conversations disconnected: " + com.locket.app.core.network.listenDiagnostic(e)) }
            finally { conversationsLive = false }
            if (foreground && activeAccount(account)) {
                if (hasRealtimeNetwork()) refreshConversations(force = true)
                kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1)); retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
            }
        }
    }
}

internal fun LocketXViewModel.removeFriend(targetUid: String, onError: (String) -> Unit = {}, onDone: () -> Unit) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        val result = apiClient.removeFriend(targetUid)
        if (!activeAccount(account)) return@launch
        if (result.getOrNull() != true) {
            onError(result.exceptionOrNull()?.message ?: "Lỗi xóa bạn")
            return@launch
        }
        // Preserve the last known identity for group and historical messages.
        apiClient.rememberGroupMemberNames(_friends.value.filter { it.uid == targetUid })
        val updated = _friends.value.filter { it.uid != targetUid }
        _friends.value = updated
        cache.saveFriends(updated)
        if (activeAccount(account)) onDone()
    }
}

internal fun LocketXViewModel.publishInbox(owner: String, requests: List<FriendRequest>) {
    if (!activeAccount(owner)) return
    com.locket.app.integration.push.FriendRequestPushJob.reconcile(LocketXApplication.instance, owner, requests)
    _incomingFriendRequests.value = requests
    sessionManager.writeAux(owner, "inbox", auxGson.toJson(requests))
}

internal suspend fun LocketXViewModel.observeOutgoingFriendRequests(account: String) {
    if (!activeAccount(account) || account.isBlank()) return
    val cached = readAuxList<FriendRequest>(account, "outbox", inboxType)
    _outgoingRequests.value = OutgoingRequests(account, cached, stale = cached.isNotEmpty())
    val ids = linkedSetOf<String>()
    suspend fun publish() {
        val requests = apiClient.resolveOutgoingFriendRequests(account, ids.toList())
        if (!activeAccount(account)) return
        if (_outgoingRequests.value.requests != requests) {
            sessionManager.writeAux(account, "outbox", auxGson.toJson(requests))
        }
        com.locket.app.integration.push.FriendRequestPushJob.rememberOutgoing(LocketXApplication.instance, account, requests.map { it.uid })
        _outgoingRequests.value = OutgoingRequests(account, requests, loading = false)
    }

    var retry = 1_000L
    while (activeAccount(account)) {
        if (!hasRealtimeNetwork()) {
            _outgoingRequests.value = _outgoingRequests.value.copy(loading = false, stale = true)
            awaitRealtimeNetwork()
            if (!activeAccount(account)) return
        }
        try {
            if (realtimeUnavailable) throw com.locket.app.core.network.ListenFailure("transport_disabled_after_linkage_error")
            apiClient.listenOutgoingFriendRequests(account).collect { delta ->
                if (!activeAccount(account)) return@collect
                if (delta.ready) ids.clear()
                ids.removeAll(delta.deletedIds)
                ids.addAll(delta.upserts)
                publish()
                if (delta.ready) retry = 1_000L
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: LinkageError) {
            listenerLinkageFailure(error)
            retry = 120_000L
        } catch (error: Exception) {
            if (com.locket.app.core.network.slowListenRetry(error)) retry = 120_000L
        }
        if (!activeAccount(account)) return
        _outgoingRequests.value = _outgoingRequests.value.copy(loading = false, stale = true)
        try {
            awaitRealtimeNetwork()
            val remote = apiClient.fetchOutgoingFriendRequestIds(account)
            ids.clear()
            ids.addAll(remote)
            publish()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Retain the last snapshot with the stale indicator while retrying.
        }
        kotlinx.coroutines.delay(retry)
        retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
    }
}

internal suspend fun LocketXViewModel.cancelOutgoingFriendRequest(
    account: String, uid: String, verifyRemote: Boolean = false
): Boolean {
    if (!activeAccount(account)) return false
    if (verifyRemote) {
        if (uid !in apiClient.fetchOutgoingFriendRequestIds(account) || !activeAccount(account)) return false
    } else if (_outgoingRequests.value.account != account || _outgoingRequests.value.stale ||
        _outgoingRequests.value.requests.none { it.uid == uid }) return false
    val result = apiClient.cancelOutgoingFriendRequest(account, uid)
    if (!activeAccount(account)) return false
    // If the callable acknowledgement is ambiguous, verify the authoritative
    // outbox once instead of retrying a mutation that may already have succeeded.
    val confirmedAbsent = if (result.getOrNull() != true) {
        try {
            val ids = apiClient.fetchOutgoingFriendRequestIds(account)
            activeAccount(account) && uid !in ids
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    } else false
    if (!activeAccount(account)) return false
    val cancelled = result.getOrNull() == true || confirmedAbsent
    if (!cancelled) result.getOrThrow()
    if (cancelled) {
        com.locket.app.integration.push.FriendRequestPushJob.forgetOutgoing(LocketXApplication.instance, account, uid)
        val current = _outgoingRequests.value
        if (current.account == account) {
            val remaining = current.requests.filterNot { it.uid == uid }
            _outgoingRequests.value = current.copy(requests = remaining)
            sessionManager.writeAux(account, "outbox", auxGson.toJson(remaining))
        }
    }
    return cancelled
}

internal suspend fun LocketXViewModel.sendTrackedFriendRequest(uid: String): Result<Boolean> {
    val account = sessionManager.currentUser.uid
    val result = apiClient.sendFriendRequest(uid, account)
    if (result.getOrNull() == true && activeAccount(account)) {
        com.locket.app.integration.push.FriendRequestPushJob.rememberOutgoing(LocketXApplication.instance, account, listOf(uid))
    }
    return result
}

internal fun LocketXViewModel.refreshFriendsScreen(force: Boolean = false) {
    val account = LocketXApplication.instance.avatarProfiles.account() ?: return
    if (!activeAccount(account.uid)) return
    val previous = friendsScreenRefresh
    if (previous != null && previous.first == account &&
        (friendsScreenRefreshJob?.isActive == true || (!force && now() - previous.second < 30_000L))) return
    friendsScreenRefreshJob?.cancel()
    friendsScreenRefresh = account to now()
    friendsScreenRefreshJob = scope.launch {
        refreshFriendsNow(account.uid, refreshAvatars = true)
    }
    refreshIncomingFriendRequests()
    refreshFriendRecommendations()
}

internal fun LocketXViewModel.refreshIncomingFriendRequests() {
    val account = sessionManager.currentUser.uid
    if (!activeAccount(account) || inboxRefreshJob?.isActive == true) return
    inboxRefreshJob = scope.launch {
        apiClient.fetchIncomingFriendRequests().onSuccess { publishInbox(account, it) }
    }
}

internal fun LocketXViewModel.refreshFriendRecommendations() {
    val account = sessionManager.currentUser.uid
    if (!activeAccount(account) || recommendationsJob?.isActive == true ||
        (recommendationsFetchedAt > 0 && now() - recommendationsFetchedAt < 300_000L)) return
    recommendationsJob = scope.launch {
        val dismissed = sessionManager.dismissedRecommendationUids
        apiClient.getFriendSuggestions(dismissed.toList()).onSuccess { recs ->
            if (!activeAccount(account)) return@onSuccess
            val friendUids = _friends.value.map { it.uid }.toSet()
            val filtered = recs.filter { it.uid != account && it.uid !in friendUids && it.uid !in sessionManager.dismissedRecommendationUids }
            _friendRecommendations.value = filtered
            sessionManager.writeAux(account, "recommendations", auxGson.toJson(filtered))
            recommendationsFetchedAt = now()
        }
    }
}

internal fun LocketXViewModel.dismissRecommendation(uid: String) {
    sessionManager.dismissedRecommendationUids = sessionManager.dismissedRecommendationUids + uid
    _friendRecommendations.value = _friendRecommendations.value.filter { it.uid != uid }
    sessionManager.writeAux(sessionManager.currentUser.uid, "recommendations", auxGson.toJson(_friendRecommendations.value))
}

/**
 * Chap nhan loi moi ket ban: goi acceptFriendRequest {user_uid}, xong
 * bo nguoi gui khoi inbox va tai lai danh sach ban be that (nguoi vua
 * chap nhan gio la ban).
 */
internal fun LocketXViewModel.acceptFriendRequest(
    userUid: String,
    onDone: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val res = apiClient.acceptFriendRequest(userUid)
        if (res.isSuccess) {
            com.locket.app.integration.push.FriendRequestPushJob.forgetOutgoing(LocketXApplication.instance, sessionManager.currentUser.uid, userUid)
            publishInbox(sessionManager.currentUser.uid, _incomingFriendRequests.value.filter { it.uid != userUid })
            apiClient.fetchFriends(sessionManager.currentUser.uid).onSuccess { liveFriends ->
                if (liveFriends.isNotEmpty()) {
                    _friends.value = liveFriends
                    cache.saveFriends(liveFriends)
                }
            }
            onDone()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi chấp nhận kết bạn")
        }
    }
}

/**
 * Tu choi loi moi ket ban: goi deleteFriendRequest
 * {user_uid, direction: "incoming"}, xong bo nguoi gui khoi inbox.
 */
internal fun LocketXViewModel.declineFriendRequest(
    userUid: String,
    onDone: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        val res = apiClient.declineFriendRequest(userUid)
        if (!activeAccount(account)) return@launch
        if (res.getOrNull() == true) {
            publishInbox(account, _incomingFriendRequests.value.filter { it.uid != userUid })
            onDone()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi từ chối kết bạn")
        }
    }
}

/**
 * Chan 1 nguoi: goi blockFriend {user_uid}, xong bo toan bo moment cua
 * ho khoi feed hien thi + Room cache va bo ho khoi danh sach ban be
 * (cache + hien thi). Khong dong vao cuoc tro chuyen cu: goc chi chan
 * tin moi (nguoi bi chan khong gui tin / xem LocketX duoc nua).
 */
internal fun LocketXViewModel.blockFriend(
    userUid: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        val res = apiClient.blockFriend(userUid)
        if (!activeAccount(account)) return@launch
        if (res.isSuccess) {
            hiddenFriendUids.add(userUid)
            removeMomentsFromCache(account, hiddenOwner = userUid) { it.userUid == userUid }
            val updatedFriends = _friends.value.filter { it.uid != userUid }
            _friends.value = updatedFriends
            cache.saveFriends(updatedFriends)
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi chặn người dùng")
        }
    }
}

/**
 * Bo chan 1 nguoi: goi unblockUser {user_uid}, xong bo ho khoi danh
 * sach chan hien thi. Danh sach ban be/moment se ve lai o lan dong bo
 * sau (syncAllData) neu server tra lai.
 */
internal fun LocketXViewModel.unblockUser(
    userUid: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    scope.launch {
        val res = apiClient.unblockUser(userUid)
        if (!activeAccount(account) || sessionManager.avatarGeneration != generation) return@launch
        if (res.isSuccess) {
            _blockedUsers.value = _blockedUsers.value.filter { it.uid != userUid }
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi bỏ chặn người dùng")
        }
    }
}

// ---- Ho so: doi ten / username / anh dai dien / link moi (batch 5) ----

/**
 * An moment cua 1 ban khoi feed: goi toggleFriendHidden {user_uid}
 * (server tu doi trang thai), xong bo moment cua ho khoi feed hien
 * thi + Room cache. KHONG xoa ho khoi danh sach ban be — goc noi ro
 * 2 ben van o trong danh sach ban be cua nhau khi an.
 */
internal fun LocketXViewModel.hideFriend(
    userUid: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        val res = apiClient.toggleFriendHidden(userUid)
        if (!activeAccount(account)) return@launch
        if (res.isSuccess) {
            hiddenFriendUids.add(userUid)
            removeMomentsFromCache(account, hiddenOwner = userUid) { it.userUid == userUid }
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi ẩn bạn bè")
        }
    }
}

/** Tai lai danh sach that cac tai khoan bi chan (goi khi mo man Profile). Loi thi giu danh sach cu. */
internal fun LocketXViewModel.refreshBlockedUsers() {
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    scope.launch {
        apiClient.fetchBlockedUsers().onSuccess { blocked ->
            if (activeAccount(owner) && sessionManager.avatarGeneration == generation) {
                _blockedUsers.value = blocked
            }
        }
    }
}
