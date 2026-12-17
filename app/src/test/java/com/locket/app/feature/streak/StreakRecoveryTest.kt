package com.locket.app.feature.streak

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StreakRecoveryTest {
    private val today = LocalDate.of(2026, 1, 1)

    @Test
    fun restoresThePreviousDayAcrossYearBoundary() {
        assertEquals(20251231, streakRecoveryDate(today, 4, today.minusDays(2)))
    }

    @Test
    fun offersRecoveryOnlyForAnExistingStreakWithOneMissedDay() {
        assertNull(streakRecoveryDate(today, 0, today.minusDays(2)))
        assertNull(streakRecoveryDate(today, 4, null))
        assertNull(streakRecoveryDate(today, 4, today.minusDays(1)))
        assertNull(streakRecoveryDate(today, 4, today.minusDays(3)))
    }
}
