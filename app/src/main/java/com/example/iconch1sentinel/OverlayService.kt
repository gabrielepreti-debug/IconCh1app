package com.example.iconch1sentinel

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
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
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var locationManager: LocationManager? = null
    private var fetchThread: HandlerThread? = null
    private var fetchHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentLat = 45.05
    private var currentLon = 7.36
    private var lastFetchLat: Double? = null
    private var lastFetchLon: Double? = null

    private var cachedSlots: List<HourSlot> = emptyList()
    private var carouselIndex = 0
    private var lastFetchStamp = ""
    private var lastSummary = "ICON-CH1: caricamento..."
    private var lastHourKey = ""
    @Volatile private var windTable = "CH1: carico..."
    private var lastLevel = FoehnLevel.OK

    private val tickIntervalMs = 60 * 1000L
    private val carouselIntervalMs = 6000L
    private val moveThresholdMeters = 2000f
    private val gpsMinTimeMs = 2 * 60 * 1000L
    private val gpsMinDistanceM = 500f

    private val hourKeyFormat = SimpleDateFormat("yyyy-MM-dd HH", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            currentLat = location.latitude
            currentLon = location.longitude

            val prevLat = lastFetchLat
            val prevLon = lastFetchLon
            if (prevLat == null || prevLon == null) {
                triggerFetch(force = true)
                return
            }

            val results = FloatArray(1)
            Location.distanceBetween(prevLat, prevLon, currentLat, currentLon, results)
            if (results[0] >= moveThresholdMeters) {
                triggerFetch(force = true)
            }
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val nowHourKey = hourKeyFormat.format(Date())
            if (nowHourKey != lastHourKey) {
                triggerFetch(force = true)
            }
            mainHandler.postDelayed(this, tickIntervalMs)
        }
    }

    private val carouselRunnable = object : Runnable {
        override fun run() {
            if (cachedSlots.isNotEmpty()) {
                val slot = cachedSlots[carouselIndex % cachedSlots.size]
                lastSummary = IconCh1Client.formatSlotText(lastLevel, slot, lastFetchStamp)
                overlayView?.apply {
                    text = "$windTable\n$lastSummary"
                    setBackgroundColor(levelColor(lastLevel))
                }
                carouselIndex = (carouselIndex + 1) % cachedSlots.size
            }
            mainHandler.postDelayed(this, carouselIntervalMs)
        }
    }

    private fun triggerFetch(force: Boolean) {
        val lat = currentLat
        val lon = currentLon
        fetchHandler?.post {
            val snapshot = IconCh1Client.fetchCurrent(lat, lon)
            val stamp = timeFormat.format(Date())
            if (!snapshot.isError && snapshot.slots.isNotEmpty()) {
                lastFetchLat = lat
                lastFetchLon = lon
                lastHourKey = hourKeyFormat.format(Date())
                lastLevel = snapshot.foehnLevel
                lastFetchStamp = stamp
                cachedSlots = snapshot.slots
                carouselIndex = snapshot.slots.indexOfFirst { it.tag == "ORA" }.coerceAtLeast(0)
                val activeSlot = cachedSlots[carouselIndex]
                lastSummary = IconCh1Client.formatSlotText(lastLevel, activeSlot, lastFetchStamp)
                carouselIndex = (carouselIndex + 1) % cachedSlots.size
            } else if (force || lastHourKey.isEmpty()) {
                lastSummary = "$lastSummary  |  ${snapshot.foehnReason} @$stamp"
            }
            windTable = WindData.table(lat, lon)
            val textToShow = "$windTable\n$lastSummary"
            val bgColor = levelColor(lastLevel)
            mainHandler.post {
                overlayView?.apply {
                    text = textToShow
                    setBackgroundColor(bgColor)
                }
            }
        }
    }

    private fun levelColor(level: FoehnLevel): Int = when (level) {
        FoehnLevel.OK -> 0xD9111827.toInt()
        FoehnLevel.WARN -> 0xE678350F.toInt()
        FoehnLevel.FOEHN -> 0xE67F1D1D.toInt()
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        startForegroundNotification()
        showOverlay()

        fetchThread = HandlerThread("IconCh1FetchThread").apply { start() }
        fetchHandler = Handler(fetchThread!!.looper)

        startLocationUpdates()
        mainHandler.postDelayed(carouselRunnable, carouselIntervalMs)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prevLat = currentLat
        val prevLon = currentLon
        intent?.let {
            currentLat = it.getDoubleExtra(EXTRA_LAT, currentLat)
            currentLon = it.getDoubleExtra(EXTRA_LON, currentLon)
        }
        val coordsChanged = currentLat != prevLat || currentLon != prevLon
        if (coordsChanged || lastHourKey.isEmpty()) {
            triggerFetch(force = true)
        }
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, tickIntervalMs)
        return START_STICKY
    }

    private fun applySuppression(suppressed: Boolean) {
        overlayView?.visibility = if (suppressed) View.GONE else View.VISIBLE
    }

    private fun startLocationUpdates() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = lm

        val providers = buildList {
            if (hasFine && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }

        val lastKnown = providers.mapNotNull { provider ->
            try {
                lm.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            }
        }.maxByOrNull { it.time }

        if (lastKnown != null) {
            currentLat = lastKnown.latitude
            currentLon = lastKnown.longitude
            if (lastHourKey.isEmpty()) {
                triggerFetch(force = true)
            }
        }

        for (provider in providers) {
            try {
                lm.requestLocationUpdates(
                    provider,
                    gpsMinTimeMs,
                    gpsMinDistanceM,
                    locationListener,
                    Looper.getMainLooper()
                )
            } catch (_: SecurityException) {
                // Ignora se il sistema blocca l'accesso in background
            }
        }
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
            .setContentText("Overlay meteo + GPS attivo")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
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
            setBackgroundColor(levelColor(lastLevel))
            setPadding(20, 12, 20, 12)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setHorizontallyScrolling(false)
            visibility = if (suppressedFlag) View.GONE else View.VISIBLE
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
                            if (abs(dx) > 8 || abs(dy) > 8) {
                                moved = true
                            }
                            params.x = (initialX + dx).coerceAtLeast(0)
                            params.y = (initialY + dy).coerceAtLeast(0)
                            wm.updateViewLayout(v, params)
                            return true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!moved) {
                                val mapIntent = Intent(this@OverlayService, WindMapActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    putExtra(EXTRA_LAT, currentLat)
                                    putExtra(EXTRA_LON, currentLon)
                                }
                                startActivity(mapIntent)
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
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.removeCallbacks(carouselRunnable)
        try {
            locationManager?.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
        fetchThread?.quitSafely()
        overlayView?.let { view ->
            windowManager?.removeViewImmediate(view)
        }
        overlayView = null
        overlayParams = null
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LON = "extra_lon"

        private var suppressedFlag = false
        private var activeInstance: WeakReference<OverlayService>? = null

        fun setSuppressed(suppressed: Boolean) {
            suppressedFlag = suppressed
            activeInstance?.get()?.let { svc ->
                svc.mainHandler.post { svc.applySuppression(suppressed) }
            }
        }
    }
}
