package com.example.iconch1sentinel

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class IconCh1Snapshot(
    val temperatureC: Double?,
    val windSpeedKmh: Double?,
    val windGustsKmh: Double?,
    val capeJkg: Double?,
    val rawSummary: String
)

object IconCh1Client {

    fun fetchCurrent(latitude: Double, longitude: Double): IconCh1Snapshot {
        val urlString = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=%.4f&longitude=%.4f" +
                "&current=temperature_2m,wind_speed_10m,wind_gusts_10m,cape" +
                "&models=icon_seamless&wind_speed_unit=kmh",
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
                return IconCh1Snapshot(
                    temperatureC = null,
                    windSpeedKmh = null,
                    windGustsKmh = null,
                    capeJkg = null,
                    rawSummary = "HTTP $code"
                )
            }

            val root = JSONObject(body)
            val current = root.optJSONObject("current")

            val temp = current?.optDouble("temperature_2m", Double.NaN)?.takeIf { !it.isNaN() }
            val wind = current?.optDouble("wind_speed_10m", Double.NaN)?.takeIf { !it.isNaN() }
            val gusts = current?.optDouble("wind_gusts_10m", Double.NaN)?.takeIf { !it.isNaN() }
            val cape = current?.optDouble("cape", Double.NaN)?.takeIf { !it.isNaN() }

            val summary = buildString {
                append("ICON-CH1")
                wind?.let { append(" | V ${String.format(Locale.US, "%.0f", it)} km/h") }
                gusts?.let { append(" (raffiche ${String.format(Locale.US, "%.0f", it)})") }
                cape?.let { append(" | CAPE ${String.format(Locale.US, "%.0f", it)}") }
                temp?.let { append(" | ${String.format(Locale.US, "%.1f", it)}°C") }
            }

            IconCh1Snapshot(
                temperatureC = temp,
                windSpeedKmh = wind,
                windGustsKmh = gusts,
                capeJkg = cape,
                rawSummary = summary
            )
        } catch (e: Exception) {
            IconCh1Snapshot(
                temperatureC = null,
                windSpeedKmh = null,
                windGustsKmh = null,
                capeJkg = null,
                rawSummary = "Errore rete: ${e.message ?: "sconosciuto"}"
            )
        } finally {
            connection.disconnect()
        }
    }
}
