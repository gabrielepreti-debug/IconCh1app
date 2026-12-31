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
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null

    private var fetchThread: HandlerThread? = null
    private var fetchHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val refreshIntervalMs = 5 * 60 * 1000L

    private val refreshRunnable = object : Runnable {
        override fun run() {
            fetchHandler?.post {
                val snapshot = IconCh1Client.fetchCurrent(45.05, 7.36)
                mainHandler.post {
                    overlayView?.text = snapshot.rawSummary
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
        mainHandler.post(refreshRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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

        val tv = TextView(this).apply {
            text = "ICON-CH1: caricamento..."
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC111827.toInt())
            setPadding(24, 14, 24, 14)
            textSize = 13f
        }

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
        super.onDestroy()
    }
}
