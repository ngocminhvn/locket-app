package com.locket.app.feature.chat

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.app.session.awaitRealtimeNetwork
import com.locket.app.app.session.now
import com.locket.app.app.session.sendsReadReceipts
import com.locket.app.app.session.startChatListener
import com.locket.app.core.database.LocketXCache
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.cachedGroupMemberNames
import com.locket.app.core.network.ensureFreshToken
import com.locket.app.core.network.fetchChatMessages
import com.locket.app.core.network.fetchConversations
import com.locket.app.core.network.groupCall
import com.locket.app.core.network.groupEvents
import com.locket.app.core.network.markConversationAsRead
import com.locket.app.core.network.rememberGroupMemberNames
import com.locket.app.core.network.reportMessage
import com.locket.app.core.network.resolveUserNames
import com.locket.app.core.network.seedUserNames
import com.locket.app.core.network.sendChatMessageReaction
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.integration.push.ActivePushChat
import androidx.compose.foundation.layout.size
import com.locket.app.app.LocketXViewModel.SocialLoad
import com.locket.app.app.LocketXViewModel.PendingChat
import com.locket.app.app.LocketXViewModel.HistoryPagingProblem
import com.locket.app.app.LocketXViewModel.GroupSendEntry
import com.locket.app.app.LocketXViewModel.GroupSendRecovery
import com.locket.app.core.network.removeChatMessageReaction
import com.locket.app.core.network.deleteChatMessage
import com.locket.app.app.LocketXViewModel.GroupChatRam
import com.locket.app.core.network.sendChatMessage as apiSendChatMessage

internal fun LocketXViewModel.cachedGroupChat(owner: String, id: String?): GroupChatRam? {
    if (id == null || !activeAccount(owner) ||
        _groupRows.value.orEmpty().none { it.get("id")?.takeIf { value -> value.isJsonPrimitive }?.asString == id }) return null
    return groupChatRam[id]
}

internal fun LocketXViewModel.rememberGroupChat(owner: String, id: String, records: List<JsonObject>, cursor: Long?) {
    if (!activeAccount(owner) || _groupRows.value.orEmpty().none { it.get("id")?.takeIf { value -> value.isJsonPrimitive }?.asString == id }) return
    // Don't retain a partially truncated history with the wrong pagination cursor.
    groupChatRam.remove(id)
    if (records.size > 100) return
    if (records.isNotEmpty()) groupChatRam[id] = GroupChatRam(records, cursor)
    while (groupChatRam.size > 3) groupChatRam.remove(groupChatRam.keys.first())
}

internal fun LocketXViewModel.forgetGroupChat(owner: String, id: String) {
    if (activeAccount(owner)) groupChatRam.remove(id)
}

internal fun LocketXViewModel.groupUnreadIds(owner: String, rows: List<JsonObject>): Set<String> {
    if (owner.isBlank()) return emptySet()
    return rows.mapNotNullTo(mutableSetOf()) { row ->
        val id = row.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNullTo null
        val lastReadAt = sessionManager.readAux(owner, "group-read-through:$id")?.toLongOrNull() ?: 0L
        id.takeIf { isGroupUnread(row, owner, lastReadAt) }
    }
}

internal fun LocketXViewModel.recordGroupRead(owner: String, id: String, shownThrough: Long) {
    if (!foreground || !activeAccount(owner) || shownThrough <= 0) return
    val key = "group-read-through:$id"
    val lastReadAt = sessionManager.readAux(owner, key)?.toLongOrNull() ?: 0L
    if (shownThrough <= lastReadAt) return
    sessionManager.writeAux(owner, key, shownThrough.toString())
    _unreadGroupIds.value = groupUnreadIds(owner, _groupRows.value.orEmpty())
}

// Only called by a composed group surface, never by a worker or polling loop.
// Cached profiles remain usable even when their owner is no longer a friend.
internal suspend fun LocketXViewModel.resolveGroupMemberProfiles(account: String, uids: Set<String>) = groupProfileLock.withLock {
    if (!activeAccount(account) || account.isBlank()) return@withLock
    val ids = uids.filter { it.isNotBlank() && it != account }
    if (ids.isEmpty()) return@withLock
    val known = _friends.value.filter { it.uid in uids }
    apiClient.rememberGroupMemberNames(known)
    val cached = apiClient.cachedGroupMemberNames(ids)
    fun publish(rows: Map<String, Pair<String, String>>) {
        if (!activeAccount(account)) return
        val profiles = rows.filter { (uid, pair) -> pair.first.isNotBlank() && pair.first != uid }
            .mapValues { (uid, pair) -> Friend(uid, "", pair.first, pair.second) }
        if (profiles.isNotEmpty()) _groupMemberProfiles.value = _groupMemberProfiles.value + profiles
    }
    publish(cached)
    val timestamp = now()
    val missing = ids.filter { uid ->
        uid !in cached && uid !in _groupMemberProfiles.value &&
            (groupProfileAttempts[uid]?.let { timestamp - it >= 60_000L } ?: true)
    }
    if (missing.isEmpty()) return@withLock
    missing.forEach { groupProfileAttempts[it] = timestamp }
    val resolved = apiClient.resolveUserNames(missing)
    if (activeAccount(account)) publish(resolved)
}

