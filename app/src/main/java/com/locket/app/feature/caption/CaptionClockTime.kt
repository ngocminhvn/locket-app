package com.locket.app.feature.caption

internal data class CaptionClockTime(val hour: Int, val minute: Int) {
    val hourDegrees: Float get() = (hour % 12) * 30f + minute * 0.5f
    val minuteDegrees: Float get() = minute * 6f
}

private val clockLabelPattern = Regex("""(?<!\p{Nd})(\p{Nd}{1,2})\s*[:：]\s*(\p{Nd}{2})(?!\p{Nd})""")

/** Match the displayed caption, not the viewer's timezone or the current time. */
internal fun captionClockTime(label: String): CaptionClockTime? {
    val match = clockLabelPattern.find(label) ?: return null
    fun decimal(value: String): Int? {
        var result = 0
        for (ch in value) result = result * 10 + (ch.digitToIntOrNull() ?: return null)
        return result
    }
    val hour = decimal(match.groupValues[1]) ?: return null
    val minute = decimal(match.groupValues[2]) ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return CaptionClockTime(hour, minute)
}
