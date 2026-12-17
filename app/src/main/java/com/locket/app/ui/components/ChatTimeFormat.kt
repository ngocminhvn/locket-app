package com.locket.app.ui.components

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val chatClockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val chatMonthDayFormat = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val chatFullDateFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

internal fun formatChatTimestamp(
    createdAtMs: Long,
    timeFirst: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): String {
    if (createdAtMs <= 0L) return ""
    val dateTime = Instant.ofEpochMilli(createdAtMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val time = dateTime.format(chatClockFormat)
    val day = when (dateTime.toLocalDate()) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        today.plusDays(1) -> "Tomorrow"
        else -> return "$time " + dateTime.format(if (dateTime.year == today.year) chatMonthDayFormat else chatFullDateFormat)
    }
    return if (timeFirst) "$time $day" else "$day, $time"
}

internal fun formatChatRelativeTime(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): String {
    if (timestampMs <= 0L) return ""
    val start = Instant.ofEpochMilli(timestampMs).atZone(zone)
    val end = Instant.ofEpochMilli(nowMs).atZone(zone)
    if (timestampMs > nowMs && start.toLocalDate().isAfter(end.toLocalDate())) {
        return if (start.toLocalDate() == end.toLocalDate().plusDays(1)) "Tomorrow"
        else start.format(if (start.year == end.year) chatMonthDayFormat else chatFullDateFormat)
    }
    val minutes = (nowMs - timestampMs).coerceAtLeast(0L) / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    if (minutes < 1L) return "now"
    if (hours < 1L) return "${minutes}m"
    if (days < 1L) return "${hours}h"
    var months = ChronoUnit.MONTHS.between(start.toLocalDate().withDayOfMonth(1), end.toLocalDate().withDayOfMonth(1))
    if (start.plusMonths(months).isAfter(end)) months--
    if (months < 1L) return if (days < 7L) "${days}d" else "${days / 7L}w"
    if (months < 12L) return "${months}mo"
    val years = months / 12L
    val remainingMonths = months % 12L
    return if (remainingMonths == 0L) "${years}y" else "${years}y ${remainingMonths}mo"
}