internal suspend fun LocketXViewModel.refreshGroupRows(account: String): Result<List<JsonObject>> = groupSyncLock.withLock {
    if (account.isBlank() || !activeAccount(account)) {
        return@withLock Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
    }
    if (_groupsLoad.value == SocialLoad.Failed && _groupRows.value.isNullOrEmpty()) {
        _groupsLoad.value = SocialLoad.Loading
    }
    val args = JsonObject().apply {
        add("current_group_ids", JsonArray())
        addProperty("last_fetched_at", 0)
    }
    val result = apiClient.groupCall("getGroupsState", args, account).mapCatching { data ->
        val rows = data.get("groups")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: error("Phản hồi nhóm không hợp lệ")
        rows.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
            .filter { row ->
                row.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.isNotBlank() == true &&
                    row.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.any { u -> u.isJsonObject && u.asJsonObject.get("user_id")?.takeIf { p -> p.isJsonPrimitive }?.asString == account } == true
            }.distinctBy { it.get("id").asString }
    }
    if (!activeAccount(account)) {
        return@withLock Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
    }
    result.onSuccess { rows ->
        groupChatRam.keys.retainAll(rows.mapNotNull { it.get("id")?.asString }.toSet())
        if (_groupRows.value != rows) {
            _groupRows.value = rows
            _unreadGroupIds.value = groupUnreadIds(account, rows)
            sessionManager.writeAux(account, "groups", auxGson.toJson(rows))
        }
        _groupsLoad.value = SocialLoad.Ready
    }.onFailure {
        _groupsLoad.value = SocialLoad.Failed
        // The individual recipient picker remains usable on a group outage.
        if (_groupRows.value == null) _groupRows.value = emptyList()
    }
}

internal suspend fun LocketXViewModel.retireGroupSends(recovery: GroupSendRecovery): Result<Unit> = groupSendLock.withLock {
    try {
        check(activeAccount(recovery.owner) && sessionManager.avatarGeneration == recovery.generation) {
            "Phiên đăng nhập đã thay đổi"
        }
        check(sessionManager.readAux(recovery.owner, groupSendJournalKey) == recovery.snapshot) {
            "Nhật ký đã thay đổi. Hãy kiểm tra tin nhắn và thử lại."
        }
        val remaining = if (recovery.allEntries) emptyList() else
            groupSendEntries(recovery.owner).filterNot { it.groupId == recovery.groupId && it.token in recovery.tokens }
        check(saveGroupSendEntries(recovery.owner, recovery.generation, remaining)) {
            "Không lưu được nhật ký gửi nhóm"
        }
        Result.success(Unit)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }
}

internal fun LocketXViewModel.groupSendEntries(owner: String): List<GroupSendEntry> {
    val rows = org.json.JSONArray(sessionManager.readAux(owner, groupSendJournalKey) ?: "[]")
    check(rows.length() <= 128) { "Nhật ký gửi nhóm không hợp lệ" }
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        GroupSendEntry(row.getString("token"), row.getString("group"), row.getLong("membership"), row.getString("digest"))
    }
}

internal suspend fun LocketXViewModel.saveGroupSendEntries(owner: String, generation: Long, rows: List<GroupSendEntry>): Boolean =
    withContext(Dispatchers.IO) {
        val json = org.json.JSONArray()
        rows.forEach { row ->
            json.put(org.json.JSONObject().put("token", row.token).put("group", row.groupId)
                .put("membership", row.membership).put("digest", row.digest))
        }
        sessionManager.writeAuxDurably(owner, generation, groupSendJournalKey, json.toString())
    }

internal fun LocketXViewModel.groupWireString(row: JsonObject, key: String): String? =
    row.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }

internal fun LocketXViewModel.currentGroupMembership(owner: String, groupId: String, rows: List<JsonObject>): Long? {
    val group = rows.firstOrNull { groupWireString(it, "id") == groupId } ?: return null
    if (group.get("removed_at")?.let { !it.isJsonNull } == true) return null
    val member = group.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
        ?.firstOrNull { it.isJsonObject && groupWireString(it.asJsonObject, "user_id") == owner }
        ?.asJsonObject ?: return null
    return member.get("joined_at")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asString?.toLongOrNull()?.takeIf { it > 0 }
}

