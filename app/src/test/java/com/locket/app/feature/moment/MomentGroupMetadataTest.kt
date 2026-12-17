package com.locket.app.feature.moment

import org.junit.Assert.*
import org.junit.Test
import com.locket.app.core.database.toEntity
import com.locket.app.core.database.toModel
import com.locket.app.core.model.Moment
import com.locket.app.core.model.reconcileFields
import com.locket.app.feature.feed.mergeMomentDelta

class MomentGroupMetadataTest {
    private val row = Moment("moment", "sender", "Sender", thumbnailUrl = "https://example.invalid/a",
        groupId = "group", groupMetadataKnown = true)

    @Test fun groupSurvivesRoomAndPartialUpdate() {
        val roundTrip = row.toEntity().toModel()
        assertEquals("group", roundTrip.groupId)
        assertTrue(roundTrip.groupMetadataKnown)
        val update = row.copy(groupId = null, groupMetadataKnown = false, caption = "new")
        assertEquals("group", update.reconcileFields(row).groupId)
        assertTrue(update.reconcileFields(row).groupMetadataKnown)
    }

    @Test fun conversationOnlyNeverEntersVisibleFeed() {
        val hidden = row.copy(groupConversationOnly = true)
        assertTrue(mergeMomentDelta(emptyList(), listOf(hidden), emptySet(), emptySet(), emptySet()).moments.isEmpty())
        val change = mergeMomentDelta(listOf(row), listOf(hidden), emptySet(), emptySet(), emptySet())
        assertTrue(change.moments.isEmpty())
        assertTrue(change.deleted.contains(row.id))
    }
}
