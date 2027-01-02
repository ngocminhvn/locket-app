package com.locket.app.feature.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraPreviewTest {
    @Test fun scaleOnlyForKeyboardOverlap() {
        assertEquals(1f, reviewScale(800, 0, 100f, 400f, 48f), 0f)
        assertEquals(1f, reviewScale(800, 252, 100f, 400f, 48f), 0f)
        assertEquals(.5f, reviewScale(800, 452, 100f, 400f, 48f), 0f)
        assertEquals(1f, reviewScale(0, 452, 100f, 400f, 48f), 0f)
        assertEquals(.01f, reviewScale(300, 240, 90f, 100f, 48f), .0001f)
    }
}
