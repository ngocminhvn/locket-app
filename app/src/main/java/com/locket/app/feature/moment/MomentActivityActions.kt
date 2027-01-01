package com.locket.app.feature.moment

import coil3.imageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import com.locket.app.app.LocketXApplication
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.activeAccount
import com.locket.app.feature.moment.MomentVideoCache
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment
import com.locket.app.core.network.MomentReaction
import com.locket.app.core.network.fetchHistoryEntry
import com.locket.app.core.network.fetchHistoryPage
import com.locket.app.core.network.fetchUserProfile
import com.locket.app.core.network.getMomentViews
import com.locket.app.core.network.resolveUserNames
import com.locket.app.core.network.markMomentAsViewed
import com.locket.app.core.network.markReactionAsViewed
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.feature.chat.sendGroupText
import com.locket.app.feature.chat.tryBeginMomentReply
import com.locket.app.feature.feed.cancelPrefetch
import com.locket.app.feature.feed.mergeMoments
import com.locket.app.feature.feed.refreshFeedNow
import com.locket.app.feature.feed.rememberDeletedMoment
import com.locket.app.feature.feed.removeMomentsFromCache
import com.locket.app.feature.feed.replaceMomentSnapshot
import com.locket.app.core.media.isPhotoMemoryKeyFor
import com.locket.app.feature.streak.invalidateDisplayStreak
import com.locket.app.feature.streak.refreshDisplayStreak
import com.locket.app.integration.widget.LocketXWidgetUpdater
import com.locket.app.integration.widget.WidgetRefreshJob
import com.locket.app.app.LocketXViewModel.PollVoteState
import com.locket.app.core.network.reportMoment
import com.locket.app.core.network.deleteMoment
import com.locket.app.core.network.reactToMoment
import com.locket.app.feature.chat.sendChatMessage

internal fun LocketXViewModel.sendsMomentViewReceipts(owner: String): Boolean =
    owner.isNotBlank() && sessionManager.readAux(owner, "moment-view-receipts-disabled") != "true"

internal fun LocketXViewModel.setSendsMomentViewReceipts(owner: String, enabled: Boolean) {
    if (!activeAccount(owner)) return
    sessionManager.writeAux(owner, "moment-view-receipts-disabled", if (enabled) null else "true")
}

internal fun LocketXViewModel.markMomentViewed(momentUid: String) {
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    if (momentUid.isBlank() || !activeAccount(owner) || !sendsMomentViewReceipts(owner)) return
    val account = owner to generation
    val key = "sent-moment-view-receipts"
    val storedId = android.net.Uri.encode(momentUid)
    if (receiptAccount != account) {
        receiptAccount = account
        viewedMomentUids.clear()
        viewedMomentUids.addAll(sessionManager.readAux(owner, key).orEmpty().lineSequence()
            .filter { it.isNotBlank() }.take(20).toList())
        momentViewsInFlight.clear()
    }
    if (storedId in viewedMomentUids) return
    val request = owner to momentUid
    if (!momentViewsInFlight.add(request)) return
    scope.launch {
        try {
            val stored = sessionManager.readAux(owner, key)
            if (stored?.lineSequence()?.any { it == storedId } == true) return@launch
            if (!activeAccount(owner) || sessionManager.avatarGeneration != generation ||
                !sendsMomentViewReceipts(owner)) return@launch
            if (apiClient.markMomentAsViewed(momentUid, owner).getOrNull() != true ||
                !activeAccount(owner) || sessionManager.avatarGeneration != generation) return@launch
            // Re-read after the request so simultaneous successful sends cannot overwrite each other.
            val recent = sessionManager.readAux(owner, key).orEmpty().lineSequence()
                .filter { it.isNotBlank() && it != storedId }.take(99).toList()
            sessionManager.writeAux(owner, key, (listOf(storedId) + recent).joinToString("\n"))
            viewedMomentUids.addFirst(storedId)
            while (viewedMomentUids.size > 20) viewedMomentUids.removeLast()
        } finally {
            if (receiptAccount == account) momentViewsInFlight.remove(request)
        }
    }
}

internal fun LocketXViewModel.cacheMomentReactions(owner: String, generation: Long, moment: Moment, items: List<MomentReaction>) {
    if (activeAccount(owner) && generation == sessionManager.avatarGeneration && moment.userUid == owner && !moment.isLocal) {
        _momentReactionSnapshots.update { boundedActivity(it, moment.id, items) }
        resolveActivityProfiles(owner, generation, items.map { it.uid }, retry = false)
    }
}

