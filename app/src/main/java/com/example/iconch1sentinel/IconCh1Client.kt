package com.example.iconch1sentinel

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class FoehnLevel {
    OK,
    WARN,
    FOEHN
}

data class LevelWind(
    val hpa: Int,
    val heightM: Double?,
    val speedKmh: Double?,
    val dirDeg: Double?,
    val tempC: Double?
)

data class LayerStability(
    val fromLabel: String,
    val toLabel: String,
    val lapseRatePerKm: Double?,
    val code: String
)

data class HourSlot(
    val tag: String,
    val timeLabel: String,
    val surfaceSpeedKmh: Double?,
    val surfaceDirDeg: Double?,
    val temp2mC: Double?,
    val rhPct: Double?,
    val dewPointC: Double?,
    val cloudBaseM: Double?,
    val isFog: Boolean,
    val capeJkg: Double?,
    val cinJkg: Double?,
    val levels: List<LevelWind>,
    val layers: List<LayerStability>
)

data class WeatherSnapshot(
    val isError: Boolean,
    val foehnLevel: FoehnLevel,
    val foehnReason: String,
    val slots: List<HourSlot>
)

data class GridPointWind(
    val lat: Double,
    val lon: Double,
    val slots: List<HourSlot>
)

object IconCh1Client {

    private const val MAX_GRID_SIZE = 20
    private const val BATCH_SIZE = 60
    private val levelsHpa = listOf(925, 850, 700, 600)

    private data class GridCacheKey(
        val latKey: Int,
        val lonKey: Int,
        val gridSize: Int,
        val spanKmTenths: Int
    )

    private var cachedGridKey: GridCacheKey? = null
    private var cachedGridData: List<GridPointWind> = emptyList()

    fun fetchCurrent(lat: Double, lon: Double): WeatherSnapshot {
        val urlStr = buildForecastUrl(
            lats = listOf(lat),
            lons = listOf(lon),
            includeThermodynamics = true,
            forecastDays = 2
        )

        return try {
            val body = httpGet(urlStr) ?: return WeatherSnapshot(true, FoehnLevel.OK, "HTTP error", emptyList())
            val root = JSONObject(body)
            val current = root.optJSONObject("current")
            val hourly = root.optJSONObject("hourly")
                ?: return WeatherSnapshot(true, FoehnLevel.OK, "No hourly", emptyList())

            val slots = parseSlots(hourly, current)
            if (slots.isEmpty()) {
                return WeatherSnapshot(true, FoehnLevel.OK, "Empty slots", emptyList())
            }

            val oraSlot = slots.firstOrNull { it.tag == "ORA" } ?: slots.first()
            val (level, reason) = evaluateFoehn(oraSlot)
            WeatherSnapshot(false, level, reason, slots)
        } catch (e: Exception) {
            WeatherSnapshot(true, FoehnLevel.OK, e.javaClass.simpleName, emptyList())
        }
    }

    fun fetchWindGrid(
        centerLat: Double,
        centerLon: Double,
        gridSize: Int = MAX_GRID_SIZE,
        spanKm: Double = 30.0
    ): List<GridPointWind> {
        val n = gridSize.coerceIn(3, MAX_GRID_SIZE)
        val safeSpanKm = spanKm.coerceIn(10.0, 160.0)

        val cacheKey = GridCacheKey(
            latKey = (centerLat * 100.0).toInt(),
            lonKey = (centerLon * 100.0).toInt(),
            gridSize = n,
            spanKmTenths = (safeSpanKm * 10.0).toInt()
        )
        synchronized(this) {
            if (cachedGridKey == cacheKey && cachedGridData.isNotEmpty()) {
                return cachedGridData
            }
        }

        val latRad = centerLat * PI / 180.0
        val latSpanDeg = safeSpanKm / 111.32
        val lonSpanDeg = safeSpanKm / (111.32 * max(0.25, cos(latRad)))

        val coords = ArrayList<Pair<Double, Double>>(n * n)
        for (r in 0 until n) {
            val tLat = if (n == 1) 0.0 else (r.toDouble() / (n - 1)) - 0.5
            val lat = centerLat + tLat * latSpanDeg
            for (c in 0 until n) {
                val tLon = if (n == 1) 0.0 else (c.toDouble() / (n - 1)) - 0.5
                val lon = centerLon + tLon * lonSpanDeg
                coords.add(lat to lon)
            }
        }

        val results = ArrayList<GridPointWind>(coords.size)
        var i = 0
        while (i < coords.size) {
            val chunk = coords.subList(i, min(coords.size, i + BATCH_SIZE))
            val lats = chunk.map { it.first }
            val lons = chunk.map { it.second }
            val url = buildForecastUrl(
                lats = lats,
                lons = lons,
                includeThermodynamics = false,
                forecastDays = 2
            )
            try {
                val body = httpGet(url)
                if (body != null) {
                    val parsed = parseMultiLocationGrid(body, chunk)
                    results.addAll(parsed)
                }
            } catch (_: Exception) {
                // Continua con i blocchi successivi per non perdere la mappa
            }
            i += BATCH_SIZE
        }

        if (results.isNotEmpty()) {
            synchronized(this) {
                cachedGridKey = cacheKey
                cachedGridData = results
            }
        }
        return results
    }

