package com.example.iconch1sentinel

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.GZIPInputStream
import kotlin.math.*

object WindData {
    private const val BASE = "https://raw.githubusercontent.com/gabrielepreti-debug/IconCh1app/dati/"

    class Index(val times: List<String>, val alts: List<Int>, val lat0: Double, val lon0: Double,
                val step: Double, val ny: Int, val nx: Int)

    class Hour(val index: Index, private val json: JSONObject) {
        private val cache = HashMap<Int, Pair<JSONArray, JSONArray>>()
        /** velocita' km/h e direzione di provenienza; null fuori area o sotto il terreno */
        fun wind(alt: Int, lat: Double, lon: Double): Pair<Double, Double>? {
            val i = ((lat - index.lat0) / index.step).roundToInt()
            val j = ((lon - index.lon0) / index.step).roundToInt()
            if (i !in 0 until index.ny || j !in 0 until index.nx) return null
            val (u, v) = cache.getOrPut(alt) {
                val o = json.getJSONObject(alt.toString())
                o.getJSONArray("u") to o.getJSONArray("v")
            }
            val k = i * index.nx + j
            if (u.isNull(k) || v.isNull(k)) return null
            val x = u.getDouble(k)
            val y = v.getDouble(k)
            return hypot(x, y) to (Math.toDegrees(atan2(-x, -y)) + 360) % 360
        }
    }

    private fun text(name: String): String {
        val c = URL(BASE + name).openConnection()
        c.connectTimeout = 15000
        c.readTimeout = 30000
        val b = c.getInputStream().use { it.readBytes() }
        val gz = b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()
        return if (gz) GZIPInputStream(b.inputStream()).bufferedReader().readText() else String(b)
    }

    fun index(): Index {
        val o = JSONObject(text("index.json"))
        val t = o.getJSONArray("times")
        val a = o.getJSONArray("alt")
        return Index(List(t.length()) { t.getString(it) }, List(a.length()) { a.getInt(it) },
            o.getDouble("lat0"), o.getDouble("lon0"), o.getDouble("step"), o.getInt("ny"), o.getInt("nx"))
    }

    fun hour(idx: Index, stamp: String) = Hour(idx, JSONObject(text("$stamp.json.gz")))

    private fun utc() = SimpleDateFormat("yyyyMMddHH", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    fun nowStamp(idx: Index): Int = idx.times.indexOfFirst { it >= utc().format(Date()) }.coerceAtLeast(0)
    fun label(stamp: String): String = SimpleDateFormat("EEE HH:00", Locale.ITALY).format(utc().parse(stamp)!!)

    fun table(lat: Double, lon: Double): String = try {
        val idx = index()
        val s = idx.times[nowStamp(idx)]
        val h = hour(idx, s)
        "CH1 1km ${label(s)}\n" + idx.alts.reversed().joinToString("\n") { a ->
            val w = h.wind(a, lat, lon)
            if (w == null) "%4d m   --".format(a)
            else "%4d m %3.0f km/h %s".format(a, w.first, IconCh1Client.degToCompass16(w.second))
        }
    } catch (e: Exception) { "CH1: dati non disponibili" }
}
