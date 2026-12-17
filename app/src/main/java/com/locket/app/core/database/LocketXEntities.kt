package com.locket.app.core.database

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.MessageReaction
import com.locket.app.core.model.Moment

@Entity(tableName = "moments", indices = [
    Index(value = ["timestampSeconds", "id"]),
    Index(value = ["userUid", "timestampSeconds", "id"])
])
data class MomentEntity(
    @PrimaryKey val id: String,
    val userUid: String,
    val userName: String,
    val userAvatarUrl: String = "",
    val thumbnailUrl: String,
    val videoUrl: String? = null,
    val caption: String = "",
    val timestampSeconds: Long = 0L,
    val timeAgo: String = "",
    val md5: String = "",
    val isLocal: Boolean = false,
    // Map<String, Int> reactions, luu dang JSON (xem Converters)
    val reactionsJson: String = "{}",
    @androidx.room.ColumnInfo(defaultValue = "'[]'") val overlaysJson: String = "[]",
    val groupId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val groupConversationOnly: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "0") val groupMetadataKnown: Boolean = false
)

// Sampled feed entries are separate from the personal history and its count.
@Entity(tableName = "rewind_picks", primaryKeys = ["owner", "eventKey", "id"])
data class RewindPickEntity(
    val owner: String, val eventKey: String, val id: String, val senderUid: String,
    val thumbnailUrl: String, val videoUrl: String?, val caption: String,
    val timestampSeconds: Long, val overlaysJson: String,
    val groupId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val groupConversationOnly: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "0") val groupMetadataKnown: Boolean = false
)

@Entity(tableName = "friends")
data class FriendEntity(
    @PrimaryKey val uid: String,
    val username: String = "",
    val displayName: String = "",
    val avatarUrl: String = "",
    val isBestFriend: Boolean = true
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val friendUid: String = "",
    val friendUsername: String = "",
    val friendDisplayName: String = "",
    val friendAvatarUrl: String = "",
    val lastMessage: String = "",
    val timeAgo: String = "",
    val unreadCount: Int = 0,
    val lastMessageAtMs: Long? = null
)

/**
 * Tin nhan chat that (xem ChatMessage trong Models.kt).
 * Khoa chinh = id that cua message tren server (doc id Firestore),
 * KHONG sinh id gia. reactions luu dang JSON.
 */
@Entity(tableName = "chat_messages", indices = [
    Index(value = ["conversationId", "createdAtMs", "id"])
])

data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String = "",
    val senderUid: String = "",
    val isMe: Boolean = false,
    val text: String = "",
    val createdAtMs: Long = 0L,
    val clientToken: String? = null,
    val replyMomentUid: String? = null,
    val thumbnailUrl: String? = null,
    val reactionsJson: String = "[]"
)

data class ChatMessageKey(val createdAtMs: Long, val id: String)

// ---------------------------------------------------------------------------
// Mappers Entity <-> Model (giu nguyen 1-1, khong them/bot field)
// ---------------------------------------------------------------------------

fun Moment.toEntity() = MomentEntity(
    id = id,
    userUid = userUid,
    userName = userName,
    userAvatarUrl = userAvatarUrl,
    thumbnailUrl = thumbnailUrl,
    videoUrl = videoUrl,
    caption = caption,
    timestampSeconds = timestampSeconds,
    timeAgo = timeAgo,
    md5 = md5,
    isLocal = isLocal,
    reactionsJson = Converters.reactionsToJson(reactions),
    overlaysJson = overlaysJson.orEmpty().ifBlank { "[]" },
    groupId = groupId, groupConversationOnly = groupConversationOnly, groupMetadataKnown = groupMetadataKnown
)

fun Friend.toEntity() = FriendEntity(
    uid = uid,
    username = username,
    displayName = displayName,
    avatarUrl = avatarUrl,
    isBestFriend = isBestFriend
)

fun Conversation.toEntity() = ConversationEntity(
    id = id,
    friendUid = friend.uid,
    friendUsername = friend.username,
    friendDisplayName = friend.displayName,
    friendAvatarUrl = friend.avatarUrl,
    lastMessage = lastMessage,
    timeAgo = timeAgo,
    unreadCount = unreadCount,
    lastMessageAtMs = lastMessageAtMs
)

