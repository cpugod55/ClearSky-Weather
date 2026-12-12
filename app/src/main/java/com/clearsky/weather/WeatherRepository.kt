package com.clearsky.weather

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

object WeatherRepository {
    private val http = OkHttpClient()

    private fun text(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "ClearSky/1.3.17")
            .build()

        http.newCall(request).execute().use {
            if (!it.isSuccessful) error("Weather service ${it.code}")
            return it.body?.string() ?: error("Empty response")
        }
    }

    private fun j(url: String) = JSONObject(text(url))

    fun search(q: String): List<Place> {
        val x = j("https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(q, "UTF-8")}&count=8&language=en&format=json")
        val a = x.optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Place(
                listOf(it.optString("name"), it.optString("admin1"), it.optString("country_code"))
                    .filter { v -> v.isNotBlank() }
                    .joinToString(", "),
                it.getDouble("latitude"),
                it.getDouble("longitude")
            )
        }
    }

    fun reverseName(lat: Double, lon: Double): String {
        if (!isUsPoint(lat, lon)) return "Current location"
        return runCatching {
            val props = j("https://api.weather.gov/points/$lat,$lon")
                .getJSONObject("properties")
                .getJSONObject("relativeLocation")
                .getJSONObject("properties")
            val city = props.optString("city")
            val state = props.optString("state")
            listOf(city, state).filter { it.isNotBlank() }.joinToString(", ")
                .ifBlank { "Current location" }
        }.getOrDefault("Current location")
    }

    fun load(name: String, lat: Double, lon: Double): Weather {
        val hourlyVars = listOf(
            "temperature_2m",
            "apparent_temperature",
            "relative_humidity_2m",
            "dew_point_2m",
            "precipitation_probability",
            "precipitation",
            "rain",
            "snowfall",
            "weather_code",
            "surface_pressure",
            "wind_speed_10m",
            "wind_direction_10m",
            "wind_gusts_10m",
            "uv_index"
        ).joinToString(",")

        val dailyVars = listOf(
            "weather_code",
            "temperature_2m_max",
            "temperature_2m_min",
            "precipitation_sum",
            "rain_sum",
            "snowfall_sum",
            "precipitation_probability_max",
            "sunrise",
            "sunset",
            "uv_index_max"
        ).joinToString(",")

        val forecast = j(
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m" +
                "&hourly=$hourlyVars" +
                "&daily=$dailyVars" +
                "&temperature_unit=fahrenheit" +
                "&wind_speed_unit=mph" +
                "&precipitation_unit=inch" +
                "&timezone=auto" +
                "&forecast_days=10"
        )

        val current = forecast.getJSONObject("current")
        val hourly = forecast.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        val hours = (0 until times.length()).map { i ->
            Hour(
                time = times.getString(i),
                temp = hourly.getJSONArray("temperature_2m").getDouble(i),
                feels = hourly.getJSONArray("apparent_temperature").getDouble(i),
                precip = hourly.getJSONArray("precipitation").getDouble(i),
                rain = hourly.getJSONArray("rain").getDouble(i),
                snow = hourly.getJSONArray("snowfall").getDouble(i),
                pop = hourly.getJSONArray("precipitation_probability").optInt(i),
                code = hourly.getJSONArray("weather_code").getInt(i),
                wind = hourly.getJSONArray("wind_speed_10m").getDouble(i),
                windDir = hourly.getJSONArray("wind_direction_10m").optInt(i),
                gust = hourly.getJSONArray("wind_gusts_10m").getDouble(i),
                humidity = hourly.getJSONArray("relative_humidity_2m").getInt(i),
                dew = hourly.getJSONArray("dew_point_2m").getDouble(i),
                pressure = hourly.getJSONArray("surface_pressure").getDouble(i),
                uv = hourly.getJSONArray("uv_index").optDouble(i)
            )
        }

        val daily = forecast.getJSONObject("daily")
        val dates = daily.getJSONArray("time")
        val days = (0 until dates.length()).map { i ->
            Day(
                date = dates.getString(i),
                hi = daily.getJSONArray("temperature_2m_max").getDouble(i),
                lo = daily.getJSONArray("temperature_2m_min").getDouble(i),
                pop = daily.getJSONArray("precipitation_probability_max").optInt(i),
                precip = daily.getJSONArray("precipitation_sum").getDouble(i),
                rain = daily.getJSONArray("rain_sum").getDouble(i),
                snow = daily.getJSONArray("snowfall_sum").getDouble(i),
                sunrise = daily.getJSONArray("sunrise").getString(i),
                sunset = daily.getJSONArray("sunset").getString(i),
                uv = daily.getJSONArray("uv_index_max").optDouble(i),
                code = daily.getJSONArray("weather_code").getInt(i)
            )
        }

        val air = runCatching {
            val a = j(
                "https://air-quality-api.open-meteo.com/v1/air-quality" +
                    "?latitude=$lat&longitude=$lon" +
                    "&current=us_aqi,pm2_5,ozone,alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,olive_pollen,ragweed_pollen" +
                    "&timezone=auto"
            ).getJSONObject("current")

            val pollenFields = listOf(
                "Alder" to "alder_pollen",
                "Birch" to "birch_pollen",
                "Grass" to "grass_pollen",
                "Mugwort" to "mugwort_pollen",
                "Olive" to "olive_pollen",
                "Ragweed" to "ragweed_pollen"
            )
            val readings = pollenFields.mapNotNull { (label, field) ->
                if (!a.has(field) || a.isNull(field)) null
                else a.optDouble(field).takeIf { it.isFinite() }?.let { label to it.coerceAtLeast(0.0) }
            }
            val pollen = if (readings.isEmpty()) {
                null
            } else {
                val dominant = readings.maxByOrNull { it.second } ?: ("Pollen" to 0.0)
                Pollen(dominant.second, dominant.first, dominant.second)
            }
            Air(a.optInt("us_aqi"), a.optDouble("pm2_5"), a.optDouble("ozone"), pollen)
        }.getOrNull()

        val alerts = if (isUsPoint(lat, lon)) {
            runCatching { nwsAlerts(lat, lon) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val nwsForecast = if (isUsPoint(lat, lon)) {
            runCatching { nwsForecast(lat, lon) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        return Weather(
            name = name,
            lat = lat,
            lon = lon,
            timezone = forecast.optString("timezone"),
            currentTemp = current.getDouble("temperature_2m"),
            apparent = current.getDouble("apparent_temperature"),
            humidity = current.getInt("relative_humidity_2m"),
            wind = current.getDouble("wind_speed_10m"),
            windDir = current.optInt("wind_direction_10m"),
            gust = current.getDouble("wind_gusts_10m"),
            pressure = current.getDouble("surface_pressure"),
            code = current.getInt("weather_code"),
            hours = hours,
            days = days,
            air = air,
            alerts = alerts,
            nwsForecast = nwsForecast
        )
    }

    fun nwsAlerts(lat: Double, lon: Double): List<AlertItem> {
        val features = j("https://api.weather.gov/alerts/active?point=$lat,$lon")
            .getJSONArray("features")
        return (0 until features.length()).map { features.getJSONObject(it) }.map {
            val p = it.getJSONObject("properties")
            AlertItem(
                it.optString("id"),
                p.optString("event"),
                p.optString("headline"),
                p.optString("severity"),
                p.optString("description")
            )
        }
    }

    private fun nwsForecast(lat: Double, lon: Double): List<NwsPeriod> {
        val point = j("https://api.weather.gov/points/$lat,$lon")
            .getJSONObject("properties")
        val forecastUrl = point.optString("forecast")
        if (forecastUrl.isBlank()) return emptyList()

        val periods = j(forecastUrl)
            .getJSONObject("properties")
            .getJSONArray("periods")

        return (0 until periods.length()).map { periods.getJSONObject(it) }.map {
            NwsPeriod(
                name = it.optString("name"),
                shortForecast = it.optString("shortForecast"),
                detailedForecast = it.optString("detailedForecast")
            )
        }
    }

    fun compass(deg: Int): String {
        val d = ((deg % 360) + 360) % 360
        return arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((d + 22) / 45) % 8]
    }

    fun label(code: Int) = when (code) {
        0 -> "Clear"
        1, 2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55, 56, 57 -> "Drizzle"
        61, 63, 65, 66, 67, 80, 81, 82 -> "Rain"
        71, 73, 75, 77, 85, 86 -> "Snow"
        95, 96, 99 -> "Thunderstorms"
        else -> "Weather"
    }

    private fun isUsPoint(lat: Double, lon: Double) =
        lat in 18.0..72.0 && lon in -180.0..-60.0
}
