package com.example.iconch1sentinel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class WindMapActivity : AppCompatActivity() {

    private var mapView: MapView? = null
    private var fieldView: WindFieldView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val ctx = applicationContext
        Configuration.getInstance().apply {
            load(ctx, PreferenceManager.getDefaultSharedPreferences(ctx))
            userAgentValue = "ICON-CH1-Sentinel/1.0 (Android; contact: local)"
            osmdroidBasePath = File(cacheDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
        }

        val lat = intent.getDoubleExtra(OverlayService.EXTRA_LAT, 45.05)
        val lon = intent.getDoubleExtra(OverlayService.EXTRA_LON, 7.36)

        val root = FrameLayout(this)

        // Sostituisci con un provider tile che non richieda API key (o tile locali in cache)
        val fallbackTiles = XYTileSource(
            "OpenTopoMap",
            0,
            17,
            256,
            ".png",
            arrayOf(
                "https://a.tile.opentopomap.org/",
                "https://b.tile.opentopomap.org/",
                "https://c.tile.opentopomap.org/"
            )
        )

        val map = MapView(this).apply {
            setTileSource(fallbackTiles)
            setMultiTouchControls(true)
            controller.setZoom(7.8)
            controller.setCenter(GeoPoint(lat, lon))
        }
        mapView = map

        val overlay = WindFieldView(this, map, lat, lon) { finish() }
        fieldView = overlay

        root.addView(
            map,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.FILL
            )
        )

        setContentView(root)

        thread(name = "WindGridFetch") {
            val grid = IconCh1Client.fetchWindGrid(lat, lon, stepDeg = 0.28)
            runOnUiThread { overlay.setGrid(grid) }
        }
    }

    override fun onResume() {
        super.onResume()
        OverlayService.setSuppressed(true)
        mapView?.onResume()
    }

    override fun onPause() {
        mapView?.onPause()
        OverlayService.setSuppressed(false)
        super.onPause()
    }

    override fun onDestroy() {
        OverlayService.setSuppressed(false)
        mapView?.onDetach()
        mapView = null
        fieldView = null
        super.onDestroy()
    }
}

