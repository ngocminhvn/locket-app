package com.locket.app.core.network

import com.google.firestore.v1.Document
import com.google.firestore.v1.Value
import com.google.firestore.v1.Value.ValueTypeCase
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.time.Instant
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.MessageReaction
import com.locket.app.core.model.Moment
import com.locket.app.core.model.momentMissingFields
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.momentAge

/** Read the fields used by both snapshot formats without converting a Listen document to REST JSON. */
internal interface FirestoreFields {
    fun text(name: String): String
    fun timestamp(name: String): Instant?
    fun boolean(name: String): Boolean?
    fun strings(name: String): List<String>
    fun map(name: String): FirestoreFields?
    fun maps(name: String): List<FirestoreFields>
    fun hasValue(name: String): Boolean
}

internal class ProtoFields(private val fields: Map<String, Value>) : FirestoreFields {
    fun hasField(name: String): Boolean = fields.containsKey(name)
    override fun text(name: String) = fields[name]?.stringValue.orEmpty()
    override fun timestamp(name: String): Instant? {
        val value = fields[name] ?: return null
        return when (value.valueTypeCase) {
            ValueTypeCase.TIMESTAMP_VALUE -> value.timestampValue.let {
                if (it.nanos !in 0..999_999_999) null else epochSeconds(it.seconds, it.nanos.toLong())
            }
            ValueTypeCase.MAP_VALUE -> value.mapValue.fieldsMap["seconds"]
                ?.takeIf { it.valueTypeCase == ValueTypeCase.INTEGER_VALUE }?.let { epochSeconds(it.integerValue) }
            else -> null
        }
    }
    override fun boolean(name: String) = fields[name]?.takeIf { it.valueTypeCase == ValueTypeCase.BOOLEAN_VALUE }?.booleanValue
    override fun strings(name: String) = fields[name]?.arrayValue?.valuesList.orEmpty()
        .mapNotNull { it.takeIf { value -> value.valueTypeCase == ValueTypeCase.STRING_VALUE }?.stringValue }
    override fun map(name: String) = fields[name]?.takeIf { it.valueTypeCase == ValueTypeCase.MAP_VALUE }
        ?.let { ProtoFields(it.mapValue.fieldsMap) }
    override fun maps(name: String) = fields[name]?.arrayValue?.valuesList.orEmpty().mapNotNull {
        it.takeIf { value -> value.valueTypeCase == ValueTypeCase.MAP_VALUE }?.let { value -> ProtoFields(value.mapValue.fieldsMap) }
    }
    override fun hasValue(name: String) = fields[name]?.valueTypeCase?.let { it != ValueTypeCase.NULL_VALUE && it != ValueTypeCase.VALUETYPE_NOT_SET } == true

    fun overlays(): JsonArray? {
        val values = fields["overlays"]?.arrayValue?.valuesList.orEmpty()
        if (values.isEmpty()) return null
        return JsonArray(values.size).apply { values.forEach { add(plainValue(it, 1)) } }
    }

    private fun plainValue(value: Value, depth: Int): JsonElement {
        require(depth <= 64) { "Firestore overlay nesting exceeds limit" }
        return when (value.valueTypeCase) {
            ValueTypeCase.STRING_VALUE -> JsonPrimitive(value.stringValue)
            ValueTypeCase.INTEGER_VALUE -> JsonPrimitive(value.integerValue)
            ValueTypeCase.DOUBLE_VALUE -> value.doubleValue.let { if (it.isFinite()) JsonPrimitive(it) else JsonPrimitive(it.toString()) }
            ValueTypeCase.BOOLEAN_VALUE -> JsonPrimitive(value.booleanValue)
            ValueTypeCase.TIMESTAMP_VALUE -> JsonPrimitive(Instant.ofEpochSecond(value.timestampValue.seconds, value.timestampValue.nanos.toLong()).toString())
            ValueTypeCase.REFERENCE_VALUE -> JsonObject().apply { addProperty("referenceValue", value.referenceValue) }
            ValueTypeCase.BYTES_VALUE -> JsonObject().apply {
                addProperty("bytesValue", java.util.Base64.getEncoder().encodeToString(value.bytesValue.toByteArray()))
            }
            ValueTypeCase.GEO_POINT_VALUE -> JsonObject().apply {
                add("geoPointValue", JsonObject().apply {
                    addProperty("latitude", value.geoPointValue.latitude)
                    addProperty("longitude", value.geoPointValue.longitude)
                })
            }
            ValueTypeCase.MAP_VALUE -> JsonObject().apply {
                value.mapValue.fieldsMap.forEach { (key, field) -> add(key, plainValue(field, depth + 1)) }
            }
            ValueTypeCase.ARRAY_VALUE -> JsonArray().apply {
                value.arrayValue.valuesList.forEach { add(plainValue(it, depth + 1)) }
            }
            else -> JsonNull.INSTANCE
        }
    }
}

