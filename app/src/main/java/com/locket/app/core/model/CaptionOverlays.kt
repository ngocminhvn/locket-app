package com.locket.app.core.model

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object CaptionOverlays {
    fun icon(type: String, data: String, color: String? = null) = JsonObject().apply {
        addProperty("type", type)
        addProperty("data", data)
        color?.let { addProperty("color", it) }
    }

    fun make(type: String, text: String, id: String = "caption:$type",
        colors: List<String> = emptyList(), textColor: String = "#FFFFFFE6",
        blur: String? = "regular", maxLines: Int = 1,
        icon: JsonObject? = null, payload: JsonObject? = null): JsonObject = JsonObject().apply {
        addProperty("overlay_id", id)
        addProperty("overlay_type", "caption")
        addProperty("alt_text", text)
        add("data", JsonObject().apply {
            addProperty("type", type)
            addProperty("text", text)
            addProperty("text_color", textColor)
            addProperty("max_lines", maxLines)
            add("background", JsonObject().apply {
                add("colors", JsonArray().apply { colors.forEach { add(it) } })
                blur?.let { addProperty("material_blur", it) }
            })
            // Omit absent icon/payload like the original client (undefined):
            // the server drops the whole overlay when icon is JSON null
            // (live-verified 2026-12-06 with location overlay variants).
            icon?.let { add("icon", it) }
            payload?.let { add("payload", it) }
        })
    }

    fun string(obj: JsonObject?, key: String): String = runCatching {
        obj?.get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    }.getOrDefault("")
    fun obj(obj: JsonObject?, key: String): JsonObject? =
        obj?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    private val supported = setOf(
        "standard", "review", "weather", "time", "location", "streak", "static_content",
        "music", "star_sign", "status", "link", "color_palette", "poll"
    )
    private val cache = object : LinkedHashMap<String, CaptionOverlay?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, CaptionOverlay?>) = size > 128
    }

    internal fun fromRaw(json: String?): CaptionOverlay? = decodeCached(json) { first(json) }

    private inline fun decodeCached(raw: String?, first: () -> JsonObject?): CaptionOverlay? {
        if (raw.isNullOrBlank() || raw == "[]" || raw.length > 65536) return null
        synchronized(cache) {
            if (cache.containsKey(raw)) return cache[raw]
        }
        val parsed = decode(first())
        synchronized(cache) { cache[raw] = parsed }
        return parsed
    }

    internal fun cacheDecoded(json: String, caption: CaptionOverlay?) {
        if (json != "[]" && json.length <= 65536) synchronized(cache) { cache[json] = caption }
    }

    internal fun first(json: String?): JsonObject? {
        if (json.isNullOrBlank() || json.length > 65536 || json.toByteArray(Charsets.UTF_8).size > 65536) return null
        return runCatching { firstCaption(JsonParser.parseString(json).asJsonArray) }.getOrNull()
    }

    internal fun fromPayload(raw: String, overlays: JsonArray?): CaptionOverlay? {
        if (overlays == null) return null
        return decodeCached(raw) {
            if (raw.toByteArray(Charsets.UTF_8).size <= 65536) firstCaption(overlays) else null
        }
    }

    private fun firstCaption(overlays: JsonArray): JsonObject? =
        overlays.firstNotNullOfOrNull { element ->
            element.takeIf { it.isJsonObject }?.asJsonObject?.takeIf {
                string(it, "overlay_type") == "caption" && isSupported(string(obj(it, "data"), "type"))
            }
        }

    internal fun isSupported(kind: String) = kind in supported

    internal fun decode(overlay: JsonObject?): CaptionOverlay? {
        val data = obj(overlay, "data") ?: return null
        val kind = string(data, "type")
        if (!isSupported(kind)) return null
        val payload = obj(data, "payload")
        val icon = obj(data, "icon")
        val foreground = color(string(data, "text_color"), 0xE6FFFFFF.toInt())
        val colors = if (kind == "color_palette") payload?.get("colors")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { entry -> entry.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?.takeIf { it.matches(Regex("#?[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")) }?.let { color(it, 0) } }
            ?.take(5).orEmpty() else obj(data, "background")?.get("colors")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.takeIf { it.size() <= 16 && it.all { entry -> entry.isJsonPrimitive && entry.asJsonPrimitive.isString } }
            ?.map { color(it.asString, 0x99000000.toInt()) }.orEmpty()
        return CaptionOverlay(
            kind, boundedText(data, "text"), boundedText(overlay, "alt_text"), foreground, colors,
            (number(data, "max_lines") ?: 4.0).coerceIn(1.0, 4.0).toInt(),
            boundedText(icon, "type"), boundedText(icon, "data"), color(string(icon, "color"), foreground),
            (number(payload, "rating") ?: 0.0).coerceIn(0.0, 5.0).toFloat(),
            boundedText(payload, "comment"), boundedText(payload, "spotify_url"),
            when (kind) {
                "link" -> LinkCaption.validUrl(boundedText(payload, "url")).orEmpty()
                "music" -> LinkCaption.validUrl(boundedText(payload, "apple_music_url")).orEmpty()
                "location" -> mapsUrl(payload, boundedText(data, "text"))
                else -> ""
            },
            if (kind == "weather") number(payload, "cloud_cover")?.takeIf { it in 0.0..1.0 }?.toFloat() else null,
            kind == "weather" && (string(data, "effect") == "snow" || isSnowWeather(string(payload, "wk_condition"))),
            boundedText(obj(data, "background"), "material_blur").ifBlank { boundedText(data, "material_blur") },
            boundedText(obj(data, "background"), "image").takeIf { it.startsWith("https://") }.orEmpty(),
            weatherSymbol = resolveCaptionWeatherSymbol(kind, boundedText(icon, "type"), boundedText(icon, "data"), payload)
        )
    }

    internal fun makeLocation(name: String, latitude: Double, longitude: Double): JsonObject? {
        if (name.isBlank() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val payload = JsonObject().apply {
            addProperty("location_name", name)
            add("location_coords", JsonObject().apply {
                addProperty("latitude", latitude)
                addProperty("longitude", longitude)
            })
            addProperty("location_url", mapsUrl(this, name))
        }
        return make("location", name, payload = payload)
    }

    /** Google Maps link for a location caption: name + coordinates when present. */
    private fun mapsUrl(payload: JsonObject?, fallbackName: String): String {
        val name = boundedText(payload, "location_name").ifBlank { fallbackName }
        // Older LocketX posts stored a coordinate pair instead of named fields.
        val point = obj(payload, "location_coords")
        val coords = payload?.get("location_coords")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.takeIf { it.size() >= 2 }
        val lat = (number(point, "latitude") ?: coords?.get(0)?.takeIf { it.isJsonPrimitive }
            ?.asString?.toDoubleOrNull())?.takeIf { it in -90.0..90.0 }
        val lng = (number(point, "longitude") ?: coords?.get(1)?.takeIf { it.isJsonPrimitive }
            ?.asString?.toDoubleOrNull())?.takeIf { it in -180.0..180.0 }
        val query = when {
            lat != null && lng != null && name.isNotBlank() -> "$name@$lat,$lng"
            lat != null && lng != null -> "$lat,$lng"
            name.isNotBlank() -> name
            else -> return ""
        }
        return "https://www.google.com/maps/search/?api=1&query=" +
            java.net.URLEncoder.encode(query, "UTF-8")
    }

    private fun boundedText(value: JsonObject?, key: String): String =
        string(value, key).takeIf { it.length <= 4096 && it.toByteArray(Charsets.UTF_8).size <= 4096 }.orEmpty()

    private fun number(value: JsonObject?, key: String): Double? =
        string(value, key).toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun color(raw: String, fallback: Int): Int {
        val hex = raw.removePrefix("#")
        if (hex.length !in listOf(6, 8) || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return fallback
        val value = hex.toLong(16).toInt()
        return if (hex.length == 6) value or 0xff000000.toInt() else Integer.rotateRight(value, 8)
    }

    internal fun pollOptions(moment: Moment): Pair<String, String>? {
        if (moment.overlay?.kind != "poll") return null
        return pollOptions(first(moment.overlaysJson))
    }

    internal fun pollOptions(overlay: JsonObject?): Pair<String, String>? {
        val data = obj(overlay, "data")
        if (string(data, "type") != "poll") return null
        val payload = obj(data, "payload")
        val left = boundedText(payload, "left_emoji").takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
        val right = boundedText(payload, "right_emoji").takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
        return (left to right).takeIf { left != right }
    }

    internal fun makePoll(question: String, left: String, right: String): JsonObject =
        make("poll", question.trim(), colors = listOf("#685AF7", "#685AF7"),
            textColor = "#FFFFFFF0", blur = null, maxLines = 2,
            payload = JsonObject().apply {
                addProperty("left_emoji", left)
                addProperty("right_emoji", right)
            }).apply {
            addProperty("alt_text", if (question.isBlank()) "$left $right" else "${question.trim()} … $left $right")
        }

    fun label(moment: Moment): String {
        val overlay = moment.overlay ?: return moment.caption
        val poll = pollOptions(moment)
        if (poll != null) return listOf(overlay.text, "${poll.first} / ${poll.second}").filter { it.isNotBlank() }.joinToString(" ")
        val text = overlay.text.ifBlank { overlay.altText }
        val icon = overlay.iconData.takeIf { overlay.iconKind == "emoji" }.orEmpty()
        return when {
            icon.isBlank() -> text.ifBlank { moment.caption }
            text.isBlank() -> icon
            else -> "$icon $text"
        }
    }
}

internal data class CaptionOverlay(
    val kind: String,
    val text: String,
    val altText: String,
    val foreground: Int,
    val colors: List<Int>,
    val maxLines: Int,
    val iconKind: String,
    val iconData: String,
    val iconColor: Int,
    val rating: Float,
    val comment: String,
    val spotifyUrl: String,
    val linkUrl: String = "",
    val cloudCover: Float? = null,
    val snow: Boolean = false,
    val blur: String = "",
    val backgroundImage: String = "",
    val weatherSymbol: CaptionWeatherSymbol? = captionWeatherSymbol(kind, iconKind, iconData)
)

/** Semantic location takes precedence over platform-specific icon names. */
internal enum class CaptionSymbol {
    LOCATION, CLOCK, FLAME, SUN, MOON, PARTLY_CLOUDY, SNOW, RAIN, THUNDER, CLOUD, WIND, FOG, SLEET
}

internal fun captionSymbol(kind: String, iconKind: String, iconData: String): CaptionSymbol? {
    if (kind == "location") return CaptionSymbol.LOCATION
    if (iconKind != "sf_symbol") return null
    return when {
        iconData.startsWith("location") || iconData.startsWith("mappin") -> CaptionSymbol.LOCATION
        iconData.startsWith("clock") -> CaptionSymbol.CLOCK
        iconData.startsWith("flame") -> CaptionSymbol.FLAME
        iconData.startsWith("sunrise") || iconData.startsWith("sunset") || iconData.startsWith("sun.max") -> CaptionSymbol.SUN
        iconData.startsWith("sun.haze") || iconData.startsWith("smoke") -> CaptionSymbol.FOG
        iconData.startsWith("wind.snow") || iconData.startsWith("sun.snow") || iconData.startsWith("thermometer.snowflake") -> CaptionSymbol.SNOW
        iconData.startsWith("cloud.sun.rain") || iconData.startsWith("cloud.heavyrain") -> CaptionSymbol.RAIN
        iconData.startsWith("moon") || iconData.startsWith("cloud.moon") -> CaptionSymbol.MOON
        iconData.startsWith("cloud.sun") -> CaptionSymbol.PARTLY_CLOUDY
        iconData.startsWith("snow") -> CaptionSymbol.SNOW
        iconData.startsWith("wind") || iconData.startsWith("hurricane") || iconData.startsWith("tropicalstorm") -> CaptionSymbol.WIND
        iconData.startsWith("cloud.fog") || iconData.startsWith("cloud.haze") -> CaptionSymbol.FOG
        iconData.startsWith("cloud.sleet") || iconData.startsWith("cloud.hail") -> CaptionSymbol.SLEET
        iconData.startsWith("cloud.snow") -> CaptionSymbol.SNOW
        iconData.startsWith("cloud.rain") || iconData.startsWith("cloud.drizzle") -> CaptionSymbol.RAIN
        iconData.startsWith("cloud.bolt") -> CaptionSymbol.THUNDER
        iconData.startsWith("cloud") -> CaptionSymbol.CLOUD
        else -> null
    }
}

internal fun isSnowWeather(condition: String): Boolean = condition in setOf("blizzard", "blowingSnow", "flurries", "heavySnow", "snow", "sunFlurries", "wintryMix")
