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
import kotlin.math.hypot
import kotlin.math.roundToInt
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

        val topoTiles = XYTileSource(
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
            setTileSource(topoTiles)
            setMultiTouchControls(false)
            isClickable = false
            controller.setZoom(11.0)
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

        // ~50 km di span con 5x5 nodi (se vuoi più densità, alza stepDeg in IconCh1Client a 7x7)
        thread(name = "WindGridFetch") {
            val grid = IconCh1Client.fetchWindGrid(lat, lon, stepDeg = 0.10)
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
    private val stepPx = 90f

    private val paintScrim = Paint().apply { color = Color.argb(0x24, 0x0B, 0x11, 0x20) }
    private val paintBitmap = Paint(Paint.FILTER_BITMAP_FLAG)

    private val paintArrowOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xE8, 0x0F, 0x17, 0x2A)
        strokeWidth = 8.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintArrowColor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4.8f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintNodeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val paintNodeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xF0, 0x0F, 0x17, 0x2A)
        strokeWidth = 2.2f
        style = Paint.Style.STROKE
    }
    private val paintLabelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xC8, 0x0F, 0x17, 0x2A)
        style = Paint.Style.FILL
    }
    private val paintLabelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 19f
        typeface = Typeface.MONOSPACE
    }

    private val paintHudBg = Paint().apply { color = Color.argb(0xE2, 0x0F, 0x17, 0x2A) }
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
            Bitmap.createBitmap((w / 2).coerceAtLeast(1), (h / 2).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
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
            QuadSample(pt.lat, pt.lon, scratchPoint.x.toFloat(), scratchPoint.y.toFloat(), slot, lv)
        }

        // Distanza media tra nodi vicini per decidere se mostrare i numeri
        val minSpacingPx = if (screenCoords.size >= 2) {
            val first = screenCoords.first()
            screenCoords.drop(1)
                .minOf { hypot((it.px - first.px).toDouble(), (it.py - first.py).toDouble()) }
        } else {
            999.0
        }
        val showLabels = minSpacingPx >= 64.0

        if (dirtyHeatmap) {
            renderLocalHalos(screenCoords, minSpacingPx)
            dirtyHeatmap = false
        }
        heatmapBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, null, Rect(0, 0, width, height), paintBitmap)
        }

        for (s in screenCoords) {
            val speed = s.level.speedKmh ?: 0.0
            val windCol = IconCh1Client.windColorArgb(speed)
            paintArrowColor.color = windCol
            paintNodeFill.color = windCol

            val dir = s.level.dirDeg
            if (dir != null) {
                val len = (14.0 + speed * 0.65).coerceIn(14.0, 56.0).toFloat()
                val rad = ((dir + 180.0) % 360.0) * PI / 180.0
                val ex = s.px + (sin(rad) * len).toFloat()
                val ey = s.py - (cos(rad) * len).toFloat()

                val headLen = 12f
                val leftRad = rad + PI * 0.82
                val rightRad = rad - PI * 0.82
                val p = Path().apply {
                    moveTo(s.px, s.py)
                    lineTo(ex, ey)
                    moveTo(ex, ey)
                    lineTo(ex + (sin(leftRad) * headLen).toFloat(), ey - (cos(leftRad) * headLen).toFloat())
                    moveTo(ex, ey)
                    lineTo(ex + (sin(rightRad) * headLen).toFloat(), ey - (cos(rightRad) * headLen).toFloat())
                }
                canvas.drawPath(p, paintArrowOutline)
                canvas.drawPath(p, paintArrowColor)
            }

            canvas.drawCircle(s.px, s.py, 7f, paintNodeFill)
            canvas.drawCircle(s.px, s.py, 7f, paintNodeStroke)

            if (showLabels) {
                val kmhTxt = "${speed.roundToInt()}"
                val tw = paintLabelText.measureText(kmhTxt)
                canvas.drawRoundRect(
                    s.px - tw / 2f - 5f,
                    s.py + 10f,
                    s.px + tw / 2f + 5f,
                    s.py + 34f,
                    5f,
                    5f,
                    paintLabelBg
                )
                canvas.drawText(kmhTxt, s.px - tw / 2f, s.py + 29f, paintLabelText)
            }
        }

        proj.toPixels(GeoPoint(centerLat, centerLon), scratchPoint)
        canvas.drawCircle(
            scratchPoint.x.toFloat(),
            scratchPoint.y.toFloat(),
            16f,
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
        canvas.drawText("<-/-> Ora   ^/v Quota (Zoom bloccato)", 24f, 108f, paintSmall)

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

    private fun renderLocalHalos(coords: List<QuadSample>, spacingPx: Double) {
        val bmp = heatmapBitmap ?: return
        val bw = bmp.width
        val bh = bmp.height
        val pixels = IntArray(bw * bh)
        val scaleX = width.toDouble() / bw.coerceAtLeast(1)
        val scaleY = height.toDouble() / bh.coerceAtLeast(1)
        val radius = (spacingPx * 0.65).coerceIn(32.0, 95.0)
        val r2Max = radius * radius

        val pts = coords.map {
            Triple(it.px / scaleX, it.py / scaleY, it.level.speedKmh ?: 0.0)
        }

        for (y in 0 until bh) {
            val ny = y.toDouble()
            for (x in 0 until bw) {
                val nx = x.toDouble()
                var bestColor = 0
                var bestAlpha = 0
                for ((px, py, speed) in pts) {
                    val dx = nx - px
                    val dy = ny - py
                    val d2 = dx * dx + dy * dy
                    if (d2 >= r2Max) continue
                    val falloff = 1.0 - (d2 / r2Max)
                    val alpha = (falloff * falloff * 0x6A).toInt().coerceIn(0, 0x6A)
                    if (alpha > bestAlpha) {
                        bestAlpha = alpha
                        bestColor = IconCh1Client.windColorArgb(speed)
                    }
                }
                if (bestAlpha > 0) {
                    pixels[y * bw + x] = (bestAlpha shl 24) or (bestColor and 0x00FFFFFF)
                }
            }
        }
        bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastStepX = event.x
                lastStepY = event.y
                gestureAxis = null
                movedTotal = 0f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastStepX
                val dy = event.y - lastStepY
                movedTotal += abs(dx) + abs(dy)
                if (gestureAxis == null && (abs(event.x - downX) > 28f || abs(event.y - downY) > 28f)) {
                    gestureAxis = if (abs(event.x - downX) >= abs(event.y - downY)) 'X' else 'Y'
                }
                val maxHours = (grid.firstOrNull()?.slots?.size ?: 1).coerceAtLeast(1)
                if (gestureAxis == 'X' && abs(dx) >= stepPx) {
                    hourIndex = (hourIndex + if (dx < 0) 1 else -1).coerceIn(0, maxHours - 1)
                    lastStepX = event.x
                    dirtyHeatmap = true
                    invalidate()
                } else if (gestureAxis == 'Y' && abs(dy) >= stepPx) {
                    levelIndex = (levelIndex + if (dy < 0) 1 else -1).coerceIn(0, levelNames.lastIndex)
                    lastStepY = event.y
                    dirtyHeatmap = true
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (movedTotal < 25f && event.x >= width - 136f && event.y <= 118f) {
                    onClose()
                }
                return true
            }
        }
        return false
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
