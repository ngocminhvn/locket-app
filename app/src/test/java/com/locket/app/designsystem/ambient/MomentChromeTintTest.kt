package com.locket.app.designsystem.ambient

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.designsystem.theme.momentChromeTint

class MomentChromeTintTest {
    @Test
    fun coloredChromeMatchesReferenceRange() {
        val base = Color(0xFF2C0C10)
        val rendered = momentChromeTint(base, Color.White, lift = 0.055f).compositeOver(base)
        assertEquals(64f / 255f, rendered.red, 0.015f)
        assertEquals(22f / 255f, rendered.green, 0.015f)
        assertEquals(27f / 255f, rendered.blue, 0.015f)
    }

    @Test
    fun neutralAndMissingBaseKeepExistingBehavior() {
        val gray = Color(0xFF242424)
        val fallback = Color.White.copy(alpha = 0.075f)
        assertEquals(ambientOverlayColor(gray, Color.White, 0.055f).copy(alpha = 0.82f),
            momentChromeTint(gray, fallback, lift = 0.055f))
        assertEquals(fallback, momentChromeTint(null, fallback))
    }

    @Test
    fun hueAndAlphaArePreservedAcrossColoredMoments() {
        for (base in listOf(Color(0xFF102C15), Color(0xFF15102C), Color(0xFF2C2910))) {
            val tint = momentChromeTint(base, Color.White, alpha = 0.80f)
            assertEquals(0.80f, tint.alpha, 0.005f)
            assertTrue((base.red - base.green) * (tint.red - tint.green) > 0f)
            assertTrue((base.green - base.blue) * (tint.green - tint.blue) > 0f)
        }
    }
}
