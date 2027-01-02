package com.locket.app.feature.caption

import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.LinkCaption
import com.locket.app.core.model.UploadCaption
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CaptionCatalogTest {
    @Test fun seasonsWrapAcrossNewYearAndLeapDay() {
        assertEquals("Sagittarius", starSignFor(LocalDate.of(2026, 12, 21)).name)
        assertEquals("Capricorn", starSignFor(LocalDate.of(2026, 12, 22)).name)
        assertEquals("Capricorn", starSignFor(LocalDate.of(2027, 1, 19)).name)
        assertEquals("Aquarius", starSignFor(LocalDate.of(2027, 1, 20)).name)
        assertEquals("Pisces", starSignFor(LocalDate.of(2028, 2, 29)).name)
        assertEquals(12, starSigns.map { it.name }.distinct().size)
    }

    @Test fun seasonalOverlayAndManualPresetsStayDistinct() {
        for (sign in starSigns) {
            val date = LocalDate.of(2027, sign.start / 100, sign.start % 100)
            assertEquals(sign, starSignFor(date))
            assertNotEquals(sign, starSignFor(date.minusDays(1)))
            val snapshot = CaptionSnapshot(sign.overlay())
            val wire = UploadCaption.validate("", snapshot.wireJson).overlays[0].asJsonObject
            assertEquals("caption:star_sign", wire.get("overlay_id").asString)
            assertEquals("star_sign", snapshot.preview?.kind)
            assertEquals(sign.title, snapshot.preview?.text)
            val image = wire.getAsJsonObject("data").getAsJsonObject("background").getAsJsonObject("image")
            assertEquals("local", image.get("source").asString)
            assertEquals("star_sign_background", image.get("data").asString)
            assertEquals("static_content", CaptionSnapshot(sign.manual().overlay()).preview?.kind)
        }
    }

    @Test fun locationAcceptsNamedAndLegacyCoordinates() {
        val current = requireNotNull(CaptionOverlays.makeLocation("Hồ", 21.1, 105.2))
        val payload = current.getAsJsonObject("data").getAsJsonObject("payload")
        assertEquals(21.1, payload.getAsJsonObject("location_coords").get("latitude").asDouble, 0.0)
        val url = payload.get("location_url").asString
        assertTrue(url.endsWith("%4021.1%2C105.2"))
        assertEquals(url, CaptionSnapshot(current).preview?.linkUrl)
        payload.remove("location_url")
        payload.add("location_coords", com.google.gson.JsonArray().apply { add(21.1); add(105.2) })
        assertEquals(url, CaptionSnapshot(current).preview?.linkUrl)
        assertNull(CaptionOverlays.makeLocation("Hồ", Double.NaN, 105.2))
    }

    @Test fun linkRoundTripRejectsUnsupportedSchemesAndCredentials() {
        assertNull(LinkCaption.create("Test", "javascript:alert(1)"))
        assertNull(LinkCaption.create("Test", "https://user@example.com"))
        assertNull(LinkCaption.create("", "https://example.com"))
        val url = "https://example.com/hello?x=1"
        val snapshot = CaptionSnapshot(requireNotNull(LinkCaption.create("Trang web", url)).overlay())
        assertEquals(url, snapshot.preview?.linkUrl)
        assertEquals(snapshot.overlay, UploadCaption.validate("", snapshot.wireJson).overlays[0])
    }
}
