package com.example.iconch1sentinel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class WindMapActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lat = intent.getDoubleExtra(OverlayService.EXTRA_LAT, 45.05)
        val lon = intent.getDoubleExtra(OverlayService.EXTRA_LON, 7.36)

        val fieldView = WindFieldView(this, lat, lon) { finish() }
        setContentView(fieldView)

        thread(name = "WindGridFetch") {
            val grid = IconCh1Client.fetchWindGrid(lat, lon)
            runOnUiThread { fieldView.setGrid(grid) }
        }
    }
}

private class WindFieldView(
    context: Context,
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
    private val stepPx = 95f

    private val paintBitmap = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paintGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        strokeWidth = 1.5f
    }
    private val paintArrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF00F172A.toInt()
        strokeWidth = 4f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintHudBg = Paint().apply { color = 0xC80F172A.toInt() }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        typeface = Typeface.MONOSPACE
    }
    private val paintSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        textSize = 26f
        typeface = Typeface.MONOSPACE
    }

    private var heatmapBitmap: Bitmap? = null
    private var dirtyHeatmap = true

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
        heatmapBitmap = if (w > 0 && h > 0) Bitmap.createBitmap(w / 4, h / 4, Bitmap.Config.ARGB_8888) else null
        dirtyHeatmap = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xFF0B1120.toInt())

        if (grid.isEmpty()) {
            canvas.drawText("Caricamento griglia ICON-CH1...", 40f, height / 2f, paintText)
            return
        }

        val samples = grid.mapNotNull { pt ->
            val slot = pt.slots.getOrNull(hourIndex) ?: pt.slots.lastOrNull() ?: return@mapNotNull null
            val lv = slot.levels.getOrNull(levelIndex) ?: slot.levels.lastOrNull() ?: return@mapNotNull null
            Triple(pt, slot, lv)
        }
        if (samples.isEmpty()) return

        if (dirtyHeatmap) {
            renderHeatmap(samples)
            dirtyHeatmap = false
        }
        heatmapBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, null, Rect(0, 0, width, height), paintBitmap)
        }

        val minLat = samples.minOf { it.first.lat }
        val maxLat = samples.maxOf { it.first.lat }
        val minLon = samples.minOf { it.first.lon }
        val maxLon = samples.maxOf { it.first.lon }
        val padX = width * 0.12f
        val padY = height * 0.18f

        fun toScreen(lat: Double, lon: Double): Pair<Float, Float> {
            val rx = if (maxLon == minLon) 0.5 else (lon - minLon) / (maxLon - minLon)
            val ry = if (maxLat == minLat) 0.5 else (lat - minLat) / (maxLat - minLat)
            val sx = padX + (rx * (width - 2f * padX)).toFloat()
            val sy = (height - padY) - (ry * (height - 2f * padY)).toFloat()
            return sx to sy
        }

        for ((pt, _, lv) in samples) {
            val (cx, cy) = toScreen(pt.lat, pt.lon)
            canvas.drawCircle(cx, cy, 4f, paintGrid)
            val dir = lv.dirDeg ?: continue
            val speed = lv.speedKmh ?: 0.0
            val len = (24.0 + speed * 1.1).coerceAtMost(95.0).toFloat()
            val rad = ((dir + 180.0) % 360.0) * PI / 180.0
            val ex = cx + (sin(rad) * len).toFloat()
            val ey = cy - (cos(rad) * len).toFloat()

            canvas.drawLine(cx, cy, ex, ey, paintArrow)
            val headLen = 16f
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

        val (hx, hy) = toScreen(centerLat, centerLon)
        canvas.drawCircle(hx, hy, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
        })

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
        canvas.drawRect(0f, 0f, width.toFloat(), 140f, paintHudBg)
        canvas.drawText(info, 28f, 64f, paintText)
        canvas.drawText("<-/-> Ora   ^/v Quota   [X] Chiudi", 28f, 114f, paintSmall)

        canvas.drawRect(width - 130f, 20f, width - 20f, 110f, Paint().apply { color = 0xFF991B1B.toInt() })
        canvas.drawText("X", width - 88f, 78f, paintText)

        val barTop = height - 70f
        val steps = 40
        val sw = width / steps.toFloat()
        for (i in 0 until steps) {
            val kmh = (i / (steps - 1).toFloat()) * 80.0
            canvas.drawRect(i * sw, barTop, (i + 1) * sw, height.toFloat(), Paint().apply {
                color = IconCh1Client.windColorArgb(kmh)
            })
        }
        canvas.drawText("0", 16f, barTop - 10f, paintSmall)
        canvas.drawText("25", width * 0.30f, barTop - 10f, paintSmall)
        canvas.drawText("45", width * 0.56f, barTop - 10f, paintSmall)
        canvas.drawText("80+ km/h", width - 165f, barTop - 10f, paintSmall)
    }

    private fun renderHeatmap(samples: List<Triple<GridPointWind, HourSlot, LevelWind>>) {
        val bmp = heatmapBitmap ?: return
        val bw = bmp.width
        val bh = bmp.height
        val pixels = IntArray(bw * bh)

        val minLat = samples.minOf { it.first.lat }
        val maxLat = samples.maxOf { it.first.lat }
        val minLon = samples.minOf { it.first.lon }
        val maxLon = samples.maxOf { it.first.lon }

        val pts = samples.map { (pt, _, lv) ->
            val rx = if (maxLon == minLon) 0.5 else (pt.lon - minLon) / (maxLon - minLon)
            val ry = if (maxLat == minLat) 0.5 else (pt.lat - minLat) / (maxLat - minLat)
            Triple(rx, ry, lv.speedKmh ?: 0.0)
        }

        for (y in 0 until bh) {
            val ny = 1.0 - (y.toDouble() / (bh - 1).coerceAtLeast(1))
            for (x in 0 until bw) {
                val nx = x.toDouble() / (bw - 1).coerceAtLeast(1)
                var num = 0.0
                var den = 0.0
                for ((px, py, speed) in pts) {
                    val d2 = (nx - px) * (nx - px) + (ny - py) * (ny - py) + 0.0025
                    val w = 1.0 / (d2 * d2)
                    num += speed * w
                    den += w
                }
                val c = IconCh1Client.windColorArgb(num / den)
                pixels[y * bw + x] = (0xB8 shl 24) or (c and 0x00FFFFFF)
            }
        }
        bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y
                lastStepX = event.x; lastStepY = event.y
                gestureAxis = null
                movedTotal = 0f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastStepX
                val dy = event.y - lastStepY
                movedTotal += abs(dx) + abs(dy)
                if (gestureAxis == null && (abs(event.x - downX) > 35f || abs(event.y - downY) > 35f)) {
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
                if (movedTotal < 25f && event.x >= width - 140f && event.y <= 125f) {
                    onClose()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
