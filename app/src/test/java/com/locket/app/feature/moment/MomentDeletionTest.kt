package com.locket.app.feature.moment

import com.locket.app.core.model.Moment
import com.locket.app.feature.history.historyPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MomentDeletionTest {
    private fun photo(id: String, seconds: Long) = Moment(
        id = id, userUid = "owner", userName = "Owner", thumbnailUrl = "", timestampSeconds = seconds
    )

    private val a = photo("a", 4)
    private val b = photo("b", 3)
    private val c = photo("c", 2)
    private val d = photo("d", 1)
    private val pages = listOf(a, b, c, d)

    @Test fun nextPageUsesOriginalOrderDespiteConcurrentChanges() {
        assertEquals(1, deletionNeighbour(pages, "a", listOf(b, c, d)))
        assertEquals(2, deletionNeighbour(pages, "b", listOf(photo("new", 5), a, c, d)))
        assertEquals(3, deletionNeighbour(pages, "b", listOf(a, d)))
    }

    @Test fun lastPageUsesPreviousAndEmptyHasNoTarget() {
        assertEquals(2, deletionNeighbour(pages, "d", listOf(a, b, c)))
        assertEquals(0, deletionNeighbour(pages, "c", listOf(a)))
        assertNull(deletionNeighbour(listOf(a), "a", emptyList()))
        assertNull(deletionNeighbour(pages, "missing", pages))
    }

    @Test fun failedRequestReleasesSnapshotAndKeepsCurrentPhoto() {
        val deletion = MomentDeletion()
        deletion.begin(pages)
        assertSame(pages, deletion.pages(emptyList()))
        deletion.clear()
        val refreshed = listOf(a, b, c)
        assertSame(refreshed, deletion.pages(refreshed))
    }

    @Test fun historyContainsOnlyLivePagesAfterRemovingOpeningPhoto() {
        assertEquals(listOf(b, c, d), historyPhotos(listOf(d, b, c, b)))
        assertEquals(emptyList<Moment>(), historyPhotos(emptyList()))
    }
}