/**
 * Nguoi tha bieu cam khong con ket ban thi khong nam trong _friends, va
 * neu cung khong nam trong danh sach viewers thi truoc day sheet Hoat
 * dong chi con UID tho + avatar "?". Resolve ten/avatar that cho cac
 * uid do: cache ho so cu (ke ca het han) -> fetchUsers -> doc
 * users/{uid} (resolveUserNames), roi fetchUserV2 tung nguoi khi mo
 * sheet (retry) cho uid van chua ra. Khong bia ten: resolve khong duoc
 * thi giu nguyen fallback UID.
 */
internal fun LocketXViewModel.resolveActivityProfiles(
    owner: String, generation: Long, uids: List<String>, retry: Boolean
) {
    if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) return
    val known = _friends.value.filter { it.displayName.isNotBlank() || it.username.isNotBlank() }
        .mapTo(mutableSetOf()) { it.uid }
    val unknown = uids.filter { it.isNotBlank() && it != owner && it !in known &&
        it !in _activityProfiles.value &&
        (retry || activityProfileAttempts.add("$owner:$it")) }.distinct()
    if (unknown.isEmpty()) return
    if (activityProfileAttempts.size > 512) activityProfileAttempts.clear()
    scope.launch {
        val resolved = try {
            apiClient.resolveUserNames(unknown)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
        val profiles = resolved.mapNotNull { (uid, pair) ->
            val name = pair.first.trim()
            if (uid !in unknown || name.isBlank() || name == uid) null
            else Friend(uid = uid, username = "", displayName = name, avatarUrl = pair.second)
        }
        if (profiles.isNotEmpty() && activeAccount(owner) &&
            generation == sessionManager.avatarGeneration) {
            _activityProfiles.update { old ->
                LinkedHashMap(old).apply {
                    profiles.forEach { remove(it.uid); put(it.uid, it) }
                    while (size > 256) remove(keys.first())
                }
            }
        }
        if (!retry) return@launch
        // Mo sheet la hanh dong chu dong cua user: thu them fetchUserV2
        // (duong viewers dang dung) cho uid van chua resolve duoc.
        val remaining = unknown.filter { it !in _activityProfiles.value }.take(20)
        for (uid in remaining) {
            if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) break
            val profile = apiClient.fetchUserProfile(uid).getOrNull() ?: continue
            val name = profile.displayName.trim().ifBlank { profile.username.trim() }
            if (name.isBlank() || name == uid) continue
            if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) break
            _activityProfiles.update { old ->
                LinkedHashMap(old).apply {
                    remove(uid)
                    put(uid, Friend(uid = uid, username = profile.username,
                        displayName = name, avatarUrl = profile.profilePictureUrl))
                    while (size > 256) remove(keys.first())
                }
            }
        }
    }
}

internal fun LocketXViewModel.setShowViewCount(show: Boolean) {
    sessionManager.showViewCount = show
    _showViewCount.value = show
}

internal fun LocketXViewModel.refreshMomentViews(moment: Moment) {
    val owner = sessionManager.currentUser.uid
    if (activeAccount(owner)) {
        resolveActivityProfiles(owner, sessionManager.avatarGeneration,
            _momentReactionSnapshots.value[moment.id].orEmpty().map { it.uid }, retry = true)
    }
    scope.launch {
        if (activeAccount(owner)) loadMomentViews(moment)
    }
}

