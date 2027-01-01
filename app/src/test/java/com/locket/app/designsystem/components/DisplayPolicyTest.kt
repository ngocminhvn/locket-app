package com.locket.app.designsystem.components

import com.locket.app.core.media.avatarConcurrency
import com.locket.app.core.media.mediaBudget
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayPolicyTest {
    @Test fun mediaFitsWindowAndReservesControls() {
        assertEquals(360, mediaSide(360, 760, 250, 600))
        assertEquals(110, mediaSide(760, 360, 250, 600))
        assertEquals(600, mediaSide(900, 1200, 250, 600))
        assertEquals(1, mediaSide(360, 200, 250, 600))
    }

    @Test fun gridBreakpoints() {
        val widths = listOf(319f, 320f, 479f, 480f, 599f, 600f, 839f, 840f, 1200f)
        assertEquals(listOf(2, 3, 3, 4, 4, 5, 5, 6, 6), widths.map(::gridColumns))
    }

    @Test fun cacheLimitsFollowFreeSpace() {
        val gib = 1024L * 1024 * 1024
        val budgets = listOf(gib - 1, gib, 3 * gib, 8 * gib).map(::mediaBudget)
        assertEquals(listOf(64, 128, 192, 250), budgets.map { it.imageMiB })
        assertEquals(listOf(32, 64, 96, 128), budgets.map { it.videoMiB })
    }

    @Test fun avatarWorkIsBounded() {
        assertEquals(2, avatarConcurrency(true, 512))
        assertEquals(2, avatarConcurrency(false, 128))
        assertEquals(3, avatarConcurrency(false, 192))
        assertEquals(4, avatarConcurrency(false, 256))
    }
}
