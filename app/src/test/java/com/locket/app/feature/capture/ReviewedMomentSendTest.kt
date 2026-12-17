package com.locket.app.feature.capture

import org.junit.Assert.*
import org.junit.Test
import com.locket.app.feature.caption.CaptionKind
import com.locket.app.feature.caption.sameCaptionTrack

class ReviewedMomentSendTest {
    private val initial = ReviewedMomentSend(CaptionKind.TEXT, "Hi", listOf("a"),
        "[]", false, "owner", null, false, false, null)

    @Test fun changedAudienceOrCaptionInvalidatesPendingSend() {
        assertNotEquals(initial, initial.copy(recipients = listOf("b")))
        assertNotEquals(initial, initial.copy(owner = "other"))
        assertNotEquals(initial, initial.copy(selfOnly = true, recipients = emptyList()))
        assertNotEquals(initial, initial.copy(groupId = "group", recipients = emptyList()))
        assertNotEquals(initial, initial.copy(overlaysJson = "[{}]"))
        assertNotEquals(initial, initial.copy(caption = "Changed"))
        assertNotEquals(initial, initial.copy(crop = SquareCrop(0, 0, 64)))
        assertEquals(initial, initial.copy())
    }

    @Test fun musicFallbackDoesNotMixDifferentArtistsOrVersions() {
        assertTrue(sameCaptionTrack("Song", "Artist", null, " song ", "artist", null))
        assertFalse(sameCaptionTrack("Song", "Artist", null, "Song", "Other", null))
        assertFalse(sameCaptionTrack("Song", "Artist", null, "Song (Live)", "Artist", null))
        assertFalse(sameCaptionTrack("Song", "", null, "Song", "Artist", null))
        assertFalse(sameCaptionTrack("Song", "Artist", "USAAA1234567", "Song", "Artist", "USBBB1234567"))
        assertTrue(sameCaptionTrack("Song", "Artist", "US-AAA-12-34567", "Song", "Artist", "usaaa1234567"))
    }
}
