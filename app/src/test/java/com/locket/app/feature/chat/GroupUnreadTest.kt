package com.locket.app.feature.chat

import com.google.gson.JsonParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupUnreadTest {
    private val owner = "account-owner"
    private val timestampMs = 1_700_000_000_000L

    @Test
    fun acceptsSecondsAndMillisecondsWithTheSameReadBoundary() {
        val inSeconds = row("another-member", timestampMs / 1000)
        val inMilliseconds = row("another-member", timestampMs)
        for (message in listOf(inSeconds, inMilliseconds)) {
            assertTrue(isGroupUnread(message, owner, timestampMs - 1))
            assertFalse(isGroupUnread(message, owner, timestampMs))
        }
    }

    @Test
    fun ignoresOwnMessagesAndRowsWithoutVerifiedSenderAndTimestamp() {
        assertFalse(isGroupUnread(row(owner, timestampMs), owner, 0))
        assertFalse(isGroupUnread(row("", timestampMs), owner, 0))
        assertFalse(isGroupUnread(row("another-member", 0), owner, 0))
        assertFalse(isGroupUnread(JsonParser.parseString("{}").asJsonObject, owner, 0))
    }

    private fun row(sender: String, timestamp: Long) = JsonParser.parseString(
        """{"latest_message":{"user_id":"$sender","created_at":$timestamp}}"""
    ).asJsonObject
}
