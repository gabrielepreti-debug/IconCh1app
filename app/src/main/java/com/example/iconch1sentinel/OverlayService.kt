package com.example.iconch1sentinel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var fetchThread: HandlerThread? = null
    private var fetchHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentLat = 45.05
    private var currentLon = 7.36
    private var lastSummary = "ICON-CH1: caricamento..."

    private val refreshIntervalMs = 5 * 60 * 1000L
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val refreshRunnable = object : Runnable {
        override fun run() {
            val lat = currentLat
            val lon = currentLon
            fetchHandler?.post {
                try {
                    val snapshot = IconCh1Client.fetchCurrent(lat, lon)
                    val stamp = timeFormat.format(Date())
                    lastSummary = "${snapshot.rawSummary} | $stamp"
                } catch (_: Exception) {
                    val stamp = timeFormat.format(Date())
                    lastSummary = "$lastSummary (err $stamp)"
                }
                val textToShow = lastSummary
                mainHandler.post {
                    overlayView?.text = textToShow
                }
            }
            mainHandler.postDelayed(this, refreshIntervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        showOverlay()

        fetchThread = HandlerThread("IconCh1FetchThread").apply { start() }
        fetchHandler = Handler(fetchThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            currentLat = it.getDoubleExtra(EXTRA_LAT, currentLat)
            currentLon = it.getDoubleExtra(EXTRA_LON, currentLon)
        }
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.post(refreshRunnable)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundNotification() {
        val channelId = "icon_ch1_sentinel_channel"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                channelId,
                "ICON-CH1 Sentinel",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("ICON-CH1 Sentinel")
            .setContentText("Overlay meteo attivo")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(1, notification)
        }
    }

    private fun showOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 120
        }
        overlayParams = params

        val tv = TextView(this).apply {
            text = lastSummary
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC111827.toInt())
            setPadding(24, 14, 24, 14)
            textSize = 13f
            setOnTouchListener(object : View.OnTouchListener {
                private var initialX = 0
                private var initialY = 0
                private var initialTouchX = 0f
                private var initialTouchY = 0f
                private var moved = false

                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            initialX = params.x
                            initialY = params.y
                            initialTouchX = event.rawX
                            initialTouchY = event.rawY
                            moved = false
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = (event.rawX - initialTouchX).toInt()
                            val dy = (event.rawY - initialTouchY).toInt()
                            if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) {
                                moved = true
                            }
                            params.x = (initialX + dx).coerceAtLeast(0)
                            params.y = (initialY + dy).coerceAtLeast(0)
                            wm.updateViewLayout(v, params)
                            return true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!moved) {
                                mainHandler.removeCallbacks(refreshRunnable)
                                mainHandler.post(refreshRunnable)
                                v.performClick()
                            }
                            return true
                        }
                    }
                    return false
                }
            })
        }

        wm.addView(tv, params)
        overlayView = tv
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshRunnable)
        fetchThread?.quitSafely()
        overlayView?.let { view ->
            windowManager?.removeViewImmediate(view)
        }
        overlayView = null
        overlayParams = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LON = "extra_lon"
    }
}
