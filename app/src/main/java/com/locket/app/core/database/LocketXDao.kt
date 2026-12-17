package com.locket.app.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LocketXDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPagingState(row: PagingStateEntity)

    @Query("SELECT * FROM paging_state WHERE owner = :owner AND feedKey = :feedKey LIMIT 1")
    suspend fun pagingState(owner: String, feedKey: String): PagingStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfileAccess(rows: List<ProfileAccessEntity>)

    @Query("DELETE FROM profile_access WHERE owner = :owner AND uid NOT IN (SELECT uid FROM profile_access WHERE owner = :owner ORDER BY lastAccessAtMs DESC LIMIT :keep)")
    suspend fun evictProfileAccess(owner: String, keep: Int)

    @Query("DELETE FROM paging_state")
    suspend fun clearPagingState()

    @Query("DELETE FROM profile_access")
    suspend fun clearProfileAccess()

    @Query("SELECT * FROM rewind_picks WHERE owner = :owner AND eventKey = :eventKey ORDER BY timestampSeconds ASC, id ASC")
    suspend fun rewindPicks(owner: String, eventKey: String): List<RewindPickEntity>

    @Query("SELECT * FROM moments WHERE userUid = :owner AND timestampSeconds >= :start AND timestampSeconds < :end AND isLocal = 0 ORDER BY timestampSeconds ASC, id ASC LIMIT :limit")
    suspend fun rewindOwnCandidates(owner: String, start: Long, end: Long, limit: Int): List<MomentEntity>

    @Query("SELECT * FROM moments WHERE userUid != :owner AND timestampSeconds >= :start AND timestampSeconds < :end AND isLocal = 0 ORDER BY timestampSeconds ASC, id ASC LIMIT :limit")
    suspend fun rewindOtherCandidates(owner: String, start: Long, end: Long, limit: Int): List<MomentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRewindPicks(rows: List<RewindPickEntity>)

    @Query("DELETE FROM rewind_picks WHERE owner = :owner AND eventKey = :eventKey")
    suspend fun deleteRewindEvent(owner: String, eventKey: String)

    @Query("DELETE FROM rewind_picks WHERE id IN (:ids)")
    suspend fun deleteRewindPicks(ids: List<String>)

    @Query("DELETE FROM rewind_picks WHERE senderUid = :uid")
    suspend fun deleteRewindPicksBySender(uid: String)

    @Query("DELETE FROM rewind_picks")
    suspend fun clearRewindPicks()

    @Transaction
    suspend fun replaceRewindPicks(owner: String, eventKey: String, rows: List<RewindPickEntity>) {
        deleteRewindEvent(owner, eventKey)
        if (rows.isNotEmpty()) insertRewindPicks(rows)
    }

    // Moments: moi nhat len truoc (giong thu tu feed cua API)
    @Query("SELECT * FROM moments ORDER BY timestampSeconds DESC, id DESC LIMIT :limit")
    suspend fun newestMoments(limit: Int): List<MomentEntity>

    @Query("""
        SELECT * FROM moments WHERE (timestampSeconds, id) < (:time, :id)
        ORDER BY timestampSeconds DESC, id DESC LIMIT :limit
    """)
    suspend fun olderMoments(time: Long, id: String, limit: Int): List<MomentEntity>

    @Query("""
        SELECT * FROM moments WHERE userUid = :uid AND (timestampSeconds, id) < (:time, :id)
        ORDER BY timestampSeconds DESC, id DESC LIMIT :limit
    """)
    suspend fun olderOwnMoments(uid: String, time: Long, id: String, limit: Int): List<MomentEntity>

    @Query("SELECT * FROM moments WHERE userUid = :uid ORDER BY timestampSeconds DESC, id DESC LIMIT :limit")
    suspend fun newestOwnMoments(uid: String, limit: Int): List<MomentEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM moments WHERE userUid = :owner AND timestampSeconds >= :start AND timestampSeconds < :end)")
    suspend fun hasOwnMomentBetween(owner: String, start: Long, end: Long): Boolean

    @Query("SELECT * FROM moments WHERE id IN (:ids)")
    suspend fun momentsByIds(ids: List<String>): List<MomentEntity>

    @Query("DELETE FROM moments WHERE userUid = :uid")
    suspend fun deleteMomentsByOwner(uid: String)

    @Query("SELECT * FROM moments WHERE userUid = :uid ORDER BY timestampSeconds DESC, id DESC LIMIT 1")
    suspend fun latestMomentByFriend(uid: String): MomentEntity?

    @Query("SELECT * FROM friends ORDER BY displayName COLLATE NOCASE ASC")
    fun observeFriends(): Flow<List<FriendEntity>>

    @Query("SELECT * FROM conversations ORDER BY lastMessageAtMs DESC, id ASC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM friends WHERE uid = :uid LIMIT 1")
    suspend fun getFriend(uid: String): FriendEntity?

    @Query("SELECT COUNT(*) FROM moments")
    suspend fun momentCount(): Int

    @Query("SELECT COUNT(*) FROM moments WHERE userUid = :owner")
    fun observeOwnMomentCount(owner: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM friends")
    suspend fun friendCount(): Int

    @Query("SELECT * FROM friends")
    suspend fun snapshotFriends(): List<FriendEntity>

    @Query("SELECT * FROM conversations")
    suspend fun snapshotConversations(): List<ConversationEntity>

    @Query("SELECT * FROM chat_messages WHERE id IN (:ids)")
    suspend fun snapshotChatMessages(ids: List<String>): List<ChatMessageEntity>

    @Query("DELETE FROM moments WHERE id IN (:ids)")
    suspend fun deleteMoments(ids: List<String>)

    @Query("DELETE FROM friends WHERE uid IN (:ids)")
    suspend fun deleteFriends(ids: List<String>)

    @Query("DELETE FROM conversations WHERE id IN (:ids)")
    suspend fun deleteConversations(ids: List<String>)

    @Transaction
    suspend fun applyMomentDelta(upserts: List<MomentEntity>, deleted: Set<String>) {
        deleted.chunked(400).forEach { deleteMoments(it) }
        if (upserts.isNotEmpty()) insertMoments(upserts)
    }

    @Transaction
    suspend fun reconcileFriends(friends: List<FriendEntity>) {
        val old = snapshotFriends().associateBy { it.uid }
        val keys = friends.mapTo(HashSet()) { it.uid }
        (old.keys - keys).chunked(400).forEach { deleteFriends(it) }
        val changed = friends.filter { old[it.uid] != it }
        if (changed.isNotEmpty()) insertFriends(changed)
    }

    @Transaction
    suspend fun reconcileConversations(conversations: List<ConversationEntity>) {
        val old = snapshotConversations().associateBy { it.id }
        val keys = conversations.mapTo(HashSet()) { it.id }
        (old.keys - keys).chunked(400).forEach { deleteConversations(it) }
        val changed = conversations.filter { old[it.id] != it }
        if (changed.isNotEmpty()) insertConversations(changed)
    }

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId AND id IN (:ids)")
    suspend fun deleteChatMessages(conversationId: String, ids: List<String>)

    @Transaction
    suspend fun applyChatChanges(conversationId: String, messages: List<ChatMessageEntity>, deleted: Set<String>) {
        deleted.chunked(400).forEach { deleteChatMessages(conversationId, it) }
        upsertChangedChatMessages(messages)
    }

    @Transaction
    suspend fun upsertChangedChatMessages(messages: List<ChatMessageEntity>) {
        for (batch in messages.chunked(400)) {
            val old = snapshotChatMessages(batch.map { it.id }).associateBy { it.id }
            val changed = batch.filter { old[it.id] != it }
            if (changed.isNotEmpty()) insertChatMessages(changed)
        }
    }

    @Query("DELETE FROM moments")
    suspend fun clearMoments()

    @Query("DELETE FROM friends")
    suspend fun clearFriends()

    @Query("DELETE FROM conversations")
    suspend fun clearConversations()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMoments(moments: List<MomentEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissingMoment(moment: MomentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFriends(friends: List<FriendEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversations(conversations: List<ConversationEntity>)

    // Thay toan bo bang trong 1 transaction: khong bao gio thay bang
    // trong do / du lieu nua voi (khop hanh vi cu: sync xong moi thay list).
    @Transaction
    suspend fun replaceMoments(moments: List<MomentEntity>) {
        clearMoments()
        if (moments.isNotEmpty()) insertMoments(moments)
    }

    @Transaction
    suspend fun replaceFriends(friends: List<FriendEntity>) {
        clearFriends()
        if (friends.isNotEmpty()) insertFriends(friends)
    }

    @Transaction
    suspend fun replaceConversations(conversations: List<ConversationEntity>) {
        clearConversations()
        if (conversations.isNotEmpty()) insertConversations(conversations)
    }

    // The paging window only needs keys, which are covered by the chat index.
    @Query("""
        SELECT createdAtMs, id FROM chat_messages WHERE conversationId = :conversationId
        ORDER BY createdAtMs DESC, id DESC LIMIT :limit
    """)
    suspend fun newestChatMessageKeys(conversationId: String, limit: Int): List<ChatMessageKey>

    @Query("""
        SELECT createdAtMs, id FROM chat_messages WHERE conversationId = :conversationId
        AND (createdAtMs, id) < (:time, :id)
        ORDER BY createdAtMs DESC, id DESC LIMIT :limit
    """)
    suspend fun olderChatMessageKeys(conversationId: String, time: Long, id: String, limit: Int): List<ChatMessageKey>

    @Query("""
        SELECT * FROM chat_messages WHERE conversationId = :conversationId
        AND (createdAtMs, id) >= (:time, :id)
        ORDER BY createdAtMs ASC, id ASC
    """)
    fun observeChatMessagesFrom(conversationId: String, time: Long, id: String): Flow<List<ChatMessageEntity>>

    @Query("DELETE FROM chat_messages")
    suspend fun clearAllChatMessages()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChatMessages(messages: List<ChatMessageEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOlderChatMessages(messages: List<ChatMessageEntity>)

    @Transaction
    suspend fun clearAll() {
        clearMoments()
        clearFriends()
        clearConversations()
        clearAllChatMessages()
        clearRewindPicks()
        clearPagingState()
        clearProfileAccess()
    }
}
