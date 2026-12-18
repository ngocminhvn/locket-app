package com.locket.app.core.database

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.locket.app.core.storage.SessionManager
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.Moment

/**
 * Lop cache that duy nhat cua app (Room/SQLite).
 *
 * - Nguon hien thi chinh: UI doc Flow tu Room -> mo app la thay du lieu
 *   cache ngay, khong cho mang. Sync chay nen, xong moi ghi de Room.
 * - Chi luu ban sao du lieu that da lay tu API. Khong sinh du lieu gia.
 * - Keep one widget moment in preferences for widget updates. Full moment
 *   history is stored in Room.
 * - Token/email/savedEmail van o SessionManager, khong chuyen sang Room.
 */
class LocketXCache(
    private val db: LocketXDatabase,
    private val sessionManager: SessionManager
) {
    private val dao: LocketXDao get() = db.dao()

    internal data class MomentCursor(val time: Long, val id: String)
    internal data class MomentPage(val rows: List<Moment>, val next: MomentCursor?)

    internal suspend fun readMomentPage(before: MomentCursor? = null, owner: String? = null): MomentPage {
        val limit = 100
        val rows = when {
            owner == null && before == null -> dao.newestMoments(limit + 1)
            owner == null -> dao.olderMoments(checkNotNull(before).time, before.id, limit + 1)
            before == null -> dao.newestOwnMoments(owner, limit + 1)
            else -> dao.olderOwnMoments(owner, before.time, before.id, limit + 1)
        }
        return withContext(Dispatchers.Default) {
            val next = if (rows.size > limit) rows[limit - 1].let { MomentCursor(it.timestampSeconds, it.id) } else null
            MomentPage(rows.take(limit).map { it.toModel() }, next)
        }
    }

    internal suspend fun momentsByIds(ids: Collection<String>): Map<String, Moment> {
        val batches = ids.chunked(400).map { dao.momentsByIds(it) }
        return withContext(Dispatchers.Default) {
            buildMap { for (batch in batches) for (row in batch) put(row.id, row.toModel()) }
        }
    }

    internal suspend fun deleteMomentsByOwner(account: String, owner: String) {
        if (isActive(account)) db.withTransaction {
            dao.deleteMomentsByOwner(owner)
            dao.deleteRewindPicksBySender(owner)
        }
    }

    internal suspend fun readRewind(owner: String, eventKey: String): List<Moment> {
        if (!isActive(owner)) return emptyList()
        val rows = dao.rewindPicks(owner, eventKey)
        return if (!isActive(owner)) emptyList() else rows.map {
            Moment(id = it.id, userUid = it.senderUid, userName = "", thumbnailUrl = it.thumbnailUrl,
                videoUrl = it.videoUrl, caption = it.caption, timestampSeconds = it.timestampSeconds,
                overlaysJson = it.overlaysJson, groupId = it.groupId,
                groupConversationOnly = it.groupConversationOnly, groupMetadataKnown = it.groupMetadataKnown)
        }
    }

    internal suspend fun rewindCandidates(owner: String, start: Long, end: Long, limit: Int): List<Moment> {
        if (!isActive(owner)) return emptyList()
        val own = dao.rewindOwnCandidates(owner, start, end, limit)
        val others = dao.rewindOtherCandidates(owner, start, end, limit)
        return if (!isActive(owner)) emptyList() else (own + others).map { it.toModel() }
    }

    internal suspend fun saveRewind(owner: String, eventKey: String, moments: List<Moment>) {
        if (!isActive(owner)) return
        val rows = moments.map {
            RewindPickEntity(owner, eventKey, it.id, it.userUid, it.thumbnailUrl,
                it.videoUrl, it.caption, it.timestampSeconds, it.overlaysJson,
                it.groupId, it.groupConversationOnly, it.groupMetadataKnown)
        }
        dao.replaceRewindPicks(owner, eventKey, rows)
    }

    internal fun observeOwnMomentCount(owner: String): Flow<Int?> =
        dao.observeOwnMomentCount(owner).map { count -> if (isActive(owner)) count else null }.distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun observeOwnStreak(owner: String, today: java.time.LocalDate, zone: java.time.ZoneId): Flow<CachedStreak> =
        db.invalidationTracker.createFlow("moments").mapLatest {
            if (!isActive(owner)) return@mapLatest CachedStreak()
            val value = countOwnStreak(today) { day ->
                dao.hasOwnMomentBetween(owner, day.atStartOfDay(zone).toEpochSecond(),
                    day.plusDays(1).atStartOfDay(zone).toEpochSecond())
            }
            if (isActive(owner)) value else CachedStreak()
        }.distinctUntilChanged()

    suspend fun latestMomentByFriend(uid: String): Moment? = dao.latestMomentByFriend(uid)?.toModel()

    fun observeFriends(): Flow<List<Friend>> =
        dao.observeFriends().map { list -> list.map { it.toModel() } }

    fun observeConversations(): Flow<List<Conversation>> =
        dao.observeConversations().map { list -> list.map { it.toModel() } }

    internal data class ChatCursor(val time: Long, val id: String)
    internal data class ChatWindow(val first: ChatCursor, val hasOlder: Boolean)

    internal suspend fun chatWindow(conversationId: String, before: ChatCursor? = null): ChatWindow? {
        val size = 100
        val rows = if (before == null) dao.newestChatMessageKeys(conversationId, size + 1)
        else dao.olderChatMessageKeys(conversationId, before.time, before.id, size + 1)
        val oldest = rows.getOrNull(minOf(size, rows.size) - 1) ?: return null
        // Keep a lower bound so new messages never shift older visible rows out.
        return ChatWindow(ChatCursor(oldest.createdAtMs, oldest.id), rows.size > size)
    }

    internal fun observeChatMessages(conversationId: String, cursor: ChatCursor): Flow<List<ChatMessage>> = flow {
        var mapped = emptyMap<String, Pair<ChatMessageEntity, ChatMessage>>()
        dao.observeChatMessagesFrom(conversationId, cursor.time, cursor.id).distinctUntilChanged().collect { rows ->
            val messages = withContext(Dispatchers.Default) {
                val next = HashMap<String, Pair<ChatMessageEntity, ChatMessage>>(rows.size)
                rows.map { entity ->
                    val previous = mapped[entity.id]
                    val entry = if (previous?.first == entity) previous else entity to entity.toModel()
                    next[entity.id] = entry
                    entry.second
                }.also { mapped = next }
            }
            emit(messages)
        }
    }

    internal suspend fun applyChatChanges(account: String, conversationId: String, messages: List<ChatMessage>, deleted: Set<String> = emptySet()) {
        val entities = withContext(Dispatchers.Default) { messages.map { it.toEntity() } }
        if (entities.isEmpty() && deleted.isEmpty()) return
        db.withTransaction {
            if (isActive(account)) dao.applyChatChanges(conversationId, entities, deleted)
        }
    }

    internal suspend fun insertOlderChatMessages(account: String, messages: List<ChatMessage>) {
        val entities = withContext(Dispatchers.Default) { messages.map { it.toEntity() } }
        if (entities.isEmpty()) return
        db.withTransaction {
            if (isActive(account)) dao.insertOlderChatMessages(entities)
        }
    }

    internal suspend fun applyMomentChanges(
        account: String,
        upserts: List<Moment>,
        deleted: Set<String>,
        newest: Moment?,
        widgetChanged: Boolean
    ) {
        val entities = withContext(Dispatchers.Default) { upserts.map { it.toEntity() } }
        if (!isActive(account)) return
        if (entities.isNotEmpty() || deleted.isNotEmpty()) db.withTransaction {
            dao.applyMomentDelta(entities, deleted)
            deleted.chunked(400).forEach { dao.deleteRewindPicks(it) }
        }
        if (widgetChanged && isActive(account)) {
            val latest = dao.newestMoments(1).firstOrNull()?.toModel() ?: newest
            if (isActive(account)) sessionManager.saveWidgetMoment(account, latest)
        }
    }

    /** A background read can fill a missing row, never overwrite a live row.
     * Caller holds the application's moment cache write lock. */
    internal suspend fun insertPrefetchedMoment(account: String, moment: Moment, stillCurrent: () -> Boolean) {
        val entity = moment.toEntity()
        db.withTransaction {
            if (isActive(account) && stillCurrent()) dao.insertMissingMoment(entity)
        }
    }

    private fun isActive(account: String): Boolean =
        !sessionManager.roomCacheClearPending && sessionManager.isLoggedIn && sessionManager.currentUser.uid == account

    suspend fun saveMomentChanges(account: String, before: List<Moment>, after: List<Moment>, tombstones: Set<String>) {
        val delta = withContext(Dispatchers.Default) {
            val old = before.associateByTo(HashMap()) { it.id }
            val deleted = HashSet(tombstones)
            val upserts = after.mapNotNull { next ->
                val previous = old.remove(next.id)
                if (previous != next) next.toEntity() else null
            }
            deleted.addAll(old.keys)
            upserts to deleted
        }
        if (!isActive(account)) return
        if (delta.first.isNotEmpty() || delta.second.isNotEmpty()) db.withTransaction {
            dao.applyMomentDelta(delta.first, delta.second)
            delta.second.chunked(400).forEach { dao.deleteRewindPicks(it) }
        }
        if (isActive(account) && (before.firstOrNull() != after.firstOrNull() || !sessionManager.hasWidgetMoment(account))) {
            val latest = dao.newestMoments(1).firstOrNull()?.toModel() ?: after.firstOrNull()
            if (isActive(account)) sessionManager.saveWidgetMoment(account, latest)
        }
    }

    suspend fun saveFriends(friends: List<Friend>) {
        dao.reconcileFriends(friends.map { it.toEntity() })
        withContext(Dispatchers.IO) { sessionManager.saveFriends(friends) }
    }

    suspend fun saveConversations(conversations: List<Conversation>) {
        // Sua hang UID cu: neu displayName dang la UID nhung bang friends
        // co ten that thi thay bang ten that — khong de hang UID nam lai
        // trong cache roi hien ra du sync moi da resolve duoc.
        val repaired = conversations.map { c ->
            if (c.friend.displayName.isBlank() || c.friend.displayName == c.friend.uid) {
                val cached = dao.getFriend(c.friend.uid)?.toModel()
                if (cached != null && cached.displayName.isNotBlank() && cached.displayName != cached.uid) {
                    c.copy(
                        friend = c.friend.copy(
                            displayName = cached.displayName,
                            username = cached.username.ifBlank { c.friend.username },
                            avatarUrl = cached.avatarUrl.ifBlank { c.friend.avatarUrl }
                        )
                    )
                } else c
            } else c
        }
        dao.reconcileConversations(repaired.map { it.toEntity() })
    }

    /** Record feed paging state (exhausted + last fetch) for [owner]. */
    internal suspend fun recordPaging(owner: String, feedKey: String, exhausted: Boolean) {
        if (!isActive(owner)) return
        runCatching {
            dao.upsertPagingState(PagingStateEntity(owner, feedKey, exhausted, System.currentTimeMillis()))
        }
    }

    internal suspend fun pagingExhausted(owner: String, feedKey: String): Boolean =
        runCatching { dao.pagingState(owner, feedKey) }
            .getOrNull()
            ?.takeIf { it.payloadVersion == PagingStateEntity.PAYLOAD_VERSION }
            ?.exhausted == true

    /** Touch profile LRU rows and evict beyond [keep] most recent. */
    internal suspend fun touchProfiles(owner: String, uids: Collection<String>, keep: Int = 500) {
        if (!isActive(owner) || uids.isEmpty()) return
        val now = System.currentTimeMillis()
        runCatching {
            dao.upsertProfileAccess(uids.distinct().map { ProfileAccessEntity(it, owner, now) })
            dao.evictProfileAccess(owner, keep)
        }
    }

    suspend fun clearAll() {
        dao.clearAll()
        sessionManager.roomCacheClearPending = false
    }

    /**
     * Migrate 1 lan duy nhat: chuyen cache JSON cu trong SharedPreferences
     * (cached_moments / cached_friends) sang Room. Chi chay khi Room con
     * trong; xong danh dau bang co room_cache_migrated_v1 trong prefs.
     * Khong xoa JSON cu — de lam fallback, widget van dung no.
     */
    suspend fun migrateLegacyCacheIfNeeded() {
        if (sessionManager.roomCacheMigrated) return
        if (dao.momentCount() == 0) {
            val legacy = sessionManager.getSavedMoments()
            if (legacy.isNotEmpty()) {
                dao.replaceMoments(legacy.map { it.toEntity() })
            }
        }
        if (dao.friendCount() == 0) {
            val legacy = sessionManager.getFriends()
            if (legacy.isNotEmpty()) {
                dao.replaceFriends(legacy.map { it.toEntity() })
            }
        }
        sessionManager.roomCacheMigrated = true
    }
}


internal data class CachedStreak(val count: Int = 0, val end: java.time.LocalDate? = null)

internal suspend fun countOwnStreak(today: java.time.LocalDate, hasMoment: suspend (java.time.LocalDate) -> Boolean): CachedStreak {
    val todayPresent = hasMoment(today)
    var day = today.minusDays(1)
    var count = if (todayPresent) 1 else 0
    while (hasMoment(day)) {
        count++
        day = day.minusDays(1)
    }
    return when {
        count == 0 -> CachedStreak()
        todayPresent -> CachedStreak(count, today)
        else -> CachedStreak(count, today.minusDays(1))
    }
}
