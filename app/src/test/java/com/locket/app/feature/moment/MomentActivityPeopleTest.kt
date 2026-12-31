package com.locket.app.feature.moment

import org.junit.Assert.assertEquals
import org.junit.Test
import com.locket.app.core.model.Friend

class MomentActivityPeopleTest {
    private val exFriendUid = "Mt5TGqcbYFOz4X1zmq1Kx5U8dSm2"

    @Test fun reactionFromExFriendShowsResolvedProfile() {
        val people = activityPeople(
            reactionUids = listOf(exFriendUid),
            viewers = emptyList(),
            friends = emptyList(),
            resolvedProfiles = mapOf(exFriendUid to Friend(
                uid = exFriendUid, username = "nguoi-cu",
                displayName = "Nguoi Cu", avatarUrl = "https://example.invalid/a.jpg"))
        )
        assertEquals(1, people.size)
        assertEquals("Nguoi Cu", people.single().displayName)
        assertEquals("https://example.invalid/a.jpg", people.single().avatarUrl)
    }

    @Test fun blankViewerRecordDoesNotHideResolvedProfile() {
        val people = activityPeople(
            reactionUids = listOf(exFriendUid),
            viewers = listOf(Friend(uid = exFriendUid, username = "", displayName = "")),
            friends = emptyList(),
            resolvedProfiles = mapOf(exFriendUid to Friend(
                uid = exFriendUid, username = "", displayName = "Nguoi Cu"))
        )
        assertEquals("Nguoi Cu", people.single().displayName)
    }

    @Test fun currentFriendWinsAndUnknownKeepsUidFallback() {
        val people = activityPeople(
            reactionUids = listOf("friend-uid", "unknown-uid"),
            viewers = emptyList(),
            friends = listOf(Friend(uid = "friend-uid", username = "ban",
                displayName = "Ban Hien Tai")),
            resolvedProfiles = mapOf("friend-uid" to Friend(
                uid = "friend-uid", username = "", displayName = "Ten Cu"))
        )
        assertEquals(listOf("Ban Hien Tai", ""), people.map { it.displayName })
        assertEquals("unknown-uid", people[1].uid)
    }
}
