package com.locket.app.feature.caption

import java.util.Locale
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.roundToInt

/** Approximate daylight from solar position only when a provider omits day/night.
 *  Uses UTC and coordinates, never the viewer's wall-clock timezone.
 */
internal fun solarDaylight(latitude: Double, longitude: Double, instant: Instant): Boolean {
    val utc = instant.atOffset(ZoneOffset.UTC)
    val hour = utc.hour + utc.minute / 60.0 + utc.second / 3600.0
    val gamma = 2.0 * PI / (if (utc.toLocalDate().isLeapYear) 366.0 else 365.0) *
        (utc.dayOfYear - 1 + (hour - 12.0) / 24.0)
    val equation = 229.18 * (0.000075 + 0.001868 * cos(gamma) - 0.032077 * sin(gamma) -
        0.014615 * cos(2 * gamma) - 0.040849 * sin(2 * gamma))
    val declination = 0.006918 - 0.399912 * cos(gamma) + 0.070257 * sin(gamma) -
        0.006758 * cos(2 * gamma) + 0.000907 * sin(2 * gamma) -
        0.002697 * cos(3 * gamma) + 0.00148 * sin(3 * gamma)
    val solarMinutes = ((hour * 60 + equation + 4 * longitude) % 1440 + 1440) % 1440
    val angle = Math.toRadians(solarMinutes / 4 - 180)
    val lat = Math.toRadians(latitude)
    return sin(lat) * sin(declination) + cos(lat) * cos(declination) * cos(angle) >= cos(Math.toRadians(90.833))
}

internal data class CaptionWeather(
    val celsius: Double, val condition: String, val daylight: Boolean, val cloudCover: Double,
    val twilight: String? = null
) {
    init {
        require(celsius.isFinite() && cloudCover.isFinite() && cloudCover in 0.0..1.0)
    }
    private val fahrenheit = celsius * 9 / 5 + 32
    private val useFahrenheit get() = Locale.getDefault().country in setOf("US", "BS", "KY", "LR", "PW", "FM", "MH")
    val label get() = if (useFahrenheit) "${fahrenheit.roundToInt()}°F" else "${celsius.roundToInt()}°C"
    private val style by lazy { com.locket.app.core.model.WeatherStyle.resolve(condition, daylight, twilight) }
    val symbol: String get() = style.symbol
    val colors: List<String> get() = style.colors
    fun overlay() = com.locket.app.core.model.CaptionOverlays.make("weather", label, colors = colors,
        icon = com.locket.app.core.model.CaptionOverlays.icon("sf_symbol", symbol),
        payload = com.google.gson.JsonObject().apply {
            addProperty("cloud_cover", cloudCover)
            addProperty("is_daylight", daylight)
            addProperty("temperature", fahrenheit)
            addProperty("wk_condition", condition)
            addProperty("condition", condition)
            addProperty("symbol_name", symbol)
        }).apply {
            if (com.locket.app.core.model.isSnowWeather(condition)) getAsJsonObject("data").addProperty("effect", "snow")
        }
}