fun ChatMessage.toEntity() = ChatMessageEntity(
    id = id,
    conversationId = conversationId,
    senderUid = senderUid,
    isMe = isMe,
    text = text,
    createdAtMs = createdAtMs,
    clientToken = clientToken,
    replyMomentUid = replyMomentUid,
    thumbnailUrl = thumbnailUrl,
    reactionsJson = Converters.chatReactionsToJson(reactions)
)

fun MomentEntity.toModel() = Moment(
    id = id,
    userUid = userUid,
    userName = userName,
    userAvatarUrl = userAvatarUrl,
    thumbnailUrl = thumbnailUrl,
    videoUrl = videoUrl,
    caption = caption,
    timestampSeconds = timestampSeconds,
    timeAgo = timeAgo,
    reactions = Converters.reactionsFromJson(reactionsJson),
    md5 = md5,
    isLocal = isLocal,
    overlaysJson = overlaysJson,
    groupId = groupId, groupConversationOnly = groupConversationOnly, groupMetadataKnown = groupMetadataKnown
)

fun FriendEntity.toModel() = Friend(
    uid = uid,
    username = username,
    displayName = displayName,
    avatarUrl = avatarUrl,
    isBestFriend = isBestFriend
)

fun ConversationEntity.toModel() = Conversation(
    id = id,
    friend = Friend(
        uid = friendUid,
        username = friendUsername,
        displayName = friendDisplayName,
        avatarUrl = friendAvatarUrl
    ),
    lastMessage = lastMessage,
    timeAgo = timeAgo,
    unreadCount = unreadCount,
    lastMessageAtMs = lastMessageAtMs
)

fun ChatMessageEntity.toModel() = ChatMessage(
    id = id,
    conversationId = conversationId,
    senderUid = senderUid,
    isMe = isMe,
    text = text,
    createdAtMs = createdAtMs,
    clientToken = clientToken,
    replyMomentUid = replyMomentUid,
    thumbnailUrl = thumbnailUrl,
    reactions = Converters.chatReactionsFromJson(reactionsJson)
)

// ---------------------------------------------------------------------------
// Converters
// ---------------------------------------------------------------------------

object Converters {
    private val gson = Gson()

    @TypeConverter
    fun reactionsToJson(value: Map<String, Int>): String = gson.toJson(value)

    @TypeConverter
    fun reactionsFromJson(value: String): Map<String, Int> {
        return try {
            val type = object : TypeToken<Map<String, Int>>() {}.type
            gson.fromJson(value, type) ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    @TypeConverter
    fun chatReactionsToJson(value: List<MessageReaction>): String = gson.toJson(value)

    @TypeConverter
    fun chatReactionsFromJson(value: String): List<MessageReaction> {
        return try {
            val type = object : TypeToken<List<MessageReaction>>() {}.type
            gson.fromJson(value, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }
}

// ---------------------------------------------------------------------------
// DAO
// ---------------------------------------------------------------------------

// Paging/LRU bookkeeping learned from original 2.2.3: remember whether a
// feed is exhausted and when it was last fetched, and evict profile access
// rows by last use. payloadVersion lets a future payload shape change
// invalidate only these rows instead of the whole cache.
@Entity(tableName = "paging_state", primaryKeys = ["owner", "feedKey"])
data class PagingStateEntity(
    val owner: String, val feedKey: String,
    val exhausted: Boolean = false,
    val lastFetchedAtMs: Long = 0L,
    val payloadVersion: Int = PAYLOAD_VERSION
) { companion object { const val PAYLOAD_VERSION = 1 } }

@Entity(tableName = "profile_access", indices = [Index(value = ["owner", "lastAccessAtMs"])])
data class ProfileAccessEntity(
    @PrimaryKey val uid: String,
    val owner: String,
    val lastAccessAtMs: Long = 0L,
    val payloadVersion: Int = PagingStateEntity.PAYLOAD_VERSION
)