internal suspend fun LocketXViewModel.loadMomentViews(moment: Moment, prefetch: Boolean = false) {
    val owner = sessionManager.currentUser.uid
    if (owner.isBlank() || moment.userUid != owner || moment.isLocal || !activeAccount(owner) || moment.id in _momentViewsLoading.value) return
    val generation = sessionManager.avatarGeneration
    _momentViewsLoading.update { it + moment.id }
    _momentViewErrors.update { it - moment.id }
    try {
            val result = kotlinx.coroutines.withTimeoutOrNull(8_000L) { apiClient.getMomentViews(moment.id) }
                ?: Result.failure(IllegalStateException("Hết thời gian tải lượt xem"))
            result.onSuccess { page ->
                if (!activeAccount(owner) || generation != sessionManager.avatarGeneration || moment.id !in _momentViewsLoading.value) return@onSuccess
                val previous = _momentViewers.value[moment.id].orEmpty().associateBy { it.uid }
                val friendsByUid = _friends.value.associateBy { it.uid }
                val resolved = page.viewers.map { viewer ->
                    val cached = friendsByUid[viewer.uid]
                    cached ?: previous[viewer.uid]?.takeIf { it.displayName.isNotBlank() || it.username.isNotBlank() } ?: viewer
                }
                val merged = resolved.distinctBy { it.uid }
                _momentViewers.update { boundedActivity(it, moment.id, merged) }
                _momentViewCounts.update { boundedActivity(it, moment.id, merged.size) }
                // Resolve unknown users from the same authenticated profile API.
                for (viewer in resolved.filter { it.displayName.isBlank() && it.username.isBlank() }
                    .let { if (prefetch) it.take(3) else it }) {
                    if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) break
                    val profile = apiClient.fetchUserProfile(viewer.uid).getOrNull() ?: continue
                    if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) break
                    _momentViewers.update { map ->
                        val current = map[moment.id] ?: return@update map
                        map + (moment.id to current.map {
                            if (it.uid == viewer.uid) it.copy(displayName = profile.displayName,
                                username = profile.username, avatarUrl = profile.profilePictureUrl) else it
                        })
                    }
                }
            }.onFailure { error ->
                if (!prefetch && activeAccount(owner) && generation == sessionManager.avatarGeneration) _momentViewErrors.update { boundedActivity(it, moment.id, error.message ?: "Không tải được hoạt động") }
            }
    } finally {
        if (activeAccount(owner) && generation == sessionManager.avatarGeneration) _momentViewsLoading.update { it - moment.id }
    }
}

internal fun LocketXViewModel.reactionVersion(momentId: String, reaction: MomentReaction): String =
    "$momentId:${reaction.id}:${reaction.seconds}:${reaction.nanos}"

internal fun LocketXViewModel.markActivityReactionsViewed(moment: Moment, reactions: List<MomentReaction>) {
    val account = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    if (!activeAccount(account) || moment.userUid != account || moment.isLocal || !sendsMomentViewReceipts(account)) return
    val senders = reactions.filterNot { it.viewed }.map { it.uid }.distinct().take(60).toSet()
    val candidates = reactions.filter { !it.viewed && it.uid in senders }.filter {
        val key = reactionVersion(moment.id, it)
        key !in seenReactionVersions && pendingReactionVersions.add(key)
    }
    if (candidates.isEmpty()) return
    scope.launch {
        // Bounded sequential calls; no background polling or automatic replay.
        for (reaction in candidates) {
            val key = reactionVersion(moment.id, reaction)
            try {
                if (!activeAccount(account) || generation != sessionManager.avatarGeneration || !sendsMomentViewReceipts(account)) break
                if (apiClient.markReactionAsViewed(moment, reaction, account).getOrDefault(false) &&
                    activeAccount(account) && generation == sessionManager.avatarGeneration) {
                    seenReactionVersions.add(key)
                    while (seenReactionVersions.size > 2000) seenReactionVersions.remove(seenReactionVersions.first())
                    _seenReactionKeys.value = seenReactionVersions.toSet()
                }
            } finally {
                if (generation == sessionManager.avatarGeneration) pendingReactionVersions.remove(key)
            }
        }
        if (generation == sessionManager.avatarGeneration) candidates.forEach { pendingReactionVersions.remove(reactionVersion(moment.id, it)) }
    }
}

internal fun LocketXViewModel.cachedPollVote(owner: String, momentId: String): String? =
    if (activeAccount(owner)) sessionManager.readAux(owner, "poll-vote:" + android.net.Uri.encode(momentId)) else null

