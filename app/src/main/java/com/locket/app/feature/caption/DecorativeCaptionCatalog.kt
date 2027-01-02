package com.locket.app.feature.caption

import com.locket.app.core.model.CaptionOverlays
import java.time.LocalDate

internal enum class CaptionKind { TEXT, REVIEW, LOCATION, WEATHER, TIME, MUSIC, COLOR_PALETTE, POLL, STREAK, STAR_SIGN, LINK, PARTY, OOTD, MISS, MORNING, NIGHT, LIBRARY_SELECTION }

internal data class DecorativePreset(val id: String, val text: String, val emoji: String, val colors: List<String>, val textColor: String) {
    val label: String get() = listOf(emoji, text).filter(String::isNotBlank).joinToString(" ")
}

internal fun DecorativePreset.overlay() = com.locket.app.core.model.CaptionOverlays.make(
    "static_content", text, id, colors = colors, textColor = textColor, blur = null,
    icon = emoji.takeIf(String::isNotBlank)?.let { com.locket.app.core.model.CaptionOverlays.icon("emoji", it) }
)

internal data class StarSign(
    val start: Int, val name: String, val localized: String, val glyph: String,
    val top: String, val bottom: String, val foreground: String
) {
    val title get() = "$name Season"

    // Keep the glyph offline. The local background identifier is understood by native clients.
    fun overlay() = CaptionOverlays.make("star_sign", title, colors = listOf(top, bottom),
        textColor = foreground, blur = null, icon = CaptionOverlays.icon("emoji", glyph)).apply {
        getAsJsonObject("data").getAsJsonObject("background").add("image",
            CaptionOverlays.icon("image", "star_sign_background").apply { addProperty("source", "local") })
    }

    fun manual() = DecorativePreset("caption:zodiac_${name.lowercase()}", localized, glyph,
        listOf(top, bottom), foreground)
}

// MMDD boundaries use the local capture date. January starts in the previous December's season.
internal val starSigns = listOf(
    StarSign(120, "Aquarius", "Bảo Bình", "♒", "#00BFFF", "#1FDDFF", "#003477"),
    StarSign(219, "Pisces", "Song Ngư", "♓", "#AFEEEE", "#C8FFFF", "#036B61"),
    StarSign(321, "Aries", "Bạch Dương", "♈", "#FF2400", "#FF5733", "#FFFFFF"),
    StarSign(420, "Taurus", "Kim Ngưu", "♉", "#55BE55", "#228B22", "#FFFFFF"),
    StarSign(521, "Gemini", "Song Tử", "♊", "#FFFF00", "#FFED01", "#875F02"),
    StarSign(621, "Cancer", "Cự Giải", "♋", "#C0D0E5", "#B0C4DE", "#0A274C"),
    StarSign(723, "Leo", "Sư Tử", "♌", "#FFD700", "#FFF01A", "#392B03"),
    StarSign(823, "Virgo", "Xử Nữ", "♍", "#808000", "#9E9E1E", "#FFFFFF"),
    StarSign(923, "Libra", "Thiên Bình", "♎", "#FFB6C1", "#FFDDEA", "#A02D42"),
    StarSign(1023, "Scorpio", "Bọ Cạp", "♏", "#800000", "#B33333", "#FFFFFF"),
    StarSign(1122, "Sagittarius", "Nhân Mã", "♐", "#800080", "#B030B0", "#FFFFFF"),
    StarSign(1222, "Capricorn", "Ma Kết", "♑", "#36454F", "#697881", "#FFFFFF")
)

internal fun starSignFor(date: LocalDate): StarSign {
    val day = date.monthValue * 100 + date.dayOfMonth
    return starSigns.lastOrNull { day >= it.start } ?: starSigns.last()
}