    private fun buildForecastUrl(
        lats: List<Double>,
        lons: List<Double>,
        includeThermodynamics: Boolean,
        forecastDays: Int
    ): String {
        val latCsv = lats.joinToString(",") { String.format(Locale.US, "%.4f", it) }
        val lonCsv = lons.joinToString(",") { String.format(Locale.US, "%.4f", it) }
        return buildString {
            append("https://api.open-meteo.com/v1/forecast")
            append("?latitude=").append(latCsv)
            append("&longitude=").append(lonCsv)
            append("&models=icon_seamless")
            if (includeThermodynamics) {
                append("&current=temperature_2m,relative_humidity_2m,dew_point_2m,wind_speed_10m,wind_direction_10m")
                append("&hourly=temperature_2m,relative_humidity_2m,dew_point_2m,wind_speed_10m,wind_direction_10m,cape,convective_inhibition")
            } else {
                append("&hourly=wind_speed_10m,wind_direction_10m,temperature_2m")
            }
            for (hpa in levelsHpa) {
                if (includeThermodynamics) {
                    append("&hourly=temperature_").append(hpa).append("hPa")
                    append("&hourly=geopotential_height_").append(hpa).append("hPa")
                }
                append("&hourly=wind_speed_").append(hpa).append("hPa")
                append("&hourly=wind_direction_").append(hpa).append("hPa")
            }
            append("&wind_speed_unit=kmh")
            append("&timezone=auto")
            append("&forecast_days=").append(forecastDays)
        }
    }