internal fun LocketXViewModel.voteMoment(moment: Moment, emoji: String) {
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    val options = com.locket.app.core.model.CaptionOverlays.pollOptions(moment) ?: return
    if (owner.isBlank() || !activeAccount(owner) || moment.isLocal || moment.userUid.isBlank() ||
        moment.userUid == owner || emoji !in listOf(options.first, options.second)) return
    val old = _pollVotes.value[moment.id] ?: PollVoteState(cachedPollVote(owner, moment.id))
    if (old.pending || old.selected == emoji) return
    _pollVotes.update { it + (moment.id to PollVoteState(emoji, true)) }
    scope.launch {
        try {
            val result = apiClient.reactToMoment(moment.id, moment.userUid, emoji, 0.0, expectedAccount = owner)
            if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) return@launch
            if (result.getOrDefault(false)) {
                sessionManager.writeAux(owner, "poll-vote:" + android.net.Uri.encode(moment.id), emoji)
                _pollVotes.update { boundedActivity(it, moment.id, PollVoteState(emoji)) }
            } else {
                _pollVotes.update { boundedActivity(it, moment.id, old) }
                com.locket.app.designsystem.components.reportFailure("Máy chủ chưa xác nhận bình chọn")
            }
        } finally {
            if (activeAccount(owner) && generation == sessionManager.avatarGeneration &&
                _pollVotes.value[moment.id]?.pending == true) _pollVotes.update { it + (moment.id to old) }
        }
    }
}

internal fun LocketXViewModel.reactToMoment(momentId: String, ownerUid: String, reaction: String) {
    val account = sessionManager.currentUser.uid
    scope.launch {
        apiClient.reactToMoment(momentId, ownerUid, reaction, expectedAccount = account).onFailure {
            if (it is CancellationException) throw it
            if (activeAccount(account)) com.locket.app.designsystem.components.reportFailure(it.message ?: "Lỗi gửi biểu cảm", "Gửi biểu cảm thất bại")
        }
    }
}

/**
 * Gui tin nhan that qua sendChatMessageV2. Chi bao thanh cong khi server
 * tra 200; tin hien len man hinh la tin that tai lai tu server (co id /
 * timestamp that), KHONG tu them tin local. momentUid: dinh kem tin vao
 * 1 moment (tra loi moment tu Home).
 */

/** Resolve a legacy cached audience before any send; never fall back from group to DM. */
internal fun LocketXViewModel.sendMomentReply(moment: Moment, message: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
    val owner = sessionManager.currentUser.uid
    val generation = sessionManager.avatarGeneration
    if (!activeAccount(owner) || moment.userUid == owner || moment.isLocal || moment.groupConversationOnly || message.isBlank()) return
    val key = owner to moment.id
    if (!tryBeginMomentReply(key)) return
    scope.launch(chatSends) {
        var handedOff = false
        try {
            val verified = if (moment.groupMetadataKnown) moment else
                apiClient.fetchHistoryEntry(owner, moment.id).getOrThrow()?.takeIf { it.userUid == moment.userUid && it.groupMetadataKnown }
                    ?: error("Chưa xác minh được người nhận. Hãy tải lại khoảnh khắc.")
            if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) return@launch
            check(!verified.groupConversationOnly && !verified.isLocal) { "Không thể trả lời khoảnh khắc này" }
            val group = verified.groupId
            if (!moment.groupMetadataKnown) {
                mergeMoments(owner, listOf(verified))
                if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) return@launch
                check(group == null) { "Khoảnh khắc này được gửi vào nhóm. Hãy đóng và mở lại ô trả lời để xác nhận đích gửi." }
            }
            if (group != null) {
                sendGroupText(owner, group, message, reply = verified).getOrThrow()
                if (activeAccount(owner) && generation == sessionManager.avatarGeneration) onSuccess()
            } else {
                // Existing direct reply handles its own pending state and journal.
                _sendingMomentReplies.update { it - key }
                handedOff = true
                sendChatMessage(verified.userUid, message, verified.id, onSuccess, onError)
                return@launch
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (activeAccount(owner) && generation == sessionManager.avatarGeneration) onError(e.message ?: "Chưa gửi được tin nhắn nhóm") }
        finally {
            if (!handedOff && activeAccount(owner) && generation == sessionManager.avatarGeneration) _sendingMomentReplies.update { it - key }
        }
    }
}

