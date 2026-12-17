package com.locket.app.feature.caption

internal enum class CaptionKind { TEXT, REVIEW, LOCATION, WEATHER, TIME, MUSIC, COLOR_PALETTE, POLL, STREAK, PARTY, OOTD, MISS, MORNING, NIGHT, LIBRARY_SELECTION }

internal data class DecorativePreset(val id: String, val text: String, val emoji: String, val colors: List<String>, val textColor: String) {
    val label: String get() = listOf(emoji, text).filter(String::isNotBlank).joinToString(" ")
}

internal fun DecorativePreset.overlay() = com.locket.app.core.model.CaptionOverlays.make(
    "static_content", text, id, colors = colors, textColor = textColor, blur = null,
    icon = emoji.takeIf(String::isNotBlank)?.let { com.locket.app.core.model.CaptionOverlays.icon("emoji", it) }
)
