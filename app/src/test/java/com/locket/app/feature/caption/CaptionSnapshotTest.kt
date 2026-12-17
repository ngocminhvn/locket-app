package com.locket.app.feature.caption

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import com.locket.app.core.model.CaptionOverlays

class CaptionSnapshotTest {
    @Test fun previewAndWireUseTheSameCaption() {
        val overlay = CaptionOverlays.make("time", "19:46",
            icon = CaptionOverlays.icon("sf_symbol", "clock.fill"))
        val snapshot = CaptionSnapshot(overlay)
        assertEquals("19:46", snapshot.preview?.text)
        assertSame(snapshot.preview, snapshot.preview)
        assertEquals(overlay, JsonParser.parseString(snapshot.wireJson).asJsonArray[0])
        assertSame(snapshot.wireJson, snapshot.wireJson)
    }

    @Test fun noCaptionRemainsEmpty() {
        val snapshot = CaptionSnapshot(null)
        assertNull(snapshot.preview)
        assertEquals("[]", snapshot.wireJson)
    }

    @Test fun customGradientRequiresAllStops() {
        val incomplete = CustomCaption(text = "Hello", background = CaptionBackground.GRADIENT_THREE,
            colors = listOf("#FFFFFF"))
        assertEquals(false, incomplete.valid)
        assertEquals(true, incomplete.copy(colors = listOf("#FFFFFF", "#000000", "#123456")).valid)
    }
}
