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

        val cartoDark = XYTileSource(
            "CartoDark",
            0,
            18,
            256,
            ".png",
            arrayOf(
                "https://a.basemaps.cartocdn.com/dark_all/",
                "https://b.basemaps.cartocdn.com/dark_all/",
                "https://c.basemaps.cartocdn.com/dark_all/"
            )
        )

        val map = MapView(this).apply {
            setTileSource(cartoDark)
            setMultiTouchControls(true)
            controller.setZoom(9.5)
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
            val grid = IconCh1Client.fetchWindGrid(lat, lon)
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
