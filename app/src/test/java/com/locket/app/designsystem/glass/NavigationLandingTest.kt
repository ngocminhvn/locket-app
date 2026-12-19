package com.locket.app.designsystem.glass

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationLandingTest {
    @Test fun shortFlickAdvancesOneTab() {
        assertEquals(2, navigationLanding(1f, 1.19f, 3.1f, 2))
        assertEquals(0, navigationLanding(1f, 0.81f, -3.1f, 2))
    }

    @Test fun fastThrowCanCrossHomeInEitherDirection() {
        assertEquals(2, navigationLanding(0f, 0.59f, 11.8f, 2))
        assertEquals(0, navigationLanding(2f, 1.41f, -11.8f, 2))
    }

    @Test fun moderateFlickAndReleaseNearHomeDoNotSkipHome() {
        assertEquals(1, navigationLanding(2f, 1.12f, -5f, 2))
        assertEquals(1, navigationLanding(0f, 0.88f, 5f, 2))
        assertEquals(1, navigationLanding(2f, 1.12f, 0f, 2))
    }

    @Test fun stoppedDragSnapsToNearestTabAndEdgesStayBounded() {
        assertEquals(0, navigationLanding(0f, 0.3f, 0f, 2))
        assertEquals(0, navigationLanding(0f, -0.13f, -12f, 2))
        assertEquals(2, navigationLanding(2f, 2.13f, 12f, 2))
    }
}
