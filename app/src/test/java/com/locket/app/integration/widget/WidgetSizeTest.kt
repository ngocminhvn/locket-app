package com.locket.app.integration.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSizeTest {
    private val fallback = WidgetSize(150, 150)

    @Test fun stableAcrossHostOrderingAndDuplicates() {
        val sizes = listOf(320, 150, 110, 150, 220, 188).map { WidgetSize(it, it + 10) }
        val result = widgetSizes(sizes, fallback)
        assertEquals(listOf(110, 188, 320), result.map { it.side })
        assertEquals(result, widgetSizes(sizes.reversed(), fallback))
    }

    @Test fun fallbackAndBounds() {
        assertEquals(listOf(fallback), widgetSizes(listOf(WidgetSize(0, 300)), fallback))
        assertEquals(110, WidgetSize(88, 300).side)
        assertEquals(600, WidgetSize(750, 800).side)
        assertEquals(0.7f, WidgetSize(110, 200).scale, 0.0001f)
        assertEquals(1f, WidgetSize(300, 300).scale, 0.0001f)
    }

    @Test fun allVariantsFitBudgetAndLeaveRoomForPoll() {
        for (width in listOf(320, 480, 720, 1080, 1440)) {
            for (count in 1..3) {
                val cap = widgetPixelCap(width, width * 2, count)
                assertTrue(cap <= 896)
                assertTrue(cap * cap * count * 4L <= 3L * width * width * 2)
            }
        }
        for (side in 110..600) {
            val scale = WidgetSize(side, side).scale
            assertTrue(side / scale - 2 * 11 - 32 - 6 >= 48)
        }
    }
}
