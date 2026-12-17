package com.locket.app.feature.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import com.locket.app.core.model.Moment

class MomentIndexTest {
    private val utc = ZoneId.of("UTC")
    private val timestamp = Instant.parse("2026-12-16T23:00:00Z")
    private val original = Moment(
        id = "moment",
        userUid = "first-owner",
        userName = "First",
        thumbnailUrl = "",
        timestampSeconds = timestamp.epochSecond
    )

    @Test
    fun reindexesAnUpdatedMomentAndRemovesTheOldOwnerBucket() {
        val index = MomentIndex(utc).update(listOf(original), emptySet())
        val replacement = original.copy(userUid = "second-owner", userName = "Second")
        val updated = index.update(listOf(replacement), emptySet())

        assertEquals(listOf(original), index.byOwner(original.userUid))
        assertEquals(emptyList<Moment>(), updated.byOwner(original.userUid))
        assertEquals(replacement, updated[original.id])

        val deleted = updated.update(emptyList(), setOf(original.id))
        assertNull(deleted[original.id])
        assertNull(deleted.oldestDay(replacement.userUid))
    }

    @Test
    fun changingZoneMovesTheDayBucketWithoutLosingTheMoment() {
        val saigon = ZoneId.of("Asia/Ho_Chi_Minh")
        val index = MomentIndex(utc).update(listOf(original), emptySet())
        val moved = index.withZone(saigon)
        val oldDay = timestamp.atZone(utc).toLocalDate()
        val newDay = timestamp.atZone(saigon).toLocalDate()

        assertEquals(original, index.onDay(original.userUid, oldDay))
        assertNull(moved.onDay(original.userUid, oldDay))
        assertEquals(original, moved.onDay(original.userUid, newDay))
    }
}
