package com.locket.app.model

/** Local rendering only: keep the original SF symbol and payload unchanged. */
internal enum class CaptionWeatherSymbol {
    SUN, CLOUD, PARTLY_CLOUDY, MOON, CLOUD_MOON, RAIN, DRIZZLE, HEAVY_RAIN,
    SUN_RAIN, THUNDER, THUNDER_RAIN, SNOW, SUN_SNOW, WIND_SNOW, SLEET, HAIL,
    WIND, FOG, SUN_HAZE, SUNRISE, SUNSET, COLD, STORM
}

internal fun captionWeatherSymbol(kind: String, iconKind: String, iconData: String): CaptionWeatherSymbol? {
    if (kind != "weather" || iconKind != "sf_symbol") return null
    // Order specific variants before their more general prefixes.
    return when {
        iconData.startsWith("sunrise") -> CaptionWeatherSymbol.SUNRISE
        iconData.startsWith("sunset") -> CaptionWeatherSymbol.SUNSET
        iconData.startsWith("cloud.bolt.rain") -> CaptionWeatherSymbol.THUNDER_RAIN
        iconData.startsWith("cloud.bolt") -> CaptionWeatherSymbol.THUNDER
        iconData.startsWith("cloud.sun.rain") -> CaptionWeatherSymbol.SUN_RAIN
        iconData.startsWith("cloud.sun") -> CaptionWeatherSymbol.PARTLY_CLOUDY
        iconData.startsWith("cloud.moon.rain") -> CaptionWeatherSymbol.RAIN
        iconData.startsWith("cloud.moon") -> CaptionWeatherSymbol.CLOUD_MOON
        iconData.startsWith("cloud.heavyrain") -> CaptionWeatherSymbol.HEAVY_RAIN
        iconData.startsWith("cloud.drizzle") -> CaptionWeatherSymbol.DRIZZLE
        iconData.startsWith("cloud.rain") -> CaptionWeatherSymbol.RAIN
        iconData.startsWith("cloud.sleet") -> CaptionWeatherSymbol.SLEET
        iconData.startsWith("cloud.hail") -> CaptionWeatherSymbol.HAIL
        iconData.startsWith("cloud.snow") || iconData.startsWith("snow") -> CaptionWeatherSymbol.SNOW
        iconData.startsWith("sun.snow") -> CaptionWeatherSymbol.SUN_SNOW
        iconData.startsWith("wind.snow") -> CaptionWeatherSymbol.WIND_SNOW
        iconData.startsWith("thermometer.snowflake") -> CaptionWeatherSymbol.COLD
        iconData.startsWith("cloud.fog") || iconData.startsWith("cloud.haze") || iconData.startsWith("smoke") -> CaptionWeatherSymbol.FOG
        iconData.startsWith("sun.haze") -> CaptionWeatherSymbol.SUN_HAZE
        iconData.startsWith("sun.max") -> CaptionWeatherSymbol.SUN
        iconData.startsWith("moon") -> CaptionWeatherSymbol.MOON
        iconData.startsWith("hurricane") || iconData.startsWith("tropicalstorm") -> CaptionWeatherSymbol.STORM
        iconData.startsWith("wind") -> CaptionWeatherSymbol.WIND
        iconData.startsWith("cloud") -> CaptionWeatherSymbol.CLOUD
        else -> null
    }
}
