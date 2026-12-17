package com.locket.app.feature.chat

import com.google.gson.JsonObject

internal fun normalizeGroupTimestampMs(raw: Long?): Long {
    val value = raw ?: return 0L
    if (value <= 0L) return 0L
    return if (value < 1_000_000_000_000L) value * 1000L else value
}

/** A group's newest message supplies both the timestamp and its actual sender. */
internal fun isGroupUnread(row: JsonObject, owner: String, lastReadAt: Long): Boolean {
    val latest = row.get("latest_message")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
    val sender = latest.get("user_id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it.isNotBlank() } ?: return false
    val raw = latest.get("created_at")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.let { runCatching { it.asLong }.getOrNull() }
    return sender != owner && normalizeGroupTimestampMs(raw) > lastReadAt
}