    private fun httpGet(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 9000
            readTimeout = 10000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "ICON-CH1-Sentinel/1.0")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }
        return BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }.also {
            conn.disconnect()
        }
    }

    private fun parseMultiLocationGrid(
        body: String,
        coords: List<Pair<Double, Double>>
    ): List<GridPointWind> {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            val out = ArrayList<GridPointWind>(arr.length())
            for (idx in 0 until arr.length()) {
                val obj = arr.optJSONObject(idx) ?: continue
                val hourly = obj.optJSONObject("hourly") ?: continue
                val current = obj.optJSONObject("current")
                val slots = parseSlots(hourly, current)
                if (slots.isNotEmpty()) {
                    val lat = obj.optDouble("latitude", coords.getOrNull(idx)?.first ?: 0.0)
                    val lon = obj.optDouble("longitude", coords.getOrNull(idx)?.second ?: 0.0)
                    out.add(GridPointWind(lat, lon, slots))
                }
            }
            return out
        }

        val root = JSONObject(trimmed)
        val hourly = root.optJSONObject("hourly") ?: return emptyList()
        val slots = parseSlots(hourly, root.optJSONObject("current"))
        if (slots.isEmpty()) return emptyList()
        val (lat, lon) = coords.firstOrNull() ?: (0.0 to 0.0)
        return listOf(GridPointWind(lat, lon, slots))
    }

    private fun findBaseHourIndex(times: JSONArray, current: JSONObject?): Int {
        val currentTime = current?.optString("time", "")?.trim().orEmpty()
        val target = if (currentTime.isNotEmpty()) {
            currentTime
        } else {
            SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US).format(Date())
        }

        val targetPrefix = target.take(13) // "YYYY-MM-DDTHH"
        var prefixIdx = -1
        for (i in 0 until times.length()) {
            val t = times.optString(i)
            if (t == target) return i
            if (prefixIdx == -1 && t.startsWith(targetPrefix)) {
                prefixIdx = i
            }
        }
        if (prefixIdx >= 0) return prefixIdx

        for (i in 0 until times.length()) {
            if (times.optString(i) >= target) return i
        }
        return 0
    }

    private fun parseSlots(hourly: JSONObject, current: JSONObject?): List<HourSlot> {
        val times = hourly.optJSONArray("time") ?: return emptyList()
        if (times.length() == 0) return emptyList()

        val baseIdx = findBaseHourIndex(times, current)

        val offsets = listOf(
            -1 to "-1h",
            0 to "ORA",
            1 to "+1h",
            2 to "+2h"
        )

        val slots = mutableListOf<HourSlot>()
        for ((off, tag) in offsets) {
            val idx = baseIdx + off
            if (idx !in 0 until times.length()) continue

            val rawTime = times.optString(idx)
            val tLabel = rawTime.substringAfter("T", rawTime).take(5)
            val temp2m = if (off == 0 && current != null && current.has("temperature_2m")) {
                current.optDouble("temperature_2m")
            } else {
                hourly.optJSONArray("temperature_2m")?.optDoubleSafe(idx)
            }
            val rh = if (off == 0 && current != null && current.has("relative_humidity_2m")) {
                current.optDouble("relative_humidity_2m")
            } else {
                hourly.optJSONArray("relative_humidity_2m")?.optDoubleSafe(idx)
            }
            val dew = if (off == 0 && current != null && current.has("dew_point_2m")) {
                current.optDouble("dew_point_2m")
            } else {
                hourly.optJSONArray("dew_point_2m")?.optDoubleSafe(idx)
            }
            val surfSpeed = if (off == 0 && current != null && current.has("wind_speed_10m")) {
                current.optDouble("wind_speed_10m")
            } else {
                hourly.optJSONArray("wind_speed_10m")?.optDoubleSafe(idx)
            }
            val surfDir = if (off == 0 && current != null && current.has("wind_direction_10m")) {
                current.optDouble("wind_direction_10m")
            } else {
                hourly.optJSONArray("wind_direction_10m")?.optDoubleSafe(idx)
            }

            val cape = hourly.optJSONArray("cape")?.optDoubleSafe(idx)
            val cin = hourly.optJSONArray("convective_inhibition")?.optDoubleSafe(idx)

            val lvList = levelsHpa.map { hpa ->
                LevelWind(
                    hpa = hpa,
                    heightM = hourly.optJSONArray("geopotential_height_${hpa}hPa")?.optDoubleSafe(idx),
                    speedKmh = hourly.optJSONArray("wind_speed_${hpa}hPa")?.optDoubleSafe(idx),
                    dirDeg = hourly.optJSONArray("wind_direction_${hpa}hPa")?.optDoubleSafe(idx),
                    tempC = hourly.optJSONArray("temperature_${hpa}hPa")?.optDoubleSafe(idx)
                )
            }

            val layers = computeLayers(temp2m, lvList)
            val lcl = computeCloudBaseM(temp2m, dew)
            val isFog = (rh != null && rh >= 97.0) || (temp2m != null && dew != null && (temp2m - dew) <= 0.8)

            slots.add(
                HourSlot(
                    tag = tag,
                    timeLabel = tLabel,
                    surfaceSpeedKmh = surfSpeed,
                    surfaceDirDeg = surfDir,
                    temp2mC = temp2m,
                    rhPct = rh,
                    dewPointC = dew,
                    cloudBaseM = lcl,
                    isFog = isFog,
                    capeJkg = cape,
                    cinJkg = cin,
                    levels = lvList,
                    layers = layers
                )
            )
        }
        return slots
    }

    private fun computeLayers(temp2m: Double?, levels: List<LevelWind>): List<LayerStability> {
        val result = mutableListOf<LayerStability>()
        var prevLabel = "10m"
        var prevTemp = temp2m
        var prevHeightM: Double? = 0.0

        for (lvl in levels) {
            val curLabel = "${lvl.hpa}"
            val curTemp = lvl.tempC
            val curH = lvl.heightM
            if (prevTemp != null && curTemp != null && prevHeightM != null && curH != null && curH > prevHeightM) {
                val dzKm = (curH - prevHeightM) / 1000.0
                val gamma = (prevTemp - curTemp) / dzKm
                val code = when {
                    gamma < 0.0 -> "INV"
                    gamma < 6.0 -> "STB"
                    gamma < 9.5 -> "COND"
                    else -> "INST"
                }
                result.add(LayerStability(prevLabel, curLabel, gamma, code))
            }
            if (curTemp != null && curH != null) {
                prevLabel = curLabel
                prevTemp = curTemp
                prevHeightM = curH
            }
        }
        return result
    }

    private fun computeCloudBaseM(tempC: Double?, dewPointC: Double?): Double? {
        if (tempC == null || dewPointC == null) return null
        val spread = max(0.0, tempC - dewPointC)
        return spread * 125.0
    }

    private fun evaluateFoehn(slot: HourSlot): Pair<FoehnLevel, String> {
        val highWind = slot.levels.filter { it.hpa in listOf(850, 700, 600) }
            .maxOfOrNull { it.speedKmh ?: 0.0 } ?: 0.0
        val dir700 = slot.levels.firstOrNull { it.hpa == 700 }?.dirDeg
        val isNortherly = dir700 != null && (dir700 <= 70.0 || dir700 >= 290.0)
        val dryAir = (slot.rhPct ?: 100.0) < 40.0

        return when {
            highWind >= 55.0 && isNortherly && dryAir -> FoehnLevel.FOEHN to "FAVONIO"
            highWind >= 40.0 && isNortherly -> FoehnLevel.WARN to "VENTO N"
            else -> FoehnLevel.OK to "OK"
        }
    }

    fun formatSlotText(level: FoehnLevel, slot: HourSlot, fetchStamp: String): String {
        val prefix = when (level) {
            FoehnLevel.OK -> "[OK"
            FoehnLevel.WARN -> "[WARN"
            FoehnLevel.FOEHN -> "[FOEHN"
        }
        val rhStr = slot.rhPct?.let { "${it.toInt()}%" } ?: "--%"
        val tStr = slot.temp2mC?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"
        val baseStr = if (slot.isFog) {
            "NEBBIA"
        } else {
            slot.cloudBaseM?.let { "LCL ${it.toInt()}m" } ?: "LCL --"
        }
        val capeStr = slot.capeJkg?.let { "${it.toInt()}" } ?: "n/d"
        val cinStr = slot.cinJkg?.let { "${it.toInt()}" } ?: "n/d"
        val gStr = slot.layers.firstOrNull()?.lapseRatePerKm
            ?.let { String.format(Locale.US, "%.1f", it) } ?: "n/d"

        val header = "$prefix ${slot.tag} ${slot.timeLabel}] RH $rhStr T2 $tStr $baseStr CAPE $capeStr CIN $cinStr Γ$gStr\n@$fetchStamp"

        val surfLine = String.format(
            Locale.US,
            " 10m %4.0f km/h %-3s %4.0f°",
            slot.surfaceSpeedKmh ?: 0.0,
            slot.surfaceDirDeg?.let { degToCompass16(it) } ?: "--",
            slot.temp2mC ?: 0.0
        )

        val levelLines = slot.levels.mapIndexed { idx, lv ->
            val hStr = lv.heightM?.let { "${it.toInt()}m" } ?: "----m"
            val spdStr = lv.speedKmh?.let { String.format(Locale.US, "%4.0f", it) } ?: "  --"
            val dirStr = lv.dirDeg?.let { degToCompass16(it) } ?: "--"
            val tLvStr = lv.tempC?.let { String.format(Locale.US, "%4.0f°", it) } ?: " --°"
            val layer = slot.layers.getOrNull(idx)
            val layerTag = layer?.let {
                val g = it.lapseRatePerKm?.let { v -> String.format(Locale.US, "%.1f", v) } ?: "?"
                " ->${it.fromLabel}:${it.code}($g)"
            } ?: ""
            "$hStr $spdStr km/h %-3s $tLvStr$layerTag".format(Locale.US, dirStr)
        }

        return (listOf(header, surfLine) + levelLines).joinToString("\n")
    }

    fun degToCompass16(deg: Double): String {
        val dirs = listOf(
            "N", "NNE", "NE", "ENE",
            "E", "ESE", "SE", "SSE",
            "S", "SSO", "SO", "OSO",
            "O", "ONO", "NO", "NNO"
        )
        val norm = ((deg % 360.0) + 360.0) % 360.0
        val idx = ((norm / 22.5) + 0.5).toInt() % 16
        return dirs[idx]
    }

    fun windColorArgb(speedKmh: Double): Int {
        val stops = listOf(
            0.0 to Color.rgb(163, 230, 53),   // verde chiaro
            25.0 to Color.rgb(250, 204, 21),  // giallo
            45.0 to Color.rgb(239, 68, 68),   // rosso
            80.0 to Color.rgb(168, 85, 247)   // viola
        )
        val clamped = max(0.0, min(80.0, speedKmh))
        for (i in 0 until stops.lastIndex) {
            val (s0, c0) = stops[i]
            val (s1, c1) = stops[i + 1]
            if (clamped <= s1) {
                val t = if (s1 > s0) (clamped - s0) / (s1 - s0) else 0.0
                val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t).toInt()
                val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t).toInt()
                val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t).toInt()
                return Color.rgb(r, g, b)
            }
        }
        return stops.last().second
    }

    private fun JSONArray.optDoubleSafe(index: Int): Double? {
        if (index < 0 || index >= length() || isNull(index)) return null
        val v = optDouble(index, Double.NaN)
        return if (v.isNaN() || abs(v) > 1e8) null else v
    }

    @Suppress("unused")
    private fun lnSafe(x: Double): Double = if (x > 0.0) ln(x) else 0.0

    @Suppress("unused")
    private fun powSafe(x: Double, y: Double): Double = x.pow(y)
}
