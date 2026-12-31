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

enum class StabilityClass(val tag: String) {
    INV("INV"),
    STB("STB"),
    COND("COND"),
    INST("INST")
}

data class LayerStability(
    val label: String,
    val lapseCPerKm: Double,
    val stability: StabilityClass
)

data class LevelWind(
    val label: String,
    val approxMeters: Int,
    val speedKmh: Double?,
    val gustKmh: Double? = null,
    val dirDeg: Double?,
    val tempC: Double? = null,
    val layerAfter: LayerStability? = null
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
    val cinJkg: Double?,
    val isFogOrSaturated: Boolean,
    val lapseRateCPerKm: Double?,
    val layerStabilities: List<LayerStability>,
    val cloudBaseAglM: Int?,
    val cloudBaseAslM: Int?,
    val levels: List<LevelWind>
)

data class GridPointWind(
    val lat: Double,
    val lon: Double,
    val slots: List<HourSlot>
)

data class IconCh1Snapshot(
    val observedTime: String?,
    val temperatureC: Double?,
    val humidityPct: Double?,
    val windSpeedKmh: Double?,
    val windDirectionDeg: Double?,
    val windGustsKmh: Double?,
    val capeJkg: Double?,
    val cinJkg: Double?,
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
                "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_direction_10m,wind_gusts_10m,cape,convective_inhibition" +
                "&hourly=temperature_2m,dew_point_2m,relative_humidity_2m,cape,convective_inhibition," +
                "wind_speed_10m,wind_direction_10m,wind_gusts_10m," +
                "temperature_925hPa,wind_speed_925hPa,wind_direction_925hPa,geopotential_height_925hPa," +
                "temperature_850hPa,wind_speed_850hPa,wind_direction_850hPa,geopotential_height_850hPa," +
                "temperature_700hPa,wind_speed_700hPa,wind_direction_700hPa,geopotential_height_700hPa," +
                "temperature_600hPa,wind_speed_600hPa,wind_direction_600hPa,geopotential_height_600hPa" +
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
            val elevationM = root.optDoubleOrNull("elevation")?.roundToInt()
            val current = root.optJSONObject("current")
            val hourly = root.optJSONObject("hourly")

            val obsTime = current?.optString("time")?.takeIf { it.isNotBlank() }
            val temp = current.optDoubleOrNull("temperature_2m")
            val rh = current.optDoubleOrNull("relative_humidity_2m")
            val wind = current.optDoubleOrNull("wind_speed_10m")
            val dir = current.optDoubleOrNull("wind_direction_10m")
            val gusts = current.optDoubleOrNull("wind_gusts_10m")
            val cape = current.optDoubleOrNull("cape")
            val cin = current.optDoubleOrNull("convective_inhibition")

            val times = hourly?.optJSONArray("time")
            val idx = findClosestHourIndex(times, obsTime)

            val hTemp = hourly?.optJSONArray("temperature_2m")
            val hDew = hourly?.optJSONArray("dew_point_2m")
            val hRh = hourly?.optJSONArray("relative_humidity_2m")
            val hCape = hourly?.optJSONArray("cape")
            val hCin = hourly?.optJSONArray("convective_inhibition")
            val hWind = hourly?.optJSONArray("wind_speed_10m")
            val hDir = hourly?.optJSONArray("wind_direction_10m")
            val hGust = hourly?.optJSONArray("wind_gusts_10m")

            val hT925 = hourly?.optJSONArray("temperature_925hPa")
            val hW925 = hourly?.optJSONArray("wind_speed_925hPa")
            val hD925 = hourly?.optJSONArray("wind_direction_925hPa")
            val hZ925 = hourly?.optJSONArray("geopotential_height_925hPa")

            val hT850 = hourly?.optJSONArray("temperature_850hPa")
            val hW850 = hourly?.optJSONArray("wind_speed_850hPa")
            val hD850 = hourly?.optJSONArray("wind_direction_850hPa")
            val hZ850 = hourly?.optJSONArray("geopotential_height_850hPa")

            val hT700 = hourly?.optJSONArray("temperature_700hPa")
            val hW700 = hourly?.optJSONArray("wind_speed_700hPa")
            val hD700 = hourly?.optJSONArray("wind_direction_700hPa")
            val hZ700 = hourly?.optJSONArray("geopotential_height_700hPa")

            val hT600 = hourly?.optJSONArray("temperature_600hPa")
            val hW600 = hourly?.optJSONArray("wind_speed_600hPa")
            val hD600 = hourly?.optJSONArray("wind_direction_600hPa")
            val hZ600 = hourly?.optJSONArray("geopotential_height_600hPa")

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
                        val cinSlot = if (delta == 0) (cin ?: hCin.optDoubleAt(i)) else hCin.optDoubleAt(i)
                        val dewSlot = hDew.optDoubleAt(i)

                        val z925 = hZ925.optDoubleAt(i)?.roundToInt() ?: 800
                        val z850 = hZ850.optDoubleAt(i)?.roundToInt() ?: 1500
                        val z700 = hZ700.optDoubleAt(i)?.roundToInt() ?: 3000
                        val z600 = hZ600.optDoubleAt(i)?.roundToInt() ?: 4200

                        val t925 = hT925.optDoubleAt(i)
                        val t850 = hT850.optDoubleAt(i)
                        val t700 = hT700.optDoubleAt(i)
                        val t600 = hT600.optDoubleAt(i)

                        val zSfc = ((elevationM ?: 0) + 2).toDouble()
                        val layerS925 = makeLayer("->925", tSlot, zSfc, t925, z925.toDouble())
                        val layer925to850 = makeLayer("->850", t925, z925.toDouble(), t850, z850.toDouble())
                        val layer850to700 = makeLayer("->700", t850, z850.toDouble(), t700, z700.toDouble())
                        val layer700to600 = makeLayer("->600", t700, z700.toDouble(), t600, z600.toDouble())

                        val layers = listOfNotNull(layerS925, layer925to850, layer850to700, layer700to600)

                        val levels = listOf(
                            LevelWind("10m", elevationM?.plus(10) ?: 10, w10, g10, d10, tSlot, layerS925),
                            LevelWind("${z925}m", z925, hW925.optDoubleAt(i), null, hD925.optDoubleAt(i), t925, layer925to850),
                            LevelWind("${z850}m", z850, hW850.optDoubleAt(i), null, hD850.optDoubleAt(i), t850, layer850to700),
                            LevelWind("${z700}m", z700, hW700.optDoubleAt(i), null, hD700.optDoubleAt(i), t700, layer700to600),
                            LevelWind("${z600}m", z600, hW600.optDoubleAt(i), null, hD600.optDoubleAt(i), t600, null)
                        )

                        val lapse = computeLapseRateCPerKm(
                            tLow = t850 ?: t925 ?: tSlot,
                            zLowM = if (t850 != null) z850.toDouble() else if (t925 != null) z925.toDouble() else zSfc,
                            tHigh = t700 ?: t600,
                            zHighM = if (t700 != null) z700.toDouble() else z600.toDouble()
                        )

                        val spread = if (tSlot != null && dewSlot != null) (tSlot - dewSlot) else null
                        val isFog = (rSlot != null && rSlot >= 97.0) || (spread != null && spread <= 0.5)
                        val lclAgl = spread?.let { (125.0 * it).coerceAtLeast(0.0).roundToInt() }
                        val lclAsl = if (lclAgl != null && elevationM != null) elevationM + lclAgl else null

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
                                cinJkg = cinSlot,
                                isFogOrSaturated = isFog,
                                lapseRateCPerKm = lapse,
                                layerStabilities = layers,
                                cloudBaseAglM = lclAgl,
                                cloudBaseAslM = lclAsl,
                                levels = levels
                            )
                        )
                    }
                }
            }

            val currentSlot = slots.firstOrNull { it.tag == "ORA" } ?: slots.firstOrNull()
            val crestLevel = currentSlot?.levels?.firstOrNull { it.approxMeters in 1200..1800 && it.speedKmh != null }
                ?: currentSlot?.levels?.firstOrNull { it.approxMeters in 2600..3400 && it.speedKmh != null }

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
                cinJkg = cin,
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

    fun fetchWindGrid(centerLat: Double, centerLon: Double, stepDeg: Double = 0.14): List<GridPointWind> {
        val offsets = listOf(-2, -1, 0, 1, 2)
        val coords = mutableListOf<Pair<Double, Double>>()
        for (dy in offsets) {
            for (dx in offsets) {
                coords.add((centerLat + dy * stepDeg) to (centerLon + dx * stepDeg))
            }
        }
        val lats = coords.joinToString(",") { String.format(Locale.US, "%.3f", it.first) }
        val lons = coords.joinToString(",") { String.format(Locale.US, "%.3f", it.second) }

        val urlString = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$lats&longitude=$lons" +
            "&hourly=temperature_2m,dew_point_2m,relative_humidity_2m,cape,convective_inhibition," +
            "wind_speed_10m,wind_direction_10m,wind_gusts_10m," +
            "temperature_925hPa,wind_speed_925hPa,wind_direction_925hPa,geopotential_height_925hPa," +
            "temperature_850hPa,wind_speed_850hPa,wind_direction_850hPa,geopotential_height_850hPa," +
            "temperature_700hPa,wind_speed_700hPa,wind_direction_700hPa,geopotential_height_700hPa," +
            "temperature_600hPa,wind_speed_600hPa,wind_direction_600hPa,geopotential_height_600hPa" +
            "&models=icon_seamless&wind_speed_unit=kmh&forecast_days=2&timezone=auto"

        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 12_000
        }

        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            if (code !in 200..299) return emptyList()

            val array = if (body.trimStart().startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
            val nowHour = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH"))
            val out = mutableListOf<GridPointWind>()

            for (p in 0 until array.length()) {
                val root = array.optJSONObject(p) ?: continue
                val lat = root.optDouble("latitude", centerLat)
                val lon = root.optDouble("longitude", centerLon)
                val elev = root.optDoubleOrNull("elevation")?.roundToInt()
                val hourly = root.optJSONObject("hourly") ?: continue
                val times = hourly.optJSONArray("time") ?: continue
                val idx = findClosestHourIndex(times, nowHour).coerceAtLeast(0)

                val hTemp = hourly.optJSONArray("temperature_2m")
                val hDew = hourly.optJSONArray("dew_point_2m")
                val hRh = hourly.optJSONArray("relative_humidity_2m")
                val hCape = hourly.optJSONArray("cape")
                val hCin = hourly.optJSONArray("convective_inhibition")
                val hWind = hourly.optJSONArray("wind_speed_10m")
                val hDir = hourly.optJSONArray("wind_direction_10m")
                val hGust = hourly.optJSONArray("wind_gusts_10m")
                val hT925 = hourly.optJSONArray("temperature_925hPa")
                val hW925 = hourly.optJSONArray("wind_speed_925hPa")
                val hD925 = hourly.optJSONArray("wind_direction_925hPa")
                val hZ925 = hourly.optJSONArray("geopotential_height_925hPa")
                val hT850 = hourly.optJSONArray("temperature_850hPa")
                val hW850 = hourly.optJSONArray("wind_speed_850hPa")
                val hD850 = hourly.optJSONArray("wind_direction_850hPa")
                val hZ850 = hourly.optJSONArray("geopotential_height_850hPa")
                val hT700 = hourly.optJSONArray("temperature_700hPa")
                val hW700 = hourly.optJSONArray("wind_speed_700hPa")
                val hD700 = hourly.optJSONArray("wind_direction_700hPa")
                val hZ700 = hourly.optJSONArray("geopotential_height_700hPa")
                val hT600 = hourly.optJSONArray("temperature_600hPa")
                val hW600 = hourly.optJSONArray("wind_speed_600hPa")
                val hD600 = hourly.optJSONArray("wind_direction_600hPa")
                val hZ600 = hourly.optJSONArray("geopotential_height_600hPa")

                val slots = mutableListOf<HourSlot>()
                for ((delta, tag) in listOf(-1 to "-1h", 0 to "ORA", 1 to "+1h", 2 to "+2h")) {
                    val i = idx + delta
                    if (i !in 0 until times.length()) continue
                    val hh = times.optString(i).substringAfter("T", "").take(5)
                    val tSlot = hTemp.optDoubleAt(i)
                    val dewSlot = hDew.optDoubleAt(i)
                    val rhSlot = hRh.optDoubleAt(i)
                    val z925 = hZ925.optDoubleAt(i)?.roundToInt() ?: 800
                    val z850 = hZ850.optDoubleAt(i)?.roundToInt() ?: 1500
                    val z700 = hZ700.optDoubleAt(i)?.roundToInt() ?: 3000
                    val z600 = hZ600.optDoubleAt(i)?.roundToInt() ?: 4200
                    val levels = listOf(
                        LevelWind("10m", elev?.plus(10) ?: 10, hWind.optDoubleAt(i), hGust.optDoubleAt(i), hDir.optDoubleAt(i), tSlot),
                        LevelWind("${z925}m", z925, hW925.optDoubleAt(i), null, hD925.optDoubleAt(i), hT925.optDoubleAt(i)),
                        LevelWind("${z850}m", z850, hW850.optDoubleAt(i), null, hD850.optDoubleAt(i), hT850.optDoubleAt(i)),
                        LevelWind("${z700}m", z700, hW700.optDoubleAt(i), null, hD700.optDoubleAt(i), hT700.optDoubleAt(i)),
                        LevelWind("${z600}m", z600, hW600.optDoubleAt(i), null, hD600.optDoubleAt(i), hT600.optDoubleAt(i))
                    )
                    slots.add(
                        HourSlot(
                            tag = tag, timeLabel = hh,
                            wind10mKmh = hWind.optDoubleAt(i), gust10mKmh = hGust.optDoubleAt(i), dir10mDeg = hDir.optDoubleAt(i),
                            rhPct = rhSlot, tempC = tSlot, capeJkg = hCape.optDoubleAt(i), cinJkg = hCin.optDoubleAt(i),
                            isFogOrSaturated = (rhSlot != null && rhSlot >= 97.0),
                            lapseRateCPerKm = null, layerStabilities = emptyList(),
                            cloudBaseAglM = null, cloudBaseAslM = null, levels = levels
                        )
                    )
                }
                if (slots.isNotEmpty()) out.add(GridPointWind(lat, lon, slots))
            }
            out
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    fun windColorArgb(speedKmh: Double?): Int {
        val v = (speedKmh ?: 0.0).coerceAtLeast(0.0)
        return when {
            v < 12.0 -> lerpColor(0xFF86EFAC.toInt(), 0xFF22C55E.toInt(), (v / 12.0).toFloat())
            v < 25.0 -> lerpColor(0xFF22C55E.toInt(), 0xFFFACC15.toInt(), ((v - 12.0) / 13.0).toFloat())
            v < 45.0 -> lerpColor(0xFFFACC15.toInt(), 0xFFEF4444.toInt(), ((v - 25.0) / 20.0).toFloat())
            else -> lerpColor(0xFFEF4444.toInt(), 0xFFA855F7.toInt(), ((v - 45.0) / 30.0).coerceIn(0.0, 1.0).toFloat())
        }
    }

    private fun lerpColor(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (((c1 ushr 24) and 0xFF) + ((((c2 ushr 24) and 0xFF) - ((c1 ushr 24) and 0xFF)) * f)).toInt()
        val r = (((c1 ushr 16) and 0xFF) + ((((c2 ushr 16) and 0xFF) - ((c1 ushr 16) and 0xFF)) * f)).toInt()
        val g = (((c1 ushr 8) and 0xFF) + ((((c2 ushr 8) and 0xFF) - ((c1 ushr 8) and 0xFF)) * f)).toInt()
        val b = ((c1 and 0xFF) + (((c2 and 0xFF) - (c1 and 0xFF)) * f)).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun makeLayer(
        label: String,
        tLow: Double?,
        zLowM: Double,
        tHigh: Double?,
        zHighM: Double
    ): LayerStability? {
        val lapse = computeLapseRateCPerKm(tLow, zLowM, tHigh, zHighM) ?: return null
        return LayerStability(label, lapse, classifyLapse(lapse))
    }

    private fun classifyLapse(lapseCPerKm: Double): StabilityClass = when {
        lapseCPerKm < 0.0 -> StabilityClass.INV
        lapseCPerKm < 3.5 -> StabilityClass.STB
        lapseCPerKm < 9.5 -> StabilityClass.COND
        else -> StabilityClass.INST
    }

    private fun computeLapseRateCPerKm(
        tLow: Double?,
        zLowM: Double,
        tHigh: Double?,
        zHighM: Double
    ): Double? {
        if (tLow == null || tHigh == null) return null
        val dzKm = (zHighM - zLowM) / 1000.0
        if (dzKm <= 0.1) return null
        return -((tHigh - tLow) / dzKm)
    }

    fun formatSlotText(level: FoehnLevel, slot: HourSlot, fetchStamp: String): String {
        val lapseTxt = slot.lapseRateCPerKm?.let { String.format(Locale.US, "%.1f", it) } ?: "n/d"
        val capeTxt = slot.capeJkg?.roundToInt()?.toString() ?: "n/d"
        val cinTxt = slot.cinJkg?.roundToInt()?.toString() ?: "n/d"
        val baseTxt = when {
            slot.isFogOrSaturated -> "NEBBIA"
            slot.cloudBaseAslM != null && slot.cloudBaseAglM != null ->
                "Cu ${slot.cloudBaseAslM}m (+${slot.cloudBaseAglM}m)"
            slot.cloudBaseAglM != null -> "Cu +${slot.cloudBaseAglM}m"
            else -> "Cu n/d"
        }
        val stampPart = if (fetchStamp.isNotBlank()) "  @$fetchStamp" else ""
        val header = "[$level ${slot.tag} ${slot.timeLabel}] RH ${slot.rhPct?.roundToInt() ?: "--"}% T2 ${slot.tempC?.let { String.format(Locale.US, "%.1f", it) } ?: "--"}° $baseTxt CAPE $capeTxt CIN $cinTxt Γ$lapseTxt$stampPart"

        val levelLines = slot.levels.map { lv ->
            val v = lv.speedKmh?.roundToInt()?.toString() ?: "n/d"
            val speedPart = if (lv.gustKmh != null) "$v/${lv.gustKmh.roundToInt()}" else v
            val d = lv.dirDeg?.let { degToCompass16(it) } ?: "--"
            val t = lv.tempC?.let { "${it.roundToInt()}°" } ?: "--"
            val stab = lv.layerAfter?.let { layer ->
                "  ${layer.label}:${layer.stability.tag}(${String.format(Locale.US, "%.1f", layer.lapseCPerKm)})"
            } ?: ""
            "${lv.label.padEnd(5)} $speedPart km/h  ${d.padEnd(3)}  ${t.padStart(3)}$stab"
        }

        return (listOf(header) + levelLines).joinToString("\n")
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
        cinJkg = null,
        foehnLevel = FoehnLevel.OK,
        foehnReason = msg,
        slots = emptyList(),
        rawSummary = "ICON-CH1 | $msg",
        isError = true
    )
}
