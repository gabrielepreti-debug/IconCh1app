package com.example.iconch1sentinel

import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import kotlin.concurrent.thread

class WindMapActivity : AppCompatActivity() {
    private lateinit var map: MapView
    private lateinit var title: TextView
    private var index: WindData.Index? = null
    private var data: WindData.Hour? = null
    private var t = 0
    private var a = 1
    private var field: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = "ICON-CH1-Sentinel/2.0 (github.com/gabrielepreti-debug/IconCh1app)"
        map = MapView(this).apply {
            setTileSource(TileSourceFactory.OpenTopo)
            setMultiTouchControls(true)
            controller.setZoom(11.5)
            controller.setCenter(GeoPoint(
                intent.getDoubleExtra(OverlayService.EXTRA_LAT, 46.0),
                intent.getDoubleExtra(OverlayService.EXTRA_LON, 9.4)))
        }
        map.overlays.add(WindLayer(this))
        title = TextView(this).apply {
            textSize = 18f; setTextColor(Color.WHITE); setBackgroundColor(0xE60F172A.toInt())
            setPadding(24, 24, 24, 24); text = "Carico ICON-CH1..."
        }
        val bar = LinearLayout(this)
        fun button(label: String, action: () -> Unit) = bar.addView(Button(this).apply {
            text = label; setOnClickListener { action() }
        }, LinearLayout.LayoutParams(0, 160, 1f))
        button("◀ ora") { move(-1, 0) }
        button("ora ▶") { move(1, 0) }
        button("▼ quota") { move(0, -1) }
        button("▲ quota") { move(0, 1) }

        val root = FrameLayout(this)
        root.fitsSystemWindows = true
        root.addView(map)
        root.addView(title, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        thread {
            try {
                val i = WindData.index()
                runOnUiThread { index = i; t = WindData.nowStamp(i); load() }
            } catch (e: Exception) { runOnUiThread { title.text = "Errore dati: ${e.message}" } }
        }
    }

    private fun move(dt: Int, da: Int) {
        val i = index ?: return
        t = (t + dt).coerceIn(0, i.times.lastIndex)
        a = (a + da).coerceIn(0, i.alts.lastIndex)
        if (dt != 0) load() else render()
    }

    private fun load() {
        val i = index ?: return
        val wanted = t
        title.text = "Carico..."
        thread {
            try {
                val h = WindData.hour(i, i.times[wanted])
                runOnUiThread { if (wanted == t) { data = h; render() } }
            } catch (e: Exception) { runOnUiThread { title.text = "Errore: ${e.message}" } }
        }
    }

    /** un pixel per cella da 1 km */
    private fun render() {
        val i = index ?: return
        val h = data ?: return
        val px = IntArray(i.nx * i.ny)
        for (y in 0 until i.ny) for (x in 0 until i.nx) {
            val w = h.wind(i.alts[a], i.lat0 + y * i.step, i.lon0 + x * i.step) ?: continue
            px[(i.ny - 1 - y) * i.nx + x] = (IconCh1Client.windColorArgb(w.first) and 0x00FFFFFF) or (0x70 shl 24)
        }
        field = Bitmap.createBitmap(px, i.nx, i.ny, Bitmap.Config.ARGB_8888)
        title.text = "${WindData.label(i.times[t])}  •  ${i.alts[a]} m"
        map.invalidate()
    }

    private inner class WindLayer(c: Context) : Overlay() {
        private val d = c.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND; color = Color.BLACK
        }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * d; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 0f, Color.WHITE)
        }

        override fun draw(canvas: Canvas, pj: Projection) {
            val i = index ?: return
            val h = data ?: return
            val bmp = field ?: return
            val half = i.step / 2
            val nw = pj.toPixels(GeoPoint(i.lat0 + (i.ny - 1) * i.step + half, i.lon0 - half), null)
            val se = pj.toPixels(GeoPoint(i.lat0 - half, i.lon0 + (i.nx - 1) * i.step + half), null)
            canvas.drawBitmap(bmp, null, Rect(nw.x, nw.y, se.x, se.y), null)
            val gap = (56 * d).toInt()
            for (sx in gap / 2 until canvas.width step gap) for (sy in gap / 2 until canvas.height step gap) {
                val g = pj.fromPixels(sx, sy)
                val w = h.wind(i.alts[a], g.latitude, g.longitude) ?: continue
                canvas.save()
                canvas.rotate(w.second.toFloat() + 180f, sx.toFloat(), sy.toFloat())
                val l = 12f * d
                canvas.drawLine(sx.toFloat(), sy + l, sx.toFloat(), sy - l, line)
                canvas.drawLine(sx.toFloat(), sy - l, sx - l / 2, sy - l / 3, line)
                canvas.drawLine(sx.toFloat(), sy - l, sx + l / 2, sy - l / 3, line)
                canvas.restore()
                canvas.drawText("%.0f".format(w.first), sx.toFloat(), sy + 26f * d, txt)
            }
        }
    }

    override fun onResume() { super.onResume(); OverlayService.setSuppressed(true); map.onResume() }
    override fun onPause() { map.onPause(); OverlayService.setSuppressed(false); super.onPause() }
}
