package com.locket.app.integration.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationPreferencesTest {
    @Test fun momentGovernedByNewMoments() {
        assertEquals(
            NotificationPreference.NEW_MOMENTS,
            NotificationPreferences.preferenceForType("moment")
        )
    }

    @Test fun memoryGovernedByMemoryMoments() {
        assertEquals(
            NotificationPreference.MEMORY_MOMENTS,
            NotificationPreferences.preferenceForType("monthly-rewind")
        )
    }

    @Test fun rollcallPostGovernedByNewRollcallPosts() {
        assertEquals(
            NotificationPreference.NEW_ROLLCALL_POSTS,
            NotificationPreferences.preferenceForType("rollcall-post")
        )
    }

    @Test fun uncoveredTypesKeepExistingBehaviour() {
        // Chat, reactions, friend requests and the Rollcall prompt are not
        // part of these toggles in the original either.
        assertNull(NotificationPreferences.preferenceForType("chat-message"))
        assertNull(NotificationPreferences.preferenceForType("moment-reaction"))
        assertNull(NotificationPreferences.preferenceForType("friend-request"))
        assertNull(NotificationPreferences.preferenceForType("rollcall-prompt"))
        assertNull(NotificationPreferences.preferenceForType(null))
    }

    @Test fun serverKeysMatchOriginal() {
        assertEquals("new_moments", NotificationPreference.NEW_MOMENTS.serverKey)
        assertEquals("memory_moments", NotificationPreference.MEMORY_MOMENTS.serverKey)
        assertEquals("new_rollcall_posts", NotificationPreference.NEW_ROLLCALL_POSTS.serverKey)
    }
}
