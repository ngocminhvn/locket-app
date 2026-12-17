package com.locket.app.feature.caption

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptionClockTimeTest {
    @Test fun localizedLabelsAndHourHand() {
        val time = requireNotNull(captionClockTime("11:52 SA"))
        assertEquals(356f, time.hourDegrees, 0.001f)
        assertEquals(312f, time.minuteDegrees, 0.001f)
        assertEquals(CaptionClockTime(19, 40), captionClockTime("19:40"))
        assertEquals(CaptionClockTime(7, 40), captionClockTime("07:40 CH"))
        assertEquals(CaptionClockTime(8, 25), captionClockTime("٨:٢٥"))
        assertEquals(0f, requireNotNull(captionClockTime("00:00")).hourDegrees, 0f)
        assertEquals(0f, requireNotNull(captionClockTime("12:00 PM")).hourDegrees, 0f)
    }

    @Test fun invalidLabelsDoNotInventATime() {
        listOf("", "unknown", "24:00", "11:60", "123:45", "11:525").forEach {
            assertNull(it, captionClockTime(it))
        }
    }
}