internal fun LocketXViewModel.deleteMoment(
    moment: Moment,
    deleteGlobally: Boolean,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    val owner = sessionManager.currentUser.uid
    if (owner.isBlank() || moment.userUid != owner || !activeAccount(owner)) {
        onError("Chỉ được xóa ảnh của chính bạn")
        return
    }
    if (!deletingMomentIds.add(moment.id)) {
        onError("Khoảnh khắc này đang được xóa")
        return
    }
    scope.launch {
        try {
            val res = apiClient.deleteMoment(moment.userUid, moment.id, deleteGlobally)
            if (!activeAccount(owner)) return@launch
            if (res.getOrNull() != true) {
                onError(res.exceptionOrNull()?.message ?: "Lỗi xóa khoảnh khắc")
                return@launch
            }
            // Server has acknowledged the deletion. Never retry the mutation
            // just because local storage or a subsequent reload fails.
            rememberDeletedMoment(owner, moment.id)
            val refreshDeletedWidget = LocketXWidgetUpdater.hasDisplayedDeletion(
                LocketXApplication.instance, owner, setOf(moment.id))
            if (refreshDeletedWidget) {
                com.locket.app.integration.widget.WidgetRefreshJob.schedule(LocketXApplication.instance, immediate = true, automatic = true)
            }
            historyReads.invalidate(emptyList(), setOf(moment.id))
            val urls = listOfNotNull(moment.thumbnailUrl, moment.videoUrl).filter { it.isNotBlank() }.toSet()
            deletedMediaUrls.addAll(urls)
            cancelPrefetch()
            _pollVotes.update { it - moment.id }
            sessionManager.writeAux(owner, "poll-vote:" + android.net.Uri.encode(moment.id), null)
            _momentViewCounts.update { it - moment.id }
            _momentReactionSnapshots.update { it - moment.id }
            _momentViewers.update { it - moment.id }
            _momentViewErrors.update { it - moment.id }
            _momentViewsLoading.update { it - moment.id }
            var localError: String? = null
            try {
                removeMomentsFromCache(owner, setOf(moment.id)) { it.id == moment.id }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                localError = e.message ?: e.javaClass.simpleName
                // Keep the UI consistent even if writing the local database fails.
                momentWriteLock.withLock {
                    if (activeAccount(owner)) replaceMomentSnapshot(_moments.value.filterNot { it.id == moment.id })
                }
            }
            if (!activeAccount(owner)) return@launch
            if (moment.userUid == owner) {
                invalidateDisplayStreak(owner)
                refreshDisplayStreak(owner, force = true)
            }
            android.widget.Toast.makeText(LocketXApplication.instance,
                if (deleteGlobally) "Đã xóa khoảnh khắc cho mọi người" else "Đã xóa khỏi kỷ niệm",
                android.widget.Toast.LENGTH_SHORT).show()
            onSuccess()
            if (localError != null) com.locket.app.designsystem.components.reportFailure(
                "Server đã xác nhận xóa. Không gửi yêu cầu xóa lần nữa.\nLỗi dọn dữ liệu cục bộ: $localError",
                "Chưa dọn xong cache")
            // The active screen no longer references this moment; evict only its
            // decoded variants and encoded bytes, never clear the entire cache.
            val app = LocketXApplication.instance
            withContext(Dispatchers.IO) {
                val loader = app.imageLoader
                val thumbnail = moment.thumbnailUrl
                if (thumbnail.isNotBlank()) {
                    runCatching {
                        loader.memoryCache?.let { memory ->
                            memory.keys.filter { key -> key.key == thumbnail ||
                                isPhotoMemoryKeyFor(key.key, thumbnail)
                            }.forEach { memory.remove(it) }
                        }
                        loader.diskCache?.remove(thumbnail)
                    }
                }
                moment.videoUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    runCatching { MomentVideoCache.evict(url) }
                }
            }
            if (!activeAccount(owner)) return@launch
            // Wait behind any in-flight refresh, then force a fresh read.
            // Preserve the pagination cursors and scroll position.
            refreshFeedNow(owner, force = true)
            historyReads.track { outdated ->
                val result = apiClient.fetchHistoryPage(ownOnly = true)
                if (!activeAccount(owner)) return@track
                result.onSuccess { page ->
                    mergeMoments(owner, page.moments.filter { it.userUid == owner }, outdated = outdated)
                }.onFailure { error ->
                    _ownHistoryError.value = error.message ?: "Không tải lại được kỷ niệm"
                }
            }
        } finally {
            deletingMomentIds.remove(moment.id)
        }
    }
}

/** Bao cao 1 moment cua nguoi khac len server (reportMoment). */
internal fun LocketXViewModel.reportMoment(
    moment: Moment,
    onSuccess: () -> Unit = {},
    onError: (String) -> Unit = {}
) {
    scope.launch {
        val res = apiClient.reportMoment(moment.userUid, moment.id)
        if (res.isSuccess) {
            onSuccess()
        } else {
            onError(res.exceptionOrNull()?.message ?: "Lỗi báo cáo khoảnh khắc")
        }
    }
}