internal suspend fun LocketXViewModel.sendGroupText(owner: String, groupId: String, content: String, reply: Moment? = null): Result<JsonObject> =
    groupSendLock.withLock {
        val generation = sessionManager.avatarGeneration
        fun active() = activeAccount(owner) && sessionManager.avatarGeneration == generation
        try {
            check(active() && owner.isNotBlank() && groupId.isNotBlank() && content.isNotBlank()) { "Thao tác nhóm không hợp lệ" }
            // Require a fresh membership before creating a command. Raw Long
            // is compared as received; no guess about its timestamp unit.
            val groups = refreshGroupRows(owner).getOrThrow()
            check(active()) { "Phiên đăng nhập đã thay đổi" }
            val membership = currentGroupMembership(owner, groupId, groups)
                ?: error("Chưa xác minh được tư cách thành viên nhóm")
            if (reply != null) {
                check(reply.groupMetadataKnown && reply.groupId == groupId && !reply.groupConversationOnly &&
                    !reply.isLocal && reply.userUid != owner && reply.id.isNotBlank() && content.length <= 5000 &&
                    normalizeGroupTimestampMs(membership) <= reply.timestampMs) { "Không thể trả lời khoảnh khắc nhóm này" }
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest((if (reply == null) content else "moment:${reply.id.length}:${reply.id}:$content").toByteArray(Charsets.UTF_8))
                .let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
            // A verified new membership invalidates old commands for this group.
            val snapshot = sessionManager.readAux(owner, groupSendJournalKey)
            val rows = try {
                groupSendEntries(owner).filterNot { it.groupId == groupId && it.membership != membership }
            } catch (e: Exception) {
                throw GroupSendRecovery(owner, groupId, generation, snapshot, emptySet(), allEntries = true)
            }
            val conflicts = rows.filter { it.groupId == groupId && it.membership == membership && it.digest == digest }
            if (conflicts.isNotEmpty()) {
                throw GroupSendRecovery(owner, groupId, generation, snapshot,
                    conflicts.mapTo(HashSet()) { it.token }, allEntries = false)
            }
            if (rows.size >= 128) {
                throw GroupSendRecovery(owner, groupId, generation, snapshot, emptySet(), allEntries = true)
            }
            val token = java.util.UUID.randomUUID().toString()
            check(saveGroupSendEntries(owner, generation, rows + GroupSendEntry(token, groupId, membership, digest))) {
                "Không lưu được nhật ký gửi nhóm"
            }
            check(active()) { "Phiên đăng nhập đã thay đổi" }
            val ack = withTimeoutOrNull(30_000L) {
                apiClient.groupCall("groupChatOp", JsonObject().apply {
                addProperty("type", "sendMessage")
                addProperty("group_id", groupId)
                addProperty("client_token", token)
                addProperty("message", content)
                add("intensity", com.google.gson.JsonNull.INSTANCE)
                if (reply == null) add("moment_id", com.google.gson.JsonNull.INSTANCE)
                else addProperty("moment_id", reply.id)
                }, owner).getOrThrow()
            } ?: error("Chưa xác nhận được tin nhắn. Hãy tải lại nhóm trước khi gửi tiếp.")
            check(active()) { "Phiên đăng nhập đã thay đổi" }
            check(groupWireString(ack, "id") != null) { "Máy chủ chưa xác nhận ID tin nhắn; hãy tải lại nhóm" }
            // If cleanup fails, retain the unresolved token; a later server
            // echo can reconcile it. Never turn a confirmed send into retry.
            saveGroupSendEntries(owner, generation, rows)
            Result.success(ack)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

internal suspend fun LocketXViewModel.reconcileGroupSends(owner: String, groupId: String, messages: List<JsonObject>) {
    groupSendLock.withLock {
        val generation = sessionManager.avatarGeneration
        if (!activeAccount(owner)) return@withLock
        val tokens = messages.mapNotNullTo(HashSet()) {
            if (groupWireString(it, "user_id") == owner && groupWireString(it, "id") != null)
                groupWireString(it, "client_token") else null
        }
        if (tokens.isEmpty()) return@withLock
        try {
            val entries = groupSendEntries(owner)
            val remaining = entries.filterNot { it.groupId == groupId && it.token in tokens }
            if (remaining.size != entries.size) saveGroupSendEntries(owner, generation, remaining)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep the journal; never replay or erase an ambiguous send. */ }
    }
}

internal fun LocketXViewModel.requestGroupRefresh() {
    val account = sessionManager.currentUser.uid
    if (foreground && activeAccount(account) && account.isNotBlank()) {
        scope.launch { refreshGroupRows(account) }
    }
}

internal fun LocketXViewModel.startGroupListener(account: String) {
    if (groupListenJob?.isActive == true) return
    groupListenJob = scope.launch {
        var retry = 1_000L
        while (foreground && activeAccount(account)) {
            awaitRealtimeNetwork()
            try {
                refreshGroupRows(account)
                apiClient.groupEvents(account).collect {
                    if (!foreground || !activeAccount(account)) return@collect
                    refreshGroupRows(account).onSuccess {
                        if (activeAccount(account)) _groupEventVersion.value++
                    }
                    retry = 1_000L
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                android.util.Log.w("LocketXGroups", "Group listener disconnected: " + e.javaClass.simpleName)
            }
            if (foreground && activeAccount(account)) {
                kotlinx.coroutines.delay(retry)
                retry = (retry * 2).coerceAtMost(30_000L)
            }
        }
    }
}

internal fun LocketXViewModel.tryBeginMomentReply(key: Pair<String, String>): Boolean {
    while (true) {
        val current = _sendingMomentReplies.value
        if (key in current) return false
        if (_sendingMomentReplies.compareAndSet(current, current + key)) return true
    }
}

internal fun LocketXViewModel.reconcilePending(friendUid: String, messages: List<ChatMessage>) {
    if (_pendingChat.value.isEmpty()) return
    _pendingChat.update { rows -> reconcilePendingChat(rows, friendUid, messages) }
}

internal fun LocketXViewModel.publishChatPagination(conversationId: String) {
    _chatHasMoreOlder.value = chatHasOlderCache ||
        !chatPagination.containsKey(conversationId) || chatNextPageToken != null
}

internal suspend fun LocketXViewModel.applyChatDelta(account: String, conversationId: String, messages: List<ChatMessage>, deleted: Set<String> = emptySet()) {
    val excluded = chatTombstones.getOrPut(conversationId) { mutableSetOf() }
    excluded.addAll(deleted)
    val accepted = if (excluded.isEmpty()) messages else messages.filter { it.id !in excluded }
    withContext(kotlinx.coroutines.NonCancellable) {
        cache.applyChatChanges(account, conversationId, accepted, deleted)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun LocketXViewModel.observeOpenChat(account: String, conversationId: String) =
    chatStart.flatMapLatest { cache.observeChatMessages(conversationId, it) }
        .onEach { if (activeAccount(account) && _activeConversationId.value == conversationId) {
            _chatMessages.value = it
            rememberChatRam(conversationId, it)
            recordDirectRead(account, conversationId, it)
            activeFriendUid?.let { friend -> reconcilePending(friend, it) }
            if (it.isNotEmpty()) _isChatLoading.value = false
        } }

internal fun LocketXViewModel.selectFriend(friend: Friend?) {
    if (_selectedFriend.value?.uid != friend?.uid) {
        // A sparse result for the previous filter must not block the new one.
        if (_historyProblem.value is HistoryPagingProblem.Stalled) _historyProblem.value = null
    }
    _selectedFriend.value = friend
}

internal fun LocketXViewModel.setReplyToFriend(friend: Friend?) {
    _replyToFriend.value = friend
}

/**
 * Mo 1 cuoc tro chuyen theo uid ban be: tim id that tu danh sach
 * conversations (Room), hien cache Room ngay, fetch tin that tu
 * Firestore, luu Room, danh dau da doc.
 * Chua co cuoc tro chuyen that (mo tu danh sach ban be) -> khong co id,
 * hien trang trong that; gui tin se tao cuoc tro chuyen tren server.
 */
// An outgoing detail may be disposed after a push opened another peer.
internal fun LocketXViewModel.closeChatIfActive(friendUid: String) {
    if (activeFriendUid == friendUid) closeChat()
}

internal fun LocketXViewModel.finishChatOpenMotion(friendUid: String) {
    if (activeFriendUid == friendUid) chatOpenMotionGate?.complete(Unit)
}

internal fun LocketXViewModel.closeChat() {
    chatOpenMotionGate?.cancel(); chatOpenMotionGate = null
    com.locket.app.integration.push.ActivePushChat.clear()
    chatOpenJob?.cancel()
    chatListenJob?.cancel(); chatListenJob = null
    _chatRealtime.value = false
    chatPollJob?.cancel()
    chatMessagesJob?.cancel()
    chatOlderJob?.cancel()
    chatAttachmentsJob?.cancel()
    _cachedChatAttachments.value = emptyMap()
    activeFriendUid = null
    _activeConversationId.value = null
    _chatMessages.value = emptyList()
    chatHasOlderCache = false
    _isChatLoading.value = false
    _isLoadingOlderChat.value = false
}

internal fun LocketXViewModel.openChat(friendUid: String, deferNetworkUntilSettled: Boolean = false) {
    // Entry points may start the open before the chat screen composes
    // (list tap, push route); the screen's own call must not restart it.
    if (activeFriendUid == friendUid &&
        (chatOpenJob?.isActive == true || _activeConversationId.value != null)) return
    closeChat()
    activeFriendUid = friendUid
    val motionGate = if (deferNetworkUntilSettled) kotlinx.coroutines.CompletableDeferred<Unit>() else null
    chatOpenMotionGate = motionGate
    val account = sessionManager.currentUser.uid
    // Publish the in-memory copy synchronously so the first frame already
    // shows messages; Room and network reconcile behind it.
    val knownId = _conversations.value.firstOrNull { it.friend.uid == friendUid }?.id
    val ram = knownId?.let { chatRamCache[it] }
    if (knownId != null && !ram.isNullOrEmpty()) {
        _activeConversationId.value = knownId
        _chatMessages.value = ram
        _isChatLoading.value = false
    } else {
        _isChatLoading.value = true
    }
    chatOpenJob = scope.launch {
        try {
            cacheReady.await()
            cacheClearJob?.join()
            if (!activeAccount(account) || activeFriendUid != friendUid) return@launch
            var convId = _conversations.value.firstOrNull { it.friend.uid == friendUid }?.id
            if (convId == null) {
                val local = cache.observeConversations().first()
                convId = local.firstOrNull { it.friend.uid == friendUid }?.id
            }
            if (convId == null) {
                motionGate?.await()
                if (!activeAccount(account) || activeFriendUid != friendUid) return@launch
                refreshConversations(force = true)
                convId = _conversations.value.firstOrNull { it.friend.uid == friendUid }?.id
            }
            val id = convId ?: return@launch
            if (!activeAccount(account) || activeFriendUid != friendUid) return@launch
            _activeConversationId.value = id
            val window = cache.chatWindow(id)
            if (!activeAccount(account) || activeFriendUid != friendUid) return@launch
            val initialized = chatPagination.containsKey(id)
            chatNextPageToken = chatPagination[id]
            chatHasOlderCache = window?.hasOlder == true
            publishChatPagination(id)
            chatStart.value = window?.first ?: LocketXCache.ChatCursor(Long.MIN_VALUE, "")
            val first = kotlinx.coroutines.CompletableDeferred<List<ChatMessage>>()
            chatMessagesJob = scope.launch {
                try {
                    observeOpenChat(account, id).collect { first.complete(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("LocketXChat", "Cache observation failed: " + e.javaClass.simpleName)
                } finally { first.cancel() }
            }
            chatAttachmentsJob = scope.launch {
                _chatMessages.collectLatest { messages ->
                    if (!activeAccount(account) || _activeConversationId.value != id) return@collectLatest
                    val ids = messages.mapNotNullTo(HashSet()) { it.replyMomentUid }
                    val already = _cachedChatAttachments.value.filterKeys { it in ids }
                    val missing = ids.filterNot { it in already || _momentIndex.value[it] != null }
                    val fetched = try { cache.momentsByIds(missing) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyMap() }
                    if (activeAccount(account) && _activeConversationId.value == id) {
                        _cachedChatAttachments.value = (already + fetched).filterValues {
                            it.id !in deletedMomentIds && it.userUid !in hiddenFriendUids
                        }
                    }
                }
            }
            val saved = first.await()
            motionGate?.await()
            if (!activeAccount(account) || activeFriendUid != friendUid) return@launch
            val recentlyRefreshed = chatRefreshedAt[id]?.let { now() - it < 15_000L } == true
            val unread = _conversations.value.any { it.id == id && it.unreadCount > 0 }
            if (activeAccount(account) && activeFriendUid == friendUid) startChatListener(id)
            if (!initialized || !recentlyRefreshed || unread || saved.isEmpty()) {
                fetchChatMessagesAndMarkRead(id, resetPagination = !initialized, incremental = initialized)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("LocketXChat", "Unable to open conversation: " + e.javaClass.simpleName)
        } finally {
            if (activeFriendUid == friendUid) _isChatLoading.value = false
        }
    }
}

internal fun LocketXViewModel.refreshChat(conversationId: String? = _activeConversationId.value) {
    val convId = conversationId ?: return
    if (_chatRealtime.value || chatPollJob?.isActive == true || chatOpenJob?.isActive == true || convId != _activeConversationId.value) return
    chatPollJob = scope.launch { fetchChatMessagesAndMarkRead(convId, incremental = true) }
}

internal suspend fun LocketXViewModel.fetchChatMessagesAndMarkRead(convId: String, resetPagination: Boolean = false, incremental: Boolean = false) {
    val account = sessionManager.currentUser.uid
    chatSyncLock.withLock {
        if (!activeAccount(account) || _activeConversationId.value != convId) return@withLock
        if (!apiClient.ensureFreshToken()) return@withLock
        val old = _chatMessages.value
        // Small overlapping window for polling; if it does not overlap
        // the cached newest message, fall back to the original page size.
        val recent = incremental && old.isNotEmpty()
        var page = apiClient.fetchChatMessages(convId, pageSize = if (recent) 24 else 100).getOrNull() ?: return@withLock
        val needsFullRefresh = recent && page.messages.none { it.id == old.last().id }
        if (needsFullRefresh) {
            page = apiClient.fetchChatMessages(convId).getOrNull() ?: return@withLock
        }
        if (!activeAccount(account) || _activeConversationId.value != convId) return@withLock
        applyChatDelta(account, convId, page.messages)
        if (!activeAccount(account) || _activeConversationId.value != convId) return@withLock
        if (resetPagination) {
            chatNextPageToken = page.nextPageToken
            chatPagination[convId] = page.nextPageToken
            publishChatPagination(convId)
        }
        chatRefreshedAt[convId] = now()
        val accepted = page.messages.filterNot { it.id in chatTombstones[convId].orEmpty() }
        recordDirectRead(account, convId, accepted)
        sendDirectReadReceipt(account, convId, accepted)
    }
}

internal fun LocketXViewModel.recordDirectRead(owner: String, id: String, messages: List<ChatMessage>) {
    if (!foreground || !activeAccount(owner) || _activeConversationId.value != id) return
    val newest = messages.maxOfOrNull { it.createdAtMs }?.takeIf { it > 0 } ?: return
    val key = "direct-read-through:$id"
    if (newest > (sessionManager.readAux(owner, key)?.toLongOrNull() ?: 0L)) {
        sessionManager.writeAux(owner, key, newest.toString())
    }
    _conversations.update { current ->
        current.map { if (it.id == id) applyDirectReadWatermark(owner, it) else it }
    }
}

internal fun LocketXViewModel.applyDirectReadWatermark(owner: String, conversation: Conversation): Conversation {
    if (conversation.unreadCount <= 0) return conversation
    val readThrough = sessionManager.readAux(owner, "direct-read-through:${conversation.id}")?.toLongOrNull()
        ?: return conversation
    val latest = conversation.lastMessageAtMs
    return if (latest == null || latest <= readThrough) conversation.copy(unreadCount = 0) else conversation
}

// Called under chatSyncLock by REST and the existing listener.
internal suspend fun LocketXViewModel.sendDirectReadReceipt(owner: String, id: String, messages: List<ChatMessage>) {
    if (!foreground || !activeAccount(owner) || _activeConversationId.value != id ||
        !sendsReadReceipts(owner)) return
    val newest = messages.maxOfOrNull { it.createdAtMs } ?: return
    if (newest <= (chatReceiptsSentThrough[id] ?: 0L)) return
    val generation = sessionManager.avatarGeneration
    if (apiClient.markConversationAsRead(id, owner).getOrNull() == true &&
        activeAccount(owner) && sessionManager.avatarGeneration == generation) {
        chatReceiptsSentThrough[id] = newest
    }
}

internal fun LocketXViewModel.sendChatMessage(
    receiverUid: String,
    message: String,
    momentUid: String? = null,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    if (!activeAccount(account)) {
        onError("Phiên đăng nhập không hợp lệ")
        return
    }
    val replyKey = momentUid?.takeIf { it.isNotBlank() }?.let { account to it }
    if (replyKey != null && !tryBeginMomentReply(replyKey)) return
    val token = java.util.UUID.randomUUID().toString()
    val pending = PendingChat(token, receiverUid, message, System.currentTimeMillis())
    if (activeFriendUid == receiverUid && momentUid == null && activeAccount(account)) _pendingChat.update { it + pending }
    submitChat(account, pending, momentUid, replyKey, onSuccess, onError)
}

// Reuse the original client token on retry and claim the failed row atomically.
internal fun LocketXViewModel.retryChatMessage(token: String) {
    val account = sessionManager.currentUser.uid
    if (!activeAccount(account)) return
    while (true) {
        val rows = _pendingChat.value
        val failed = rows.firstOrNull { it.token == token && it.failed && it.receiver == activeFriendUid } ?: return
        val retry = failed.copy(failed = false, acknowledged = false)
        if (_pendingChat.compareAndSet(rows, rows.map { if (it.token == token) retry else it })) {
            val conversationId = _activeConversationId.value
            scope.launch(chatSends) {
                val ready = conversationId != null && verifyChatRetry(account, conversationId, retry)
                if (activeAccount(account) && !ready) {
                    _pendingChat.update { pending -> pending.map {
                        if (it.token == retry.token) it.copy(failed = true) else it
                    } }
                    com.locket.app.designsystem.components.reportFailure("Chưa xác minh được lịch sử tin nhắn trước khi gửi lại.",
                        "Gửi lại tin nhắn thất bại", onRetry = { if (activeAccount(account)) retryChatMessage(token) })
                }
                if (ready && activeAccount(account) && _pendingChat.value.any { it.token == retry.token }) {
                    submitChat(account, retry, null, null, {}, {})
                }
            }
            return
        }
    }
}

internal suspend fun LocketXViewModel.verifyChatRetry(account: String, conversationId: String, pending: PendingChat): Boolean = chatSyncLock.withLock {
    if (!activeAccount(account) || _activeConversationId.value != conversationId) return@withLock false
    if (!apiClient.ensureFreshToken() || !activeAccount(account)) return@withLock false
    val page = apiClient.fetchChatMessages(conversationId).getOrNull() ?: return@withLock false
    if (!activeAccount(account) || _activeConversationId.value != conversationId) return@withLock false
    applyChatDelta(account, conversationId, page.messages)
    reconcilePending(pending.receiver, page.messages)
    activeAccount(account) && _activeConversationId.value == conversationId
}

internal fun LocketXViewModel.submitChat(
    account: String,
    pending: PendingChat,
    momentUid: String?,
    replyKey: Pair<String, String>?,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
) {
    val token = pending.token
    val receiverUid = pending.receiver
    scope.launch(chatSends) {
        try {
            val res = apiClient.apiSendChatMessage(receiverUid, pending.text, momentUid, token, account)
            if (!activeAccount(account)) return@launch
            if (res.isSuccess) {
                _pendingChat.update { rows -> rows.map { if (it.token == token) it.copy(acknowledged = true, failed = false) else it } }
                onSuccess()
                val current = _activeConversationId.value
                if (activeFriendUid == receiverUid && current != null) {
                    if (!_chatRealtime.value) launch { fetchChatMessagesAndMarkRead(current, incremental = true) }
                    else launch {
                        kotlinx.coroutines.delay(3_000L)
                        if (activeAccount(account) && _activeConversationId.value == current && _pendingChat.value.any { it.token == token }) {
                            fetchChatMessagesAndMarkRead(current, incremental = true)
                        }
                    }
                    if (!conversationsLive) launch { refreshConversations(force = false) }
                } else if (activeFriendUid == receiverUid) {
                    openChat(receiverUid)
                } else refreshConversations()
            } else {
                _pendingChat.update { rows -> rows.map { if (it.token == token) it.copy(failed = true, acknowledged = false) else it } }
                val detail = res.exceptionOrNull()?.message ?: "Lỗi gửi tin nhắn"
                if (momentUid == null && _pendingChat.value.any { it.token == token && it.failed }) {
                    com.locket.app.designsystem.components.reportFailure(detail, "Gửi tin nhắn thất bại",
                        onRetry = { if (activeAccount(account)) retryChatMessage(token) })
                }
                onError(detail)
            }
        } finally {
            if (replyKey != null) _sendingMomentReplies.update { it - replyKey }
        }
    }
}

/**
 * Tai them 1 trang tin cu hon (100 tin) cho cuoc tro chuyen dang mo:
 * goi fetchChatMessages voi nextPageToken da luu, gop vao dau danh
 * sach (dedupe theo id that, giu sort cu -> moi). Luu Room thi danh
 * sach hien thi tu cap nhat qua Flow. onLoaded tra so tin moi that su
 * duoc them — man hinh dung de giu vi tri cuon (tin cu chen len dau
 * se day tin dang xem xuong). Het tin cu khi server het tra token.
 */
internal fun LocketXViewModel.loadOlderChatMessages(conversationId: String, onLoaded: suspend (Int) -> Unit = {}) {
    if (!_isLoggedIn.value || _isLoadingOlderChat.value || !_chatHasMoreOlder.value ||
        conversationId != _activeConversationId.value) return
    val account = sessionManager.currentUser.uid
    val anchor = _chatMessages.value.firstOrNull()?.let { LocketXCache.ChatCursor(it.createdAtMs, it.id) } ?: return
    _isLoadingOlderChat.value = true
    chatOlderJob = scope.launch {
        try {
            var window = cache.chatWindow(conversationId, anchor)
            val seen = mutableSetOf<String>()
            if (window == null && activeAccount(account) && conversationId == _activeConversationId.value) {
                chatHasOlderCache = false
            }
            while (window == null) {
                val token = chatNextPageToken ?: return@launch
                check(seen.add(token)) { "Máy chủ trả lại cùng con trỏ tin nhắn" }
                val page = apiClient.fetchChatMessages(conversationId, token).getOrThrow()
                chatSyncLock.withLock {
                    if (!activeAccount(account) || conversationId != _activeConversationId.value) return@launch
                    val excluded = chatTombstones[conversationId].orEmpty()
                    cache.insertOlderChatMessages(account, page.messages.filter { it.id !in excluded })
                    if (!activeAccount(account) || conversationId != _activeConversationId.value) return@launch
                    chatNextPageToken = page.nextPageToken
                    chatPagination[conversationId] = page.nextPageToken
                }
                window = cache.chatWindow(conversationId, anchor)
            }
            if (!activeAccount(account) || conversationId != _activeConversationId.value) return@launch
            chatStart.value = window.first
            chatHasOlderCache = window.hasOlder
            val before = _chatMessages.value.size
            val first = window.first.id
            val expanded = withTimeoutOrNull(2000) { _chatMessages.first { rows -> rows.any { it.id == first } } }
            onLoaded(((expanded?.size ?: before) - before).coerceAtLeast(0))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the last committed cursor when a request fails.
        } finally {
            if (activeAccount(account) && conversationId == _activeConversationId.value) {
                publishChatPagination(conversationId)
                _isLoadingOlderChat.value = false
            }
        }
    }
}

/**
 * Reaction len 1 tin nhan chat that (message id that, khong id gia).
 * Toggle nhu goc (decompiled.js ~1733500): tim reaction cua chinh
 * minh tren tin (reactions[].sender == myUid) — bam dung emoji da
 * react thi go (removeChatMessageReaction), bam emoji khac thi gui
 * moi (sendChatMessageReaction). onRemoved chay khi da go xong.
 */
internal fun LocketXViewModel.reactToChatMessage(
    conversationId: String,
    messageId: String,
    emoji: String,
    onSuccess: () -> Unit = {},
    onRemoved: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val myUid = sessionManager.currentUser.uid
        val myReaction = _chatMessages.value.firstOrNull { it.id == messageId }
            ?.reactions?.firstOrNull { it.senderUid == myUid }
        val alreadyReactedSame = myReaction?.emoji == emoji
        val res = if (alreadyReactedSame) {
            apiClient.removeChatMessageReaction(conversationId, messageId, emoji)
        } else {
            apiClient.sendChatMessageReaction(conversationId, messageId, emoji)
        }
        if (res.isSuccess) {
            fetchChatMessagesAndMarkRead(conversationId)
            if (alreadyReactedSame) onRemoved() else onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi gửi reaction")
        }
    }
}

/** Go thang reaction cua minh khoi 1 tin nhan chat (nut "Go reaction"). */
internal fun LocketXViewModel.removeChatMessageReaction(
    conversationId: String,
    messageId: String,
    emoji: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val res = apiClient.removeChatMessageReaction(conversationId, messageId, emoji)
        if (res.isSuccess) {
            fetchChatMessagesAndMarkRead(conversationId)
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi gỡ reaction")
        }
    }
}

/**
 * Thu hoi (unsend) 1 tin nhan do minh gui: chi bao thanh cong khi
 * server tra 200; xong xoa tin khoi Room cache (tin se bien khoi man
 * hinh qua Flow) va tai lai danh sach tro chuyen de preview cap nhat.
 */
internal fun LocketXViewModel.deleteChatMessage(
    messageId: String,
    conversationId: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        val res = apiClient.deleteChatMessage(messageId, conversationId)
        if (!activeAccount(account)) return@launch
        if (res.isSuccess) {
            chatSyncLock.withLock {
                if (!activeAccount(account)) return@launch
                applyChatDelta(account, conversationId, emptyList(), setOf(messageId))
            }
            if (!activeAccount(account)) return@launch
            refreshConversations()
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi xóa tin nhắn")
        }
    }
}

/** Bao cao 1 tin nhan cua nguoi khac len server. */
internal fun LocketXViewModel.reportChatMessage(
    messageId: String,
    conversationId: String,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val res = apiClient.reportMessage(messageId, conversationId)
        if (res.isSuccess) {
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi báo cáo tin nhắn")
        }
    }
}

/** Cached list remains visible; coalesce repeated screen-entry refreshes. */
internal suspend fun LocketXViewModel.refreshConversations(force: Boolean = true) {
    val account = sessionManager.currentUser.uid
    if (account.isBlank() || !_isLoggedIn.value) return
    cacheReady.await()
    cacheClearJob?.join()
    conversationSyncLock.withLock {
        if (!activeAccount(account)) return@withLock
        if (!force && conversationsLive) return@withLock
        if (!force && lastConversationSync != 0L && now() - lastConversationSync < 30_000L) return@withLock
        apiClient.seedUserNames(_friends.value)
        if (_conversationsLoad.value == SocialLoad.Failed && _conversations.value.isEmpty()) {
            _conversationsLoad.value = SocialLoad.Loading
        }
        val live = apiClient.fetchConversations(account, resolveNames = false).getOrElse {
            if (activeAccount(account)) _conversationsLoad.value = SocialLoad.Failed
            return@withLock
        }
        if (!activeAccount(account)) return@withLock
        val cached = (_conversations.value.map { it.friend } + _friends.value).associateBy { it.uid }
        val resolved = live.map { c ->
            applyDirectReadWatermark(account, c.copy(friend = mergeConversationFriend(c.friend, cached[c.friend.uid])))
        }
        if (resolved != _conversations.value) {
            cache.saveConversations(resolved)
            if (activeAccount(account)) _conversations.value = resolved.map { applyDirectReadWatermark(account, it) }
        }
        if (activeAccount(account)) _conversationsLoad.value = SocialLoad.Ready
        lastConversationSync = now()
        val missing = resolved.filter { it.friend.displayName.isBlank() || it.friend.displayName == it.friend.uid }.map { it.friend.uid }
        if (missing.isNotEmpty()) scope.launch {
            val names = apiClient.resolveUserNames(missing)
            conversationSyncLock.withLock {
                if (!activeAccount(account)) return@withLock
                val updated = _conversations.value.map { c ->
                    val name = names[c.friend.uid]
                    if (name != null && (c.friend.displayName.isBlank() || c.friend.displayName == c.friend.uid))
                        c.copy(friend = c.friend.copy(displayName = name.first, avatarUrl = name.second.ifBlank { c.friend.avatarUrl }))
                    else c
                }
                if (updated != _conversations.value) {
                    cache.saveConversations(updated)
                    if (activeAccount(account)) _conversations.value = updated.map { applyDirectReadWatermark(account, it) }
                }
            }
        }
    }
}

/**
 * Gop ten ban be tu 2 nguon (live fetchConversations + Room friends cache):
 * lay displayName/username/avatar that tu bat cu nguon nao co; UID chi
 * dung khi ca 2 nguon deu khong co ten that. Khong bao gio de muc
 * cache ten-UID ghi de ten that vua resolve duoc.
 */
internal fun LocketXViewModel.mergeConversationFriend(live: Friend, cached: Friend?): Friend {
    if (cached == null) return live
    val liveNameReal = live.displayName.isNotBlank() && live.displayName != live.uid
    val cachedNameReal = cached.displayName.isNotBlank() && cached.displayName != cached.uid
    val displayName = when {
        liveNameReal -> live.displayName
        cachedNameReal -> cached.displayName
        else -> live.displayName
    }
    val liveUsernameReal = live.username.isNotBlank() && live.username != live.uid
    val cachedUsernameReal = cached.username.isNotBlank() && cached.username != cached.uid
    val username = when {
        liveUsernameReal -> live.username
        cachedUsernameReal -> cached.username
        else -> live.username
    }
    val avatarUrl = live.avatarUrl.ifBlank { cached.avatarUrl }
    return live.copy(displayName = displayName, username = username, avatarUrl = avatarUrl)
}

/** Only server echoes of the sender's token can settle a pending message. */
internal fun reconcilePendingChat(
rows: List<LocketXViewModel.PendingChat>,
receiver: String,
messages: List<ChatMessage>
): List<LocketXViewModel.PendingChat> {
val candidates = rows.filter { it.receiver == receiver }
if (candidates.isEmpty()) return rows
val tokens = candidates.mapTo(HashSet()) { it.token }
val confirmed = messages.mapNotNullTo(HashSet()) { message ->
    message.clientToken?.takeIf { message.isMe && it in tokens }
}
if (confirmed.isEmpty()) return rows
return rows.filterNot { it.receiver == receiver && it.token in confirmed }
}
