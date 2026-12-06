package com.locket.app.ui.screens

internal enum class CaptionKind { REVIEW, LOCATION, WEATHER, TIME, MUSIC, STREAK, PARTY, OOTD, MISS, MORNING, NIGHT, LIBRARY_SELECTION }

internal data class DecorativePreset(val id: String, val text: String, val emoji: String, val colors: List<String>, val textColor: String) {
    val label: String get() = listOf(emoji, text).filter(String::isNotBlank).joinToString(" ")
}
