package com.hberkez.island

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object WeatherFetcher {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DynamicLand-Weather").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val inFlight = AtomicBoolean(false)
    @Volatile private var cachedCityKey = ""
    @Volatile private var cachedLat = 51.5072
    @Volatile private var cachedLon = -0.1276

    fun fetchAsync(ctx: Context, force: Boolean = false, onDone: (String) -> Unit) {
        val appCtx = ctx.applicationContext
        val sp = Prefs.sp(appCtx)
        val cached = sp.getString(Prefs.WEATHER_CACHE, "") ?: ""
        val last = sp.getLong(Prefs.WEATHER_TIME, 0L)
        if (!force && cached.isNotEmpty() && System.currentTimeMillis() - last < 20 * 60 * 1000L) {
            onDone(cached)
            return
        }
        if (!inFlight.compareAndSet(false, true)) {
            if (cached.isNotEmpty()) onDone(cached)
            return
        }
        executor.execute {
            try {
                var city = (sp.getString(Prefs.WEATHER_CITY, "") ?: "").trim()
                if (city.isEmpty()) {
                    city = detectCityByIp() ?: "London"
                    sp.edit().putString(Prefs.WEATHER_CITY, city).apply()
                }
                val res = fetchFromOpenMeteo(appCtx, city)
                    ?: fetchFromAccuWeather(city)
                    ?: cached.ifEmpty { "$city • --°" }
                sp.edit()
                    .putString(Prefs.WEATHER_CACHE, res)
                    .putLong(Prefs.WEATHER_TIME, System.currentTimeMillis())
                    .apply()
                onDone(res)
            } finally {
                inFlight.set(false)
            }
        }
    }

    private fun readHttp(urlStr: String, timeoutMs: Int = 3500, userAgent: String? = null): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                if (userAgent != null) setRequestProperty("User-Agent", userAgent)
            }
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun detectCityByIp(): String? {
        val body = readHttp("https://ipwho.is/", 3500) ?: return null
        return try {
            val obj = JSONObject(body)
            if (obj.optBoolean("success", true)) {
                obj.optString("city", "").ifEmpty { obj.optString("region", "London") }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromOpenMeteo(ctx: Context, city: String): String? {
        return try {
            val lang = Locale.getDefault().language.ifEmpty { "en" }
            val key = city.lowercase(Locale.ROOT)
            if (cachedCityKey != key) {
                val geoBody = readHttp(
                    "https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(city, "UTF-8")}&count=1&language=$lang",
                    3500
                )
                if (geoBody != null) {
                    val gObj = JSONObject(geoBody)
                    val resArr = gObj.optJSONArray("results")
                    if (resArr != null && resArr.length() > 0) {
                        val r0 = resArr.getJSONObject(0)
                        cachedLat = r0.optDouble("latitude", cachedLat)
                        cachedLon = r0.optDouble("longitude", cachedLon)
                        cachedCityKey = key
                    }
                }
            }
            val body = readHttp(
                "https://api.open-meteo.com/v1/forecast?latitude=$cachedLat&longitude=$cachedLon&current_weather=true",
                3500
            ) ?: return null
            val cw = JSONObject(body).getJSONObject("current_weather")
            val temp = cw.getDouble("temperature").toInt()
            val code = cw.optInt("weathercode", 0)
            val desc = when (code) {
                0 -> ctx.getString(R.string.weather_clear)
                1, 2, 3 -> ctx.getString(R.string.weather_cloudy)
                45, 48 -> ctx.getString(R.string.weather_foggy)
                51, 53, 55, 61, 63, 65 -> ctx.getString(R.string.weather_rainy)
                71, 73, 75 -> ctx.getString(R.string.weather_snowy)
                95, 96, 99 -> ctx.getString(R.string.weather_storm)
                else -> ctx.getString(R.string.idle_weather_lbl)
            }
            "$temp° $desc"
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromAccuWeather(city: String): String? {
        return try {
            val lang = Locale.getDefault().language.ifEmpty { "en" }
            val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36"
            val encoded = URLEncoder.encode(city, "UTF-8")
            val body = readHttp(
                "https://www.accuweather.com/web-api/autocomplete?query=$encoded&language=$lang",
                3500, ua
            ) ?: return null
            val arr = JSONArray(body)
            if (arr.length() == 0) return null
            val first = arr.getJSONObject(0)
            val key = first.optString("key", "")
            val locName = first.optString("localizedName", city)
            if (key.isEmpty()) return null
            val html = readHttp(
                "https://www.accuweather.com/$lang/us/${locName.lowercase(Locale.ROOT)}/$key/weather-forecast/$key",
                3500, ua
            ) ?: return null
            val tMatch = Regex("""<div class="temp">(-?\d+)&#xB0;""").find(html) ?: return null
            val pMatch = Regex("""<span class="phrase">([^<]+)</span>""").find(html)
            val deg = tMatch.groupValues[1]
            val phrase = pMatch?.groupValues?.get(1)?.trim() ?: ""
            if (phrase.isNotEmpty()) "$deg° $phrase" else "$locName $deg°"
        } catch (_: Exception) {
            null
        }
    }
}