internal class RestFields(private val fields: JsonObject?) : FirestoreFields {
    override fun text(name: String): String = primitive(field(name), "stringValue")?.takeIf { it.isString }?.asString.orEmpty()
    override fun timestamp(name: String): Instant? {
        val value = field(name)
        primitive(value, "timestampValue")?.asString?.let { return runCatching { Instant.parse(it) }.getOrNull()?.takeIf { parsed -> epochSeconds(parsed.epochSecond) != null } }
        val seconds = primitive(objectField(objectField(objectField(value, "mapValue"), "fields"), "seconds"), "integerValue")
            ?.asString?.toLongOrNull() ?: return null
        return epochSeconds(seconds)
    }
    override fun boolean(name: String): Boolean? = primitive(field(name), "booleanValue")?.takeIf { it.isBoolean }?.asBoolean
    override fun strings(name: String): List<String> = array(name).mapNotNull {
        primitive(it.takeIf { item -> item.isJsonObject }?.asJsonObject, "stringValue")?.asString
    }
    override fun map(name: String): FirestoreFields? =
        objectField(objectField(field(name), "mapValue"), "fields")?.let(::RestFields)
    override fun maps(name: String): List<FirestoreFields> = array(name).mapNotNull {
        objectField(objectField(it.takeIf { item -> item.isJsonObject }?.asJsonObject, "mapValue"), "fields")?.let(::RestFields)
    }
    override fun hasValue(name: String): Boolean = field(name)?.let { !it.has("nullValue") } == true

    private fun field(name: String): JsonObject? = objectField(fields, name)
    private fun array(name: String): JsonArray =
        objectField(field(name), "arrayValue")?.get("values")?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
    private fun objectField(obj: JsonObject?, name: String) = obj?.get(name)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun primitive(obj: JsonObject?, name: String) = obj?.get(name)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
}

// Restrict to the Firestore Timestamp contract before converting to epoch milliseconds.
private fun epochSeconds(seconds: Long, nanos: Long = 0): Instant? =
    if (seconds in -62_135_596_800L..253_402_300_799L) Instant.ofEpochSecond(seconds, nanos) else null


internal fun parseRealtimeMoments(documents: List<Document>, nowSeconds: Long = System.currentTimeMillis() / 1000): List<Moment> =
    documents.map { parseRealtimeMoment(it, nowSeconds) }

internal data class RealtimeChatPage(val messages: List<ChatMessage>, val removedAttachments: Set<String>)

internal fun parseRealtimeChat(documents: List<Document>, conversationId: String, account: String): RealtimeChatPage {
    val messages = ArrayList<ChatMessage>(documents.size)
    val deleted = HashSet<String>()
    for (doc in documents) {
        val id = doc.name.substringAfterLast('/')
        val fields = ProtoFields(doc.fieldsMap)
        val message = parseChatMessage(id, fields, conversationId, account, strict = true)
        if (message != null) messages.add(message)
        else if (fields.hasValue("deleted_moment")) deleted.add(id)
    }
    return RealtimeChatPage(messages, deleted)
}

private fun parseRealtimeMoment(doc: Document, nowSeconds: Long): Moment {
    val fields = ProtoFields(doc.fieldsMap)
    val id = fields.text("canonical_uid").ifBlank { doc.name.substringAfterLast('/') }
    val owner = fields.text("user")
    val thumb = fields.text("thumbnail_url")
    val timestamp = requireNotNull(fields.timestamp("date")) { "Missing realtime moment timestamp" }
    val time = timestamp.epochSecond
    require(id.isNotBlank() && owner.isNotBlank() && thumb.isNotBlank()) { "Incomplete realtime moment" }
    val overlays = fields.overlays()
    val raw = overlays?.toString() ?: "[]"
    val decoded = CaptionOverlays.fromPayload(raw, overlays)
    return Moment(id = id, userUid = owner, userName = "", thumbnailUrl = thumb,
        videoUrl = fields.text("video_url").ifBlank { null }, caption = fields.text("caption"),
        timestampSeconds = time, timeAgo = momentAge(nowSeconds, time), md5 = fields.text("md5"),
        overlaysJson = raw, missingFields = momentMissingFields(fields::hasField),
        groupId = fields.text("group_id").takeIf { it.isNotBlank() },
        groupConversationOnly = fields.boolean("group_conversation_only") == true, groupMetadataKnown = true,
        timestampSubsecondMs = timestamp.nano / 1_000_000)
        .also { it.setDecodedOverlay(decoded) }
}


internal fun parseChatMessage(
    id: String, fields: FirestoreFields, conversationId: String, myUid: String, strict: Boolean = false
): ChatMessage? {
    val body = fields.text("body")
    val sender = fields.text("sender")
    val createdAtMs = fields.timestamp("created_at")?.toEpochMilli()
    if (id.isBlank() || createdAtMs == null) {
        require(!strict) { "Incomplete realtime chat message" }
        return null
    }
    val thumbnailUrl = fields.text("thumbnail_url").takeIf { it.isNotBlank() && !fields.hasValue("deleted_moment") }
    if (body.isBlank() && thumbnailUrl == null) return null

    val reactions = fields.maps("reactions").mapNotNull { reaction ->
        val who = reaction.text("sender")
        val emoji = reaction.text("emoji")
        if (who.isBlank() || emoji.isBlank()) null
        else MessageReaction(who, emoji, reaction.timestamp("created_at")?.toEpochMilli() ?: 0L)
    }

    return ChatMessage(id, conversationId, sender, sender.isNotBlank() && sender == myUid, body,
        createdAtMs, fields.text("client_token").ifBlank { null }, fields.text("reply_moment").ifBlank { null },
        thumbnailUrl, reactions)
}
