package com.example.iconch1sentinel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var latInput: EditText
    private lateinit var lonInput: EditText

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            fillCoordinatesFromGps()
        } else {
            Toast.makeText(this, "Permesso posizione negato", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("icon_ch1_prefs", MODE_PRIVATE)
        val defaultLat = prefs.getString("lat", "45.05") ?: "45.05"
        val defaultLon = prefs.getString("lon", "7.36") ?: "7.36"

        latInput = EditText(this).apply {
            hint = "Latitudine (es. 45.05)"
            setText(defaultLat)
        }
        lonInput = EditText(this).apply {
            hint = "Longitudine (es. 7.36)"
            setText(defaultLon)
        }

        val gpsButton = Button(this).apply {
            text = "Usa posizione GPS"
            setOnClickListener { requestOrReadGps() }
        }

        val startButton = Button(this).apply {
            text = "Avvia overlay ICON-CH1"
            setOnClickListener {
                val lat = latInput.text.toString().trim().replace(',', '.').toDoubleOrNull()
                val lon = lonInput.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    Toast.makeText(this@MainActivity, "Coordinate non valide", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit()
                    .putString("lat", lat.toString())
                    .putString("lon", lon.toString())
                    .apply()

                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                } else {
                    val serviceIntent = Intent(this@MainActivity, OverlayService::class.java).apply {
                        putExtra(OverlayService.EXTRA_LAT, lat)
                        putExtra(OverlayService.EXTRA_LON, lon)
                    }
                    ContextCompat.startForegroundService(this@MainActivity, serviceIntent)
                }
            }
        }

        val stopButton = Button(this).apply {
            text = "Ferma overlay"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
            addView(latInput)
            addView(lonInput)
            addView(gpsButton)
            addView(startButton)
            addView(stopButton)
        }
        setContentView(root)
    }

    private fun requestOrReadGps() {
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

        if (hasFine || hasCoarse) {
            fillCoordinatesFromGps()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    private fun fillCoordinatesFromGps() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val bestLocation = providers.mapNotNull { provider ->
            try {
                lm.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            }
        }.maxByOrNull { it.time }

        if (bestLocation != null) {
            latInput.setText(String.format(Locale.US, "%.4f", bestLocation.latitude))
            lonInput.setText(String.format(Locale.US, "%.4f", bestLocation.longitude))
            Toast.makeText(this, "Coordinate aggiornate da GPS", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Nessuna posizione recente in cache: apri Maps o inserisci a mano",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
