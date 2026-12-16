package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var etLockPin: EditText

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
        if (micGranted) {
            checkSpecialPermissions()
        } else {
            Toast.makeText(this, "Izin Mikrofon wajib diaktifkan agar Jarvis bisa mendengar!", Toast.LENGTH_LONG).show()
        }
        updateStatusText()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etLockPin = findViewById(R.id.etLockPin)
        val btnSavePin = findViewById<Button>(R.id.btnSavePin)
        val btnGrantPermissions = findViewById<Button>(R.id.btnGrantPermissions)
        val btnAccessibility = findViewById<Button>(R.id.btnAccessibility)
        val btnStartJarvis = findViewById<Button>(R.id.btnStartJarvis)
        val btnStopJarvis = findViewById<Button>(R.id.btnStopJarvis)

        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        etLockPin.setText(prefs.getString("lock_pin", ""))

        btnSavePin.setOnClickListener {
            val pin = etLockPin.text.toString().trim()
            prefs.edit().putString("lock_pin", pin).apply()
            val msg = if (pin.isEmpty()) "PIN dihapus" else "PIN lockscreen disimpan!"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            updateStatusText()
        }

        btnGrantPermissions.setOnClickListener {
            requestAllRequiredPermissions()
        }

        btnAccessibility.setOnClickListener {
            Toast.makeText(this, "Cari 'Jarvis' di Layanan Terinstal lalu aktifkan", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnStartJarvis.setOnClickListener {
            if (!hasMicPermission()) {
                Toast.makeText(this, "Klik tombol 1 dulu untuk izinkan Mikrofon!", Toast.LENGTH_SHORT).show()
                requestAllRequiredPermissions()
                return@setOnClickListener
            }
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Aktifkan izin 'Tampil di atas aplikasi lain' untuk Jarvis!", Toast.LENGTH_LONG).show()
                openOverlaySettings()
                return@setOnClickListener
            }

            prefs.edit().putBoolean("jarvis_enabled", true).apply()

            val serviceIntent = Intent(this, JarvisService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            updateStatusText()
            Toast.makeText(this, "Jarvis aktif di background!", Toast.LENGTH_LONG).show()
        }

        btnStopJarvis.setOnClickListener {
            prefs.edit().putBoolean("jarvis_enabled", false).apply()
            stopService(Intent(this, JarvisService::class.java))
            updateStatusText()
            Toast.makeText(this, "Jarvis dimatikan.", Toast.LENGTH_SHORT).show()
        }

        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        updateStatusText()
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestAllRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun checkSpecialPermissions() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aktifkan izin 'Tampil di atas aplikasi lain'", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Pilih 'Izinkan' agar Jarvis tidak dimatikan sistem di background", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } else {
            Toast.makeText(this, "Izin dasar lengkap!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun updateStatusText() {
        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        val micOk = hasMicPermission()
        val overlayOk = Settings.canDrawOverlays(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val accessOk = JarvisAccessibilityService.instance != null
        val pinSet = !prefs.getString("lock_pin", "").isNullOrEmpty()
        val enabled = prefs.getBoolean("jarvis_enabled", false)

        val status = buildString {
            append(if (enabled) "Status Service: AKTIF DI BACKGROUND\n" else "Status Service: NONAKTIF\n")
            append("Mic: ${if (micOk) "OK" else "Belum"} | ")
            append("Overlay: ${if (overlayOk) "OK" else "Belum"} | ")
            append("Baterai: ${if (batteryOk) "OK" else "Belum"}\n")
            append("Aksesibilitas: ${if (accessOk) "AKTIF" else "Belum"} | ")
            append("PIN: ${if (pinSet) "Tersimpan" else "Kosong"}")
        }
        tvStatus.text = status
    }
}
