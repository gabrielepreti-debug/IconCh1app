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

data class LevelWind(
    val label: String,
    val approxMeters: Int,
    val speedKmh: Double?,
    val dirDeg: Double?
)

data class HourSlot(
    val tag: String,
    val timeLabel: String,
    val wind10mKmh: Double?,
    val gust10mKmh: Double?,
    val dir10mDeg: Double?,
    val rhPct: Double?,
    val tempC: Double?,
    val capeJkg: Double?,
    val levels: List<LevelWind>
)

data class IconCh1Snapshot(
    val observedTime: String?,
    val temperatureC: Double?,
    val humidityPct: Double?,
    val windSpeedKmh: Double?,
    val windDirectionDeg: Double?,
    val windGustsKmh: Double?,
    val capeJkg: Double?,
    val foehnLevel: FoehnLevel,
    val foehnReason: String,
    val slots: List<HourSlot>,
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
                "&hourly=temperature_2m,relative_humidity_2m,cape,wind_speed_10m,wind_direction_10m,wind_gusts_10m," +
                "wind_speed_925hPa,wind_direction_925hPa," +
                "wind_speed_850hPa,wind_direction_850hPa," +
                "wind_speed_700hPa,wind_direction_700hPa," +
                "wind_speed_600hPa,wind_direction_600hPa" +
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
            val hCape = hourly?.optJSONArray("cape")
            val hWind = hourly?.optJSONArray("wind_speed_10m")
            val hDir = hourly?.optJSONArray("wind_direction_10m")
            val hGust = hourly?.optJSONArray("wind_gusts_10m")

            val hW925 = hourly?.optJSONArray("wind_speed_925hPa")
            val hD925 = hourly?.optJSONArray("wind_direction_925hPa")
            val hW850 = hourly?.optJSONArray("wind_speed_850hPa")
            val hD850 = hourly?.optJSONArray("wind_direction_850hPa")
            val hW700 = hourly?.optJSONArray("wind_speed_700hPa")
            val hD700 = hourly?.optJSONArray("wind_direction_700hPa")
            val hW600 = hourly?.optJSONArray("wind_speed_600hPa")
            val hD600 = hourly?.optJSONArray("wind_direction_600hPa")

            val slots = mutableListOf<HourSlot>()
            if (times != null && idx >= 0) {
                val offsets = listOf(-1 to "-1h", 0 to "ORA", 1 to "+1h", 2 to "+2h")
                for ((delta, tag) in offsets) {
                    val i = idx + delta
                    if (i in 0 until times.length()) {
                        val hh = times.optString(i).substringAfter("T", "").take(5)
                        val w10 = if (delta == 0) (wind ?: hWind.optDoubleAt(i)) else hWind.optDoubleAt(i)
                        val d10 = if (delta == 0) (dir ?: hDir.optDoubleAt(i)) else hDir.optDoubleAt(i)
                        val g10 = if (delta == 0) (gusts ?: hGust.optDoubleAt(i)) else hGust.optDoubleAt(i)
                        val rSlot = if (delta == 0) (rh ?: hRh.optDoubleAt(i)) else hRh.optDoubleAt(i)
                        val tSlot = if (delta == 0) (temp ?: hTemp.optDoubleAt(i)) else hTemp.optDoubleAt(i)
                        val cSlot = if (delta == 0) (cape ?: hCape.optDoubleAt(i)) else hCape.optDoubleAt(i)

                        val levels = listOf(
                            LevelWind("10m", 10, w10, d10),
                            LevelWind("~800m", 800, hW925.optDoubleAt(i), hD925.optDoubleAt(i)),
                            LevelWind("~1500m", 1500, hW850.optDoubleAt(i), hD850.optDoubleAt(i)),
                            LevelWind("~3000m", 3000, hW700.optDoubleAt(i), hD700.optDoubleAt(i)),
                            LevelWind("~4200m", 4200, hW600.optDoubleAt(i), hD600.optDoubleAt(i))
                        )

                        slots.add(
                            HourSlot(
                                tag = tag,
                                timeLabel = hh,
                                wind10mKmh = w10,
                                gust10mKmh = g10,
                                dir10mDeg = d10,
                                rhPct = rSlot,
                                tempC = tSlot,
                                capeJkg = cSlot,
                                levels = levels
                            )
                        )
                    }
                }
            }

            val currentSlot = slots.firstOrNull { it.tag == "ORA" } ?: slots.firstOrNull()
            val crestLevel = currentSlot?.levels?.firstOrNull { it.approxMeters == 1500 && it.speedKmh != null }
                ?: currentSlot?.levels?.firstOrNull { it.approxMeters == 3000 && it.speedKmh != null }

            val (foehnLevel, foehnReason) = evaluateFoehn(
                gustKmh = gusts ?: currentSlot?.gust10mKmh,
                windCrestKmh = crestLevel?.speedKmh ?: wind,
                dirCrestDeg = crestLevel?.dirDeg ?: dir,
                rhPct = rh ?: currentSlot?.rhPct
            )

            val summary = currentSlot?.let { formatSlotText(foehnLevel, it, "") }
                ?: "ICON-CH1 | Nessun dato orario"

            IconCh1Snapshot(
                observedTime = obsTime,
                temperatureC = temp,
                humidityPct = rh,
                windSpeedKmh = wind,
                windDirectionDeg = dir,
                windGustsKmh = gusts,
                capeJkg = cape,
                foehnLevel = foehnLevel,
                foehnReason = foehnReason,
                slots = slots,
                rawSummary = summary,
                isError = false
            )
        } catch (e: Exception) {
            errorSnapshot("Errore rete: ${e.message ?: "sconosciuto"}")
        } finally {
            connection.disconnect()
        }
    }

    fun formatSlotText(level: FoehnLevel, slot: HourSlot, fetchStamp: String): String {
        val header = "[$level ${slot.tag} ${slot.timeLabel}] g ${slot.gust10mKmh?.roundToInt() ?: "--"} | RH ${slot.rhPct?.roundToInt() ?: "--"}% | ${slot.tempC?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}°C | CAPE ${slot.capeJkg?.roundToInt() ?: "--"}"
        val profile = slot.levels.joinToString(" | ") { lv ->
            val v = lv.speedKmh?.roundToInt()?.toString() ?: "n/d"
            val d = lv.dirDeg?.let { degToCompass16(it) } ?: ""
            "${lv.label}:$v $d".trim()
        }
        return if (fetchStamp.isNotBlank()) "$header\n$profile  (fetch $fetchStamp)" else "$header\n$profile"
    }

    private fun evaluateFoehn(
        gustKmh: Double?,
        windCrestKmh: Double?,
        dirCrestDeg: Double?,
        rhPct: Double?
    ): Pair<FoehnLevel, String> {
        val crestWind = windCrestKmh ?: 0.0
        val gust = gustKmh ?: 0.0
        val rh = rhPct ?: 100.0
        val isFoehnSector = dirCrestDeg != null && (dirCrestDeg in 300.0..360.0 || dirCrestDeg in 0.0..95.0)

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

    fun degToCompass16(deg: Double): String {
        val dirs = arrayOf(
            "N", "NNE", "NE", "ENE",
            "E", "ESE", "SE", "SSE",
            "S", "SSO", "SO", "OSO",
            "O", "ONO", "NO", "NNO"
        )
        val norm = ((deg % 360.0) + 360.0) % 360.0
        val idx = ((norm + 11.25) / 22.5).toInt() % 16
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
        foehnLevel = FoehnLevel.OK,
        foehnReason = msg,
        slots = emptyList(),
        rawSummary = "ICON-CH1 | $msg",
        isError = true
    )
}
