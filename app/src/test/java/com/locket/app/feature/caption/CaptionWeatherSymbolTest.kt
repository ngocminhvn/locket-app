package com.locket.app.feature.caption

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import com.locket.app.core.model.CaptionOverlays
import com.locket.app.core.model.CaptionWeatherSymbol
import com.locket.app.core.model.WeatherStyle
import com.locket.app.core.model.captionWeatherSymbol

class CaptionWeatherSymbolTest {
    @Test fun specificSymbolsDoNotCollapseToGenericWeather() {
        val cases = mapOf(
            "sunrise.fill" to CaptionWeatherSymbol.SUNRISE,
            "sunset.fill" to CaptionWeatherSymbol.SUNSET,
            "cloud.moon.fill" to CaptionWeatherSymbol.CLOUD_MOON,
            "cloud.sun.rain.fill" to CaptionWeatherSymbol.SUN_RAIN,
            "cloud.bolt.rain.fill" to CaptionWeatherSymbol.THUNDER_RAIN,
            "cloud.heavyrain.fill" to CaptionWeatherSymbol.HEAVY_RAIN,
            "cloud.drizzle.fill" to CaptionWeatherSymbol.DRIZZLE,
            "cloud.sleet.fill" to CaptionWeatherSymbol.SLEET,
            "cloud.hail.fill" to CaptionWeatherSymbol.HAIL,
            "cloud.fog.fill" to CaptionWeatherSymbol.FOG,
            "cloud.fill" to CaptionWeatherSymbol.CLOUD,
            "sun.haze.fill" to CaptionWeatherSymbol.SUN_HAZE
        )
        cases.forEach { (symbol, expected) ->
            assertEquals(symbol, expected, captionWeatherSymbol("weather", "sf_symbol", symbol))
        }
    }

    @Test fun locallyGeneratedStylesHaveArtwork() {
        val conditions = listOf("blowingDust", "clear", "cloudy", "foggy", "haze", "mostlyClear",
            "mostlyCloudy", "partlyCloudy", "smoky", "breezy", "windy", "drizzle", "heavyRain",
            "isolatedThunderstorms", "rain", "sunShowers", "scatteredThunderstorms", "strongStorms",
            "thunderstorms", "frigid", "hail", "hot", "flurries", "sleet", "snow", "sunFlurries",
            "wintryMix", "blizzard", "blowingSnow", "freezingDrizzle", "freezingRain", "heavySnow",
            "hurricane", "tropicalStorm", "clearNight", "mostlyClearNight", "hotNight", "partlyCloudyNight")
        for (condition in conditions) for (daylight in listOf(true, false)) {
            for (twilight in listOf(null, "sunrise", "sunset")) {
                val symbol = WeatherStyle.resolve(condition, daylight, twilight).symbol
                assertNotNull(symbol, captionWeatherSymbol("weather", "sf_symbol", symbol))
            }
        }
    }

    @Test fun incomingCloudyMomentKeepsDisplayTemperatureAndIcon() {
        val overlay = JsonParser.parseString("""
            {"overlay_id":"caption:weather","overlay_type":"caption","alt_text":"16°C",
             "data":{"type":"weather","text":"16°C","text_color":"#FFFFFF","max_lines":1,
             "background":{"colors":["#7790A6","#AAAAAA"]},
             "icon":{"type":"sf_symbol","data":"cloud.fill","color":"#FFFFFF"},
             "payload":{"temperature":60.008563804622234,"wk_condition":"cloudy","is_daylight":false,"cloud_cover":1}}}
        """.trimIndent()).asJsonObject
        val decoded = requireNotNull(CaptionOverlays.decode(overlay))
        assertEquals("16°C", decoded.text)
        assertEquals(CaptionWeatherSymbol.CLOUD, decoded.weatherSymbol)
        val data = overlay.getAsJsonObject("data")
        data.remove("icon")
        assertEquals(CaptionWeatherSymbol.CLOUD, CaptionOverlays.decode(overlay)?.weatherSymbol)
        val payload = data.getAsJsonObject("payload")
        payload.remove("wk_condition")
        assertNull(CaptionOverlays.decode(overlay)?.weatherSymbol)
        payload.addProperty("condition", "clear")
        assertEquals(CaptionWeatherSymbol.MOON, CaptionOverlays.decode(overlay)?.weatherSymbol)
        payload.addProperty("symbol_name", "sunrise.fill")
        assertEquals(CaptionWeatherSymbol.SUNRISE, CaptionOverlays.decode(overlay)?.weatherSymbol)
    }

    @Test fun unrelatedAndUnknownIconsRetainExistingFallback() {
        assertNull(captionWeatherSymbol("time", "sf_symbol", "clock.fill"))
        assertNull(captionWeatherSymbol("standard", "sf_symbol", "cloud.fill"))
        assertNull(captionWeatherSymbol("weather", "image", "cloud.fill"))
        assertNull(captionWeatherSymbol("weather", "sf_symbol", "unknown"))
    }
}
