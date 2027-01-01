package com.locket.app.app

import android.graphics.Bitmap
import com.google.gson.JsonObject
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File
import com.locket.app.core.storage.SessionManager
import com.locket.app.app.session.activeAccount
import com.locket.app.app.session.hasRealtimeNetwork
import com.locket.app.app.session.readAuxList
import com.locket.app.app.session.syncAllData
import com.locket.app.core.database.LocketXCache
import com.locket.app.core.media.PhotoEncodingStats
import com.locket.app.core.model.BlockedUser
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.FriendRequest
import com.locket.app.core.model.Moment
import com.locket.app.core.model.RecommendedFriend
import com.locket.app.core.model.User
import com.locket.app.core.network.HistoryCursor
import com.locket.app.core.network.LocketXApiClient
import com.locket.app.core.network.MomentReaction
import com.locket.app.core.network.ServerStreak
import com.locket.app.core.network.fetchServerStreak
import com.locket.app.core.network.generateInviteToken
import com.locket.app.core.network.listenDiagnostic
import com.locket.app.core.network.seedUserNames
import com.locket.app.core.storage.AvatarProfiles
import com.locket.app.feature.chat.applyDirectReadWatermark
import com.locket.app.feature.chat.groupUnreadIds
import com.locket.app.feature.feed.MomentIndex
import com.locket.app.feature.feed.MomentReadFence
import com.locket.app.feature.feed.mergeMoments
import com.locket.app.feature.feed.prefetchRecentAvatars
import com.locket.app.feature.feed.publishHistoryAvailability
import com.locket.app.feature.feed.refreshFeed
import com.locket.app.feature.feed.replaceMomentSnapshot
import com.locket.app.feature.feed.restoreDeletedMomentIds
import com.locket.app.feature.profile.refreshOwnAvatar
import com.locket.app.feature.streak.fetchAndRememberServerStreak
import com.locket.app.feature.streak.invalidateDisplayStreak
import com.locket.app.feature.streak.refreshDisplayStreak
import com.locket.app.feature.streak.todayYyyymmdd
import com.locket.app.feature.upload.MomentOutboxJob
import com.locket.app.feature.upload.MomentOutboxUpdate
import com.locket.app.feature.upload.UploadCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

