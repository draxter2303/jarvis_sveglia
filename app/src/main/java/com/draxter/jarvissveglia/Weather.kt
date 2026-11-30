package com.draxter.jarvissveglia

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class WeatherInfo(
    val place: String,
    val temp: Double,
    val feels: Double,
    val code: Int,
    val wind: Double,
    val max: Double,
    val min: Double,
    val rainProb: Int,
    val fetchedAt: Long
) {
    val description get() = WeatherRepo.describe(code)
    val glyph get() = WeatherRepo.glyph(code)

    fun toJson(): String = JSONObject()
        .put("p", place).put("t", temp).put("f", feels).put("c", code).put("w", wind)
        .put("mx", max).put("mn", min).put("r", rainProb).put("at", fetchedAt).toString()

    companion object {
        fun fromJson(s: String): WeatherInfo? = try {
            val o = JSONObject(s)
            WeatherInfo(
                o.optString("p"), o.optDouble("t"), o.optDouble("f"), o.optInt("c"), o.optDouble("w"),
                o.optDouble("mx"), o.optDouble("mn"), o.optInt("r"), o.optLong("at")
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** Meteo da Open-Meteo (gratuito, senza chiave). Posizione del telefono o città impostata. */
object WeatherRepo {
    private const val TAG = "WeatherRepo"
    private val prefs = { ctx: Context -> ctx.getSharedPreferences("jarvis_weather", Context.MODE_PRIVATE) }

    fun hasLocationPermission(ctx: Context) = ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    fun cached(ctx: Context, maxAgeMs: Long = 3 * 60 * 60 * 1000L): WeatherInfo? {
        val w = prefs(ctx).getString("last", null)?.let { WeatherInfo.fromJson(it) } ?: return null
        return if (System.currentTimeMillis() - w.fetchedAt <= maxAgeMs) w else null
    }

    /** Scarica il meteo (bloccante: chiamare fuori dal thread principale). */
    fun fetch(ctx: Context): WeatherInfo? {
        val app = ctx.applicationContext
        val coords = resolveCoords(app) ?: return null
        val (lat, lon, placeHint) = coords
        return try {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=1"
            val o = JSONObject(httpGet(url))
            val cur = o.getJSONObject("current")
            val daily = o.getJSONObject("daily")
            val info = WeatherInfo(
                place = placeHint ?: placeName(app, lat, lon) ?: "",
                temp = cur.optDouble("temperature_2m"),
                feels = cur.optDouble("apparent_temperature"),
                code = cur.optInt("weather_code"),
                wind = cur.optDouble("wind_speed_10m"),
                max = daily.getJSONArray("temperature_2m_max").optDouble(0),
                min = daily.getJSONArray("temperature_2m_min").optDouble(0),
                rainProb = daily.optJSONArray("precipitation_probability_max")?.optInt(0, -1) ?: -1,
                fetchedAt = System.currentTimeMillis()
            )
            prefs(app).edit().putString("last", info.toJson()).apply()
            info
        } catch (e: Exception) {
            Log.w(TAG, "Meteo non disponibile", e)
            null
        }
    }

    /** Meteo recente dalla cache, altrimenti lo scarica. */
    fun getOrFetch(ctx: Context): WeatherInfo? = cached(ctx, 60 * 60 * 1000L) ?: fetch(ctx) ?: cached(ctx, 12 * 60 * 60 * 1000L)

    /** Avvia lo scaricamento in background (per averlo pronto quando spegni la sveglia). */
    fun prefetch(ctx: Context) {
        val app = ctx.applicationContext
        Executors.newSingleThreadExecutor().execute { fetch(app) }
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        c.setRequestProperty("User-Agent", "JarvisSveglia/1.6")
        return try {
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Città impostata nell'app, altrimenti posizione del telefono, altrimenti l'ultima nota. */
    private fun resolveCoords(ctx: Context): Triple<Double, Double, String?>? {
        val city = Prefs.weatherCity(ctx)
        if (city.isNotBlank()) {
            try {
                val q = URLEncoder.encode(city, "UTF-8")
                val o = JSONObject(httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=it&format=json"))
                val r = o.optJSONArray("results")?.optJSONObject(0)
                if (r != null) {
                    return Triple(r.getDouble("latitude"), r.getDouble("longitude"), r.optString("name", city))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Città non trovata", e)
            }
        }
        val loc = currentLocation(ctx)
        if (loc != null) {
            prefs(ctx).edit()
                .putString("lat", loc.latitude.toString())
                .putString("lon", loc.longitude.toString()).apply()
            return Triple(loc.latitude, loc.longitude, null)
        }
        val lat = prefs(ctx).getString("lat", null)?.toDoubleOrNull()
        val lon = prefs(ctx).getString("lon", null)?.toDoubleOrNull()
        return if (lat != null && lon != null) Triple(lat, lon, null) else null
    }

    @SuppressLint("MissingPermission")
    private fun currentLocation(ctx: Context): Location? {
        if (!hasLocationPermission(ctx)) return null
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val last = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
            .mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } }
            .maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 6 * 60 * 60 * 1000L) return last
        if (Build.VERSION.SDK_INT >= 30 && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
            val latch = CountDownLatch(1)
            var result: Location? = null
            val exec = Executors.newSingleThreadExecutor()
            try {
                lm.getCurrentLocation(LocationManager.NETWORK_PROVIDER, CancellationSignal(), exec) {
                    result = it; latch.countDown()
                }
                latch.await(6, TimeUnit.SECONDS)
            } catch (_: Exception) {
            } finally {
                exec.shutdown()
            }
            if (result != null) return result
        }
        return last
    }

    private fun placeName(ctx: Context, lat: Double, lon: Double): String? = try {
        @Suppress("DEPRECATION")
        Geocoder(ctx, Locale.ITALY).getFromLocation(lat, lon, 1)?.firstOrNull()?.let {
            it.locality ?: it.subAdminArea ?: it.adminArea
        }
    } catch (_: Exception) {
        null
    }

    /** Codici meteo WMO in italiano. */
    fun describe(code: Int): String = when (code) {
        0 -> "cielo sereno"
        1 -> "prevalentemente sereno"
        2 -> "parzialmente nuvoloso"
        3 -> "cielo coperto"
        45, 48 -> "nebbia"
        51, 53, 55 -> "pioviggine"
        56, 57 -> "pioviggine gelata"
        61 -> "pioggia debole"
        63 -> "pioggia"
        65 -> "pioggia forte"
        66, 67 -> "pioggia gelata"
        71 -> "neve debole"
        73 -> "neve"
        75 -> "neve forte"
        77 -> "nevischio"
        80, 81 -> "rovesci"
        82 -> "rovesci violenti"
        85, 86 -> "rovesci di neve"
        95 -> "temporale"
        96, 99 -> "temporale con grandine"
        else -> "condizioni variabili"
    }

    fun glyph(code: Int): String = when (code) {
        0, 1 -> "☀"
        2 -> "⛅"
        3, 45, 48 -> "☁"
        in 51..67, in 80..82 -> "☂"
        in 71..77, 85, 86 -> "❄"
        in 95..99 -> "⚡"
        else -> "◌"
    }

    /** Frase da dire ad alta voce. */
    fun spoken(w: WeatherInfo): String {
        val sb = StringBuilder()
        if (w.place.isNotBlank()) sb.append("A ${w.place} ") else sb.append("Fuori ")
        val t = w.temp.roundToInt()
        sb.append(if (t == 1 || t == -1) "c'è $t grado" else "ci sono $t gradi")
        sb.append(", ${w.description}")
        val f = w.feels.roundToInt()
        if (kotlin.math.abs(f - t) >= 3) sb.append(", percepiti $f")
        sb.append(". Oggi massima ${w.max.roundToInt()} e minima ${w.min.roundToInt()}")
        if (w.rainProb >= 0) {
            sb.append(
                when {
                    w.rainProb >= 60 -> ", probabilità di pioggia del ${w.rainProb} per cento: prendi l'ombrello"
                    w.rainProb >= 30 -> ", probabilità di pioggia del ${w.rainProb} per cento"
                    else -> ", niente pioggia prevista"
                }
            )
        }
        sb.append(".")
        if (w.max <= 5) sb.append(" Fa freddo, copriti bene.")
        return sb.toString()
    }
}
