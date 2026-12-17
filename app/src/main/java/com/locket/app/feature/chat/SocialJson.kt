package com.locket.app.feature.chat

import com.google.gson.JsonObject
import com.locket.app.core.common.obj
import com.locket.app.core.common.string
import com.locket.app.core.model.Moment

internal fun parseGroupMomentAttachment(row: JsonObject?, groupId: String?): Moment? {
    if (row == null || groupId.isNullOrBlank()) return null
    val id = row.string("canonical_uid")?.takeIf { it.isNotBlank() } ?: return null
    val user = row.string("user")?.takeIf { it.isNotBlank() } ?: return null
    val thumb = row.string("thumbnail_url")?.takeIf { it.startsWith("https://") } ?: return null
    val date = row.obj("date")
    val time = date?.get("_seconds")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrNull() } ?: return null
    return Moment(id, user, "", thumbnailUrl = thumb,
        videoUrl = row.string("video_url")?.takeIf { it.startsWith("https://") },
        caption = row.string("caption").orEmpty(), timestampSeconds = time,
        overlaysJson = row.get("overlays")?.takeIf { it.isJsonArray }?.toString() ?: "[]",
        groupId = groupId, groupMetadataKnown = true,
        groupConversationOnly = row.get("group_conversation_only")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean == true)
}
