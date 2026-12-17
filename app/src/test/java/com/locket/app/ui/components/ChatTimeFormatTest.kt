package com.locket.app.ui.components

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTimeFormatTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val now = Instant.parse("2026-12-17T06:00:00Z").toEpochMilli()
    private fun at(value: String) = Instant.parse(value).toEpochMilli()

    @Test fun englishCalendarLabels() {
        assertEquals("13:00 Today", formatChatTimestamp(now, true, now, zone))
        assertEquals("13:00 Yesterday", formatChatTimestamp(now - 86_400_000L, true, now, zone))
        assertEquals("13:00 Tomorrow", formatChatTimestamp(now + 86_400_000L, true, now, zone))
        assertEquals("13:00 12/12", formatChatTimestamp(at("2026-12-12T06:00:00Z"), true, now, zone))
        assertEquals("13:00 12/12/2025", formatChatTimestamp(at("2025-12-12T06:00:00Z"), true, now, zone))
        assertEquals("13:00 03/01", formatChatTimestamp(at("2026-01-03T06:00:00Z"), true, now, zone))
    }

    @Test fun compactRelativeLabels() {
        assertEquals("now", formatChatRelativeTime(now, now, zone))
        assertEquals("5m", formatChatRelativeTime(now - 300_000L, now, zone))
        assertEquals("2h", formatChatRelativeTime(now - 7_200_000L, now, zone))
        assertEquals("1d", formatChatRelativeTime(now - 86_400_000L, now, zone))
        assertEquals("2w", formatChatRelativeTime(now - 14 * 86_400_000L, now, zone))
        assertEquals("1mo", formatChatRelativeTime(at("2026-11-17T06:00:00Z"), now, zone))
        assertEquals("1y", formatChatRelativeTime(at("2025-12-17T06:00:00Z"), now, zone))
        assertEquals("Tomorrow", formatChatRelativeTime(now + 86_400_000L, now, zone))
        assertEquals("20/12", formatChatRelativeTime(now + 3 * 86_400_000L, now, zone))
    }
}
