package com.locket.app.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.util.*
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Moment
import com.locket.app.core.network.LocketXApiClient.LiveDelta

internal fun LocketXApiClient.listenFeed(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<Moment>> = kotlinx.coroutines.flow.flow {
    check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
    val db = "projects/locket-4252a/databases/locket"
    realtime.listen(db, "$db/documents/history/$account", "entries", "date", 24, checkNotNull(getToken())).collect { event ->
        val records = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            parseRealtimeMoments(event.documents)
        }
        emit(LiveDelta(records, event.deletedIds, event.ready))
    }
}

data class MomentReaction(val uid: String, val emoji: String, val createdAt: Long, val intensity: Double?,
    val id: String, val seconds: Long?, val nanos: Int?, val viewed: Boolean)

internal fun LocketXApiClient.listenOwnMomentReactions(account: String, moment: Moment): kotlinx.coroutines.flow.Flow<List<MomentReaction>> = kotlinx.coroutines.flow.flow {
    check(account.isNotBlank() && account == getUid() && moment.userUid == account && !moment.isLocal &&
        moment.id.isNotBlank() && '/' !in moment.id && ensureFreshToken() && account == getUid()) { "Phiên hoặc khoảnh khắc không hợp lệ" }
    val db = "projects/locket-4252a/databases/(default)"
    val records = linkedMapOf<String, MomentReaction>()
    var ready = false
    realtime.listen(db, "$db/documents/moments/${moment.id}", "reactions", "created_at", 100, checkNotNull(getToken())).collect { event ->
        check(account == getUid()) { "Phiên đăng nhập đã thay đổi" }
        for (id in event.deletedIds + event.removedIds) records.remove(id)
        for (doc in event.documents) {
            val fields = doc.fieldsMap
            val id = doc.name.substringAfterLast('/')
            val uid = fields["user"]?.stringValue.orEmpty()
            val emoji = fields["string"]?.stringValue.orEmpty()
            val timestamp = fields["created_at"]?.takeIf { it.valueTypeCase == com.google.firestore.v1.Value.ValueTypeCase.TIMESTAMP_VALUE }?.timestampValue
            val created = (timestamp?.seconds ?: 0L) * 1000L + (timestamp?.nanos ?: 0) / 1_000_000L
            val intensity = fields["intensity"]?.let { value ->
                when (value.valueTypeCase) {
                    com.google.firestore.v1.Value.ValueTypeCase.DOUBLE_VALUE -> value.doubleValue
                    com.google.firestore.v1.Value.ValueTypeCase.INTEGER_VALUE -> value.integerValue.toDouble()
                    else -> null
                }
            }
            if (uid.isNotBlank() && emoji.isNotBlank() && emoji.length <= 64)
                records[id] = MomentReaction(uid, emoji, created, intensity, id, timestamp?.seconds, timestamp?.nanos,
                    fields["viewed_at"]?.valueTypeCase in setOf(com.google.firestore.v1.Value.ValueTypeCase.INTEGER_VALUE,
                        com.google.firestore.v1.Value.ValueTypeCase.DOUBLE_VALUE, com.google.firestore.v1.Value.ValueTypeCase.TIMESTAMP_VALUE))
            else records.remove(id)
        }
        ready = ready || event.ready
        if (ready) emit(records.values.sortedByDescending { it.createdAt }.toList())
    }
}

internal fun LocketXApiClient.listenChat(account: String, conversationId: String): kotlinx.coroutines.flow.Flow<LiveDelta<ChatMessage>> = kotlinx.coroutines.flow.flow {
    check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
    val db = "projects/locket-4252a/databases/(default)"
    realtime.listen(db, "$db/documents/conversations/$conversationId", "messages", "created_at", 100, checkNotNull(getToken())).collect { event ->
        val delta = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val records = parseRealtimeChat(event.documents, conversationId, account)
            LiveDelta(records.messages, event.deletedIds + records.removedAttachments, event.ready)
        }
        emit(delta)
    }
}
internal data class CachedName(val value: Pair<String, String>, val expiresAt: Long, val username: String? = null)