internal class WindFieldView(
    context: Context,
    private val mapView: MapView,
    private val centerLat: Double,
    private val centerLon: Double,
    private val onClose: () -> Unit
) : View(context) {

    private var grid: List<GridPointWind> = emptyList()
    private var hourIndex = 1 // 0:-1h, 1:ORA, 2:+1h, 3:+2h
    private var levelIndex = 2 // 0:10m, 1:925, 2:850, 3:700, 4:600
    private val levelNames = listOf("10m", "925hPa", "850hPa", "700hPa", "600hPa")

    private var downX = 0f
    private var downY = 0f
    private var lastStepX = 0f
    private var lastStepY = 0f
    private var gestureAxis: Char? = null
    private var movedTotal = 0f
    private var isTwoFinger = false
    private val stepPx = 110f

    private val paintScrim = Paint().apply { color = Color.argb(0x38, 0x0B, 0x11, 0x20) }
    private val paintBitmap = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paintGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xAA, 0xFF, 0xFF, 0xFF)
        strokeWidth = 2f
    }
    private val paintArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xFA, 0xF8, 0xFA, 0xFC)
        strokeWidth = 4.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintHudBg = Paint().apply { color = Color.argb(0xD8, 0x0F, 0x17, 0x2A) }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 32f
        typeface = Typeface.MONOSPACE
    }
    private val paintSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xFF, 0xE2, 0xE8, 0xF0)
        textSize = 24f
        typeface = Typeface.MONOSPACE
    }

    private var heatmapBitmap: Bitmap? = null
    private var dirtyHeatmap = true
    private val scratchPoint = Point()

    fun setGrid(newGrid: List<GridPointWind>) {
        grid = newGrid
        if (grid.isNotEmpty()) {
            hourIndex = grid.first().slots.indexOfFirst { it.tag == "ORA" }.coerceAtLeast(0)
        }
        dirtyHeatmap = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        heatmapBitmap?.recycle()
        heatmapBitmap = if (w > 0 && h > 0) {
            Bitmap.createBitmap((w / 6).coerceAtLeast(1), (h / 6).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        } else {
            null
        }
        dirtyHeatmap = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintScrim)

        if (grid.isEmpty()) {
            canvas.drawRect(0f, height / 2f - 60f, width.toFloat(), height / 2f + 40f, paintHudBg)
            canvas.drawText("Caricamento griglia ICON-CH1...", 40f, height / 2f, paintText)
            return
        }

        val samples = grid.mapNotNull { pt ->
            val slot = pt.slots.getOrNull(hourIndex) ?: pt.slots.lastOrNull() ?: return@mapNotNull null
            val lv = slot.levels.getOrNull(levelIndex) ?: slot.levels.lastOrNull() ?: return@mapNotNull null
            Triple(pt, slot, lv)
        }
        if (samples.isEmpty()) return

        val proj = mapView.projection
        val screenCoords = samples.map { (pt, slot, lv) ->
            proj.toPixels(GeoPoint(pt.lat, pt.lon), scratchPoint)
            val px = scratchPoint.x.toFloat()
            val py = scratchPoint.y.toFloat()
            QuadSample(pt.lat, pt.lon, px, py, slot, lv)
        }

        if (dirtyHeatmap) {
            renderHeatmapProjected(screenCoords)
            dirtyHeatmap = false
        }
        heatmapBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, null, Rect(0, 0, width, height), paintBitmap)
        }

        for (s in screenCoords) {
            canvas.drawCircle(s.px, s.py, 4.5f, paintGrid)
            val dir = s.level.dirDeg ?: continue
            val speed = s.level.speedKmh ?: 0.0
            val len = (22.0 + speed * 1.0).coerceAtMost(90.0).toFloat()
            val rad = ((dir + 180.0) % 360.0) * PI / 180.0
            val ex = s.px + (sin(rad) * len).toFloat()
            val ey = s.py - (cos(rad) * len).toFloat()

            canvas.drawLine(s.px, s.py, ex, ey, paintArrow)
            val headLen = 15f
            val leftRad = rad + PI * 0.82
            val rightRad = rad - PI * 0.82
            val p = Path().apply {
                moveTo(ex, ey)
                lineTo(ex + (sin(leftRad) * headLen).toFloat(), ey - (cos(leftRad) * headLen).toFloat())
                moveTo(ex, ey)
                lineTo(ex + (sin(rightRad) * headLen).toFloat(), ey - (cos(rightRad) * headLen).toFloat())
            }
            canvas.drawPath(p, paintArrow)
        }

        proj.toPixels(GeoPoint(centerLat, centerLon), scratchPoint)
        canvas.drawCircle(
            scratchPoint.x.toFloat(),
            scratchPoint.y.toFloat(),
            15f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 5f
            }
        )

        val sampleSlot = samples.first().second
        val centerLv = samples.minByOrNull {
            abs(it.first.lat - centerLat) + abs(it.first.lon - centerLon)
        }?.third
        val lvlLabel = levelNames.getOrElse(levelIndex) { "LVL" }
        val info = String.format(
            Locale.US,
            "%s %s | %s | %.0f km/h %s",
            sampleSlot.tag,
            sampleSlot.timeLabel,
            lvlLabel,
            centerLv?.speedKmh ?: 0.0,
            centerLv?.dirDeg?.let { IconCh1Client.degToCompass16(it) } ?: "--"
        )
        canvas.drawRect(0f, 0f, width.toFloat(), 138f, paintHudBg)
        canvas.drawText(info, 24f, 60f, paintText)
        canvas.drawText("1 dito: Mappa | 2 dita <-/-> Ora ^/v Quota", 24f, 108f, paintSmall)

        canvas.drawRect(width - 126f, 18f, width - 18f, 108f, Paint().apply { color = Color.argb(0xFF, 0x99, 0x1B, 0x1B) })
        canvas.drawText("X", width - 84f, 74f, paintText)

        val barTop = height - 66f
        val steps = 40
        val sw = width / steps.toFloat()
        for (i in 0 until steps) {
            val kmh = (i / (steps - 1).toFloat()) * 80.0
            canvas.drawRect(i * sw, barTop, (i + 1) * sw, height.toFloat(), Paint().apply {
                color = IconCh1Client.windColorArgb(kmh)
            })
        }
        canvas.drawText("0", 16f, barTop - 8f, paintSmall)
        canvas.drawText("25", width * 0.30f, barTop - 8f, paintSmall)
        canvas.drawText("45", width * 0.56f, barTop - 8f, paintSmall)
        canvas.drawText("80+ km/h", width - 160f, barTop - 8f, paintSmall)
    }

    private fun renderHeatmapProjected(coords: List<QuadSample>) {
        val bmp = heatmapBitmap ?: return
        val bw = bmp.width
        val bh = bmp.height
        val pixels = IntArray(bw * bh)
        val scaleX = width.toDouble() / bw.coerceAtLeast(1)
        val scaleY = height.toDouble() / bh.coerceAtLeast(1)

        val pts = coords.map {
            Triple(it.px / scaleX, it.py / scaleY, it.level.speedKmh ?: 0.0)
        }

        for (y in 0 until bh) {
            val ny = y.toDouble()
            for (x in 0 until bw) {
                val nx = x.toDouble()
                var num = 0.0
                var den = 0.0
                for ((px, py, speed) in pts) {
                    val d2 = (nx - px) * (nx - px) + (ny - py) * (ny - py) + 64.0
                    val w = 1.0 / (d2 * d2)
                    num += speed * w
                    den += w
                }
                val c = IconCh1Client.windColorArgb(num / den)
                pixels[y * bw + x] = (0x88 shl 24) or (c and 0x00FFFFFF)
            }
        }
        bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && movedTotal < 25f && event.x >= width - 136f && event.y <= 118f) {
            onClose()
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y
                lastStepX = event.x; lastStepY = event.y
                gestureAxis = null
                movedTotal = 0f
                isTwoFinger = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    isTwoFinger = true
                    lastStepX = event.getX(0)
                    lastStepY = event.getY(0)
                    gestureAxis = null
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isTwoFinger && event.pointerCount >= 2) {
                    val x = event.getX(0)
                    val y = event.getY(0)
                    val dx = x - lastStepX
                    val dy = y - lastStepY
                    if (gestureAxis == null && (abs(dx) > 25f || abs(dy) > 25f)) {
                        gestureAxis = if (abs(dx) >= abs(dy)) 'X' else 'Y'
                    }
                    val maxHours = (grid.firstOrNull()?.slots?.size ?: 1).coerceAtLeast(1)
                    if (gestureAxis == 'X' && abs(dx) >= stepPx) {
                        hourIndex = (hourIndex + if (dx < 0) 1 else -1).coerceIn(0, maxHours - 1)
                        lastStepX = x
                        dirtyHeatmap = true
                        invalidate()
                        return true
                    } else if (gestureAxis == 'Y' && abs(dy) >= stepPx) {
                        levelIndex = (levelIndex + if (dy < 0) 1 else -1).coerceIn(0, levelNames.lastIndex)
                        lastStepY = y
                        dirtyHeatmap = true
                        invalidate()
                        return true
                    }
                    return true
                }
                val dx = event.x - lastStepX
                val dy = event.y - lastStepY
                movedTotal += abs(dx) + abs(dy)
                lastStepX = event.x
                lastStepY = event.y
                dirtyHeatmap = true
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                if (event.pointerCount <= 1) isTwoFinger = false
                dirtyHeatmap = true
                invalidate()
            }
        }
        return mapView.dispatchTouchEvent(event)
    }

    private data class QuadSample(
        val lat: Double,
        val lon: Double,
        val px: Float,
        val py: Float,
        val slot: HourSlot,
        val level: LevelWind
    )
}