class LocketXViewModel(
    val sessionManager: SessionManager,
    val apiClient: LocketXApiClient,
    internal val cache: LocketXCache
) : ViewModel() {

    internal val networkStatus = com.locket.app.app.session.NetworkStatusMonitor(viewModelScope)
    internal val _currentUser = MutableStateFlow<User>(sessionManager.currentUser)
    val currentUser: StateFlow<User> = _currentUser.asStateFlow()

    internal val _friends = MutableStateFlow<List<Friend>>(sessionManager.getFriends())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()

    // Loi moi ket ban den (inbox): REST moi lan mo man Ban be, khong cache
    // Room. Nguon that: Firestore users/{uid}/incoming_friend_requests.
    internal val auxGson = com.google.gson.Gson()
    internal val inboxType = object : com.google.gson.reflect.TypeToken<List<FriendRequest>>() {}.type
    internal val recommendationsType = object : com.google.gson.reflect.TypeToken<List<RecommendedFriend>>() {}.type
    internal val _incomingFriendRequests = MutableStateFlow(readAuxList<FriendRequest>(sessionManager.currentUser.uid, "inbox", inboxType))
    val incomingFriendRequests: StateFlow<List<FriendRequest>> = _incomingFriendRequests.asStateFlow()

    // Goi y ket ban (Batch 6, defensive): chi co gia tri khi server tra 200;
    // loi/401 thi rong -> UI an section, khong bao loi.
    internal val _friendRecommendations = MutableStateFlow(readAuxList<RecommendedFriend>(sessionManager.currentUser.uid, "recommendations", recommendationsType).filter { it.uid !in sessionManager.dismissedRecommendationUids })
    val friendRecommendations: StateFlow<List<RecommendedFriend>> = _friendRecommendations.asStateFlow()

    // Danh sach that cac tai khoan bi chan: REST moi lan mo man Profile,
    // khong cache Room. Nguon that: Firestore users/{uid}/blocked_users.
    internal val _blockedUsers = MutableStateFlow<List<BlockedUser>>(emptyList())
    val blockedUsers: StateFlow<List<BlockedUser>> = _blockedUsers.asStateFlow()

    // Tombstone trong phien (khong luu DB): id moment da xoa + uid ban da
    // an — mergeMoments loc bo chung de moment vua xoa/an khong hien lai
    // khi sync/feed/history tai lai truoc khi server lan xong. Xoa la vinh
    // vien tren server; an thi toggle duoc (mo lai se go khoi set khi co
    // thao tac bo an — hien chua co UI bo an).
    // Persist confirmed local deletions per account so stale REST/cache data
    // cannot resurrect them after a process restart.
    internal val deletedMomentIds = mutableSetOf<String>()
    internal val deletedMediaUrls = mutableSetOf<String>()

    internal val hiddenFriendUids = mutableSetOf<String>()

    internal val _moments = MutableStateFlow<List<Moment>>(emptyList())
    val moments: StateFlow<List<Moment>> = _moments.asStateFlow()
    internal val _momentIndex = MutableStateFlow(MomentIndex(java.time.ZoneId.systemDefault()))
    internal val momentIndex = _momentIndex.asStateFlow()

    internal val momentWriteLock = LocketXApplication.instance.momentCacheWriteLock
    internal val cachedFeed = CachedHistory()
    internal val cachedOwn = CachedHistory()
    // Count synchronization can advance the server cursor without hydrating the UI index.
    internal var ownHistoryHasCountOnlyPages = false
    internal var serverFeedHasMore = true
    internal val _serverOwnHasMore = MutableStateFlow(true)
    internal val serverOwnHistoryHasMore = _serverOwnHasMore.asStateFlow()
    internal var serverOwnHasMore: Boolean
        get() = _serverOwnHasMore.value
        set(value) { _serverOwnHasMore.value = value }
    internal val _displayOwnCoveredThrough = MutableStateFlow<Long?>(null)
    internal val displayOwnCoveredThrough = _displayOwnCoveredThrough.asStateFlow()

    internal class CachedHistory {
        var next: LocketXCache.MomentCursor? = null
        var hasMore = true
        var coveredThrough: Long? = null
        private var lastRead: LocketXCache.MomentCursor? = null

        fun advance(page: LocketXCache.MomentPage) {
            next = page.next
            hasMore = next != null
            if (page.rows.isNotEmpty()) {
                val last = page.rows.last()
                coveredThrough = last.timestampSeconds
                lastRead = LocketXCache.MomentCursor(last.timestampSeconds, last.id)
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

    internal var cacheClearJob: Job? = null
    internal var historyCursor: HistoryCursor? = null
    internal val feedSyncLock = Mutex()
    internal val historyReads = MomentReadFence()
    internal var feedRefreshJob: Job? = null
    internal var lastFeedRefreshAt = 0L
    internal val conversationSyncLock = Mutex()
    internal val chatSyncLock = Mutex()
    internal var chatSends = kotlinx.coroutines.SupervisorJob(viewModelScope.coroutineContext[Job])
    internal var syncJob: Job? = null
    internal var feedListenJob: Job? = null
    internal var chatListenJob: Job? = null
    internal var foreground = false
    internal var realtimeUnavailable = false
    internal fun listenerLinkageFailure(error: LinkageError) {
        realtimeUnavailable = true
        android.util.Log.e("LocketXListen", "Realtime transport unavailable; using REST fallback: " + com.locket.app.core.network.listenDiagnostic(error))
    }
    internal var cacheHydrated = false
    internal val cacheReady = kotlinx.coroutines.CompletableDeferred<Unit>()
    internal var friendsListenJob: Job? = null
    internal var conversationsListenJob: Job? = null
    internal var inboxListenJob: Job? = null
    internal var inboxRefreshJob: Job? = null
    internal var recommendationsJob: Job? = null
    internal var recommendationsFetchedAt = 0L
    internal val friendsSyncLock = Mutex()
    internal var friendsLive = false
    internal var conversationsLive = false
    internal val _feedLoading = MutableStateFlow(false)
    val feedLoading = _feedLoading.asStateFlow()
    internal val _feedError = MutableStateFlow<String?>(null)
    val feedError = _feedError.asStateFlow()
    internal val _feedRealtime = MutableStateFlow(false)
    val feedRealtime = _feedRealtime.asStateFlow()
    internal val _chatRealtime = MutableStateFlow(false)
    val chatRealtime = _chatRealtime.asStateFlow()
    internal var syncAgain = false
    internal var chatOpenJob: Job? = null
    internal var chatOpenMotionGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    internal var chatPollJob: Job? = null
    internal var activeFriendUid: String? = null
    internal var lastConversationSync = 0L
    internal val chatRefreshedAt = mutableMapOf<String, Long>()
    internal val chatPagination = mutableMapOf<String, String?>()
    // Bounded in-memory copy of recently opened conversations so
    // reopening a chat renders on the first frame instead of waiting for the
    // Room flow to emit again. Room stays the persistent source of truth and
    // overwrites this as soon as it emits. Cleared on logout/account switch.
    internal val chatRamCache = LinkedHashMap<String, List<ChatMessage>>()

    internal fun rememberChatRam(conversationId: String, messages: List<ChatMessage>) {
        chatRamCache.remove(conversationId)
        if (messages.isEmpty()) return
        chatRamCache[conversationId] = messages.takeLast(100)
        while (chatRamCache.size > 4) chatRamCache.remove(chatRamCache.keys.first())
    }
    internal val chatReceiptsSentThrough = mutableMapOf<String, Long>()
    internal var historyJob: Job? = null
    internal var ownHistoryCursor: HistoryCursor? = null
    internal var ownHistoryJob: Job? = null
    internal val _ownHistoryLoading = MutableStateFlow(false)
    val ownHistoryLoading = _ownHistoryLoading.asStateFlow()
    internal val _ownHistoryHasMore = MutableStateFlow(true)
    val ownHistoryHasMore = _ownHistoryHasMore.asStateFlow()
    internal val _ownHistoryError = MutableStateFlow<String?>(null)
    val ownHistoryError = _ownHistoryError.asStateFlow()
    internal val _ownHistoryCoveredThrough = MutableStateFlow<Long?>(null)
    val ownHistoryCoveredThrough = _ownHistoryCoveredThrough.asStateFlow()

    internal val _historyLoading = MutableStateFlow(false)
    val historyLoading = _historyLoading.asStateFlow()
    internal val _historyHasMore = MutableStateFlow(true)
    val historyHasMore = _historyHasMore.asStateFlow()
    internal sealed interface HistoryPagingProblem {
        val message: String
        data class Stalled(override val message: String) : HistoryPagingProblem
        data class Failure(override val message: String) : HistoryPagingProblem
    }

    internal val _historyProblem = MutableStateFlow<HistoryPagingProblem?>(null)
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
    internal class FriendHistory {
        var cursor: HistoryCursor? = null
        var hasMore = true
        var duplicateWindows = 0
    }
    internal val friendHistory = mutableMapOf<String, FriendHistory>()
    internal val _friendHistoryExhausted = MutableStateFlow<Set<String>>(emptySet())
    internal val friendHistoryExhausted = _friendHistoryExhausted.asStateFlow()

    internal val viewedMomentUids = ArrayDeque<String>()
    internal val momentViewsInFlight = mutableSetOf<Pair<String, String>>()
    internal var receiptAccount: Pair<String, Long>? = null

    // Luot xem moment CUA MINH (Batch 7a): map momentId -> so luot xem.
    // Chi co gia tri khi server tra 200; loi/401 -> khong co entry ->
    // UI an chip, khong hien so gia.
    internal val _momentViewCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val momentViewCounts: StateFlow<Map<String, Int>> = _momentViewCounts.asStateFlow()
    internal val _momentReactionSnapshots = MutableStateFlow<Map<String, List<MomentReaction>>>(emptyMap())
    internal val momentReactionSnapshots = _momentReactionSnapshots.asStateFlow()
    internal val _momentViewers = MutableStateFlow<Map<String, List<Friend>>>(emptyMap())
    val momentViewers = _momentViewers.asStateFlow()
    // Ho so da resolve cho nguoi tha bieu cam nhung khong con la ban be
    // (khong nam trong _friends, co the cung khong nam trong viewers):
    // uid -> ten/avatar that tu cache/fetchUsers/fetchUserV2/doc.
    internal val _activityProfiles = MutableStateFlow<Map<String, Friend>>(emptyMap())
    val activityProfiles = _activityProfiles.asStateFlow()
    internal val activityProfileAttempts = mutableSetOf<String>()
    internal val _momentViewErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val momentViewErrors = _momentViewErrors.asStateFlow()
    internal val _momentViewsLoading = MutableStateFlow<Set<String>>(emptySet())
    val momentViewsLoading = _momentViewsLoading.asStateFlow()

    // Nut tat "Hien luot xem" o Mod Center. Mac dinh bat; tat thi an
    // chip luot xem du server co tra so lieu.
    internal val _showViewCount = MutableStateFlow(sessionManager.showViewCount)
    val showViewCount: StateFlow<Boolean> = _showViewCount.asStateFlow()

    /**
     * Tai luot xem cho 1 moment CUA MINH (owner_uid == myUid). Khong goi
     * cho moment cua ban (server tra 401 "User does not have access to
     * this moment"). Loi thi giu gia tri cu (hoac rong -> an chip).
     */
    internal fun <T> boundedActivity(old: Map<String, T>, id: String, value: T): Map<String, T> =
        LinkedHashMap(old).apply { remove(id); put(id, value); while (size > 64) remove(keys.first()) }

    internal val foregroundPrefetchJobs = mutableSetOf<Job>()
    internal val prefetchSlots = kotlinx.coroutines.sync.Semaphore(3)
    internal val avatarPrefetchSlots by lazy {
        val manager = com.locket.app.app.LocketXApplication.instance
            .getSystemService(android.app.ActivityManager::class.java)
        kotlinx.coroutines.sync.Semaphore(com.locket.app.core.media.avatarConcurrency(
            manager?.isLowRamDevice ?: true, manager?.memoryClass ?: 0))
    }
    internal var recentAvatarJob: Job? = null
    internal val prefetchInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    internal val _selectedFriend = MutableStateFlow<Friend?>(null)
    val selectedFriend: StateFlow<Friend?> = _selectedFriend.asStateFlow()

    val filteredMoments: StateFlow<List<Moment>> = combine(_moments, _momentIndex, _selectedFriend) { moments, index, friend ->
        if (friend == null) moments else index.byOwner(friend.uid)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _moments.value)

    internal enum class SocialLoad { Loading, Ready, Failed }

    internal val _friendsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val friendsLoad = _friendsLoad.asStateFlow()
    internal val _conversationsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val conversationsLoad = _conversationsLoad.asStateFlow()
    internal val _groupsLoad = MutableStateFlow(SocialLoad.Loading)
    internal val groupsLoad = _groupsLoad.asStateFlow()

    internal val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    // Shared account-scoped group snapshot: never reset it on tab navigation.
    internal val groupCacheType = object : com.google.gson.reflect.TypeToken<List<JsonObject>>() {}.type
    internal val _groupRows = MutableStateFlow<List<JsonObject>?>(
        sessionManager.readAux(sessionManager.currentUser.uid, "groups")?.let {
            readAuxList<JsonObject>(sessionManager.currentUser.uid, "groups", groupCacheType)
        }
    )
    internal val groupRows = _groupRows.asStateFlow()
    // Only conversations the user actually opened; no background message downloads.
    internal data class GroupChatRam(val records: List<JsonObject>, val cursor: Long?)
    internal val groupChatRam = LinkedHashMap<String, GroupChatRam>()

    internal val _unreadGroupIds = MutableStateFlow(groupUnreadIds(sessionManager.currentUser.uid, _groupRows.value.orEmpty()))
    internal val unreadGroupIds = _unreadGroupIds.asStateFlow()

    internal val _groupMemberProfiles = MutableStateFlow<Map<String, Friend>>(emptyMap())
    internal val groupMemberProfiles = _groupMemberProfiles.asStateFlow()
    internal val groupProfileLock = Mutex()
    internal val groupProfileAttempts = mutableMapOf<String, Long>()

    internal val _groupEventVersion = MutableStateFlow(0L)
    internal val groupEventVersion = _groupEventVersion.asStateFlow()
    internal val groupSyncLock = Mutex()
    internal var groupListenJob: Job? = null

    // Send-only write-ahead journal. Keep only the token, membership and text
    // fingerprint (no message body); unresolved sends are never replayed.
    internal val groupSendLock = Mutex()
    internal val groupSendJournalKey = "group-send-journal-v1"
    internal data class GroupSendEntry(val token: String, val groupId: String, val membership: Long, val digest: String)

    // A recovery request is bound to the exact journal and session that
    // produced it. Explicit user confirmation retires local entries only.
    internal class GroupSendRecovery(
        val owner: String, val groupId: String, val generation: Long,
        internal val snapshot: String?, internal val tokens: Set<String>,
        val allEntries: Boolean
    ) : IllegalStateException("Có lệnh gửi nhóm chưa xác nhận")

    // Tin nhan that cua cuoc tro chuyen dang mo (Room cache-first + sync tu Firestore).
    internal val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages.asStateFlow()
    data class PendingChat(val token: String, val receiver: String, val text: String, val createdAt: Long, val acknowledged: Boolean = false, val failed: Boolean = false)
    internal val _pendingChat = MutableStateFlow<List<PendingChat>>(emptyList())
    val pendingChat = _pendingChat.asStateFlow()
    // Lock per account and moment, across Home recomposition/navigation.
    internal val _sendingMomentReplies = MutableStateFlow<Set<Pair<String, String>>>(emptySet())
    val sendingMomentReplies = _sendingMomentReplies.asStateFlow()

    internal val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    internal val _isChatLoading = MutableStateFlow(false)
    val isChatLoading: StateFlow<Boolean> = _isChatLoading.asStateFlow()

    internal var chatMessagesJob: Job? = null
    internal var chatAttachmentsJob: Job? = null
    internal val _cachedChatAttachments = MutableStateFlow<Map<String, Moment>>(emptyMap())
    internal val cachedChatAttachments = _cachedChatAttachments.asStateFlow()
    internal val chatStart = MutableStateFlow(LocketXCache.ChatCursor(Long.MIN_VALUE, ""))
    internal var chatHasOlderCache = false
    internal val chatTombstones = mutableMapOf<String, MutableSet<String>>()

    // Phan trang tin cu trong chat dang mo: token trang ke tiep cua
    // Firestore REST list (nextPageToken, null = het tin cu). Chi dat lai
    // khi mo chat moi; refresh/polling chi tai lai trang 1 (100 tin moi
    // nhat) nen khong cham vao token — tranh tai trung trang cu da tai.
    internal var chatNextPageToken: String? = null
    internal val _chatHasMoreOlder = MutableStateFlow(true)
    val chatHasMoreOlder: StateFlow<Boolean> = _chatHasMoreOlder.asStateFlow()
    internal val _isLoadingOlderChat = MutableStateFlow(false)
    val isLoadingOlderChat: StateFlow<Boolean> = _isLoadingOlderChat.asStateFlow()
    internal var chatOlderJob: Job? = null

    internal val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    internal val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    internal val _isLoggedIn = MutableStateFlow(sessionManager.isLoggedIn)
    val isLoggedInFlow: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    val isLoggedIn: Boolean
        get() = sessionManager.isLoggedIn


    // Tra loi rieng 1 ban: bam vao moment cua ban do -> mo camera, gui chi cho ban do.
    // Dat truoc khi mo man hinh camera; camera tu xoa khi roi man hinh / dang xong / huy.
    internal val _replyToFriend = MutableStateFlow<Friend?>(null)
    val replyToFriend: StateFlow<Friend?> = _replyToFriend.asStateFlow()

    internal val rewindLock = Mutex()

    internal data class OwnStreakDisplay(
        val count: Int,
        val authoritative: Boolean,
        val end: java.time.LocalDate? = null
    )
    internal data class StreakSnapshot(
        val owner: String,
        val fetchedDay: java.time.LocalDate,
        val streak: ServerStreak
    )
    internal val displayStreak = MutableStateFlow<StreakSnapshot?>(null)
    internal val streakReadLock = Mutex()
    internal var streakDisplayJob: Job? = null
    internal var lastStreakReadOwner: String? = null
    internal var lastStreakReadAt = 0L


    internal val scope: kotlinx.coroutines.CoroutineScope get() = viewModelScope

    internal val uploadCoordinator = com.locket.app.feature.upload.UploadCoordinator(
        scope = viewModelScope,
        sessionManager = sessionManager,
        apiClient = apiClient,
        activeAccount = { activeAccount(it) },
        momentIndex = { _momentIndex.value },
        refreshFeed = { refreshFeed() },
        hasRealtimeNetwork = { hasRealtimeNetwork() },
        fetchServerStreak = { fetchAndRememberServerStreak(it) },
        todayYyyymmdd = { todayYyyymmdd() },
        invalidateDisplayStreak = { invalidateDisplayStreak(it) },
        refreshDisplayStreak = { owner, force -> refreshDisplayStreak(owner, force) }
    )
    val momentUploadFailures get() = uploadCoordinator.momentUploadFailures
    internal val uploadPreviews get() = uploadCoordinator.uploadPreviews
    val streakRecoveryRevision get() = uploadCoordinator.streakRecoveryRevision
    internal fun prepareMomentThumbnail(bitmap: Bitmap, original: ByteArray? = null,
        onStats: ((com.locket.app.core.media.PhotoEncodingStats) -> Unit)? = null) =
        uploadCoordinator.prepareMomentThumbnail(bitmap, original, onStats)
    internal suspend fun enqueueMoment(bitmap: Bitmap, caption: String, recipients: List<String>,
        videoFile: File?, preparedThumbnail: Deferred<ByteArray>?, overlaysJson: String = "[]",
        restoreDate: Int? = null, selfOnly: Boolean = false, expectedOwner: String? = null,
        groupId: String? = null, originalPhoto: ByteArray? = null) =
        uploadCoordinator.enqueueMoment(bitmap, caption, recipients, videoFile, preparedThumbnail,
            overlaysJson, restoreDate, selfOnly, expectedOwner, groupId, originalPhoto)
    fun retryMomentUpload(id: Long) = uploadCoordinator.retryMomentUpload(id)
    fun discardMomentUpload(id: Long) = uploadCoordinator.discardMomentUpload(id)
    internal suspend fun fetchRecoveryCandidate(owner: String) = uploadCoordinator.fetchRecoveryCandidate(owner)
    internal fun acceptOutboxUpdate(update: com.locket.app.feature.upload.MomentOutboxUpdate) =
        uploadCoordinator.acceptOutboxUpdate(update)
    internal fun pruneConfirmedUploadPreviews(index: com.locket.app.feature.feed.MomentIndex) =
        uploadCoordinator.pruneConfirmedUploadPreviews(index)
    internal fun restoreMomentUploads() = uploadCoordinator.restoreMomentUploads()
    internal fun clearMomentUploads() = uploadCoordinator.clearMomentUploads()

    override fun onCleared() {
        clearMomentUploads()
        super.onCleared()
    }

    data class PollVoteState(val selected: String?, val pending: Boolean = false)
    internal val _pollVotes = MutableStateFlow<Map<String, PollVoteState>>(emptyMap())
    val pollVotes = _pollVotes.asStateFlow()
    internal val seenReactionVersions = LinkedHashSet<String>()
    internal val pendingReactionVersions = mutableSetOf<String>()
    internal val _seenReactionKeys = MutableStateFlow<Set<String>>(emptySet())
    val seenReactionKeys = _seenReactionKeys.asStateFlow()

    internal data class OutgoingRequests(
        val account: String = "",
        val requests: List<FriendRequest> = emptyList(),
        val loading: Boolean = true,
        val stale: Boolean = false
    )

    internal val _outgoingRequests = MutableStateFlow(OutgoingRequests())
    internal val outgoingRequests = _outgoingRequests.asStateFlow()

    internal var friendsScreenRefresh: Pair<AvatarProfiles.Account, Long>? = null
    internal var friendsScreenRefreshJob: Job? = null

    /**
     * Xoa 1 moment cua minh: goi deleteMomentV2 {owner_uid, moment_uid,
     * delete_globally}. Chi bao thanh cong khi server tra 200; xong bo
     * moment khoi danh sach hien thi + Room cache (ghi tombstone de sync
     * sau khong tai lai) roi refresh feed that tu server.
     * deleteGlobally = true: xoa cho moi nguoi (ban be khong xem duoc
     * nua); false: chi xoa khoi lich su cua minh (xem ApiClient).
     */
    internal val deletingMomentIds = mutableSetOf<String>()

    internal val ownBirthdayLock = Mutex()
    internal var ownBirthdayRetry: Pair<String, Long>? = null

    internal val avatarEditLock = Mutex()
    internal var ownAvatarJob: Job? = null
    internal var ownAvatarJobSource: Pair<AvatarProfiles.Account, String>? = null

    @androidx.annotation.Keep
    internal data class BirthdaySnapshot(val ids: List<String>, val values: Map<String, Int>, val expiresAt: Long)
    internal val birthdayLock = Mutex()

    // Screen entry is cache-first. Explicit post-edit refreshes still bypass
    // this short cooldown and preserve the existing mutation callbacks.
    internal var profileScreenRefresh: Pair<AvatarProfiles.Account, Long>? = null

    /**
     * Link mời QR thật (generateInviteToken + createDynamicLink,
     * type=QRCode như gốc). Cache persistent theo uid + type trong aux
     * (invite:QRCode); copy/share lấy type riêng qua inviteLinkForType.
     */
    internal val _inviteLink = MutableStateFlow(sessionManager.readAux(sessionManager.currentUser.uid, "invite:QRCode"))
    val inviteLink: StateFlow<String?> = _inviteLink.asStateFlow()

    internal val _inviteLinkLoading = MutableStateFlow(false)
    val inviteLinkLoading: StateFlow<Boolean> = _inviteLinkLoading.asStateFlow()

    internal var logoutJob: Job? = null

    // Run only after all fields, including the persistent upload journal, exist.
    init {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            MomentOutboxJob.updates.collect { acceptOutboxUpdate(it) }
        }
        val startupAccount = sessionManager.currentUser.uid
        restoreDeletedMomentIds(startupAccount)
        if (_isLoggedIn.value) refreshOwnAvatar(sessionManager.currentUser)
        scope.launch {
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
                    prefetchRecentAvatars(_friends.value)
                    apiClient.seedUserNames(_friends.value)
                    val cachedOwners = withContext(Dispatchers.Default) {
                        _moments.value.distinctBy { it.userUid }.map { Friend(it.userUid, "", it.userName, it.userAvatarUrl) }
                    }
                    if (activeAccount(startupAccount)) apiClient.seedUserNames(cachedOwners)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Preserve existing legacy cache and login; don't erase data on a read failure.
                android.util.Log.e("LocketXStartup", "Room cache hydration failed: " + e.javaClass.simpleName)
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
