package com.locket.app.feature.caption

import com.google.gson.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import com.locket.app.core.model.UploadCaption

class WeatherUploadTest {
    @Test fun captionPreservesFahrenheitWireValue() {
        val weather = CaptionWeather(15.6, "cloudy", false, 1.0)
        val overlay = weather.overlay()
        val raw = JsonArray().apply { add(overlay) }.toString()
        val validated = UploadCaption.validate("", raw)
        val payload = validated.overlays[0].asJsonObject.getAsJsonObject("data").getAsJsonObject("payload")
        assertEquals(60.08, payload.get("temperature").asDouble, 0.001)
        assertEquals("cloudy", payload.get("wk_condition").asString)
        assertEquals("cloudy", payload.get("condition").asString)
        assertEquals("cloud.fill", payload.get("symbol_name").asString)
        assertFalse(payload.get("is_daylight").asBoolean)
        assertEquals(overlay, validated.overlays[0])
        assertEquals("", validated.caption)
    }

    @Test fun incompleteWeatherIsRejected() {
        val overlay = CaptionWeather(15.6, "cloudy", false, 1.0).overlay()
        overlay.getAsJsonObject("data").getAsJsonObject("payload").remove("temperature")
        val raw = JsonArray().apply { add(overlay) }.toString()
        assertTrue(runCatching { UploadCaption.validate("", raw) }.isFailure)
    }

    @Test fun daylightDependsOnLocationNotDeviceTimeZone() {
        val noonUtc = Instant.parse("2026-03-20T12:00:00Z")
        assertTrue(solarDaylight(0.0, 0.0, noonUtc))
        assertFalse(solarDaylight(0.0, 180.0, noonUtc))
    }
}
