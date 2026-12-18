package com.locket.app.feature.history

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarStreakTest {
    private val december = LocalDate.of(2026, 12, 1)

    @Test fun saturdayToSundayWrapsAtColumnZero() {
        assertEquals(CalendarSegment(6, 7, 2, true), calendarSegment(december, december.withDayOfMonth(6), 2))
    }

    @Test fun clipsAtNewYearAndShowsOnlyOneBadge() {
        val january = december.plusMonths(1)
        assertEquals(CalendarSegment(31, 32, 3, false), calendarSegment(december, january, 3))
        assertEquals(CalendarSegment(5, 5, 3, true), calendarSegment(january, january, 3))
        assertNull(calendarSegment(january.plusMonths(1), january, 3))
        assertNull(calendarSegment(december.minusMonths(1), january, 3))
    }

    @Test fun longStreakKeepsItsCountAndSkipsLeadingBlanks() {
        val may = LocalDate.of(2026, 5, 1)
        assertEquals(CalendarSegment(5, 35, 100, true), calendarSegment(may, may.withDayOfMonth(31), 100))
        assertNull(calendarSegment(may, may, 0))
    }
}
