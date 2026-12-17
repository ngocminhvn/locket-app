package com.locket.app.core.model

import com.google.gson.JsonObject
import java.time.MonthDay

internal fun decodeBirthday(mdd: Int?): MonthDay? = mdd?.let {
    runCatching { MonthDay.of(it / 100, it % 100) }.getOrNull()
}

internal fun parseBirthday(user: JsonObject, requireShared: Boolean): Int? = runCatching {
    if (requireShared) {
        val visible = user.get("available_birthday")
        if (visible == null || !visible.isJsonPrimitive ||
            !visible.asJsonPrimitive.isBoolean || !visible.asBoolean) return@runCatching null
    }
    val value = user.getAsJsonObject("birthday").get("encoded_mdd")
    if (!value.isJsonPrimitive) return@runCatching null
    value.asString.toIntOrNull()?.takeIf { decodeBirthday(it) != null }
}.getOrNull()

internal fun parseFirestoreBirthday(fields: JsonObject?): Int? = runCatching {
    val value = fields?.getAsJsonObject("birthday")?.getAsJsonObject("mapValue")
        ?.getAsJsonObject("fields")?.getAsJsonObject("encoded_mdd") ?: return@runCatching null
    (value.get("integerValue") ?: value.get("stringValue"))?.asString?.toIntOrNull()
        ?.takeIf { decodeBirthday(it) != null }
}.getOrNull()
