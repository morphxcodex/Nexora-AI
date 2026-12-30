package com.velox.ai.data.weather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.velox.ai.ai.GeminiException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Human-friendly weather snapshot for the Home card. */
data class Weather(
    val temperatureC: Double,
    val code: Int,
    val isDay: Boolean,
    val windKmh: Double,
    val humidity: Int,
    val place: String,
    val fetchedAt: Long = System.currentTimeMillis(),
) {
    /** WMO weather interpretation code → short label. */
    val description: String
        get() = when (code) {
            0 -> "Clear sky"
            1 -> "Mainly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61, 63, 65 -> "Rain"
            66, 67 -> "Freezing rain"
            71, 73, 75, 77 -> "Snow"
            80, 81, 82 -> "Rain showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Thunderstorm with hail"
            else -> "Unknown"
        }

    /** Stable icon key consumed by the UI. */
    val kind: WeatherKind
        get() = when (code) {
            0, 1 -> if (isDay) WeatherKind.CLEAR_DAY else WeatherKind.CLEAR_NIGHT
            2 -> if (isDay) WeatherKind.PARTLY_DAY else WeatherKind.PARTLY_NIGHT
            3 -> WeatherKind.CLOUDY
            45, 48 -> WeatherKind.FOG
            in 51..67, in 80..82 -> WeatherKind.RAIN
            in 71..77, 85, 86 -> WeatherKind.SNOW
            in 95..99 -> WeatherKind.STORM
            else -> WeatherKind.CLOUDY
        }
}

enum class WeatherKind { CLEAR_DAY, CLEAR_NIGHT, PARTLY_DAY, PARTLY_NIGHT, CLOUDY, FOG, RAIN, SNOW, STORM }

@Serializable
data class OpenMeteoResponse(
    val current: Current? = null,
    @SerialName("timezone") val timezone: String? = null,
) {
    @Serializable
    data class Current(
        @SerialName("temperature_2m") val temperature: Double? = null,
        @SerialName("weather_code") val code: Int? = null,
        @SerialName("is_day") val isDay: Int? = null,
        @SerialName("wind_speed_10m") val windKmh: Double? = null,
        @SerialName("relative_humidity_2m") val humidity: Int? = null,
        val time: String? = null,
    )
}

@Serializable
data class ReverseGeocode(
    val city: String? = null,
    val locality: String? = null,
    @SerialName("principalSubdivision") val region: String? = null,
    @SerialName("countryName") val country: String? = null,
)

/**
 * Local weather for the Home dashboard via the free, key-less Open-Meteo API
 * (reverse geocoding by BigDataCloud's free client API). Cached for 10 minutes.
 * Location is only read when the user enabled "use device location" AND granted it.
 */
@Singleton
class WeatherRepository @Inject constructor(@ApplicationContext private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var cache: Weather? = null

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Best-effort last known location; null when permission is missing or nothing is known yet. */
    fun lastKnownLocation(): Pair<Double, Double>? {
        if (!hasLocationPermission()) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        for (p in providers) {
            val loc: Location? = runCatching { if (lm.isProviderEnabled(p)) lm.getLastKnownLocation(p) else null }.getOrNull()
            if (loc != null) return loc.latitude to loc.longitude
        }
        return null
    }

    suspend fun fetch(useDeviceLocation: Boolean, fallbackLat: Double, fallbackLon: Double, fallbackCity: String, force: Boolean = false): Weather {
        val cached = cache
        if (!force && cached != null && System.currentTimeMillis() - cached.fetchedAt < CACHE_MS) return cached
        return withContext(Dispatchers.IO) {
            val (lat, lon) = if (useDeviceLocation) lastKnownLocation() ?: (fallbackLat to fallbackLon) else (fallbackLat to fallbackLon)
            val current = json.decodeFromString(
                OpenMeteoResponse.serializer(),
                get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day,wind_speed_10m,relative_humidity_2m&timezone=auto"),
            ).current ?: throw GeminiException("Weather service returned no data.")

            // Place name: reverse geocode when we used the device location, otherwise the user's label.
            val place = if (useDeviceLocation && (lat != fallbackLat || lon != fallbackLon)) {
                runCatching {
                    val geo = json.decodeFromString(ReverseGeocode.serializer(), get("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=$lat&longitude=$lon&localityLanguage=en"))
                    geo.city ?: geo.locality ?: geo.region ?: geo.country ?: "Current location"
                }.getOrDefault("Current location")
            } else fallbackCity.ifBlank { "Home" }

            Weather(
                temperatureC = current.temperature ?: 0.0,
                code = current.code ?: 0,
                isDay = current.isDay != 0,
                windKmh = current.windKmh ?: 0.0,
                humidity = current.humidity ?: 0,
                place = place,
            ).also { cache = it }
        }
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).get().build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw GeminiException("Weather service error HTTP ${response.code}")
            return body
        }
    }

    companion object {
        private const val CACHE_MS = 10 * 60 * 1000L
        @Suppress("unused")
        private const val MIN_SDK_FOR_FUSED = Build.VERSION_CODES.LOLLIPOP
    }
}
