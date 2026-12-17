package com.locket.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** Foreground-only, on-demand location. No background tracking. */
internal object CaptionLocationData {
    fun hasPermission(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            granted(context, Manifest.permission.ACCESS_FINE_LOCATION)

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun currentLocation(context: Context): Location {
        check(hasPermission(context)) { "Chưa cấp quyền vị trí" }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { it != LocationManager.GPS_PROVIDER || granted(context, Manifest.permission.ACCESS_FINE_LOCATION) }
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        check(providers.isNotEmpty()) { "Hãy bật vị trí trên điện thoại" }
        for (provider in providers) {
            val location = try { withTimeoutOrNull(8_000L) {
                suspendCancellableCoroutine<Location?> { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    try {
                        LocationManagerCompat.getCurrentLocation(
                            manager, provider, signal, ContextCompat.getMainExecutor(context)
                        ) { result ->
                            if (continuation.isActive) continuation.resume(result)
                        }
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            } } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            if (location != null) return location
        }
        error("Chưa lấy được vị trí. Hãy bấm lại để thử.")
    }

    private fun area(address: android.location.Address): String? =
        listOfNotNull(address.locality, address.subLocality, address.subAdminArea, address.adminArea)
            .map { it.trim() }.firstOrNull { it.isNotBlank() }

    /** Most specific label first, like the original's POI name: place, then
     *  street address, then area. Numeric feature names are house numbers. */
    private fun detailedName(address: android.location.Address): String? {
        val feature = address.featureName?.trim().orEmpty()
        if (feature.isNotBlank() && feature.any { it.isLetter() } &&
            feature != address.locality && feature != address.subLocality) return feature
        val street = listOfNotNull(address.subThoroughfare, address.thoroughfare)
            .map { it.trim() }.filter { it.isNotBlank() }.joinToString(" ")
        val locality = area(address)
        return when {
            street.isNotBlank() && locality != null -> "$street, $locality"
            street.isNotBlank() -> street
            else -> locality
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun platformArea(context: Context, location: Location): String? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.forLanguageTag("vi-VN"))
        val addresses = if (android.os.Build.VERSION.SDK_INT >= 33) {
            withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine<List<android.location.Address>> { continuation ->
                    try {
                        geocoder.getFromLocation(location.latitude, location.longitude, 3,
                            object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<android.location.Address>) {
                                    if (continuation.isActive) continuation.resume(addresses)
                                }
                                override fun onError(errorMessage: String?) {
                                    if (continuation.isActive) continuation.resume(emptyList())
                                }
                            })
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }.orEmpty()
        } else withContext(Dispatchers.IO) {
            geocoder.getFromLocation(location.latitude, location.longitude, 3).orEmpty()
        }
        return addresses.firstNotNullOfOrNull(::detailedName)
    }

    /** Resolve only the current device location, on the device, after an explicit Location action. */
    suspend fun placeName(context: Context, location: Location): String {
        // Photon (OpenStreetMap, free, no key) has the best POI names, so it
        // goes first; on-device Geocoder is the offline fallback.
        val photon = try { photonName(location) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        if (!photon.isNullOrBlank()) return photon

        val local = try { platformArea(context, location) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
        if (!local.isNullOrBlank()) return local

        return withContext(Dispatchers.IO) {
            val url = "https://api.bigdatacloud.net/data/reverse-geocode-client".toHttpUrl().newBuilder()
                .addQueryParameter("latitude", location.latitude.toString())
                .addQueryParameter("longitude", location.longitude.toString())
                .addQueryParameter("localityLanguage", "vi").build()
            client.newCall(Request.Builder().url(url).build()).awaitCaptionResponse { response ->
                check(response.isSuccessful) { "Dịch vụ tra cứu địa danh tạm thời không khả dụng. Hãy thử lại." }
                val json = JSONObject(response.body?.string() ?: error("Thiếu dữ liệu địa danh"))
                readAreaName(json) ?: error("Không tìm thấy tên khu vực. Hãy thử lại ở nơi có tín hiệu vị trí tốt hơn.")
            }
        }
    }

    private suspend fun photonName(location: Location): String? = withContext(Dispatchers.IO) {
        val url = "https://photon.komoot.io/reverse".toHttpUrl().newBuilder()
            .addQueryParameter("lat", location.latitude.toString())
            .addQueryParameter("lon", location.longitude.toString())
            .addQueryParameter("lang", "vi").build()
        client.newCall(Request.Builder().url(url)
            .header("User-Agent", "LocketAndroid/1.0 (https://github.com/ngocminhvn/locket-app/issues)")
            .build()).awaitCaptionResponse { response ->
            if (!response.isSuccessful) return@awaitCaptionResponse null
            val props = JSONObject(response.body?.string() ?: return@awaitCaptionResponse null)
                .optJSONArray("features")?.optJSONObject(0)?.optJSONObject("properties")
                ?: return@awaitCaptionResponse null
            val name = props.optString("name").trim()
            if (name.isNotBlank() && name.any { it.isLetter() }) return@awaitCaptionResponse name
            val street = listOf(props.optString("housenumber"), props.optString("street"))
                .map { it.trim() }.filter { it.isNotBlank() }.joinToString(" ")
            val city = listOf(props.optString("district"), props.optString("city"))
                .map { it.trim() }.firstOrNull { it.isNotBlank() }
            when {
                street.isNotBlank() && city != null -> "$street, $city"
                street.isNotBlank() -> street
                else -> city
            }
        }
    }

    internal fun readAreaName(json: JSONObject): String? =
        listOf("locality", "city", "principalSubdivision")
            .asSequence().filter { !json.isNull(it) }
            .map { json.optString(it).trim() }
            .firstOrNull { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS).build()

    // Share the existing HTTP pool but bound the three weather attempts to 15s.
    private val weatherClient = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS).build()

    private data class WeatherKey(val owner: String, val lat: String, val lon: String)
    private data class WeatherCache(val key: WeatherKey, val timestamp: Long, val value: CaptionWeather)
    @Volatile private var cachedWeather: WeatherCache? = null
    private val weatherMutex = kotlinx.coroutines.sync.Mutex()

    private fun weatherKey(owner: String, location: Location) = WeatherKey(
        owner, String.format(Locale.US, "%.2f", location.latitude), String.format(Locale.US, "%.2f", location.longitude)
    )

    private suspend fun <T> weatherRequest(url: String, parse: (JSONObject) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url)
                .header("User-Agent", "LocketAndroid/1.0 (https://github.com/ngocminhvn/locket-app/issues)").build()
            val call = weatherClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            check(it.isSuccessful) { "Dịch vụ thời tiết HTTP ${it.code}" }
                            parse(JSONObject(it.body?.string() ?: error("Thiếu dữ liệu thời tiết")))
                        }
                    })
                }
            })
        }

    /** Cache only successful observations for the same account and rounded coordinates.
     *  No request or location lookup is scheduled in the background. */
    suspend fun weather(location: Location, owner: String): CaptionWeather = weatherMutex.withLock {
        val key = weatherKey(owner, location)
        cachedWeather?.takeIf {
            it.key == key && android.os.SystemClock.elapsedRealtime() - it.timestamp in 0L until 300_000L
        }?.let { return@withLock it.value }
        val result = withTimeoutOrNull(15_000L) {
            try { openMeteoWeather(location) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                try { metNorwayWeather(location) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { wttrWeather(location) }
            }
        } ?: error("Hết thời gian lấy thời tiết. Hãy bấm lại.")
        cachedWeather = WeatherCache(key, android.os.SystemClock.elapsedRealtime(), result)
        result
    }

    private suspend fun openMeteoWeather(location: Location): CaptionWeather {
        val lat = String.format(Locale.US, "%.2f", location.latitude)
        val lon = String.format(Locale.US, "%.2f", location.longitude)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,is_day,cloud_cover&daily=sunrise,sunset&timezone=auto&timeformat=unixtime&temperature_unit=celsius"
        return weatherRequest(url) { document ->
            val current = document.getJSONObject("current")
            val temperature = current.getDouble("temperature_2m")
            val cloudCover = current.getDouble("cloud_cover") / 100.0
            check(temperature.isFinite() && cloudCover.isFinite())
            val condition = when (current.getInt("weather_code")) {
                0 -> "clear"
                1 -> "mostlyClear"
                2 -> "partlyCloudy"
                3 -> "cloudy"
                45, 48 -> "foggy"
                51, 53, 55 -> "drizzle"
                56, 57 -> "freezingDrizzle"
                61, 63, 80, 81 -> "rain"
                65, 82 -> "heavyRain"
                66, 67 -> "freezingRain"
                71, 77, 85 -> "flurries"
                73 -> "snow"
                75, 86 -> "heavySnow"
                95 -> "thunderstorms"
                96, 99 -> "strongStorms"
                else -> error("Mã thời tiết không hỗ trợ")
            }
            val now = current.optLong("time", 0L)
            val daily = document.optJSONObject("daily")
            fun near(key: String): Boolean {
                val event = daily?.optJSONArray(key)?.optLong(0, 0L) ?: 0L
                return event > 0L && now > 0L && kotlin.math.abs(now - event) <= 1200L
            }
            val twilight = when { near("sunrise") -> "sunrise"; near("sunset") -> "sunset"; else -> null }
            val isDay = current.getInt("is_day").also { check(it in 0..1) }
            CaptionWeather(temperature, condition, isDay == 1, cloudCover.coerceIn(0.0, 1.0), twilight)
        }
    }
    private suspend fun metNorwayWeather(location: Location): CaptionWeather {
        val lat = String.format(Locale.US, "%.2f", location.latitude)
        val lon = String.format(Locale.US, "%.2f", location.longitude)
        val url = "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=$lat&lon=$lon"
        return weatherRequest(url) { document ->
            val observation = document.getJSONObject("properties").getJSONArray("timeseries").getJSONObject(0)
            val first = observation.getJSONObject("data")
            val details = first.getJSONObject("instant").getJSONObject("details")
            val symbol = first.optJSONObject("next_1_hours")?.optJSONObject("summary")
                ?.optString("symbol_code").orEmpty()
            val daylight = when {
                symbol.endsWith("_night") -> false
                symbol.endsWith("_day") -> true
                else -> solarDaylight(location.latitude, location.longitude, Instant.parse(observation.getString("time")))
            }
            val condition = when {
                symbol.startsWith("clearsky") -> "clear"
                symbol.startsWith("fair") -> "mostlyClear"
                symbol.startsWith("partlycloudy") -> "partlyCloudy"
                symbol.startsWith("cloudy") -> "cloudy"
                symbol.startsWith("fog") -> "foggy"
                symbol.contains("thunder") -> "thunderstorms"
                symbol.startsWith("heavyrain") || symbol.startsWith("heavyrainshowers") -> "heavyRain"
                symbol.startsWith("lightrain") || symbol.startsWith("lightrainshowers") -> "drizzle"
                symbol.contains("sleet") -> "sleet"
                symbol.contains("rain") -> "rain"
                symbol.startsWith("heavysnow") -> "heavySnow"
                symbol.startsWith("lightsnow") -> "flurries"
                symbol.contains("snow") -> "snow"
                else -> error("Mã thời tiết MET Norway không hỗ trợ")
            }
            val cover = details.getDouble("cloud_area_fraction") / 100.0
            CaptionWeather(details.getDouble("air_temperature"), condition, daylight, cover.coerceIn(0.0, 1.0))
        }
    }

    private suspend fun wttrWeather(location: Location): CaptionWeather {
        val lat = String.format(Locale.US, "%.2f", location.latitude)
        val lon = String.format(Locale.US, "%.2f", location.longitude)
        val url = "https://wttr.in/$lat,$lon?format=j1"
        return weatherRequest(url) { document ->
            val current = document.getJSONArray("current_condition").getJSONObject(0)
            val code = current.getString("weatherCode").toInt()
            val condition = when (code) {
                113 -> "clear"
                116 -> "partlyCloudy"
                119, 122 -> "cloudy"
                143, 248, 260 -> "foggy"
                176, 263, 266, 293, 296, 353 -> "drizzle"
                179, 227, 323, 326, 368 -> "flurries"
                182, 185, 281, 284, 311, 314, 317, 320, 350, 362, 365, 374, 377 -> "sleet"
                200, 386, 389, 392, 395 -> "thunderstorms"
                230, 338, 371 -> "heavySnow"
                299, 302, 356 -> "rain"
                305, 308, 359 -> "heavyRain"
                329, 332, 335 -> "snow"
                else -> error("Mã thời tiết wttr.in không hỗ trợ")
            }
            val daylight = wttrDaylight(document, current)
                ?: solarDaylight(location.latitude, location.longitude, Instant.now())
            CaptionWeather(current.getString("temp_C").toDouble(), condition, daylight,
                (current.getString("cloudcover").toDouble() / 100.0).coerceIn(0.0, 1.0))
        }
    }

    private fun wttrDaylight(document: JSONObject, current: JSONObject): Boolean? {
        val observed = current.optString("localObsDateTime")
        val local = sequenceOf("uuuu-MM-dd hh:mm a", "uuuu-MM-dd HH:mm").firstNotNullOfOrNull { format ->
            runCatching { LocalDateTime.parse(observed, DateTimeFormatter.ofPattern(format, Locale.US)) }.getOrNull()
        } ?: return null
        val forecasts = document.optJSONArray("weather") ?: return null
        for (i in 0 until forecasts.length()) {
            val day = forecasts.optJSONObject(i) ?: continue
            if (day.optString("date") != local.toLocalDate().toString()) continue
            val astronomy = day.optJSONArray("astronomy")?.optJSONObject(0) ?: return null
            val formatter = DateTimeFormatter.ofPattern("hh:mm a", Locale.US)
            val sunrise = runCatching { LocalTime.parse(astronomy.optString("sunrise"), formatter) }.getOrNull() ?: return null
            val sunset = runCatching { LocalTime.parse(astronomy.optString("sunset"), formatter) }.getOrNull() ?: return null
            return !local.toLocalTime().isBefore(sunrise) && local.toLocalTime().isBefore(sunset)
        }
        return null
    }
}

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
    private val style by lazy { com.locket.app.model.WeatherStyle.resolve(condition, daylight, twilight) }
    val symbol: String get() = style.symbol
    val colors: List<String> get() = style.colors
    fun overlay() = com.locket.app.model.CaptionOverlays.make("weather", label, colors = colors,
        icon = com.locket.app.model.CaptionOverlays.icon("sf_symbol", symbol),
        payload = com.google.gson.JsonObject().apply {
            addProperty("cloud_cover", cloudCover)
            addProperty("is_daylight", daylight)
            addProperty("temperature", fahrenheit)
            addProperty("wk_condition", condition)
        }).apply {
            if (com.locket.app.model.isSnowWeather(condition)) getAsJsonObject("data").addProperty("effect", "snow")
        }
}
