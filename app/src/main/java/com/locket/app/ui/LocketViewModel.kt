package com.locket.app.ui

import com.locket.app.ui.components.photoRequest
import com.locket.app.ui.components.PhotoRequestPurpose
import com.locket.app.ui.components.diskPhotoRequest
import com.locket.app.ui.components.isPhotoMemoryKeyFor
import android.graphics.Bitmap
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.imageLoader
import com.locket.app.LocketApplication
import com.locket.app.storage.AvatarImages
import com.locket.app.storage.AvatarProfiles
import com.locket.app.api.LocketApiClient
import com.locket.app.model.UploadCaption
import com.locket.app.model.BlockedUser
import com.locket.app.model.ChatMessage
import com.locket.app.model.Conversation
import com.locket.app.model.Friend
import com.locket.app.model.FriendRequest
import com.locket.app.model.Moment
import com.locket.app.model.RecommendedFriend
import com.locket.app.model.User
import com.locket.app.model.decodeBirthday
import com.locket.app.rust.RustLocketCore
import com.locket.app.storage.SessionManager
import com.locket.app.storage.db.LocketCache
import com.locket.app.widget.LocketWidgetUpdater
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LocketViewModel(
    val sessionManager: SessionManager,
    val apiClient: LocketApiClient,
    private val cache: LocketCache
) : ViewModel() {

    private val _currentUser = MutableStateFlow<User>(sessionManager.currentUser)
    val currentUser: StateFlow<User> = _currentUser.asStateFlow()

    private val _friends = MutableStateFlow<List<Friend>>(sessionManager.getFriends())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()

    // Loi moi ket ban den (inbox): REST moi lan mo man Ban be, khong cache
    // Room. Nguon that: Firestore users/{uid}/incoming_friend_requests.
    private val auxGson = com.google.gson.Gson()
    private fun <T> readAuxList(owner: String, key: String, type: java.lang.reflect.Type): List<T> =
        runCatching { sessionManager.readAux(owner, key)?.let { auxGson.fromJson<List<T>>(it, type) } }.getOrNull().orEmpty()
    private val inboxType = object : com.google.gson.reflect.TypeToken<List<FriendRequest>>() {}.type
    private val recommendationsType = object : com.google.gson.reflect.TypeToken<List<RecommendedFriend>>() {}.type
    private val _incomingFriendRequests = MutableStateFlow(readAuxList<FriendRequest>(sessionManager.currentUser.uid, "inbox", inboxType))
    val incomingFriendRequests: StateFlow<List<FriendRequest>> = _incomingFriendRequests.asStateFlow()

    // Goi y ket ban (Batch 6, defensive): chi co gia tri khi server tra 200;
    // loi/401 thi rong -> UI an section, khong bao loi.
    private val _friendRecommendations = MutableStateFlow(readAuxList<RecommendedFriend>(sessionManager.currentUser.uid, "recommendations", recommendationsType).filter { it.uid !in sessionManager.dismissedRecommendationUids })
    val friendRecommendations: StateFlow<List<RecommendedFriend>> = _friendRecommendations.asStateFlow()

    // Danh sach that cac tai khoan bi chan: REST moi lan mo man Profile,
    // khong cache Room. Nguon that: Firestore users/{uid}/blocked_users.
    private val _blockedUsers = MutableStateFlow<List<BlockedUser>>(emptyList())
    val blockedUsers: StateFlow<List<BlockedUser>> = _blockedUsers.asStateFlow()

    // Tombstone trong phien (khong luu DB): id moment da xoa + uid ban da
    // an — mergeMoments loc bo chung de moment vua xoa/an khong hien lai
    // khi sync/feed/history tai lai truoc khi server lan xong. Xoa la vinh
    // vien tren server; an thi toggle duoc (mo lai se go khoi set khi co
    // thao tac bo an — hien chua co UI bo an).
    // Persist confirmed local deletions per account so stale REST/cache data
    // cannot resurrect them after a process restart.
    private val deletedMomentIds = mutableSetOf<String>()
    private val deletedMediaUrls = mutableSetOf<String>()

    private fun restoreDeletedMomentIds(owner: String) {
        deletedMomentIds.clear()
        deletedMomentIds.addAll(readAuxList<String>(owner, "confirmed-deleted-moments",
            object : com.google.gson.reflect.TypeToken<List<String>>() {}.type))
        trimDeletedMomentIds()
        deletedMediaUrls.clear()
    }

    // Bounded tombstones: keep the most recent ids so prefs cannot grow
    // without limit. Server deletion is permanent; this set only guards
    // against stale local/cache rows resurrecting a moment.
    private fun trimDeletedMomentIds() {
        while (deletedMomentIds.size > 1_000) deletedMomentIds.remove(deletedMomentIds.first())
    }

    private fun rememberDeletedMoment(owner: String, id: String) {
        if (deletedMomentIds.add(id)) {
            trimDeletedMomentIds()
            sessionManager.writeAux(owner, "confirmed-deleted-moments", auxGson.toJson(deletedMomentIds.toList()))
            LocketApplication.instance.momentBadgeStore.record(owner, emptyList(), setOf(id))
        }
    }
    private val hiddenFriendUids = mutableSetOf<String>()

    private val _moments = MutableStateFlow<List<Moment>>(emptyList())
    val moments: StateFlow<List<Moment>> = _moments.asStateFlow()
    private val _momentIndex = MutableStateFlow(MomentIndex(java.time.ZoneId.systemDefault()))
    internal val momentIndex = _momentIndex.asStateFlow()

    private suspend fun publishMomentDelta(account: String, delta: MomentDelta) {
        val index = _momentIndex.value
        val next = withContext(Dispatchers.Default) { index.update(delta.upserts, delta.deleted) }
        if (!activeAccount(account)) return
        _momentIndex.value = next
        _moments.value = delta.moments
        pruneConfirmedUploadPreviews(next)
    }

    private fun replaceMomentSnapshot(rows: List<Moment>) {
        val visible = rows.filterNot { it.groupConversationOnly }
        _momentIndex.value = MomentIndex(_momentIndex.value.zone).update(visible, emptySet())
        _moments.value = visible
        pruneConfirmedUploadPreviews(_momentIndex.value)
    }

    internal suspend fun updateMomentIndexZone(zone: java.time.ZoneId) = momentWriteLock.withLock {
        val index = _momentIndex.value
        if (index.zone != zone) {
            val updated = withContext(Dispatchers.Default) { index.withZone(zone) }
            if (_momentIndex.value === index) _momentIndex.value = updated
        }
    }

    private val momentWriteLock = LocketApplication.instance.momentCacheWriteLock
    private val cachedFeed = CachedHistory()
    private val cachedOwn = CachedHistory()
    // Count synchronization can advance the server cursor without hydrating the UI index.
    private var ownHistoryHasCountOnlyPages = false
    private var serverFeedHasMore = true
    private val _serverOwnHasMore = MutableStateFlow(true)
    internal val serverOwnHistoryHasMore = _serverOwnHasMore.asStateFlow()
    private var serverOwnHasMore: Boolean
        get() = _serverOwnHasMore.value
        set(value) { _serverOwnHasMore.value = value }
    private val _displayOwnCoveredThrough = MutableStateFlow<Long?>(null)
    internal val displayOwnCoveredThrough = _displayOwnCoveredThrough.asStateFlow()

    private fun publishHistoryAvailability() {
        _historyHasMore.value = cachedFeed.hasMore || serverFeedHasMore
        _ownHistoryHasMore.value = cachedOwn.hasMore || serverOwnHasMore
        _displayOwnCoveredThrough.value = if (ownHistoryHasCountOnlyPages && cachedOwn.hasMore) {
            cachedOwn.coveredThrough
        } else listOfNotNull(cachedOwn.coveredThrough, _ownHistoryCoveredThrough.value).minOrNull()
    }

    private class CachedHistory {
        var next: LocketCache.MomentCursor? = null
        var hasMore = true
        var coveredThrough: Long? = null
        private var lastRead: LocketCache.MomentCursor? = null

        fun advance(page: LocketCache.MomentPage) {
            next = page.next
            hasMore = next != null
            if (page.rows.isNotEmpty()) {
                val last = page.rows.last()
                coveredThrough = last.timestampSeconds
                lastRead = LocketCache.MomentCursor(last.timestampSeconds, last.id)
            }
        }

        // New rows older than the last consumed key can be hydrated from that key.
        // If an insertion precedes it, restart so the calendar cannot skip a row.
        fun onInsert(rows: List<Moment>) {
            if (rows.isEmpty()) return
            val last = lastRead
            if (last == null || rows.any { it.timestampSeconds >= last.time }) {
                reset()
            } else if (!hasMore) {
                next = last
                hasMore = true
            }
        }

        fun reset() {
            next = null
            hasMore = true
            coveredThrough = null
            lastRead = null
        }
    }

    private suspend fun loadCachedHistory(account: String, ownOnly: Boolean): Boolean = momentWriteLock.withLock {
        if (!activeAccount(account)) return@withLock false
        val paging = if (ownOnly) cachedOwn else cachedFeed
        val owner = account.takeIf { ownOnly }
        while (paging.hasMore) {
            val page = cache.readMomentPage(paging.next, owner)
            if (!activeAccount(account)) return@withLock false
            val current = _moments.value
            val known = momentIndex.value
            val newRows = page.rows.filter { known[it.id] == null && it.id !in deletedMomentIds && it.userUid !in hiddenFriendUids }
            val delta = withContext(Dispatchers.Default) {
                mergeMomentDelta(current, newRows, emptySet(), emptySet(), emptySet())
            }
            if (!activeAccount(account)) return@withLock false
            paging.advance(page)
            publishHistoryAvailability()
            if (delta.moments !== current) {
                publishMomentDelta(account, delta)
                return@withLock true
            }
        }
        false
    }

    private var cacheClearJob: Job? = null
    private var historyCursor: LocketApiClient.HistoryCursor? = null
    private val feedSyncLock = Mutex()
    private val historyReads = MomentReadFence()
    private var feedRefreshJob: Job? = null
    private var lastFeedRefreshAt = 0L
    private val conversationSyncLock = Mutex()
    private val chatSyncLock = Mutex()
    private var chatSends = kotlinx.coroutines.SupervisorJob(viewModelScope.coroutineContext[Job])
    private var syncJob: Job? = null
    private var feedListenJob: Job? = null
    private var chatListenJob: Job? = null
    private var foreground = false
    private var realtimeUnavailable = false
    private fun listenerLinkageFailure(error: LinkageError) {
        realtimeUnavailable = true
        android.util.Log.e("LocketListen", "Realtime transport unavailable; using REST fallback: " + com.locket.app.api.listenDiagnostic(error))
    }
    private var cacheHydrated = false
    private val cacheReady = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var friendsListenJob: Job? = null
    private var conversationsListenJob: Job? = null
    private var inboxListenJob: Job? = null
    private var inboxRefreshJob: Job? = null
    private var recommendationsJob: Job? = null
    private var recommendationsFetchedAt = 0L
    private val friendsSyncLock = Mutex()
    private var friendsLive = false
    private var conversationsLive = false
    private val _feedLoading = MutableStateFlow(false)
    val feedLoading = _feedLoading.asStateFlow()
    private val _feedError = MutableStateFlow<String?>(null)
    val feedError = _feedError.asStateFlow()
    private val _feedRealtime = MutableStateFlow(false)
    val feedRealtime = _feedRealtime.asStateFlow()
    private val _chatRealtime = MutableStateFlow(false)
    val chatRealtime = _chatRealtime.asStateFlow()
    private var syncAgain = false
    private var chatOpenJob: Job? = null
    private var chatOpenMotionGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private var chatPollJob: Job? = null
    private var activeFriendUid: String? = null
    private var lastConversationSync = 0L
    private val chatRefreshedAt = mutableMapOf<String, Long>()
    private val chatPagination = mutableMapOf<String, String?>()
    // Bounded in-memory copy of recently opened conversations so
    // reopening a chat renders on the first frame instead of waiting for the
    // Room flow to emit again. Room stays the persistent source of truth and
    // overwrites this as soon as it emits. Cleared on logout/account switch.
    private val chatRamCache = LinkedHashMap<String, List<ChatMessage>>()

    private fun rememberChatRam(conversationId: String, messages: List<ChatMessage>) {
        chatRamCache.remove(conversationId)
        if (messages.isEmpty()) return
        chatRamCache[conversationId] = messages.takeLast(100)
        while (chatRamCache.size > 4) chatRamCache.remove(chatRamCache.keys.first())
    }
    private val chatReceiptsSentThrough = mutableMapOf<String, Long>()
    fun sendsReadReceipts(owner: String): Boolean = sessionManager.readAux(owner, "read-receipts-disabled") != "true"
    fun setSendsReadReceipts(owner: String, enabled: Boolean) {
        sessionManager.writeAux(owner, "read-receipts-disabled", if (enabled) null else "true")
    }
    private fun now() = android.os.SystemClock.elapsedRealtime()
    private fun activeAccount(uid: String) = _isLoggedIn.value && uid == sessionManager.currentUser.uid

    private var historyJob: Job? = null
    private var ownHistoryCursor: LocketApiClient.HistoryCursor? = null
    private var ownHistoryJob: Job? = null
    private val _ownHistoryLoading = MutableStateFlow(false)
    val ownHistoryLoading = _ownHistoryLoading.asStateFlow()
    private val _ownHistoryHasMore = MutableStateFlow(true)
    val ownHistoryHasMore = _ownHistoryHasMore.asStateFlow()
    private val _ownHistoryError = MutableStateFlow<String?>(null)
    val ownHistoryError = _ownHistoryError.asStateFlow()
    private val _ownHistoryCoveredThrough = MutableStateFlow<Long?>(null)
    val ownHistoryCoveredThrough = _ownHistoryCoveredThrough.asStateFlow()

    // Independent cursor: calendar queries own posts only and never advance
    // the friends-feed pagination cursor.
    fun loadOwnHistory(verifyRecent: Boolean = false, countOnly: Boolean = false) {
        if (!_isLoggedIn.value || _ownHistoryLoading.value ||
            (if (verifyRecent || countOnly) !serverOwnHasMore else !_ownHistoryHasMore.value)) return
        _ownHistoryLoading.value = true
        _ownHistoryError.value = null
        val account = sessionManager.currentUser.uid
        ownHistoryJob = viewModelScope.launch {
            try {
                cacheReady.await()
                if (!activeAccount(account)) return@launch
                cacheClearJob?.join()
                if (!verifyRecent && !countOnly && loadCachedHistory(account, ownOnly = true)) return@launch
                if (!activeAccount(account) || !serverOwnHasMore) return@launch
                historyReads.track { outdated ->
                    val page = apiClient.fetchHistoryPage(ownHistoryCursor, ownOnly = true).getOrThrow()
                    if (!_isLoggedIn.value || account != sessionManager.currentUser.uid) return@track
                    val own = page.moments.filter { it.userUid == account }.map {
                        it.copy(userName = _currentUser.value.displayName.ifBlank { "Bạn" },
                            userAvatarUrl = _currentUser.value.profilePictureUrl)
                    }
                    if (countOnly) {
                        storeOwnCountPage(account, own, outdated)
                    } else {
                        mergeMoments(account, own, outdated = outdated)
                    }
                    if (!activeAccount(account)) return@track
                    val next = page.nextPageToken
                    if (next == null && page.partial) error("Phản hồi lịch sử chưa đầy đủ")
                    if (next != null && next == ownHistoryCursor) error("Máy chủ trả lại cùng con trỏ")
                    ownHistoryCursor = next
                    _ownHistoryCoveredThrough.value = next?.let { java.time.Instant.parse(it.date).epochSecond }
                    serverOwnHasMore = next != null
                    publishHistoryAvailability()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _ownHistoryError.value = e.localizedMessage ?: "Không tải được kỷ niệm"
            } finally {
                _ownHistoryLoading.value = false
            }
        }
    }

    private suspend fun storeOwnCountPage(account: String, rows: List<Moment>, outdated: Set<String>) {
        momentWriteLock.withLock {
            if (!activeAccount(account)) return
            val candidates = rows.filter { it.userUid == account && it.id !in outdated && it.id !in deletedMomentIds }
                .distinctBy { it.id }
            val existing = cache.momentsByIds(candidates.map { it.id })
            if (!activeAccount(account)) return
            // Never replace a cached or live record with a potentially older REST snapshot.
            val missing = candidates.filter { it.id !in existing && it.id !in outdated && it.id !in deletedMomentIds }
            withContext(kotlinx.coroutines.NonCancellable) {
                cache.applyMomentChanges(account, missing, emptySet(), null, false)
                if (activeAccount(account)) {
                    ownHistoryHasCountOnlyPages = true
                    cachedOwn.onInsert(missing)
                    publishHistoryAvailability()
                }
            }
        }
    }

    private val _historyLoading = MutableStateFlow(false)
    val historyLoading = _historyLoading.asStateFlow()
    private val _historyHasMore = MutableStateFlow(true)
    val historyHasMore = _historyHasMore.asStateFlow()
    internal sealed interface HistoryPagingProblem {
        val message: String
        data class Stalled(override val message: String) : HistoryPagingProblem
        data class Failure(override val message: String) : HistoryPagingProblem
    }

    private val _historyProblem = MutableStateFlow<HistoryPagingProblem?>(null)
    internal val historyProblem = _historyProblem.asStateFlow()
    // Preserve the existing UI and retry contract. Availability remains independent
    // of a temporary stall/failure; only a confirmed end exhausts the cursor.
    val historyError: StateFlow<String?> = _historyProblem.map { it?.message }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Per-friend history paging: a filtered grid pages that friend's own
    // server history instead of scanning the shared feed and counting only
    // new IDs. The shared scan stalls on duplicate-only windows (rows
    // already hydrated from cache) even for friends who post often, because
    // the feed cursor restarts near the newest row on every app launch.
    private class FriendHistory {
        var cursor: LocketApiClient.HistoryCursor? = null
        var hasMore = true
        var duplicateWindows = 0
    }
    private val friendHistory = mutableMapOf<String, FriendHistory>()
    private val _friendHistoryExhausted = MutableStateFlow<Set<String>>(emptySet())
    internal val friendHistoryExhausted = _friendHistoryExhausted.asStateFlow()

    private val viewedMomentUids = ArrayDeque<String>()
    private val momentViewsInFlight = mutableSetOf<Pair<String, String>>()
    private var receiptAccount: Pair<String, Long>? = null

    fun sendsMomentViewReceipts(owner: String): Boolean =
        owner.isNotBlank() && sessionManager.readAux(owner, "moment-view-receipts-disabled") != "true"

    fun setSendsMomentViewReceipts(owner: String, enabled: Boolean) {
        if (!activeAccount(owner)) return
        sessionManager.writeAux(owner, "moment-view-receipts-disabled", if (enabled) null else "true")
    }

    fun markMomentViewed(momentUid: String) {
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
        viewModelScope.launch {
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

    // Luot xem moment CUA MINH (Batch 7a): map momentId -> so luot xem.
    // Chi co gia tri khi server tra 200; loi/401 -> khong co entry ->
    // UI an chip, khong hien so gia.
    private val _momentViewCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val momentViewCounts: StateFlow<Map<String, Int>> = _momentViewCounts.asStateFlow()
    private val _momentReactionSnapshots = MutableStateFlow<Map<String, List<LocketApiClient.MomentReaction>>>(emptyMap())
    internal val momentReactionSnapshots = _momentReactionSnapshots.asStateFlow()
    internal fun cacheMomentReactions(owner: String, generation: Long, moment: Moment, items: List<LocketApiClient.MomentReaction>) {
        if (activeAccount(owner) && generation == sessionManager.avatarGeneration && moment.userUid == owner && !moment.isLocal)
            _momentReactionSnapshots.update { boundedActivity(it, moment.id, items) }
    }
    private val _momentViewers = MutableStateFlow<Map<String, List<Friend>>>(emptyMap())
    val momentViewers = _momentViewers.asStateFlow()
    private val _momentViewErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val momentViewErrors = _momentViewErrors.asStateFlow()
    private val _momentViewsLoading = MutableStateFlow<Set<String>>(emptySet())
    val momentViewsLoading = _momentViewsLoading.asStateFlow()

    // Nut tat "Hien luot xem" o Mod Center. Mac dinh bat; tat thi an
    // chip luot xem du server co tra so lieu.
    private val _showViewCount = MutableStateFlow(sessionManager.showViewCount)
    val showViewCount: StateFlow<Boolean> = _showViewCount.asStateFlow()

    fun setShowViewCount(show: Boolean) {
        sessionManager.showViewCount = show
        _showViewCount.value = show
    }

    /**
     * Tai luot xem cho 1 moment CUA MINH (owner_uid == myUid). Khong goi
     * cho moment cua ban (server tra 401 "User does not have access to
     * this moment"). Loi thi giu gia tri cu (hoac rong -> an chip).
     */
    private fun <T> boundedActivity(old: Map<String, T>, id: String, value: T): Map<String, T> =
        LinkedHashMap(old).apply { remove(id); put(id, value); while (size > 64) remove(keys.first()) }

    fun refreshMomentViews(moment: Moment) {
        val owner = sessionManager.currentUser.uid
        viewModelScope.launch {
            if (activeAccount(owner)) loadMomentViews(moment)
        }
    }

    private suspend fun loadMomentViews(moment: Moment, prefetch: Boolean = false) {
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

    /** One-shot snapshots for the adjacent history cards. No persistent listeners or receipts. */
    internal suspend fun prefetchHistoryActivity(moments: List<Moment>, avatarSizePx: Int) = withForegroundPrefetch {
        val owner = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        fun valid() = foreground && activeAccount(owner) && generation == sessionManager.avatarGeneration
        for (moment in moments.distinctBy { it.id }.take(2)) {
            if (!valid()) return@withForegroundPrefetch
            if (moment.userUid != owner || moment.isLocal || moment.id.isBlank()) continue
            // Only one neighbour at a time; reuse the visible viewer request's in-flight guard.
            kotlinx.coroutines.coroutineScope {
                if (_momentViewers.value[moment.id] == null) launch {
                    withTimeoutOrNull(8_000L) { loadMomentViews(moment, prefetch = true) }
                }
                if (_momentReactionSnapshots.value[moment.id] == null) launch {
                    try {
                        val items = withTimeoutOrNull(6_000L) {
                            apiClient.listenOwnMomentReactions(owner, moment).first()
                        }
                        if (items != null && valid()) {
                            // A live subscription may have won the race; never overwrite it.
                            _momentReactionSnapshots.update { cached ->
                                if (cached.containsKey(moment.id)) cached else boundedActivity(cached, moment.id, items)
                            }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Visible card owns retry and error UI. */ }
                    catch (_: LinkageError) { /* Visible card owns retry and error UI. */ }
                }
            }
            if (!valid()) return@withForegroundPrefetch
            val viewers = _momentViewers.value[moment.id].orEmpty()
            val profiles = (viewers + _friends.value).associateBy { it.uid }
            val people = (_momentReactionSnapshots.value[moment.id].orEmpty().map { it.uid } +
                viewers.map { it.uid }).distinct().take(3).mapNotNull { profiles[it] }
            prefetchVisibleAvatars(people, avatarSizePx)
        }
    }

    /** Ngay hom nay dang YYYYMMDD (Gregorian), nhu getGregorianYYYYMMDD goc. */
    private fun todayYyyymmdd(): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private val foregroundPrefetchJobs = mutableSetOf<Job>()
    private val prefetchSlots = kotlinx.coroutines.sync.Semaphore(3)
    private val avatarPrefetchSlots = kotlinx.coroutines.sync.Semaphore(6)
    private val prefetchInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // The screen owns the moving window. STOP, logout and deletion also cancel outstanding I/O.
    private suspend fun withForegroundPrefetch(block: suspend CoroutineScope.() -> Unit) {
        if (!foreground) return
        try {
            kotlinx.coroutines.coroutineScope {
                val job = checkNotNull(coroutineContext[Job])
                foregroundPrefetchJobs.add(job)
                try { block() } finally { foregroundPrefetchJobs.remove(job) }
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    private fun cancelPrefetch() {
        foregroundPrefetchJobs.toList().forEach { it.cancel() }
    }

    private suspend fun preload(request: coil3.request.ImageRequest, owner: String, url: String, generation: Long) {
        val app = LocketApplication.instance
        val key = request.memoryCacheKey ?: return
        if (!prefetchInFlight.add(key)) return
        try {
            prefetchSlots.acquire()
            try {
                if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation &&
                    url !in deletedMediaUrls && app.imageLoader.memoryCache?.get(coil3.memory.MemoryCache.Key(key, request.memoryCacheKeyExtras)) == null) {
                    app.imageLoader.execute(request)
                }
            } finally {
                prefetchSlots.release()
            }
        } finally {
            prefetchInFlight.remove(key)
        }
    }

    private suspend fun preloadDisk(url: String, owner: String, generation: Long) {
        val app = LocketApplication.instance
        val key = "disk:$url"
        if (!prefetchInFlight.add(key)) return
        try {
            prefetchSlots.acquire()
            try {
                if (!foreground || !activeAccount(owner) || sessionManager.avatarGeneration != generation || url in deletedMediaUrls) return
                val cached = withContext(Dispatchers.IO) {
                    app.imageLoader.diskCache?.openSnapshot(url)?.use { true } ?: false
                }
                if (!cached && foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation && url !in deletedMediaUrls) {
                    app.imageLoader.execute(diskPhotoRequest(app, url))
                }
            } finally {
                prefetchSlots.release()
            }
        } finally {
            prefetchInFlight.remove(key)
        }
    }

    internal suspend fun prefetchThumbnailWindow(urls: List<String>, sizePx: Int) =
        prefetchMomentWindow(MomentPrefetchWindow(emptyList(), null, urls.take(9)), sizePx)

    internal suspend fun prefetchDiskWindow(urls: List<String>) =
        prefetchMomentWindow(MomentPrefetchWindow(emptyList(), null, urls.take(10)), 1)

    internal suspend fun prefetchMomentWindow(window: MomentPrefetchWindow, sizePx: Int) = withForegroundPrefetch {
        val app = LocketApplication.instance
        val owner = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        val decoded = window.photos.filter { it.isNotBlank() && it !in deletedMediaUrls }.distinct().take(2)
        // The nearest full-size requests run first; distant files never fill
        // the decoded memory cache. Keep the existing shared concurrency bound.
        kotlinx.coroutines.coroutineScope {
            decoded.forEach { url ->
                launch {
                    if (foreground && activeAccount(owner) && url !in deletedMediaUrls) {
                        preload(photoRequest(app, url, sizePx, PhotoRequestPurpose.Ui).build(), owner, url, generation)
                    }
                }
            }
        }
        if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation) {
            com.locket.app.ui.screens.prefetchAmbientPalettes(app, decoded.filterNot { it in deletedMediaUrls })
        }
        val queue = window.diskPhotos.asSequence().filter { it.isNotBlank() && it !in decoded }
            .distinct().take(10).iterator()
        kotlinx.coroutines.coroutineScope {
            repeat(2) {
                launch {
                    while (foreground && activeAccount(owner) && queue.hasNext()) {
                        preloadDisk(queue.next(), owner, generation)
                    }
                }
            }
        }
        val video = window.video ?: return@withForegroundPrefetch
        kotlinx.coroutines.delay(350L)
        prefetchSlots.acquire()
        try {
            if (foreground && activeAccount(owner) && sessionManager.avatarGeneration == generation && video !in deletedMediaUrls) MomentVideoCache.prefetch(app, video)
        } finally {
            prefetchSlots.release()
        }
    }

    private suspend fun preloadAvatar(
        account: com.locket.app.storage.AvatarProfiles.Account,
        friend: Friend,
        sizePx: Int
    ) {
        val app = LocketApplication.instance
        val profiles = app.avatarProfiles
        val source = profiles.source(account, friend.uid, friend.avatarUrl)
        if (source.url.isBlank()) return
        if (AvatarImages.sameAvatarAsset(AvatarImages.retainedUrl(account, friend.uid, sizePx), source.url)) return
        val request = AvatarImages.request(app, account, friend.uid, source, sizePx)
        val key = request.memoryCacheKey ?: return
        if (!prefetchInFlight.add(key)) return
        try {
            avatarPrefetchSlots.acquire()
            try {
                if (foreground && profiles.isActive(account)) {
                    AvatarImages.retain(account, friend.uid, source, sizePx, app.imageLoader.execute(request))
                }
            } finally {
                avatarPrefetchSlots.release()
            }
        } finally {
            prefetchInFlight.remove(key)
        }
    }

    internal suspend fun prefetchVisibleAvatars(friends: List<Friend>, sizePx: Int) = withForegroundPrefetch {
        val profiles = LocketApplication.instance.avatarProfiles
        val account = profiles.account() ?: return@withForegroundPrefetch
        for (friend in friends.take(4)) {
            if (!foreground || !profiles.isActive(account)) return@withForegroundPrefetch
            if (friend.uid == account.uid) continue
            preloadAvatar(account, friend, sizePx)
        }
    }

    /** Keep every friend avatar resident; the whole set is only a few MB. */
    private fun prefetchAllFriendAvatars(friends: List<Friend>) {
        if (friends.isEmpty()) return
        viewModelScope.launch {
            withForegroundPrefetch {
                val app = LocketApplication.instance
                val profiles = app.avatarProfiles
                val account = profiles.account() ?: return@withForegroundPrefetch
                val sizePx = AvatarImages.bucketPx(64f, app.resources.displayMetrics.density)
                val queue = friends.filter { it.uid != account.uid }.distinctBy { it.uid }.iterator()
                kotlinx.coroutines.coroutineScope {
                    repeat(6) {
                        launch {
                            while (foreground && profiles.isActive(account) && queue.hasNext()) {
                                preloadAvatar(account, queue.next(), sizePx)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun knownMomentNames(incoming: List<Moment>): List<Moment> {
        val friends = _friends.value
        val own = _currentUser.value
        val profiles = LocketApplication.instance.avatarProfiles
        val avatarAccount = profiles.account()
        return withContext(Dispatchers.Default) {
            val byOwner = if (incoming.size > 1) friends.associateBy { it.uid } else null
            val byId = momentIndex.value
            incoming.map { m ->
                val friend = if (byOwner == null) friends.firstOrNull { it.uid == m.userUid } else byOwner[m.userUid]
                val prior = byId[m.id]
                val name = when {
                    m.userUid == own.uid -> own.displayName
                    friend != null && friend.displayName != friend.uid -> friend.displayName
                    else -> m.userName.takeUnless { it == m.userUid }.orEmpty()
                }.ifBlank { prior?.userName.orEmpty() }.ifBlank { m.userUid }
                val fallback = friend?.avatarUrl.orEmpty().ifBlank { m.userAvatarUrl }
                    .ifBlank { prior?.userAvatarUrl.orEmpty() }
                val avatar = when {
                    m.userUid == own.uid -> own.profilePictureUrl
                    avatarAccount != null -> profiles.source(avatarAccount, m.userUid, fallback).url
                    else -> fallback
                }
                if (m.userName == name && m.userAvatarUrl == avatar) m else m.copy(userName = name, userAvatarUrl = avatar).decodedFrom(m)
            }
        }
    }

    private fun enrichMomentNames(account: String, records: List<Moment>) {
        val missing = records.filter { it.userName.isBlank() || it.userName == it.userUid }.map { it.userUid }.distinct()
        if (missing.isEmpty()) return
        viewModelScope.launch {
            val profiles = LocketApplication.instance.avatarProfiles
            val avatarAccount = profiles.account()?.takeIf { it.uid == account } ?: return@launch
            val names = apiClient.resolveUserNames(missing)
            if (!activeAccount(account) || !profiles.isActive(avatarAccount) || names.isEmpty()) return@launch
            momentWriteLock.withLock {
                if (!activeAccount(account)) return@withLock
                val updated = _moments.value.map { m ->
                    val name = names[m.userUid]
                    if (name != null && (m.userName.isBlank() || m.userName == m.userUid)) {
                        val avatar = profiles.source(avatarAccount, m.userUid, name.second.ifBlank { m.userAvatarUrl }).url
                        m.copy(userName = name.first, userAvatarUrl = avatar).decodedFrom(m)
                    } else m
                }
                if (updated != _moments.value) {
                    persistMoments(account, updated)
                }
            }
        }
    }

    private suspend fun persistMoments(account: String, updated: List<Moment>, tombstones: Set<String> = emptySet()) {
        val before = _moments.value
        val changed = updated != before
        val widgetChanged = before.firstOrNull() != updated.firstOrNull() || !sessionManager.hasWidgetMoment(account)
        if (!changed && tombstones.isEmpty() && !widgetChanged) return
        cache.saveMomentChanges(account, before, updated, tombstones)
        if (!activeAccount(account)) return
        if (changed) {
            val previous = momentIndex.value
            val updates = updated.filter { previous[it.id] != it }
            val kept = updated.mapTo(HashSet()) { it.id }
            publishMomentDelta(account, MomentDelta(updated, updates, before.mapNotNullTo(HashSet()) { it.id.takeUnless(kept::contains) }))
        }
        if (widgetChanged || changed || tombstones.isNotEmpty()) LocketWidgetUpdater.updateAll(LocketApplication.instance)
    }

    private suspend fun mergeMoments(
        account: String,
        incoming: List<Moment>,
        tombstones: Set<String> = emptySet(),
        outdated: Set<String> = emptySet(),
        live: Boolean = false,
        fromWidgetCache: Boolean = false
    ) {
        cacheReady.await()
        cacheClearJob?.join()
        momentWriteLock.withLock {
            if (!activeAccount(account)) return
            // Firestore DOCUMENT_DELETE (not a bounded-query removal).
            tombstones.forEach { rememberDeletedMoment(account, it) }
            if (tombstones.isNotEmpty()) _cachedChatAttachments.update { it - tombstones }
            if (live) historyReads.invalidate(incoming, tombstones)
            val accepted = if (outdated.isEmpty()) incoming else incoming.filter { it.id !in outdated }
            if (!fromWidgetCache) LocketApplication.instance.momentBadgeStore.record(account, accepted.filterNot { it.groupConversationOnly }, deletedMomentIds)
            val current = _moments.value
            val deleted = deletedMomentIds.toSet()
            val hidden = hiddenFriendUids.toSet()
            val index = momentIndex.value
            val cold = accepted.mapNotNullTo(HashSet()) { if (index[it.id] == null && it.id !in deleted) it.id else null }
            val persisted = if (cold.isEmpty()) emptyMap() else cache.momentsByIds(cold)
            if (!activeAccount(account)) return
            val delta = withContext(Dispatchers.Default) {
                mergeMomentDelta(current, accepted, tombstones, deleted, hidden, persisted)
            }
            if (!activeAccount(account)) return
            val changed = delta.moments !== current
            val widgetChanged = current.firstOrNull() != delta.moments.firstOrNull() ||
                !sessionManager.hasWidgetMoment(account)
            if (!changed && delta.deleted.isEmpty() && !widgetChanged) return
            withContext(kotlinx.coroutines.NonCancellable) {
                cache.applyMomentChanges(account, delta.upserts.filter { it != persisted[it.id] }, delta.deleted, delta.moments.firstOrNull(), widgetChanged)
                if (activeAccount(account)) {
                    if (changed) publishMomentDelta(account, delta)
                    if (changed || widgetChanged || tombstones.isNotEmpty()) LocketWidgetUpdater.updateAll(LocketApplication.instance)
                    if (tombstones.isNotEmpty() && LocketWidgetUpdater.hasDisplayedDeletion(LocketApplication.instance, account, tombstones)) {
                        com.locket.app.widget.WidgetRefreshJob.schedule(LocketApplication.instance, immediate = true, automatic = true)
                    }
                }
            }
        }
    }

    private suspend fun removeMomentsFromCache(
        account: String,
        tombstones: Set<String> = emptySet(),
        hiddenOwner: String? = null,
        predicate: (Moment) -> Boolean
    ) {
        cacheReady.await()
        cacheClearJob?.join()
        momentWriteLock.withLock {
            if (activeAccount(account)) {
                if (hiddenOwner != null) {
                    _cachedChatAttachments.update { rows -> rows.filterValues { it.userUid != hiddenOwner } }
                    cache.deleteMomentsByOwner(account, hiddenOwner)
                }
                if (tombstones.isNotEmpty()) _cachedChatAttachments.update { it - tombstones }
                val updated = withContext(Dispatchers.Default) { _moments.value.filterNot(predicate) }
                if (activeAccount(account)) persistMoments(account, updated, tombstones)
            }
        }
    }

    fun loadOlderMoments() = loadOlderMoments(48)

    /** Fetch up to three 24-row server pages, counting newly visible IDs rather
     * than raw rows. Cache hits still take priority over additional network reads.
     * With a friend selected, pages come from that friend's filtered history
     * with its own cursor; the shared feed cursor is left untouched. */
    private fun loadOlderMoments(minResults: Int) {
        val selection = _selectedFriend.value?.uid
        val friendState = selection?.let { friendHistory.getOrPut(it) { FriendHistory() } }
        if (!_isLoggedIn.value || _historyLoading.value) return
        if (friendState != null && !friendState.hasMore) return
        if (friendState == null && !_historyHasMore.value) return
        // A manual retry after a stall gets a fresh duplicate-window budget;
        // paging still resumes from the saved per-friend cursor.
        if (_historyProblem.value is HistoryPagingProblem.Stalled) friendState?.duplicateWindows = 0
        _historyLoading.value = true
        _historyProblem.value = null
        val account = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        fun active() = activeAccount(account) && sessionManager.avatarGeneration == generation
        historyJob = viewModelScope.launch {
            try {
                cacheReady.await()
                if (!active()) return@launch
                cacheClearJob?.join()
                if (!active() || loadCachedHistory(account, ownOnly = false) || !active()) return@launch
                if (friendState == null && !serverFeedHasMore) return@launch
                var added = 0
                var requests = 0
                val seenCursors = HashSet<LocketApiClient.HistoryCursor?>()
                while (active() && (friendState?.hasMore ?: serverFeedHasMore) && _historyProblem.value == null &&
                    _selectedFriend.value?.uid == selection && requests < 3 && added < minResults.coerceIn(1, 48)) {
                    currentCoroutineContext().ensureActive()
                    val cursor = friendState?.cursor ?: historyCursor
                    if (!seenCursors.add(cursor)) {
                        _historyProblem.value = HistoryPagingProblem.Stalled("Phân trang lịch sử bị lặp; hãy thử lại")
                        break
                    }
                    requests++
                    val count = historyReads.track { outdated ->
                        val page = apiClient.fetchHistoryPage(cursor, friendUid = selection).getOrThrow()
                        if (!active()) return@track 0
                        val friends = _friends.value.associateBy { it.uid }
                        val incoming = page.moments.map { m ->
                            val friend = friends[m.userUid]
                            when {
                                m.userUid == account -> m.copy(userName = _currentUser.value.displayName.ifBlank { "Bạn" },
                                    userAvatarUrl = _currentUser.value.profilePictureUrl)
                                friend != null -> m.copy(userName = friend.displayName.ifBlank { m.userName }, userAvatarUrl = friend.avatarUrl.ifBlank { m.userAvatarUrl })
                                else -> m
                            }
                        }
                        val resolved = knownMomentNames(incoming)
                        if (!active()) return@track 0
                        val index = momentIndex.value
                        val candidates = resolved.asSequence()
                            .filter { it.id !in outdated && index[it.id] == null }.map { it.id }.toSet()
                        mergeMoments(account, resolved, outdated = outdated)
                        if (!active()) return@track 0
                        enrichMomentNames(account, resolved)
                        val next = page.nextPageToken
                        if (next == null && page.partial) {
                            _historyProblem.value = HistoryPagingProblem.Failure("Phản hồi lịch sử chưa đầy đủ")
                        } else if (next != null && next in seenCursors) {
                            _historyProblem.value = HistoryPagingProblem.Stalled("Máy chủ trả lại con trỏ lịch sử đã đọc")
                        } else {
                            if (friendState != null && selection != null) {
                                if (active()) {
                                    friendState.cursor = next
                                    friendState.hasMore = next != null
                                    if (next == null) _friendHistoryExhausted.value += selection
                                }
                            } else {
                                historyCursor = next
                                serverFeedHasMore = next != null
                                publishHistoryAvailability()
                                cache.recordPaging(account, "history", exhausted = next == null)
                            }
                            if (active()) cache.touchProfiles(account, resolved.map { it.userUid })
                        }
                        val updated = momentIndex.value
                        candidates.count { id ->
                            val moment = updated[id]
                            id !in outdated && moment != null && moment.thumbnailUrl.isNotBlank() &&
                                (selection == null || moment.userUid == selection)
                        }
                    }
                    added += count
                }
                if (added > 0) friendState?.duplicateWindows = 0
                // A sparse or duplicate-only window must not trigger an
                // unbounded chain of automatic requests from a near-end grid.
                if (active() && requests == 3 && added == 0 &&
                    _historyProblem.value == null && _selectedFriend.value?.uid == selection) {
                    if (friendState == null) {
                        if (serverFeedHasMore) {
                            _historyProblem.value = HistoryPagingProblem.Stalled("Chưa tìm thấy thêm ảnh phù hợp; hãy thử lại")
                        }
                    } else if (friendState.hasMore && ++friendState.duplicateWindows >= 20) {
                        // 20 duplicate-only windows are 1,440 filtered rows
                        // already known; stop the automatic chain here and let
                        // a manual retry continue from the saved cursor.
                        _historyProblem.value = HistoryPagingProblem.Stalled("Chưa tìm thấy thêm ảnh phù hợp; hãy thử lại")
                    }
                    // Otherwise the problem stays clear on purpose: the
                    // near-end grid retriggers loadOlderMoments when loading
                    // flips off, so filtered paging walks past already-known
                    // rows by itself instead of dead-ending on a banner.
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (active()) _historyProblem.value = HistoryPagingProblem.Failure(e.localizedMessage ?: "Không tải được ảnh cũ")
            } finally {
                if (active()) _historyLoading.value = false
            }
        }
    }

    private val _selectedFriend = MutableStateFlow<Friend?>(null)
    val selectedFriend: StateFlow<Friend?> = _selectedFriend.asStateFlow()

    val filteredMoments: StateFlow<List<Moment>> = combine(_moments, _momentIndex, _selectedFriend) { moments, index, friend ->
        if (friend == null) moments else index.byOwner(friend.uid)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _moments.value)

    internal enum class SocialLoad { Loading, Ready, Failed }

    private val _friendsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val friendsLoad = _friendsLoad.asStateFlow()
    private val _conversationsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val conversationsLoad = _conversationsLoad.asStateFlow()
    private val _groupsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val groupsLoad = _groupsLoad.asStateFlow()

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    // Shared account-scoped group snapshot: never reset it on tab navigation.
    private val groupCacheType = object : com.google.gson.reflect.TypeToken<List<JsonObject>>() {}.type
    private val _groupRows = MutableStateFlow<List<JsonObject>?>(
        sessionManager.readAux(sessionManager.currentUser.uid, "groups")?.let {
            readAuxList<JsonObject>(sessionManager.currentUser.uid, "groups", groupCacheType)
        }
    )
    internal val groupRows = _groupRows.asStateFlow()
    // Only conversations the user actually opened; no background message downloads.
    internal data class GroupChatRam(val records: List<JsonObject>, val cursor: Long?)
    private val groupChatRam = LinkedHashMap<String, GroupChatRam>()

    internal fun cachedGroupChat(owner: String, id: String?): GroupChatRam? {
        if (id == null || !activeAccount(owner) ||
            _groupRows.value.orEmpty().none { it.get("id")?.takeIf { value -> value.isJsonPrimitive }?.asString == id }) return null
        return groupChatRam[id]
    }

    internal fun rememberGroupChat(owner: String, id: String, records: List<JsonObject>, cursor: Long?) {
        if (!activeAccount(owner) || _groupRows.value.orEmpty().none { it.get("id")?.takeIf { value -> value.isJsonPrimitive }?.asString == id }) return
        // Don't retain a partially truncated history with the wrong pagination cursor.
        groupChatRam.remove(id)
        if (records.size > 100) return
        if (records.isNotEmpty()) groupChatRam[id] = GroupChatRam(records, cursor)
        while (groupChatRam.size > 3) groupChatRam.remove(groupChatRam.keys.first())
    }

    internal fun forgetGroupChat(owner: String, id: String) {
        if (activeAccount(owner)) groupChatRam.remove(id)
    }
    private val _unreadGroupIds = MutableStateFlow(groupUnreadIds(sessionManager.currentUser.uid, _groupRows.value.orEmpty()))
    internal val unreadGroupIds = _unreadGroupIds.asStateFlow()

    private fun groupUnreadIds(owner: String, rows: List<JsonObject>): Set<String> {
        if (owner.isBlank()) return emptySet()
        return rows.mapNotNullTo(mutableSetOf()) { row ->
            val id = row.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNullTo null
            val lastReadAt = sessionManager.readAux(owner, "group-read-through:$id")?.toLongOrNull() ?: 0L
            id.takeIf { isGroupUnread(row, owner, lastReadAt) }
        }
    }

    internal fun recordGroupRead(owner: String, id: String, shownThrough: Long) {
        if (!foreground || !activeAccount(owner) || shownThrough <= 0) return
        val key = "group-read-through:$id"
        val lastReadAt = sessionManager.readAux(owner, key)?.toLongOrNull() ?: 0L
        if (shownThrough <= lastReadAt) return
        sessionManager.writeAux(owner, key, shownThrough.toString())
        _unreadGroupIds.value = groupUnreadIds(owner, _groupRows.value.orEmpty())
    }
    private val _groupMemberProfiles = MutableStateFlow<Map<String, Friend>>(emptyMap())
    internal val groupMemberProfiles = _groupMemberProfiles.asStateFlow()
    private val groupProfileLock = Mutex()
    private val groupProfileAttempts = mutableMapOf<String, Long>()

    // Only called by a composed group surface, never by a worker or polling loop.
    // Cached profiles remain usable even when their owner is no longer a friend.
    internal suspend fun resolveGroupMemberProfiles(account: String, uids: Set<String>) = groupProfileLock.withLock {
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
    private val _groupEventVersion = MutableStateFlow(0L)
    internal val groupEventVersion = _groupEventVersion.asStateFlow()
    private val groupSyncLock = Mutex()
    private var groupListenJob: Job? = null

    internal suspend fun refreshGroupRows(account: String): Result<List<JsonObject>> = groupSyncLock.withLock {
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

    // Send-only write-ahead journal. Keep only the token, membership and text
    // fingerprint (no message body); unresolved sends are never replayed.
    private val groupSendLock = Mutex()
    private val groupSendJournalKey = "group-send-journal-v1"
    private data class GroupSendEntry(val token: String, val groupId: String, val membership: Long, val digest: String)

    // A recovery request is bound to the exact journal and session that
    // produced it. Explicit user confirmation retires local entries only.
    internal class GroupSendRecovery(
        val owner: String, val groupId: String, val generation: Long,
        internal val snapshot: String?, internal val tokens: Set<String>,
        val allEntries: Boolean
    ) : IllegalStateException("Có lệnh gửi nhóm chưa xác nhận")

    internal suspend fun retireGroupSends(recovery: GroupSendRecovery): Result<Unit> = groupSendLock.withLock {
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

    private fun groupSendEntries(owner: String): List<GroupSendEntry> {
        val rows = org.json.JSONArray(sessionManager.readAux(owner, groupSendJournalKey) ?: "[]")
        check(rows.length() <= 128) { "Nhật ký gửi nhóm không hợp lệ" }
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            GroupSendEntry(row.getString("token"), row.getString("group"), row.getLong("membership"), row.getString("digest"))
        }
    }

    private suspend fun saveGroupSendEntries(owner: String, generation: Long, rows: List<GroupSendEntry>): Boolean =
        withContext(Dispatchers.IO) {
            val json = org.json.JSONArray()
            rows.forEach { row ->
                json.put(org.json.JSONObject().put("token", row.token).put("group", row.groupId)
                    .put("membership", row.membership).put("digest", row.digest))
            }
            sessionManager.writeAuxDurably(owner, generation, groupSendJournalKey, json.toString())
        }

    private fun groupWireString(row: JsonObject, key: String): String? =
        row.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }

    private fun currentGroupMembership(owner: String, groupId: String, rows: List<JsonObject>): Long? {
        val group = rows.firstOrNull { groupWireString(it, "id") == groupId } ?: return null
        if (group.get("removed_at")?.let { !it.isJsonNull } == true) return null
        val member = group.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.firstOrNull { it.isJsonObject && groupWireString(it.asJsonObject, "user_id") == owner }
            ?.asJsonObject ?: return null
        return member.get("joined_at")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull()?.takeIf { it > 0 }
    }

    internal suspend fun sendGroupText(owner: String, groupId: String, content: String, reply: Moment? = null): Result<JsonObject> =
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

    internal suspend fun reconcileGroupSends(owner: String, groupId: String, messages: List<JsonObject>) {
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

    internal fun requestGroupRefresh() {
        val account = sessionManager.currentUser.uid
        if (foreground && activeAccount(account) && account.isNotBlank()) {
            viewModelScope.launch { refreshGroupRows(account) }
        }
    }

    private fun startGroupListener(account: String) {
        if (groupListenJob?.isActive == true) return
        groupListenJob = viewModelScope.launch {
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
                    android.util.Log.w("LocketGroups", "Group listener disconnected: " + e.javaClass.simpleName)
                }
                if (foreground && activeAccount(account)) {
                    kotlinx.coroutines.delay(retry)
                    retry = (retry * 2).coerceAtMost(30_000L)
                }
            }
        }
    }

    // Tin nhan that cua cuoc tro chuyen dang mo (Room cache-first + sync tu Firestore).
    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()
    data class PendingChat(val token: String, val receiver: String, val text: String, val createdAt: Long, val acknowledged: Boolean = false, val failed: Boolean = false)
    private val _pendingChat = MutableStateFlow<List<PendingChat>>(emptyList())
    val pendingChat = _pendingChat.asStateFlow()
    // Lock per account and moment, across Home recomposition/navigation.
    private val _sendingMomentReplies = MutableStateFlow<Set<Pair<String, String>>>(emptySet())
    val sendingMomentReplies = _sendingMomentReplies.asStateFlow()

    private fun tryBeginMomentReply(key: Pair<String, String>): Boolean {
        while (true) {
            val current = _sendingMomentReplies.value
            if (key in current) return false
            if (_sendingMomentReplies.compareAndSet(current, current + key)) return true
        }
    }

    private fun reconcilePending(friendUid: String, messages: List<ChatMessage>) {
        if (_pendingChat.value.isEmpty()) return
        _pendingChat.update { rows -> reconcilePendingChat(rows, friendUid, messages) }
    }

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _isChatLoading = MutableStateFlow(false)
    val isChatLoading: StateFlow<Boolean> = _isChatLoading.asStateFlow()

    private var chatMessagesJob: Job? = null
    private var chatAttachmentsJob: Job? = null
    private val _cachedChatAttachments = MutableStateFlow<Map<String, Moment>>(emptyMap())
    internal val cachedChatAttachments = _cachedChatAttachments.asStateFlow()
    private val chatStart = MutableStateFlow(LocketCache.ChatCursor(Long.MIN_VALUE, ""))
    private var chatHasOlderCache = false
    private val chatTombstones = mutableMapOf<String, MutableSet<String>>()

    private fun publishChatPagination(conversationId: String) {
        _chatHasMoreOlder.value = chatHasOlderCache ||
            !chatPagination.containsKey(conversationId) || chatNextPageToken != null
    }

    private suspend fun applyChatDelta(account: String, conversationId: String, messages: List<ChatMessage>, deleted: Set<String> = emptySet()) {
        val excluded = chatTombstones.getOrPut(conversationId) { mutableSetOf() }
        excluded.addAll(deleted)
        val accepted = if (excluded.isEmpty()) messages else messages.filter { it.id !in excluded }
        withContext(kotlinx.coroutines.NonCancellable) {
            cache.applyChatChanges(account, conversationId, accepted, deleted)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeOpenChat(account: String, conversationId: String) =
        chatStart.flatMapLatest { cache.observeChatMessages(conversationId, it) }
            .onEach { if (activeAccount(account) && _activeConversationId.value == conversationId) {
                _chatMessages.value = it
                rememberChatRam(conversationId, it)
                recordDirectRead(account, conversationId, it)
                activeFriendUid?.let { friend -> reconcilePending(friend, it) }
                if (it.isNotEmpty()) _isChatLoading.value = false
            } }

    // Phan trang tin cu trong chat dang mo: token trang ke tiep cua
    // Firestore REST list (nextPageToken, null = het tin cu). Chi dat lai
    // khi mo chat moi; refresh/polling chi tai lai trang 1 (100 tin moi
    // nhat) nen khong cham vao token — tranh tai trung trang cu da tai.
    private var chatNextPageToken: String? = null
    private val _chatHasMoreOlder = MutableStateFlow(true)
    val chatHasMoreOlder: StateFlow<Boolean> = _chatHasMoreOlder.asStateFlow()
    private val _isLoadingOlderChat = MutableStateFlow(false)
    val isLoadingOlderChat: StateFlow<Boolean> = _isLoadingOlderChat.asStateFlow()
    private var chatOlderJob: Job? = null

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    private val _isLoggedIn = MutableStateFlow(sessionManager.isLoggedIn)
    val isLoggedInFlow: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    val isLoggedIn: Boolean
        get() = sessionManager.isLoggedIn


    fun selectFriend(friend: Friend?) {
        if (_selectedFriend.value?.uid != friend?.uid) {
            // A sparse result for the previous filter must not block the new one.
            if (_historyProblem.value is HistoryPagingProblem.Stalled) _historyProblem.value = null
        }
        _selectedFriend.value = friend
    }

    // Tra loi rieng 1 ban: bam vao moment cua ban do -> mo camera, gui chi cho ban do.
    // Dat truoc khi mo man hinh camera; camera tu xoa khi roi man hinh / dang xong / huy.
    private val _replyToFriend = MutableStateFlow<Friend?>(null)
    val replyToFriend: StateFlow<Friend?> = _replyToFriend.asStateFlow()

    fun setReplyToFriend(friend: Friend?) {
        _replyToFriend.value = friend
    }

    private val rewindLock = Mutex()

    internal suspend fun loadMonthlyRewind(account: String, month: java.time.YearMonth,
        zone: java.time.ZoneId, refresh: Boolean = false): List<Moment> = rewindLock.withLock {
        cacheReady.await()
        cacheClearJob?.join()
        check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
        val range = rewindMonthRange(month, zone)
        val eventKey = "${month}:${zone.id}"
        fun allowed(row: Moment): Boolean = row.id !in deletedMomentIds && row.userUid !in hiddenFriendUids
        val cached = momentWriteLock.withLock {
            check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
            cache.readRewind(account, eventKey).filter(::allowed)
        }
        if (!refresh && cached.isNotEmpty()) return@withLock cached
        // The server samples the feed; Room supplements it with real cached moments.
        // No server-side Rewind event is written, and no sample pollutes the history count.
        val sampled = apiClient.getSampledMoments(account, range.first, range.second, REWIND_MAX_MOMENTS).getOrThrow()
        momentWriteLock.withLock {
            check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
            val candidates = cache.rewindCandidates(account, range.first / 1000, range.second / 1000, REWIND_MAX_MOMENTS)
            val selected = finalizeRewindPicks((candidates + sampled).filter(::allowed),
                account, range.first, range.second)
            check(activeAccount(account)) { "Phiên đăng nhập đã thay đổi" }
            cache.saveRewind(account, eventKey, selected)
            selected
        }
    }

    internal fun observeOwnMomentCount(account: String): Flow<Int?> = flow {
        cacheReady.await()
        cacheClearJob?.join()
        if (account.isBlank() || !activeAccount(account)) emit(null)
        else emitAll(cache.observeOwnMomentCount(account))
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(null)
    }

    internal data class OwnStreakDisplay(val count: Int, val authoritative: Boolean)
    private data class StreakSnapshot(
        val owner: String,
        val fetchedDay: java.time.LocalDate,
        val streak: LocketApiClient.ServerStreak
    )
    private val displayStreak = MutableStateFlow<StreakSnapshot?>(null)
    private val streakReadLock = Mutex()
    private var streakDisplayJob: Job? = null
    private var lastStreakReadOwner: String? = null
    private var lastStreakReadAt = 0L

    private fun readStreakCache(owner: String): StreakSnapshot? = runCatching {
        val fields = sessionManager.readAux(owner, "server_streak_display_v1")?.split('|') ?: return@runCatching null
        require(fields.size == 3 || fields.size == 5)
        val count = fields[1].toInt()
        val last = fields[2].takeIf(String::isNotBlank)?.let(java.time.LocalDate::parse)
        require(count >= 0 && (count == 0 || last != null))
        val past = fields.getOrNull(3)?.toIntOrNull()?.takeIf { it > 0 }?.let { n ->
            fields.getOrNull(4)?.takeIf(String::isNotBlank)?.let {
                LocketApiClient.PastStreak(n, java.time.LocalDate.parse(it))
            }
        }
        StreakSnapshot(owner, java.time.LocalDate.parse(fields[0]), LocketApiClient.ServerStreak(count, last, past))
    }.getOrNull()

    private suspend fun fetchAndRememberServerStreak(owner: String): Result<LocketApiClient.ServerStreak> =
        streakReadLock.withLock {
            if (owner.isBlank() || !activeAccount(owner))
                return@withLock Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
            val result = apiClient.fetchServerStreak(owner)
            if (activeAccount(owner)) {
                result.onSuccess { streak ->
                    val day = java.time.LocalDate.now()
                    displayStreak.value = StreakSnapshot(owner, day, streak)
                    sessionManager.writeAux(owner, "server_streak_display_v1",
                        "$day|${streak.count}|${streak.lastUpdated ?: ""}|${streak.past?.count ?: ""}|${streak.past?.lastUpdated ?: ""}")
                    lastStreakReadOwner = owner
                    lastStreakReadAt = now()
                }
            }
            result
        }

    private fun refreshDisplayStreak(owner: String, force: Boolean = false) {
        if (owner.isBlank() || !foreground || !activeAccount(owner)) return
        if (!force && streakDisplayJob?.isActive == true) return
        val day = java.time.LocalDate.now()
        if (!force && lastStreakReadOwner == owner && displayStreak.value?.fetchedDay == day &&
            now() - lastStreakReadAt < 5 * 60_000L) return
        if (force) streakDisplayJob?.cancel()
        streakDisplayJob = viewModelScope.launch {
            fetchAndRememberServerStreak(owner)
        }
    }

    private fun invalidateDisplayStreak(owner: String) {
        if (!activeAccount(owner)) return
        streakDisplayJob?.cancel()
        streakDisplayJob = null
        displayStreak.value = null
        sessionManager.writeAux(owner, "server_streak_display_v1", null)
        lastStreakReadOwner = null
        lastStreakReadAt = 0L
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observeOwnStreak(account: String, today: java.time.LocalDate, zone: java.time.ZoneId): Flow<OwnStreakDisplay> = flow {
        cacheReady.await()
        cacheClearJob?.join()
        if (account.isBlank() || !activeAccount(account)) {
            emit(OwnStreakDisplay(0, false))
        } else {
            if (displayStreak.value?.owner != account) displayStreak.value = readStreakCache(account)
            refreshDisplayStreak(account)
            // Stop the local history streak query while a current authoritative
            // snapshot is available; re-subscribe only when a fallback is needed.
            emitAll(displayStreak.flatMapLatest { snapshot ->
                val server = snapshot?.takeIf { it.owner == account && it.fetchedDay == today }?.streak
                if (server == null || (server.lastUpdated?.isAfter(today) == true)) {
                    cache.observeOwnStreak(account, today, zone).map { OwnStreakDisplay(it, false) }
                } else {
                    val count = if (server.lastUpdated == today || server.lastUpdated == today.minusDays(1))
                        server.count else 0
                    flowOf(OwnStreakDisplay(count, true))
                }
            }.distinctUntilChanged())
        }
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(OwnStreakDisplay(0, false))
    }

    fun setForeground(active: Boolean) {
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
            com.locket.app.push.ActivePushChat.clear()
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

    private suspend fun applyFeed(
        account: String,
        records: List<Moment>,
        tombstones: Set<String> = emptySet(),
        outdated: Set<String> = emptySet(),
        live: Boolean = false
    ) {
        if (!activeAccount(account) || (records.isEmpty() && tombstones.isEmpty())) return
        val resolved = if (records.isEmpty()) emptyList() else knownMomentNames(records)
        mergeMoments(account, resolved, tombstones, outdated, live)
        if (!activeAccount(account)) return
        enrichMomentNames(account, resolved)
    }

    private suspend fun refreshFeedNow(account: String, force: Boolean = false) = feedSyncLock.withLock {
        if (!activeAccount(account)) return@withLock
        if (!force && lastFeedRefreshAt > 0 && now() - lastFeedRefreshAt < 10_000L) return@withLock
        _feedLoading.value = true
        _feedError.value = null
        try {
            // Read the same history collection as Listen, not the widget endpoint.
            historyReads.track { outdated ->
                val page = apiClient.fetchHistoryPage().getOrThrow()
                if (activeAccount(account)) {
                    applyFeed(account, page.moments, outdated = outdated)
                    if (!activeAccount(account)) return@track
                    lastFeedRefreshAt = now()
                    // Initialize pagination once from the same query; don't fetch page 1 twice.
                    if (historyCursor == null && serverFeedHasMore && historyJob?.isActive != true &&
                        (page.nextPageToken != null || !page.partial)) {
                        historyCursor = page.nextPageToken
                        serverFeedHasMore = page.nextPageToken != null
                        publishHistoryAvailability()
                        _historyProblem.value = null
                    }
                    val app = LocketApplication.instance
                    val before = app.momentBadgeStore.counts.value
                    app.momentBadgeStore.scan(apiClient, account, firstPage = page, unchanged = true)
                    if (app.momentBadgeStore.counts.value != before) LocketWidgetUpdater.updateAll(app)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (activeAccount(account)) _feedError.value = e.message ?: "Không tải được khoảnh khắc" }
        finally { if (activeAccount(account)) _feedLoading.value = false }
    }

    /** Hydrate the tapped widget's trusted local snapshot before opening the pager.
     * The widget refresh already fetched this row, so no duplicate network call
     * is needed on the normal path. Deleted/hidden rows remain excluded.
     */
    internal suspend fun prepareWidgetOpen(owner: String, targetId: String?, snapshot: Moment?): String? {
        cacheReady.await()
        cacheClearJob?.join()
        if (!activeAccount(owner)) return null
        if (targetId.isNullOrBlank()) {
            refreshFeedNow(owner, force = true)
            return _moments.value.firstOrNull()?.id
        }
        if (targetId in deletedMomentIds) return null
        if (_moments.value.none { it.id == targetId }) {
            val candidate = snapshot?.takeIf { it.id == targetId && it.userUid !in hiddenFriendUids }
                ?: cache.momentsByIds(listOf(targetId))[targetId]
            if (candidate != null && activeAccount(owner)) {
                mergeMoments(owner, listOf(candidate), live = true, fromWidgetCache = true)
            }
        }
        if (_moments.value.none { it.id == targetId }) refreshFeedNow(owner, force = true)
        return targetId.takeIf { activeAccount(owner) && _moments.value.any { row -> row.id == it } }
    }

    fun refreshFeed() {
        val account = sessionManager.currentUser.uid
        if (account.isNotBlank() && activeAccount(account) && feedRefreshJob?.isActive != true) {
            feedRefreshJob = viewModelScope.launch { refreshFeedNow(account, force = true) }
        }
    }

    private fun hasRealtimeNetwork(): Boolean {
        val manager = LocketApplication.instance.getSystemService(android.net.ConnectivityManager::class.java)
            ?: return true
        return manager.activeNetwork != null
    }

    // Only run while the foreground listener coroutine is alive. No radio
    // requests, alarms or wake locks are needed while waiting for connectivity.
    private suspend fun awaitRealtimeNetwork() {
        while (!hasRealtimeNetwork()) kotlinx.coroutines.delay(2_000L)
    }

    private fun startFeedListener() {
        val account = sessionManager.currentUser.uid
        if (!foreground || !cacheHydrated || !activeAccount(account) || account.isBlank() || feedListenJob?.isActive == true) return
        feedListenJob = viewModelScope.launch {
            var retry = 1_000L
            while (foreground && activeAccount(account)) {
                awaitRealtimeNetwork()
                try {
                    if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
                    apiClient.listenFeed(account).collect { delta ->
                        if (!activeAccount(account)) return@collect
                        applyFeed(account, delta.upserts, delta.deletedIds, live = true)
                        if (delta.ready) {
                            retry = 1_000L
                            _feedRealtime.value = true
                            _feedError.value = null
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
                catch (e: Exception) {
                    if (com.locket.app.api.slowListenRetry(e)) retry = 120_000L
                    android.util.Log.w("LocketListen", "Feed Listen disconnected: " + com.locket.app.api.listenDiagnostic(e))
                } finally { _feedRealtime.value = false }
                if (foreground && activeAccount(account)) {
                    if (hasRealtimeNetwork()) refreshFeedNow(account)
                    kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1))
                    retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
                }
            }
        }
    }

    private fun startChatListener(convId: String) {
        val account = sessionManager.currentUser.uid
        if (!foreground || !activeAccount(account)) return
        chatListenJob?.cancel()
        val pushChat = com.locket.app.push.ActivePushChat.Entry(account, convId)
        chatListenJob = viewModelScope.launch {
            var retry = 1_000L
            while (foreground && activeAccount(account) && _activeConversationId.value == convId) {
                awaitRealtimeNetwork()
                try {
                    if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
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
                                com.locket.app.push.ActivePushChat.set(pushChat)
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
                catch (e: Exception) { if (com.locket.app.api.slowListenRetry(e)) retry = 120_000L
                    android.util.Log.w("LocketListen", "Chat Listen disconnected: " + com.locket.app.api.listenDiagnostic(e)) }
                finally {
                    com.locket.app.push.ActivePushChat.clear(pushChat)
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

    private suspend fun publishFriends(account: String, records: List<Friend>) {
        if (!activeAccount(account)) return
        val app = LocketApplication.instance
        val avatarAccount = app.avatarProfiles.account()?.takeIf { it.uid == account } ?: return
        val friends = records.map { friend ->
            val url = app.avatarProfiles.source(avatarAccount, friend.uid, friend.avatarUrl).url
            if (url == friend.avatarUrl) friend else friend.copy(avatarUrl = url)
        }
        apiClient.seedUserNames(friends)
        com.locket.app.push.FriendRequestPushJob.reconcileAccepted(app, account, friends)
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
        if (avatarChanged && activeAccount(account)) LocketWidgetUpdater.updateAll(app, avatarNetwork = foreground)
        if (activeAccount(account)) prefetchAllFriendAvatars(friends)
    }

    private suspend fun refreshFriendsNow(account: String, refreshAvatars: Boolean = false) = friendsSyncLock.withLock {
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

    private fun startSocialListeners() {
        val account = sessionManager.currentUser.uid
        if (!foreground || !cacheHydrated || account.isBlank() || !activeAccount(account)) return
        startGroupListener(account)
        if (friendsListenJob?.isActive != true) friendsListenJob = viewModelScope.launch {
            var retry = 1_000L
            while (foreground && activeAccount(account)) {
                awaitRealtimeNetwork()
                try {
                    if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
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
                catch (e: Exception) { if (com.locket.app.api.slowListenRetry(e)) retry = 120_000L
                    android.util.Log.w("LocketListen", "Friends disconnected: " + com.locket.app.api.listenDiagnostic(e)) }
                finally { friendsLive = false }
                if (foreground && activeAccount(account)) {
                    if (hasRealtimeNetwork()) refreshFriendsNow(account)
                    kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1)); retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
                }
            }
        }
        if (inboxListenJob?.isActive != true) inboxListenJob = viewModelScope.launch {
            var retry = 1_000L
            while (foreground && activeAccount(account)) {
                awaitRealtimeNetwork()
                try {
                    if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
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
                            android.util.Log.i("LocketPush", "Friend request realtime snapshot ready")
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: LinkageError) { listenerLinkageFailure(e); retry = 120_000L }
                catch (e: Exception) { if (com.locket.app.api.slowListenRetry(e)) retry = 120_000L
                    android.util.Log.w("LocketListen", "Inbox disconnected: " + com.locket.app.api.listenDiagnostic(e)) }
                if (foreground && activeAccount(account)) {
                    if (hasRealtimeNetwork()) refreshIncomingFriendRequests()
                    kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1))
                    retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
                }
            }
        }
        if (conversationsListenJob?.isActive != true) conversationsListenJob = viewModelScope.launch {
            var retry = 1_000L
            while (foreground && activeAccount(account)) {
                awaitRealtimeNetwork()
                try {
                    if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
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
                                                LocketApplication.instance.notifyNewMessage(conv)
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
                catch (e: Exception) { if (com.locket.app.api.slowListenRetry(e)) retry = 120_000L
                    android.util.Log.w("LocketListen", "Conversations disconnected: " + com.locket.app.api.listenDiagnostic(e)) }
                finally { conversationsLive = false }
                if (foreground && activeAccount(account)) {
                    if (hasRealtimeNetwork()) refreshConversations(force = true)
                    kotlinx.coroutines.delay(retry + kotlin.random.Random.nextLong(0L, retry / 4 + 1)); retry = (retry * 2).coerceAtMost(if (retry >= 120_000L) 120_000L else 30_000L)
                }
            }
        }
    }

    fun syncAllData() {
        if (syncJob?.isActive == true) {
            syncAgain = true
            return
        }
        val account = sessionManager.currentUser.uid
        if (account.isBlank() || !_isLoggedIn.value) return
        startFeedListener()
        startSocialListeners()
        _feedLoading.value = true
        syncJob = viewModelScope.launch {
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
                        val birthdayAtStart = _currentUser.value.birthdayMdd
                        apiClient.fetchUserProfile(account).onSuccess { user ->
                            if (activeAccount(account)) {
                                val merged = mergeProfileBirthday(user, birthdayAtStart)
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

    /** Cached list remains visible; coalesce repeated screen-entry refreshes. */
    suspend fun refreshConversations(force: Boolean = true) {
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
            if (missing.isNotEmpty()) viewModelScope.launch {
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
    private fun mergeConversationFriend(live: Friend, cached: Friend?): Friend {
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

    /**
     * Mo 1 cuoc tro chuyen theo uid ban be: tim id that tu danh sach
     * conversations (Room), hien cache Room ngay, fetch tin that tu
     * Firestore, luu Room, danh dau da doc.
     * Chua co cuoc tro chuyen that (mo tu danh sach ban be) -> khong co id,
     * hien trang trong that; gui tin se tao cuoc tro chuyen tren server.
     */
    // An outgoing detail may be disposed after a push opened another peer.
    internal fun closeChatIfActive(friendUid: String) {
        if (activeFriendUid == friendUid) closeChat()
    }

    internal fun finishChatOpenMotion(friendUid: String) {
        if (activeFriendUid == friendUid) chatOpenMotionGate?.complete(Unit)
    }

    fun closeChat() {
        chatOpenMotionGate?.cancel(); chatOpenMotionGate = null
        com.locket.app.push.ActivePushChat.clear()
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

    fun openChat(friendUid: String, deferNetworkUntilSettled: Boolean = false) {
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
        chatOpenJob = viewModelScope.launch {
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
                chatStart.value = window?.first ?: LocketCache.ChatCursor(Long.MIN_VALUE, "")
                val first = kotlinx.coroutines.CompletableDeferred<List<ChatMessage>>()
                chatMessagesJob = viewModelScope.launch {
                    try {
                        observeOpenChat(account, id).collect { first.complete(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("LocketChat", "Cache observation failed: " + e.javaClass.simpleName)
                    } finally { first.cancel() }
                }
                chatAttachmentsJob = viewModelScope.launch {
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
                android.util.Log.w("LocketChat", "Unable to open conversation: " + e.javaClass.simpleName)
            } finally {
                if (activeFriendUid == friendUid) _isChatLoading.value = false
            }
        }
    }

    fun refreshChat(conversationId: String? = _activeConversationId.value) {
        val convId = conversationId ?: return
        if (_chatRealtime.value || chatPollJob?.isActive == true || chatOpenJob?.isActive == true || convId != _activeConversationId.value) return
        chatPollJob = viewModelScope.launch { fetchChatMessagesAndMarkRead(convId, incremental = true) }
    }

    private suspend fun fetchChatMessagesAndMarkRead(convId: String, resetPagination: Boolean = false, incremental: Boolean = false) {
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

    private fun recordDirectRead(owner: String, id: String, messages: List<ChatMessage>) {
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

    private fun applyDirectReadWatermark(owner: String, conversation: Conversation): Conversation {
        if (conversation.unreadCount <= 0) return conversation
        val readThrough = sessionManager.readAux(owner, "direct-read-through:${conversation.id}")?.toLongOrNull()
            ?: return conversation
        val latest = conversation.lastMessageAtMs
        return if (latest == null || latest <= readThrough) conversation.copy(unreadCount = 0) else conversation
    }

    // Called under chatSyncLock by REST and the existing listener.
    private suspend fun sendDirectReadReceipt(owner: String, id: String, messages: List<ChatMessage>) {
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

    // Real pending work, independent from camera/review composables. Never
    // inject a synthetic posted moment into the feed.
    data class MomentUploadFailure(val id: Long, val message: String, val mayHavePosted: Boolean, val showBanner: Boolean = true)
    private val uploadStore by lazy { MomentUploadStore(LocketApplication.instance.noBackupFilesDir) }
    private val uploadRestoreLock = Mutex()
    private var restoredUploadOwner: String? = null
    private val pendingUploads = ArrayDeque<StoredMomentUpload>()
    private val failedUploads = linkedMapOf<Long, StoredMomentUpload>()
    private var activeUpload: StoredMomentUpload? = null
    private var uploadJob: Job? = null
    private var uploadSequence = 0L
    private val _momentUploadFailures = MutableStateFlow<List<MomentUploadFailure>>(emptyList())
    val momentUploadFailures = _momentUploadFailures.asStateFlow()

    // UI-only projection of the durable journal; never enters Room, feed,
    // widget, streak or server history counts.
    internal enum class UploadPreviewStatus { SENDING, FAILED, CONFIRMED }
    internal data class UploadPreview(
        val id: Long, val owner: String, val thumbnail: java.io.File,
        val caption: String, val status: UploadPreviewStatus,
        val remoteUrl: String?, val canonicalId: String? = null,
        val mayHavePosted: Boolean = false
    ) {
        fun matches(moment: Moment): Boolean = moment.userUid == owner &&
            ((canonicalId != null && moment.id == canonicalId) ||
                (remoteUrl != null && moment.thumbnailUrl == remoteUrl))
    }
    private val _uploadPreviews = MutableStateFlow<List<UploadPreview>>(emptyList())
    internal val uploadPreviews = _uploadPreviews.asStateFlow()

    private fun publishUploadPreview(item: StoredMomentUpload, status: UploadPreviewStatus, canonicalId: String? = null) {
        if (!activeAccount(item.owner)) return
        val row = UploadPreview(item.id, item.owner, item.thumbnail, item.caption, status,
            item.thumbnailUrl, canonicalId, item.attemptedPost)
        _uploadPreviews.update { rows ->
            (rows.filterNot { it.id == item.id } + row)
                .filterNot { it.status == UploadPreviewStatus.CONFIRMED && _momentIndex.value.byOwner(it.owner).any(it::matches) }
                .sortedByDescending { it.id }
        }
    }

    private fun rememberQueuedUpload(item: StoredMomentUpload, message: String) {
        if (!activeAccount(item.owner)) return
        failedUploads[item.id] = item
        publishUploadPreview(item, UploadPreviewStatus.FAILED)
        _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } +
            MomentUploadFailure(item.id, message, item.attemptedPost, showBanner = false) }
    }

    private fun acceptOutboxUpdate(update: MomentOutboxUpdate) {
        val item = update.item
        if (!activeAccount(item.owner)) return
        if (update.sent) {
            failedUploads.remove(item.id)
            _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } }
            // Acknowledged by the worker, not inferred from a missing file.
            publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, update.canonicalId)
            refreshFeed()
        } else if (MomentOutboxJob.foregroundClaim(item.owner, item.id) == null &&
            failedUploads.containsKey(item.id)) {
            rememberQueuedUpload(item, item.failure ?: "Chưa gửi được. Hãy thử lại.")
        }
    }

    private fun removeUploadPreview(id: Long) {
        _uploadPreviews.update { rows -> rows.filterNot { it.id == id } }
    }

    private fun pruneConfirmedUploadPreviews(index: MomentIndex) {
        _uploadPreviews.update { rows -> rows.filterNot { row ->
            row.status == UploadPreviewStatus.CONFIRMED && index.byOwner(row.owner).any(row::matches)
        } }
    }

    internal fun prepareMomentThumbnail(
        bitmap: Bitmap,
        original: ByteArray? = null,
        onStats: ((PhotoEncodingStats) -> Unit)? = null
    ): Deferred<ByteArray> =
        viewModelScope.async(Dispatchers.Default) { encodeMomentThumbnail(bitmap, original, onStats) }

    private suspend fun restoreUploadsLocked(owner: String) {
        if (restoredUploadOwner == owner || !activeAccount(owner)) return
        MomentOutboxJob.gate.withLock {
            val saved = withContext(Dispatchers.IO) { uploadStore.read(owner) }
            if (!activeAccount(owner)) return@withLock
            restoredUploadOwner = owner
            for (item in saved) {
                uploadSequence = maxOf(uploadSequence, item.id)
                if (item.confirmed) continue
                rememberQueuedUpload(item, item.failure ?: if (item.attemptedPost)
                    "Chưa xác nhận lần đăng trước." else "Ảnh đang chờ gửi.")
            }
            if (saved.any { !it.attemptedPost && !it.confirmed && it.restoreDate == null }) {
                MomentOutboxJob.schedule(LocketApplication.instance, owner)
            }
        }
    }

    private fun restoreMomentUploads() {
        val owner = sessionManager.currentUser.uid
        if (owner.isBlank() || !activeAccount(owner)) return
        viewModelScope.launch {
            uploadRestoreLock.withLock { restoreUploadsLocked(owner) }
        }
    }

    private val _streakRecoveryRevision = MutableStateFlow(0)
    val streakRecoveryRevision = _streakRecoveryRevision.asStateFlow()

    internal data class RecoveryCandidate(val date: Int, val count: Int)

    internal suspend fun fetchRecoveryCandidate(owner: String): Result<RecoveryCandidate?> {
        if (owner.isBlank() || !activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        val result = fetchAndRememberServerStreak(owner)
        if (!activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        return result.map { streak ->
            // Server metadata is authoritative; never hide a candidate using
            // legacy local success flags or retained moment history.
            streakRecoveryDate(java.time.LocalDate.now(), streak.count, streak.lastUpdated)
                ?.let { RecoveryCandidate(it, streak.count) }
        }
    }

    internal suspend fun enqueueMoment(
        bitmap: Bitmap,
        caption: String,
        recipients: List<String>,
        videoFile: File?,
        preparedThumbnail: Deferred<ByteArray>?,
        overlaysJson: String = "[]",
        restoreDate: Int? = null,
        selfOnly: Boolean = false,
        expectedOwner: String? = null,
        groupId: String? = null,
        originalPhoto: ByteArray? = null
    ): MomentSendOutcome? {
        val firstAttempt = uploadRestoreLock.withLock {
            val owner = sessionManager.currentUser.uid
            if (owner.isBlank() || !activeAccount(owner) || (expectedOwner != null && expectedOwner != owner)) return@withLock null
            com.locket.app.api.MomentAudience.validate(owner, recipients, selfOnly, groupId)
            require(groupId == null || restoreDate == null) { "Không thể dùng bài nhóm để khôi phục chuỗi" }
            require(restoreDate == null || recipients.isEmpty()) { "Khôi phục chuỗi chỉ hỗ trợ Tất cả hoặc Tôi" }
            restoreUploadsLocked(owner)
            if (!activeAccount(owner) ||
                pendingUploads.size + failedUploads.size + (if (activeUpload != null) 1 else 0) >= 8) return@withLock null
            if (restoreDate != null) {
                check(videoFile == null && restoreDate == fetchRecoveryCandidate(owner).getOrThrow()?.date) { "Ngày khôi phục không còn phù hợp" }
                check(activeUpload?.restoreDate != restoreDate && pendingUploads.none { it.restoreDate == restoreDate } && failedUploads.values.none { it.restoreDate == restoreDate }) { "Ảnh khôi phục ngày này đã có trong hàng đợi" }
            }
            UploadCaption.validate(caption, overlaysJson)
            if (videoFile != null) check(videoFile.length() in 1L..com.locket.app.model.MomentVideoLimits.MAX_BYTES) { "Video không hợp lệ hoặc vượt quá 100 MB" }
            val bytes = if (videoFile == null) {
                // A reviewed payload must never silently change after preview.
                preparedThumbnail?.await()
                    ?: withContext(Dispatchers.Default) { encodeMomentThumbnail(bitmap, originalPhoto) }
            } else withContext(Dispatchers.Default) { encodeVideoMomentThumbnail(bitmap) }
            if (!activeAccount(owner)) return@withLock null
            uploadSequence = maxOf(uploadSequence + 1, System.currentTimeMillis())
            val id = uploadSequence
            // Once disk commit starts, finish the handoff even if the review
            // composable is disposed. An accepted job must not get stranded.
            withContext(kotlinx.coroutines.NonCancellable) {
                // Register ownership before the durable job can be seen by the worker.
                val completion = MomentOutboxJob.claim(owner, id)
                val item = try {
                    // A journal scan may clean an incomplete directory. Serialize the
                    // initial file commit with every worker scan and media transfer.
                    MomentOutboxJob.gate.withLock {
                        withContext(Dispatchers.IO) {
                            uploadStore.create(id, owner, videoFile, caption, recipients.toList(), overlaysJson, restoreDate, selfOnly, groupId) { output ->
                                output.write(bytes)
                            }
                        }
                    }
                } catch (e: Exception) {
                    MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    throw e
                }
                if (!activeAccount(owner)) {
                    MomentOutboxJob.gate.withLock {
                        withContext(Dispatchers.IO) { uploadStore.remove(item) }
                    }
                    MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    null
                } else {
                    if (!hasRealtimeNetwork() && restoreDate == null) {
                        rememberQueuedUpload(item, "Không có mạng. Ảnh đang chờ gửi.")
                        MomentOutboxJob.finish(owner, id, MomentSendOutcome.QUEUED)
                    } else {
                        pendingUploads.addLast(item)
                        publishUploadPreview(item, UploadPreviewStatus.SENDING)
                        drainMomentUploads()
                    }
                    if (restoreDate == null) MomentOutboxJob.schedule(LocketApplication.instance, owner, newJob = true)
                    completion
                }
            }
        } ?: return null
        // The journal lock is released before waiting for the network.
        return firstAttempt.await()
    }

    fun retryMomentUpload(id: Long) {
        viewModelScope.launch {
            uploadRestoreLock.withLock {
                MomentOutboxJob.gate.withLock operation@{
                    val previous = failedUploads[id] ?: return@operation
                    if (!activeAccount(previous.owner)) return@operation
                    val item = withContext(Dispatchers.IO) {
                        uploadStore.read(previous.owner).firstOrNull { it.id == id }
                    } ?: run {
                        failedUploads.remove(id)
                        removeUploadPreview(id)
                        _momentUploadFailures.update { rows -> rows.filterNot { it.id == id } }
                        return@operation
                    }
                    // An ambiguous restore may already have posted even if the
                    // streak has not advanced. Never replay it merely on user retry.
                    if (item.restoreDate != null && item.attemptedPost) {
                        val current = fetchAndRememberServerStreak(item.owner)
                        if (!activeAccount(item.owner)) return@operation
                        _streakRecoveryRevision.update { it + 1 }
                        val day = java.time.LocalDate.parse(item.restoreDate.toString(), java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                        val last = current.getOrNull()?.lastUpdated
                        val message = if (last != null && !last.isBefore(day))
                            "Chuỗi trên máy chủ đã cập nhật; không gửi lại ảnh khôi phục."
                        else "Chưa xác nhận được lần gửi trước; không gửi lại để tránh đăng trùng."
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = message, showBanner = true) else it } }
                        return@operation
                    }
                    if (item.attemptedPost) {
                        val result = apiClient.fetchHistoryPage(ownOnly = true)
                        if (!activeAccount(item.owner)) return@operation
                        val page = result.getOrNull()
                        if (page == null) {
                            _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = "Không kiểm tra được lịch sử; hãy thử lại khi có mạng.", showBanner = true) else it } }
                            return@operation
                        }
                        val existing = page.moments.firstOrNull { it.userUid == item.owner && item.thumbnailUrl != null && it.thumbnailUrl == item.thumbnailUrl }
                        if (existing != null) {
                            item.confirmed = true
                            publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, existing.id)
                            withContext(Dispatchers.IO) { uploadStore.save(item); uploadStore.remove(item) }
                            failedUploads.remove(id)
                            _momentUploadFailures.update { rows -> rows.filterNot { it.id == id } }
                            refreshFeed()
                            return@operation
                        }
                        // A missing recent page entry is not proof the mutation failed.
                        // Do not replay a potentially successful non-idempotent POST.
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = "Chưa xác nhận được lần gửi trước; không gửi lại để tránh đăng trùng.", showBanner = true) else it } }
                        return@operation
                    }
                    // A retry is explicit. Keep the attemptedPost marker until a
                    // successful server response, so a second interruption is safe.
                    try {
                        item.failure = null
                        withContext(Dispatchers.IO) { uploadStore.save(item) }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        item.failure = e.message ?: "Không lưu được trạng thái gửi lại"
                        _momentUploadFailures.update { rows -> rows.map { if (it.id == id) it.copy(message = item.failure!!, showBanner = true) else it } }
                        return@operation
                    }
                    if (!activeAccount(item.owner)) return@operation
                    failedUploads.remove(id)
                    _momentUploadFailures.update { list -> list.filterNot { it.id == id } }
                    MomentOutboxJob.claim(item.owner, item.id)
                    pendingUploads.addLast(item)
                    publishUploadPreview(item, UploadPreviewStatus.SENDING)
                    if (item.restoreDate == null) MomentOutboxJob.schedule(LocketApplication.instance, item.owner, newJob = true)
                    drainMomentUploads()
                }
            }
        }
    }

    fun discardMomentUpload(id: Long) {
        viewModelScope.launch {
            uploadRestoreLock.withLock {
                MomentOutboxJob.gate.withLock operation@{
                    val item = failedUploads[id] ?: return@operation
                    if (!activeAccount(item.owner)) return@operation
                    val removed = withContext(Dispatchers.IO) { uploadStore.remove(item) }
                    if (removed) {
                        failedUploads.remove(id)
                        removeUploadPreview(id)
                        _momentUploadFailures.update { list -> list.filterNot { it.id == id } }
                    }
                }
            }
        }
    }

    private fun drainMomentUploads() {
        if (uploadJob?.isActive == true) return
        uploadJob = viewModelScope.launch {
            try {
                while (pendingUploads.isNotEmpty()) {
                    val queued = pendingUploads.removeFirst()
                    activeUpload = queued
                    var outcome = MomentSendOutcome.QUEUED
                    try {
                        MomentOutboxJob.gate.withLock {
                            if (!activeAccount(queued.owner)) return@withLock
                            val item = withContext(Dispatchers.IO) {
                                uploadStore.read(queued.owner).firstOrNull { it.id == queued.id }
                            } ?: run {
                                removeUploadPreview(queued.id)
                                return@withLock
                            }
                            activeUpload = item
                            if (item.attemptedPost) {
                                rememberQueuedUpload(item, "Chưa xác nhận lần đăng trước.")
                                return@withLock
                            }
                            try {
                                if (!hasRealtimeNetwork()) error("Không có mạng. Ảnh đang chờ gửi.")
                                val canonicalId = uploadQueuedMoment(item)
                                item.confirmed = true
                                outcome = MomentSendOutcome.SENT
                                // A real server acknowledgement ends the visible attempt.
                                val cleanup = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                                    runCatching {
                                        uploadStore.save(item)
                                        uploadStore.remove(item)
                                    }
                                }
                                if (cleanup.isFailure) android.util.Log.w("LocketUpload", "Confirmed journal cleanup failed")
                                if (activeAccount(item.owner)) {
                                    failedUploads.remove(item.id)
                                    _momentUploadFailures.update { rows -> rows.filterNot { it.id == item.id } }
                                    publishUploadPreview(item, UploadPreviewStatus.CONFIRMED, canonicalId)
                                    refreshFeed()
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                if (item.confirmed) {
                                    if (activeAccount(item.owner)) refreshFeed()
                                } else {
                                    item.failure = com.locket.app.api.safeMomentDiagnostic(
                                        e.message ?: "Không gửi được khoảnh khắc")
                                    withContext(Dispatchers.IO) { runCatching { uploadStore.save(item) } }
                                    rememberQueuedUpload(item, checkNotNull(item.failure))
                                }
                            }
                        }
                    } finally {
                        activeUpload = null
                        MomentOutboxJob.finish(queued.owner, queued.id, outcome)
                    }
                }
            } finally {
                // Process/VM shutdown must not leave an in-memory claim blocking the outbox.
                pendingUploads.forEach { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
            }
        }
    }

    private suspend fun uploadQueuedMoment(item: StoredMomentUpload): String? {
        com.locket.app.api.MomentAudience.validate(item.owner, item.recipients, item.selfOnly, item.groupId)
        val caption = UploadCaption.validate(item.caption, item.overlaysJson)
        check(activeAccount(item.owner) && apiClient.ensureFreshToken() && activeAccount(item.owner)) { "Phiên đăng nhập không hợp lệ" }
        val recovery = item.restoreDate?.let { date ->
            // Preserve the reviewed audience (all friends or self-only).
            check(item.recipients.isEmpty() && item.groupId == null && !item.hasVideo) {
                "Yêu cầu khôi phục không hợp lệ; hãy hủy và chọn lại ảnh"
            }
            checkNotNull(fetchRecoveryCandidate(item.owner).getOrThrow()?.takeIf { it.date == date }) {
                "Ngày khôi phục không còn phù hợp"
            }
        }
        uploadMomentMedia(LocketApplication.instance, apiClient, uploadStore, item) { activeAccount(item.owner) }
        check(activeAccount(item.owner)) { "Phiên đăng nhập đã thay đổi" }
        val today = todayYyyymmdd()
        val streak = today.takeIf { item.restoreDate == null && sessionManager.streakLastUpdatedYyyymmdd != it }
        check(apiClient.ensureFreshToken() && activeAccount(item.owner)) { "Phiên đăng nhập không hợp lệ" }
        if (recovery != null) {
            check(streakRecoveryDate(java.time.LocalDate.now(), recovery.count,
                java.time.LocalDate.parse(recovery.date.toString(), java.time.format.DateTimeFormatter.BASIC_ISO_DATE).minusDays(1)) == recovery.date) {
                "Ngày khôi phục không còn phù hợp"
            }
        }
        item.attemptedPost = true
        // Write-ahead marker: never blindly retry an ambiguous post after restart.
        withContext(Dispatchers.IO) { uploadStore.save(item) }
        check(activeAccount(item.owner)) { "Phiên đăng nhập đã thay đổi" }
        val post = apiClient.postMoment(
            thumbnailUrl = checkNotNull(item.thumbnailUrl),
            caption = caption,
            recipients = item.recipients,
            md5 = checkNotNull(item.md5),
            videoUrl = item.videoUrl,
            updateStreakForYyyymmdd = streak,
            expectedUid = item.owner,
            restoreStreakForYyyymmdd = item.restoreDate,
            selfOnly = item.selfOnly,
            groupId = item.groupId,
            recoveryPreviousCount = recovery?.count
        )
        if (recovery != null && activeAccount(item.owner)) {
            // Only an explicit rate-limit rejection permits a manual retry.
            if (post.restoreRateLimited) {
                item.attemptedPost = false
                withContext(Dispatchers.IO) { uploadStore.save(item) }
            }
            _streakRecoveryRevision.update { it + 1 }
            if (!post.success && !post.restoreRateLimited) {
                // Re-read the authoritative state, but absence of progress is
                // not evidence that the previous POST did not create a moment.
                fetchAndRememberServerStreak(item.owner)
                if (activeAccount(item.owner)) _streakRecoveryRevision.update { it + 1 }
            }
        }
        check(post.success) { post.errorMessage ?: "Lỗi đăng khoảnh khắc" }
        if (activeAccount(item.owner) && (streak != null || recovery != null)) {
            if (streak != null) sessionManager.streakLastUpdatedYyyymmdd = streak
            // The successful upload changed the day/restore state. Do not retain
            // a pre-upload snapshot or wake a background app to refresh it.
            invalidateDisplayStreak(item.owner)
            refreshDisplayStreak(item.owner, force = true)
        }
        return post.momentId
    }

    private fun clearMomentUploads() {
        uploadJob?.cancel()
        uploadJob = null
        activeUpload?.let { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
        pendingUploads.forEach { MomentOutboxJob.finish(it.owner, it.id, MomentSendOutcome.QUEUED) }
        activeUpload = null
        pendingUploads.clear()
        failedUploads.clear()
        restoredUploadOwner = null
        _momentUploadFailures.value = emptyList()
        _uploadPreviews.value = emptyList()
    }

    override fun onCleared() {
        clearMomentUploads()
        super.onCleared()
    }

    data class PollVoteState(val selected: String?, val pending: Boolean = false)
    private val _pollVotes = MutableStateFlow<Map<String, PollVoteState>>(emptyMap())
    val pollVotes = _pollVotes.asStateFlow()
    private val seenReactionVersions = LinkedHashSet<String>()
    private val pendingReactionVersions = mutableSetOf<String>()
    private val _seenReactionKeys = MutableStateFlow<Set<String>>(emptySet())
    val seenReactionKeys = _seenReactionKeys.asStateFlow()

    internal fun reactionVersion(momentId: String, reaction: LocketApiClient.MomentReaction): String =
        "$momentId:${reaction.id}:${reaction.seconds}:${reaction.nanos}"

    fun markActivityReactionsViewed(moment: Moment, reactions: List<LocketApiClient.MomentReaction>) {
        val account = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        if (!activeAccount(account) || moment.userUid != account || moment.isLocal || !sendsMomentViewReceipts(account)) return
        val senders = reactions.filterNot { it.viewed }.map { it.uid }.distinct().take(60).toSet()
        val candidates = reactions.filter { !it.viewed && it.uid in senders }.filter {
            val key = reactionVersion(moment.id, it)
            key !in seenReactionVersions && pendingReactionVersions.add(key)
        }
        if (candidates.isEmpty()) return
        viewModelScope.launch {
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

    fun cachedPollVote(owner: String, momentId: String): String? =
        if (activeAccount(owner)) sessionManager.readAux(owner, "poll-vote:" + android.net.Uri.encode(momentId)) else null

    fun voteMoment(moment: Moment, emoji: String) {
        val owner = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        val options = com.locket.app.model.CaptionOverlays.pollOptions(moment) ?: return
        if (owner.isBlank() || !activeAccount(owner) || moment.isLocal || moment.userUid.isBlank() ||
            moment.userUid == owner || emoji !in listOf(options.first, options.second)) return
        val old = _pollVotes.value[moment.id] ?: PollVoteState(cachedPollVote(owner, moment.id))
        if (old.pending || old.selected == emoji) return
        _pollVotes.update { it + (moment.id to PollVoteState(emoji, true)) }
        viewModelScope.launch {
            try {
                val result = apiClient.reactToMoment(moment.id, moment.userUid, emoji, 0.0, expectedAccount = owner)
                if (!activeAccount(owner) || generation != sessionManager.avatarGeneration) return@launch
                if (result.getOrDefault(false)) {
                    sessionManager.writeAux(owner, "poll-vote:" + android.net.Uri.encode(moment.id), emoji)
                    _pollVotes.update { boundedActivity(it, moment.id, PollVoteState(emoji)) }
                } else {
                    _pollVotes.update { boundedActivity(it, moment.id, old) }
                    com.locket.app.ui.components.reportFailure("Máy chủ chưa xác nhận bình chọn")
                }
            } finally {
                if (activeAccount(owner) && generation == sessionManager.avatarGeneration &&
                    _pollVotes.value[moment.id]?.pending == true) _pollVotes.update { it + (moment.id to old) }
            }
        }
    }

    fun reactToMoment(momentId: String, ownerUid: String, reaction: String) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
            apiClient.reactToMoment(momentId, ownerUid, reaction, expectedAccount = account).onFailure {
                if (it is CancellationException) throw it
                if (activeAccount(account)) com.locket.app.ui.components.reportFailure(it.message ?: "Lỗi gửi biểu cảm", "Gửi biểu cảm thất bại")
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
    fun sendMomentReply(moment: Moment, message: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val owner = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        if (!activeAccount(owner) || moment.userUid == owner || moment.isLocal || moment.groupConversationOnly || message.isBlank()) return
        val key = owner to moment.id
        if (!tryBeginMomentReply(key)) return
        viewModelScope.launch(chatSends) {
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

    fun sendChatMessage(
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
    fun retryChatMessage(token: String) {
        val account = sessionManager.currentUser.uid
        if (!activeAccount(account)) return
        while (true) {
            val rows = _pendingChat.value
            val failed = rows.firstOrNull { it.token == token && it.failed && it.receiver == activeFriendUid } ?: return
            val retry = failed.copy(failed = false, acknowledged = false)
            if (_pendingChat.compareAndSet(rows, rows.map { if (it.token == token) retry else it })) {
                val conversationId = _activeConversationId.value
                viewModelScope.launch(chatSends) {
                    val ready = conversationId != null && verifyChatRetry(account, conversationId, retry)
                    if (activeAccount(account) && !ready) {
                        _pendingChat.update { pending -> pending.map {
                            if (it.token == retry.token) it.copy(failed = true) else it
                        } }
                        com.locket.app.ui.components.reportFailure("Chưa xác minh được lịch sử tin nhắn trước khi gửi lại.",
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

    private suspend fun verifyChatRetry(account: String, conversationId: String, pending: PendingChat): Boolean = chatSyncLock.withLock {
        if (!activeAccount(account) || _activeConversationId.value != conversationId) return@withLock false
        if (!apiClient.ensureFreshToken() || !activeAccount(account)) return@withLock false
        val page = apiClient.fetchChatMessages(conversationId).getOrNull() ?: return@withLock false
        if (!activeAccount(account) || _activeConversationId.value != conversationId) return@withLock false
        applyChatDelta(account, conversationId, page.messages)
        reconcilePending(pending.receiver, page.messages)
        activeAccount(account) && _activeConversationId.value == conversationId
    }

    private fun submitChat(
        account: String,
        pending: PendingChat,
        momentUid: String?,
        replyKey: Pair<String, String>?,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val token = pending.token
        val receiverUid = pending.receiver
        viewModelScope.launch(chatSends) {
            try {
                val res = apiClient.sendChatMessage(receiverUid, pending.text, momentUid, token, account)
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
                        com.locket.app.ui.components.reportFailure(detail, "Gửi tin nhắn thất bại",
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
    fun loadOlderChatMessages(conversationId: String, onLoaded: suspend (Int) -> Unit = {}) {
        if (!_isLoggedIn.value || _isLoadingOlderChat.value || !_chatHasMoreOlder.value ||
            conversationId != _activeConversationId.value) return
        val account = sessionManager.currentUser.uid
        val anchor = _chatMessages.value.firstOrNull()?.let { LocketCache.ChatCursor(it.createdAtMs, it.id) } ?: return
        _isLoadingOlderChat.value = true
        chatOlderJob = viewModelScope.launch {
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
    fun reactToChatMessage(
        conversationId: String,
        messageId: String,
        emoji: String,
        onSuccess: () -> Unit = {},
        onRemoved: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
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
    fun removeChatMessageReaction(
        conversationId: String,
        messageId: String,
        emoji: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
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
    fun deleteChatMessage(
        messageId: String,
        conversationId: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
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
    fun reportChatMessage(
        messageId: String,
        conversationId: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = apiClient.reportMessage(messageId, conversationId)
            if (res.isSuccess) {
                onSuccess()
            } else {
                onError(res.exceptionOrNull()?.message ?: "Lỗi báo cáo tin nhắn")
            }
        }
    }

    fun removeFriend(targetUid: String, onError: (String) -> Unit = {}, onDone: () -> Unit) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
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

    private fun publishInbox(owner: String, requests: List<FriendRequest>) {
        if (!activeAccount(owner)) return
        com.locket.app.push.FriendRequestPushJob.reconcile(LocketApplication.instance, owner, requests)
        _incomingFriendRequests.value = requests
        sessionManager.writeAux(owner, "inbox", auxGson.toJson(requests))
    }

    internal data class OutgoingRequests(
        val account: String = "",
        val requests: List<FriendRequest> = emptyList(),
        val loading: Boolean = true,
        val stale: Boolean = false
    )

    private val _outgoingRequests = MutableStateFlow(OutgoingRequests())
    internal val outgoingRequests = _outgoingRequests.asStateFlow()

    internal suspend fun observeOutgoingFriendRequests(account: String) {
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
            com.locket.app.push.FriendRequestPushJob.rememberOutgoing(LocketApplication.instance, account, requests.map { it.uid })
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
                if (realtimeUnavailable) throw com.locket.app.api.ListenFailure("transport_disabled_after_linkage_error")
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
                if (com.locket.app.api.slowListenRetry(error)) retry = 120_000L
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

    internal suspend fun cancelOutgoingFriendRequest(account: String, uid: String): Boolean {
        if (!activeAccount(account) || _outgoingRequests.value.account != account ||
            _outgoingRequests.value.stale || _outgoingRequests.value.requests.none { it.uid == uid }) return false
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
            com.locket.app.push.FriendRequestPushJob.forgetOutgoing(LocketApplication.instance, account, uid)
            val current = _outgoingRequests.value
            if (current.account == account) {
                val remaining = current.requests.filterNot { it.uid == uid }
                _outgoingRequests.value = current.copy(requests = remaining)
                sessionManager.writeAux(account, "outbox", auxGson.toJson(remaining))
            }
        }
        return cancelled
    }

    internal suspend fun sendTrackedFriendRequest(uid: String): Result<Boolean> {
        val account = sessionManager.currentUser.uid
        val result = apiClient.sendFriendRequest(uid)
        if (result.getOrNull() == true && activeAccount(account)) {
            com.locket.app.push.FriendRequestPushJob.rememberOutgoing(LocketApplication.instance, account, listOf(uid))
        }
        return result
    }

    private var friendsScreenRefresh: Pair<AvatarProfiles.Account, Long>? = null
    private var friendsScreenRefreshJob: Job? = null

    fun refreshFriendsScreen(force: Boolean = false) {
        val account = LocketApplication.instance.avatarProfiles.account() ?: return
        if (!activeAccount(account.uid)) return
        val previous = friendsScreenRefresh
        if (previous != null && previous.first == account &&
            (friendsScreenRefreshJob?.isActive == true || (!force && now() - previous.second < 30_000L))) return
        friendsScreenRefreshJob?.cancel()
        friendsScreenRefresh = account to now()
        friendsScreenRefreshJob = viewModelScope.launch {
            refreshFriendsNow(account.uid, refreshAvatars = true)
        }
        refreshIncomingFriendRequests()
        refreshFriendRecommendations()
    }

    fun refreshIncomingFriendRequests() {
        val account = sessionManager.currentUser.uid
        if (!activeAccount(account) || inboxRefreshJob?.isActive == true) return
        inboxRefreshJob = viewModelScope.launch {
            apiClient.fetchIncomingFriendRequests().onSuccess { publishInbox(account, it) }
        }
    }

    fun refreshFriendRecommendations() {
        val account = sessionManager.currentUser.uid
        if (!activeAccount(account) || recommendationsJob?.isActive == true ||
            (recommendationsFetchedAt > 0 && now() - recommendationsFetchedAt < 300_000L)) return
        recommendationsJob = viewModelScope.launch {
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

    fun dismissRecommendation(uid: String) {
        sessionManager.dismissedRecommendationUids = sessionManager.dismissedRecommendationUids + uid
        _friendRecommendations.value = _friendRecommendations.value.filter { it.uid != uid }
        sessionManager.writeAux(sessionManager.currentUser.uid, "recommendations", auxGson.toJson(_friendRecommendations.value))
    }

    /**
     * Chap nhan loi moi ket ban: goi acceptFriendRequest {user_uid}, xong
     * bo nguoi gui khoi inbox va tai lai danh sach ban be that (nguoi vua
     * chap nhan gio la ban).
     */
    fun acceptFriendRequest(
        userUid: String,
        onDone: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = apiClient.acceptFriendRequest(userUid)
            if (res.isSuccess) {
                com.locket.app.push.FriendRequestPushJob.forgetOutgoing(LocketApplication.instance, sessionManager.currentUser.uid, userUid)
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
    fun declineFriendRequest(
        userUid: String,
        onDone: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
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
     * Xoa 1 moment cua minh: goi deleteMomentV2 {owner_uid, moment_uid,
     * delete_globally}. Chi bao thanh cong khi server tra 200; xong bo
     * moment khoi danh sach hien thi + Room cache (ghi tombstone de sync
     * sau khong tai lai) roi refresh feed that tu server.
     * deleteGlobally = true: xoa cho moi nguoi (ban be khong xem duoc
     * nua); false: chi xoa khoi lich su cua minh (xem ApiClient).
     */
    private val deletingMomentIds = mutableSetOf<String>()

    fun deleteMoment(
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
        if (!deletingMomentIds.add(moment.id)) return
        viewModelScope.launch {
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
                val refreshDeletedWidget = LocketWidgetUpdater.hasDisplayedDeletion(
                    LocketApplication.instance, owner, setOf(moment.id))
                if (refreshDeletedWidget) {
                    com.locket.app.widget.WidgetRefreshJob.schedule(LocketApplication.instance, immediate = true, automatic = true)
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
                android.widget.Toast.makeText(LocketApplication.instance,
                    if (deleteGlobally) "Đã xóa khoảnh khắc cho mọi người" else "Đã xóa khỏi kỷ niệm",
                    android.widget.Toast.LENGTH_SHORT).show()
                onSuccess()
                if (localError != null) com.locket.app.ui.components.reportFailure(
                    "Server đã xác nhận xóa. Không gửi yêu cầu xóa lần nữa.\nLỗi dọn dữ liệu cục bộ: $localError",
                    "Chưa dọn xong cache")
                // The active screen no longer references this moment; evict only its
                // decoded variants and encoded bytes, never clear the entire cache.
                val app = LocketApplication.instance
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
    fun reportMoment(
        moment: Moment,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = apiClient.reportMoment(moment.userUid, moment.id)
            if (res.isSuccess) {
                onSuccess()
            } else {
                onError(res.exceptionOrNull()?.message ?: "Lỗi báo cáo khoảnh khắc")
            }
        }
    }

    /**
     * Chan 1 nguoi: goi blockFriend {user_uid}, xong bo toan bo moment cua
     * ho khoi feed hien thi + Room cache va bo ho khoi danh sach ban be
     * (cache + hien thi). Khong dong vao cuoc tro chuyen cu: goc chi chan
     * tin moi (nguoi bi chan khong gui tin / xem Locket duoc nua).
     */
    fun blockFriend(
        userUid: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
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
    fun unblockUser(
        userUid: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val account = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        viewModelScope.launch {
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

    fun cachedGeneralAccount(): LocketApiClient.AccountDetails? {
        val raw = sessionManager.readAux(sessionManager.currentUser.uid, "account_details") ?: return null
        return runCatching {
            val obj = org.json.JSONObject(raw)
            LocketApiClient.AccountDetails(
                if (obj.isNull("email")) null else obj.getString("email"),
                if (obj.isNull("phone")) null else obj.getString("phone"),
                if (obj.isNull("birthday")) null else obj.getInt("birthday"),
                if (!obj.has("joinedAt") || obj.isNull("joinedAt")) null
                else obj.getLong("joinedAt").takeIf { it > 0 })
        }.getOrNull()
    }

    private fun writeGeneralAccount(owner: String, value: LocketApiClient.AccountDetails) {
        if (activeAccount(owner)) sessionManager.writeAux(owner, "account_details", org.json.JSONObject().apply {
            put("email", value.email ?: org.json.JSONObject.NULL)
            put("phone", value.phone ?: org.json.JSONObject.NULL)
            put("birthday", value.birthdayMdd ?: org.json.JSONObject.NULL)
            put("joinedAt", value.joinedAtMs ?: org.json.JSONObject.NULL)
            put("fetchedAt", System.currentTimeMillis())
        }.toString())
    }

    private fun publishBirthday(owner: String, mdd: Int) {
        if (!activeAccount(owner) || _currentUser.value.uid != owner || decodeBirthday(mdd) == null) return
        val user = _currentUser.value.copy(birthdayMdd = mdd)
        _currentUser.value = user
        sessionManager.currentUser = user
        cachedGeneralAccount()?.let { writeGeneralAccount(owner, it.copy(birthdayMdd = mdd)) }
    }

    // Do not let a profile response missing this optional field, or one started
    // before an edit, erase a birthday already confirmed by the server.
    private fun mergeProfileBirthday(user: User, birthdayAtStart: Int?): User {
        val current = _currentUser.value.takeIf { it.uid == user.uid }?.birthdayMdd
        return user.copy(birthdayMdd = if (current != birthdayAtStart) current else user.birthdayMdd ?: current)
    }

    suspend fun readGeneralAccount(): Result<LocketApiClient.AccountDetails> {
        val owner = sessionManager.currentUser.uid
        val birthdayAtStart = _currentUser.value.birthdayMdd
        return apiClient.fetchAccountDetails().map { value ->
            if (!activeAccount(owner)) return@map value
            val current = _currentUser.value.birthdayMdd
            val birthday = if (current != birthdayAtStart) current else value.birthdayMdd ?: current
            if (birthday != null) publishBirthday(owner, birthday)
            value.copy(birthdayMdd = birthday).also { writeGeneralAccount(owner, it) }
        }
    }

    suspend fun changeGeneralEmail(email: String): Result<Unit> {
        val result = apiClient.changeAccountEmail(email)
        if (result.isSuccess) {
            sessionManager.savedEmail = email.trim()
            refreshProfile()
        }
        return result
    }

    suspend fun requestGeneralPhoneCode(phone: String) = apiClient.requestEditedPhoneCode(phone)
    suspend fun changeGeneralPhone(phone: String, code: String) = apiClient.verifyEditedPhone(phone, code)
    suspend fun changeGeneralBirthday(month: Int, day: Int): Result<Unit> {
        val owner = _currentUser.value.uid
        if (!activeAccount(owner)) return Result.failure(IllegalStateException("Chưa đăng nhập"))
        val result = apiClient.changeBirthday(month, day)
        if (!activeAccount(owner)) return Result.failure(IllegalStateException("Phiên đăng nhập đã thay đổi"))
        if (result.isSuccess) publishBirthday(owner, month * 100 + day)
        return result
    }

    private val ownBirthdayLock = Mutex()
    private var ownBirthdayRetry: Pair<String, Long>? = null

    internal suspend fun ensureCalendarOwnBirthday(owner: String) = ownBirthdayLock.withLock {
        if (!activeAccount(owner) || _currentUser.value.birthdayMdd != null) return@withLock
        cachedGeneralAccount()?.birthdayMdd?.takeIf { decodeBirthday(it) != null }?.let {
            publishBirthday(owner, it)
            return@withLock
        }
        val now = System.currentTimeMillis()
        if (ownBirthdayRetry?.let { it.first == owner && it.second > now } == true) return@withLock
        val result = apiClient.fetchOwnBirthday(owner)
        if (!activeAccount(owner)) return@withLock
        ownBirthdayRetry = owner to (System.currentTimeMillis() + if (result.isSuccess) 3_600_000L else 300_000L)
        if (_currentUser.value.birthdayMdd == null) result.getOrNull()?.let { publishBirthday(owner, it) }
    }

    private var ownAvatarJob: Job? = null
    private var ownAvatarJobSource: Pair<AvatarProfiles.Account, String>? = null

    private fun refreshOwnAvatar(user: User, force: Boolean = false) {
        val app = LocketApplication.instance
        val account = app.avatarProfiles.account()?.takeIf { it.uid == user.uid } ?: return
        val source = account to user.profilePictureUrl
        if (!force && ownAvatarJob?.isActive == true && ownAvatarJobSource == source) return
        ownAvatarJob?.cancel()
        ownAvatarJobSource = source
        ownAvatarJob = viewModelScope.launch {
            val previous = app.ownAvatarStore.snapshot.value
            app.ownAvatarStore.refresh(user.uid, user.profilePictureUrl, force, generation = account.generation)
            val current = app.ownAvatarStore.snapshot.value
            if (activeAccount(user.uid) && app.avatarProfiles.isActive(account) &&
                (previous?.file != current?.file || previous?.requestedUrl != current?.requestedUrl)) {
                LocketWidgetUpdater.updateAll(app)
            }
        }
    }

    @androidx.annotation.Keep
    internal data class BirthdaySnapshot(val ids: List<String>, val values: Map<String, Int>, val expiresAt: Long)
    private val birthdayLock = Mutex()

    internal fun cachedCalendarBirthdays(owner: String, friendIds: List<String>): Map<String, Int> {
        if (owner.isBlank() || !activeAccount(owner)) return emptyMap()
        val ids = friendIds.distinct().sorted()
        val now = System.currentTimeMillis()
        val cached = runCatching {
            auxGson.fromJson(sessionManager.readAux(owner, "calendar_birthdays_v2"), BirthdaySnapshot::class.java)
        }.getOrNull()
        return cached?.takeIf { it.ids == ids && it.expiresAt in (now + 1)..(now + 3_600_000L) }?.values.orEmpty()
    }

    internal suspend fun calendarBirthdays(owner: String, friendIds: List<String>): BirthdaySnapshot = birthdayLock.withLock {
        val ids = friendIds.distinct().sorted()
        val now = System.currentTimeMillis()
        fun empty(retryAt: Long) = BirthdaySnapshot(ids, emptyMap(), retryAt)
        if (!activeAccount(owner) || ids.isEmpty()) return@withLock empty(now + 3_600_000L)
        if (ids != _friends.value.map { it.uid }.distinct().sorted()) return@withLock empty(now + 300_000L)
        val cached = runCatching {
            auxGson.fromJson(sessionManager.readAux(owner, "calendar_birthdays_v2"), BirthdaySnapshot::class.java)
        }.getOrNull()
        if (cached != null && cached.ids == ids && cached.expiresAt in (now + 1)..(now + 3_600_000L)) {
            return@withLock cached
        }
        sessionManager.writeAux(owner, "calendar_birthdays_v2", null)
        val fetched = apiClient.fetchSharedBirthdays(owner, ids)
        if (!activeAccount(owner) || ids != _friends.value.map { it.uid }.distinct().sorted()) {
            return@withLock empty(System.currentTimeMillis() + 300_000L)
        }
        val values = fetched.getOrNull() ?: return@withLock empty(System.currentTimeMillis() + 300_000L)
        BirthdaySnapshot(ids, values, System.currentTimeMillis() + 3_600_000L).also {
            sessionManager.writeAux(owner, "calendar_birthdays_v2", auxGson.toJson(it))
        }
    }

    fun updateBirthday(mdd: Int, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val owner = _currentUser.value.uid
        if (!activeAccount(owner)) { onError("Chưa đăng nhập"); return }
        viewModelScope.launch {
            val result = changeGeneralBirthday(mdd / 100, mdd % 100)
            if (!activeAccount(owner)) return@launch
            if (result.isSuccess) onSuccess()
            else onError(result.exceptionOrNull()?.message ?: "Không thể lưu sinh nhật")
        }
    }

    // Screen entry is cache-first. Explicit post-edit refreshes still bypass
    // this short cooldown and preserve the existing mutation callbacks.
    private var profileScreenRefresh: Pair<AvatarProfiles.Account, Long>? = null

    fun refreshProfileScreen() {
        val account = LocketApplication.instance.avatarProfiles.account() ?: return
        val previous = profileScreenRefresh
        if (previous != null && previous.first == account && now() - previous.second < 30_000L) return
        profileScreenRefresh = account to now()
        refreshProfile()
    }

    fun refreshProfile(onDone: () -> Unit = {}) = refreshProfileInternal(onDone, false)

    private fun refreshProfileInternal(onDone: () -> Unit, forceAvatar: Boolean) {
        viewModelScope.launch {
            val uid = sessionManager.currentUser.uid
            if (uid.isBlank()) {
                onDone()
                return@launch
            }
            val birthdayAtStart = _currentUser.value.birthdayMdd
            apiClient.fetchUserProfile(uid).onSuccess { user ->
                if (activeAccount(uid)) {
                    val merged = mergeProfileBirthday(user, birthdayAtStart)
                    _currentUser.value = merged
                    sessionManager.currentUser = merged
                    refreshOwnAvatar(merged, forceAvatar)
                }
            }
            onDone()
        }
    }

    /** Doi ten hien thi qua changeProfileInfo {first_name, last_name}. */
    fun updateProfileName(
        firstName: String,
        lastName: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = apiClient.changeProfileInfo(firstName, lastName)
            if (res.isSuccess) refreshProfile(onSuccess)
            else onError(res.exceptionOrNull()?.message ?: "Lỗi đổi tên hồ sơ")
        }
    }

    /**
     * Doi anh dai dien: upload JPEG len Storage
     * users/{uid}/public/profile_pic.jpg (locket-img) roi
     * changeProfileInfo {profile_picture_url} nhu goc.
     */
    fun updateProfilePicture(
        imageBytes: ByteArray,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val up = apiClient.uploadProfilePicture(imageBytes)
            if (!up.success || up.downloadUrl.isNullOrBlank()) {
                onError(up.errorMessage ?: "Lỗi tải ảnh lên")
                return@launch
            }
            val res = apiClient.changeProfilePictureUrl(up.downloadUrl)
            if (res.isSuccess) refreshProfileInternal(onSuccess, forceAvatar = true)
            else onError(res.exceptionOrNull()?.message ?: "Lỗi đổi ảnh đại diện")
        }
    }

    /**
     * Link moi that (generateInviteToken + createDynamicLink). Chi tao 1
     * lan roi giu trong RAM — goc cache theo uid trong MMKV
     * (getInviteLink/setInviteLink); repo chua luu persistent.
     */
    private val _inviteLink = MutableStateFlow(sessionManager.readAux(sessionManager.currentUser.uid, "invite:Link"))
    val inviteLink: StateFlow<String?> = _inviteLink.asStateFlow()

    private val _inviteLinkLoading = MutableStateFlow(false)
    val inviteLinkLoading: StateFlow<Boolean> = _inviteLinkLoading.asStateFlow()

    fun loadInviteLink(onError: (String) -> Unit = {}) {
        val owner = sessionManager.currentUser.uid
        if (!activeAccount(owner) || _inviteLinkLoading.value) return
        sessionManager.readAux(owner, "invite:Link")?.takeIf { it.isNotBlank() }?.let { _inviteLink.value = it; return }
        _inviteLinkLoading.value = true
        viewModelScope.launch {
            try {
                apiClient.createInviteLink()
                    .onSuccess { if (activeAccount(owner)) { _inviteLink.value = it; sessionManager.writeAux(owner, "invite:Link", it) } }
                    .onFailure { if (activeAccount(owner)) onError(it.message ?: "Không tạo được link mời") }
            } finally { if (activeAccount(owner)) _inviteLinkLoading.value = false }
        }
    }

    /**
     * An moment cua 1 ban khoi feed: goi toggleFriendHidden {user_uid}
     * (server tu doi trang thai), xong bo moment cua ho khoi feed hien
     * thi + Room cache. KHONG xoa ho khoi danh sach ban be — goc noi ro
     * 2 ben van o trong danh sach ban be cua nhau khi an.
     */
    fun hideFriend(
        userUid: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val account = sessionManager.currentUser.uid
        viewModelScope.launch {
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
    fun refreshBlockedUsers() {
        val owner = sessionManager.currentUser.uid
        val generation = sessionManager.avatarGeneration
        viewModelScope.launch {
            apiClient.fetchBlockedUsers().onSuccess { blocked ->
                if (activeAccount(owner) && sessionManager.avatarGeneration == generation) {
                    _blockedUsers.value = blocked
                }
            }
        }
    }

    fun loginWithEmail(email: String, pass: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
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

    fun sendPhoneOtp(phone: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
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

    fun verifyPhoneOtp(phone: String, code: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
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

    fun loginWithDirectToken(idToken: String, uid: String, onSuccess: () -> Unit) {
        sessionManager.idToken = idToken
        sessionManager.currentUser = sessionManager.currentUser.copy(uid = uid)
        _currentUser.value = sessionManager.currentUser
        restoreDeletedMomentIds(sessionManager.currentUser.uid)
        _isLoggedIn.value = true
        restoreMomentUploads()
        syncAllData()
        onSuccess()
    }

    private var logoutJob: Job? = null

    internal fun canChangeAccount(): Boolean =
        logoutJob?.isActive != true && uploadJob?.isActive != true &&
            !chatSends.children.any { it.isActive } && _pendingChat.value.none { !it.acknowledged }

    // Called from outside viewModelScope; drain every owned request before
    // changing credentials. Durable unsent media is retained for its owner.
    internal suspend fun stopForAccountChange() {
        chatRamCache.clear()
        groupChatRam.clear()
        setForeground(false)
        _isLoggedIn.value = false
        apiClient.invalidateAccountSession()
        viewModelScope.coroutineContext[Job]?.cancelAndJoin()
    }

    fun logout(onDone: () -> Unit = {}) {
        if (logoutJob?.isActive == true) return
        val owner = sessionManager.currentUser.uid
        logoutJob = viewModelScope.launch {
            try {
                try {
                    com.locket.app.push.PushBridge.beforeLogout(LocketApplication.instance)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { android.util.Log.w("LocketPush", "Push cleanup failed; continuing logout") }
                if (sessionManager.currentUser.uid == owner) {
                    finishLogout()
                    onDone()
                }
            } finally {
                com.locket.app.push.PushBridge.afterLogout()
            }
        }
    }

    private fun finishLogout() {
        val oldOwner = sessionManager.currentUser.uid
        val oldUploadJob = uploadJob
        clearMomentUploads()
        // Logout explicitly discards private unsent media for that account.
        viewModelScope.launch {
            oldUploadJob?.join()
            uploadRestoreLock.withLock {
                withContext(Dispatchers.IO) { uploadStore.clear(oldOwner) }
            }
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
        chatSends = kotlinx.coroutines.SupervisorJob(viewModelScope.coroutineContext[Job])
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
        com.locket.app.push.FriendRequestPushJob.cancel(LocketApplication.instance)
        ownAvatarJob?.cancel(); ownAvatarJob = null; ownAvatarJobSource = null
        sessionManager.logout()
        LocketWidgetUpdater.clearRenderedCache(LocketApplication.instance)
        LocketApplication.instance.avatarProfiles.onLogout()
        LocketApplication.instance.clearMessageNotifications()
        LocketApplication.instance.ownAvatarStore.hide(oldOwner)
        viewModelScope.launch { LocketApplication.instance.ownAvatarStore.clear(oldOwner) }
        cacheClearJob = viewModelScope.launch { momentWriteLock.withLock { cache.clearAll() } }
        LocketWidgetUpdater.updateAll(LocketApplication.instance)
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

    // Run only after all fields, including the persistent upload journal, exist.
    init {
        viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            MomentOutboxJob.updates.collect { acceptOutboxUpdate(it) }
        }
        val startupAccount = sessionManager.currentUser.uid
        restoreDeletedMomentIds(startupAccount)
        if (_isLoggedIn.value) refreshOwnAvatar(sessionManager.currentUser)
        viewModelScope.launch {
            try {
                momentWriteLock.withLock {
                    if (sessionManager.roomCacheClearPending) cache.clearAll()
                    cache.migrateLegacyCacheIfNeeded()
                }
                if (activeAccount(startupAccount) && startupAccount.isNotBlank()) {
                    kotlinx.coroutines.coroutineScope {
                        val friendsTask = async { cache.observeFriends().first() }
                        val conversationsTask = async { cache.observeConversations().first() }
                        momentWriteLock.withLock {
                            if (!activeAccount(startupAccount)) return@withLock
                            // A prior server-confirmed deletion may have survived a
                            // failed local transaction or process death. Purge those
                            // exact IDs before hydrating Room again.
                            if (deletedMomentIds.isNotEmpty()) {
                                cache.applyMomentChanges(startupAccount, emptyList(), deletedMomentIds.toSet(), null, false)
                            }
                            val page = cache.readMomentPage()
                            if (!activeAccount(startupAccount)) return@withLock
                            cachedFeed.advance(page)
                            val visible = page.rows.filterNot { it.id in deletedMomentIds }
                            replaceMomentSnapshot(visible)
                            publishHistoryAvailability()
                            // An empty Room at startup (purged for an account
                            // switch) must not erase the preserved widget
                            // snapshot; only a real row replaces it.
                            visible.firstOrNull()?.let { sessionManager.saveWidgetMoment(startupAccount, it) }
                        }
                        if (activeAccount(startupAccount)) {
                            _friends.value = friendsTask.await()
                            _conversations.value = conversationsTask.await().map { applyDirectReadWatermark(startupAccount, it) }
                        }
                    }
                    if (!activeAccount(startupAccount)) return@launch
                    prefetchAllFriendAvatars(_friends.value)
                    apiClient.seedUserNames(_friends.value)
                    val cachedOwners = withContext(Dispatchers.Default) {
                        _moments.value.distinctBy { it.userUid }.map { Friend(it.userUid, "", it.userName, it.userAvatarUrl) }
                    }
                    if (activeAccount(startupAccount)) apiClient.seedUserNames(cachedOwners)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Preserve existing legacy cache and login; don't erase data on a read failure.
                android.util.Log.e("LocketStartup", "Room cache hydration failed: " + e.javaClass.simpleName)
            } finally {
                cacheHydrated = true
                cacheReady.complete(Unit)
            }
            if (_isLoggedIn.value) {
                restoreMomentUploads()
                syncAllData()
            }
        }
    }

}

/** Only server echoes of the sender's token can settle a pending message. */
internal fun reconcilePendingChat(
    rows: List<LocketViewModel.PendingChat>,
    receiver: String,
    messages: List<ChatMessage>
): List<LocketViewModel.PendingChat> {
    val candidates = rows.filter { it.receiver == receiver }
    if (candidates.isEmpty()) return rows
    val tokens = candidates.mapTo(HashSet()) { it.token }
    val confirmed = messages.mapNotNullTo(HashSet()) { message ->
        message.clientToken?.takeIf { message.isMe && it in tokens }
    }
    if (confirmed.isEmpty()) return rows
    return rows.filterNot { it.receiver == receiver && it.token in confirmed }
}
