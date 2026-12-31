package com.example.iconch1sentinel

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class FoehnLevel { OK, WARN, FOEHN }

data class HourSlot(
    val label: String,
    val windKmh: Double?,
    val gustKmh: Double?,
    val dirDeg: Double?,
    val rhPct: Double?,
    val tempC: Double?
)

data class IconCh1Snapshot(
    val observedTime: String?,
    val temperatureC: Double?,
    val humidityPct: Double?,
    val windSpeedKmh: Double?,
    val windDirectionDeg: Double?,
    val windGustsKmh: Double?,
    val capeJkg: Double?,
    val wind850Kmh: Double?,
    val dir850Deg: Double?,
    val wind700Kmh: Double?,
    val dir700Deg: Double?,
    val foehnLevel: FoehnLevel,
    val foehnReason: String,
    val windowSlots: List<HourSlot>,
    val rawSummary: String,
    val isError: Boolean = false
)

object IconCh1Client {

    fun fetchCurrent(latitude: Double, longitude: Double): IconCh1Snapshot {
        val urlString = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=%.4f&longitude=%.4f" +
                "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,wind_gusts_10m,cape" +
                "&hourly=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,wind_gusts_10m," +
                "wind_speed_850hPa,wind_direction_850hPa,wind_speed_700hPa,wind_direction_700hPa" +
                "&models=icon_seamless&wind_speed_unit=kmh&forecast_days=2&timezone=auto",
            latitude,
            longitude
        )

        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
        }

        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }

            if (code !in 200..299) {
                return errorSnapshot("HTTP $code")
            }

            val root = JSONObject(body)
            val current = root.optJSONObject("current")
            val hourly = root.optJSONObject("hourly")

            val obsTime = current?.optString("time")?.takeIf { it.isNotBlank() }
            val temp = current.optDoubleOrNull("temperature_2m")
            val rh = current.optDoubleOrNull("relative_humidity_2m")
            val wind = current.optDoubleOrNull("wind_speed_10m")
            val dir = current.optDoubleOrNull("wind_direction_10m")
            val gusts = current.optDoubleOrNull("wind_gusts_10m")
            val cape = current.optDoubleOrNull("cape")

            val times = hourly?.optJSONArray("time")
            val idx = findClosestHourIndex(times, obsTime)

            val hTemp = hourly?.optJSONArray("temperature_2m")
            val hRh = hourly?.optJSONArray("relative_humidity_2m")
            val hWind = hourly?.optJSONArray("wind_speed_10m")
            val hDir = hourly?.optJSONArray("wind_direction_10m")
            val hGust = hourly?.optJSONArray("wind_gusts_10m")
            val hW850 = hourly?.optJSONArray("wind_speed_850hPa")
            val hD850 = hourly?.optJSONArray("wind_direction_850hPa")
            val hW700 = hourly?.optJSONArray("wind_speed_700hPa")
            val hD700 = hourly?.optJSONArray("wind_direction_700hPa")

            val wind850 = hW850.optDoubleAt(idx) ?: wind
            val dir850 = hD850.optDoubleAt(idx) ?: dir
            val wind700 = hW700.optDoubleAt(idx)
            val dir700 = hD700.optDoubleAt(idx)

            val slots = mutableListOf<HourSlot>()
            if (times != null && idx >= 0) {
                val offsets = listOf(-1 to "-1h", 0 to "ORA", 1 to "+1h", 2 to "+2h")
                for ((delta, tag) in offsets) {
                    val i = idx + delta
                    if (i in 0 until times.length()) {
                        val hh = times.optString(i).substringAfter("T", "").take(5)
                        slots.add(
                            HourSlot(
                                label = if (hh.isNotEmpty()) "$tag($hh)" else tag,
                                windKmh = hWind.optDoubleAt(i),
                                gustKmh = hGust.optDoubleAt(i),
                                dirDeg = hDir.optDoubleAt(i),
                                rhPct = hRh.optDoubleAt(i),
                                tempC = hTemp.optDoubleAt(i)
                            )
                        )
                    }
                }
            }

            val (foehnLevel, foehnReason) = evaluateFoehn(
                gustKmh = gusts ?: hGust.optDoubleAt(idx),
                wind850Kmh = wind850,
                dir850Deg = dir850,
                dir10Deg = dir,
                rhPct = rh ?: hRh.optDoubleAt(idx)
            )

            val shortTime = obsTime?.substringAfter("T", "")?.take(5) ?: "--:--"
            val dirTxt = dir?.let { "${degToCompass(it)} ${it.roundToInt()}°" } ?: "--"
            val w850Txt = wind850?.let {
                "${it.roundToInt()}km/h ${dir850?.let { d -> degToCompass(d) } ?: ""}"
            } ?: "n/d"
            val w700Txt = wind700?.let {
                "${it.roundToInt()}km/h ${dir700?.let { d -> degToCompass(d) } ?: ""}"
            } ?: "n/d"

            val line1 = "[$foehnLevel $shortTime] 10m ${wind?.roundToInt() ?: "--"} (g ${gusts?.roundToInt() ?: "--"}) $dirTxt | RH ${rh?.roundToInt() ?: "--"}% | ${temp?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}°C | CAPE ${cape?.roundToInt() ?: "--"}"
            val line2 = "850hPa: $w850Txt  |  700hPa: $w700Txt"
            val line3 = if (slots.isNotEmpty()) {
                slots.joinToString("  ") { s ->
                    "${s.label.substringBefore("(")}:${s.windKmh?.roundToInt() ?: "--"}/${s.gustKmh?.roundToInt() ?: "--"}"
                }
            } else {
                ""
            }

            val summary = listOfNotNull(line1, line2, line3.takeIf { it.isNotBlank() }).joinToString("\n")

            IconCh1Snapshot(
                observedTime = obsTime,
                temperatureC = temp,
                humidityPct = rh,
                windSpeedKmh = wind,
                windDirectionDeg = dir,
                windGustsKmh = gusts,
                capeJkg = cape,
                wind850Kmh = wind850,
                dir850Deg = dir850,
                wind700Kmh = wind700,
                dir700Deg = dir700,
                foehnLevel = foehnLevel,
                foehnReason = foehnReason,
                windowSlots = slots,
                rawSummary = summary,
                isError = false
            )
        } catch (e: Exception) {
            errorSnapshot("Errore rete: ${e.message ?: "sconosciuto"}")
        } finally {
            connection.disconnect()
        }
    }

    private fun evaluateFoehn(
        gustKmh: Double?,
        wind850Kmh: Double?,
        dir850Deg: Double?,
        dir10Deg: Double?,
        rhPct: Double?
    ): Pair<FoehnLevel, String> {
        val crestWind = wind850Kmh ?: 0.0
        val gust = gustKmh ?: 0.0
        val rh = rhPct ?: 100.0
        val dCrest = dir850Deg ?: dir10Deg
        val isFoehnSector = dCrest != null && (dCrest in 300.0..360.0 || dCrest in 0.0..95.0)

        return when {
            isFoehnSector && (crestWind >= 40.0 || gust >= 45.0) && rh <= 45.0 ->
                FoehnLevel.FOEHN to "Vento quota forte + secco"
            isFoehnSector && (crestWind >= 28.0 || gust >= 32.0) && rh <= 55.0 ->
                FoehnLevel.WARN to "Tendenza favonio"
            else ->
                FoehnLevel.OK to "Nessun segnale favonio"
        }
    }

    private fun findClosestHourIndex(times: JSONArray?, obsTime: String?): Int {
        if (times == null || times.length() == 0) return -1
        val target = obsTime?.take(13) ?: LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH"))
        for (i in 0 until times.length()) {
            if (times.optString(i).startsWith(target)) return i
        }
        return 0
    }

    private fun degToCompass(deg: Double): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        val idx = (((deg % 360.0) + 360.0) % 360.0 / 45.0).roundToInt() % 8
        return dirs[idx]
    }

    private fun JSONObject?.optDoubleOrNull(key: String): Double? {
        if (this == null || !has(key) || isNull(key)) return null
        val v = optDouble(key, Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun JSONArray?.optDoubleAt(index: Int): Double? {
        if (this == null || index !in 0 until length() || isNull(index)) return null
        val v = optDouble(index, Double.NaN)
        return if (v.isNaN()) null else v
    }

    private fun errorSnapshot(msg: String) = IconCh1Snapshot(
        observedTime = null,
        temperatureC = null,
        humidityPct = null,
        windSpeedKmh = null,
        windDirectionDeg = null,
        windGustsKmh = null,
        capeJkg = null,
        wind850Kmh = null,
        dir850Deg = null,
        wind700Kmh = null,
        dir700Deg = null,
        foehnLevel = FoehnLevel.OK,
        foehnReason = msg,
        windowSlots = emptyList(),
        rawSummary = "ICON-CH1 | $msg",
        isError = true
    )
}
