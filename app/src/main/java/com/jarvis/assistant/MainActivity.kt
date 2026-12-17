package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var swDynamicBar: Switch
    private val mainHandler = Handler(Looper.getMainLooper())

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
        VoicePrintManager.installCrashLogger(this)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        swDynamicBar = findViewById(R.id.swDynamicBar)
        val btnTestDynamicBar = findViewById<Button>(R.id.btnTestDynamicBar)
        val btnUnlockSetup = findViewById<Button>(R.id.btnUnlockSetup)
        val btnWaCallSetup = findViewById<Button>(R.id.btnWaCallSetup)
        val btnVoiceLock = findViewById<Button>(R.id.btnVoiceLock)
        val btnGrantPermissions = findViewById<Button>(R.id.btnGrantPermissions)
        val btnAccessibility = findViewById<Button>(R.id.btnAccessibility)
        val btnStartJarvis = findViewById<Button>(R.id.btnStartJarvis)
        val btnStopJarvis = findViewById<Button>(R.id.btnStopJarvis)

        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)

        swDynamicBar.isChecked = DynamicBarController.isEnabled(this)
        swDynamicBar.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && JarvisAccessibilityService.instance == null && !Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Aktifkan izin Overlay (tombol 1) atau Aksesibilitas (tombol 2) dulu!",
                    Toast.LENGTH_LONG
                ).show()
            }
            DynamicBarController.setEnabled(this, isChecked)
            if (isChecked) {
                DynamicBarController.preview(this)
            }
            updateStatusText()
        }

        btnTestDynamicBar.setOnClickListener {
            if (JarvisAccessibilityService.instance == null && !Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Aktifkan izin Overlay (tombol 1) atau Aksesibilitas (tombol 2) dulu!",
                    Toast.LENGTH_LONG
                ).show()
                openOverlaySettings()
                return@setOnClickListener
            }
            DynamicBarController.preview(this)
        }

        btnUnlockSetup.setOnClickListener {
            startActivity(Intent(this, UnlockSetupActivity::class.java))
        }

        btnWaCallSetup.setOnClickListener {
            startActivity(Intent(this, WaCallSetupActivity::class.java))
        }

        btnVoiceLock.setOnClickListener {
            startActivity(Intent(this, VoiceLockSetupActivity::class.java))
        }

        btnGrantPermissions.setOnClickListener {
            requestAllRequiredPermissions()
        }

        btnAccessibility.setOnClickListener {
            Toast.makeText(this, "Cari 'Jarvis Assistant' di Layanan Terinstal lalu aktifkan", Toast.LENGTH_LONG).show()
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

            VoicePrintManager.clearLastCrash(this)
            VoicePrintManager.setRestartPending(this, false)
            prefs.edit().putBoolean("jarvis_enabled", true).apply()

            startJarvisServiceSafe(showToast = true)
            updateStatusText()
        }

        btnStopJarvis.setOnClickListener {
            VoicePrintManager.setRestartPending(this, false)
            prefs.edit().putBoolean("jarvis_enabled", false).apply()
            DynamicBarController.hideImmediate()
            try {
                stopService(Intent(this, JarvisService::class.java))
            } catch (_: Exception) {
            }
            updateStatusText()
            Toast.makeText(this, "Jarvis dimatikan.", Toast.LENGTH_SHORT).show()
        }

        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        if (VoicePrintManager.isRestartPending(this) &&
            prefs.getBoolean("jarvis_enabled", false) &&
            hasMicPermission() &&
            Settings.canDrawOverlays(this)
        ) {
            VoicePrintManager.setRestartPending(this, false)
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed && prefs.getBoolean("jarvis_enabled", false)) {
                    startJarvisServiceSafe(showToast = false)
                    updateStatusText()
                }
            }, 400L)
        }
        updateStatusText()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startJarvisServiceSafe(showToast: Boolean) {
        try {
            val serviceIntent = Intent(this, JarvisService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            if (showToast) {
                Toast.makeText(this, "Jarvis aktif di background!", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            val msg = "Start gagal: ${e.javaClass.simpleName}: ${e.message}"
            VoicePrintManager.saveLastCrash(this, msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestAllRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS
        )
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
        val contactsOk = hasContactsPermission()
        val overlayOk = Settings.canDrawOverlays(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val accessOk = JarvisAccessibilityService.instance != null
        val enabled = prefs.getBoolean("jarvis_enabled", false)

        val vlEnabled = VoicePrintManager.isEnabled(this)
        val vlHasProfile = VoicePrintManager.loadOwnerProfile(this) != null
        val vlPipe = VoicePrintManager.getPipeStatus(this)
        val vlThreshold = VoicePrintManager.getThreshold(this)
        val vlStatusText = when {
            !vlHasProfile -> "Belum Rekam"
            !vlEnabled -> "Nonaktif"
            vlPipe == "active" -> "AKTIF ($vlThreshold%) - Pipe"
            vlPipe == "fallback_google" -> "TERBLOKIR (Google tolak Pipe)"
            vlPipe == "unsupported_sdk" -> "Butuh Android 13+"
            vlPipe == "mic_error" -> "Error Mic"
            else -> "AKTIF ($vlThreshold%) - Siap"
        }

        val auCfg = UnlockConfigManager.loadConfig(this)
        val auStatusText = if (auCfg.enabled) {
            "AKTIF (${auCfg.taps.size} ketuk, ${UnlockConfigManager.speedLabel(auCfg)})"
        } else {
            "Nonaktif"
        }

        val waCfg = WaCallConfigManager.loadConfig(this)
        val waCallStatusText = when {
            !waCfg.enabled -> "Nonaktif"
            waCfg.hasVoicePoint() && waCfg.hasVideoPoint() -> "AKTIF (TEL & VC)"
            waCfg.hasVoicePoint() -> "AKTIF (TEL saja)"
            waCfg.hasVideoPoint() -> "AKTIF (VC saja)"
            else -> "AKTIF (Titik belum diatur)"
        }

        val dbStatusText = if (DynamicBarController.isEnabled(this)) "AKTIF" else "Nonaktif"
        val auLast = UnlockConfigManager.getLastResult(this)
        val lastCheck = VoicePrintManager.getLastCheck(this)
        val lastCrash = VoicePrintManager.getLastCrash(this)

        val status = buildString {
            append(if (enabled) "Status Service: AKTIF DI BACKGROUND\n" else "Status Service: NONAKTIF\n")
            append("Mic: ${if (micOk) "OK" else "Belum"} | ")
            append("Kontak: ${if (contactsOk) "OK" else "Belum"} | ")
            append("Overlay: ${if (overlayOk) "OK" else "Belum"} | ")
            append("Baterai: ${if (batteryOk) "OK" else "Belum"}\n")
            append("Aksesibilitas: ${if (accessOk) "AKTIF" else "Belum"} | ")
            append("Voice Lock: $vlStatusText\n")
            append("Dynamic Bar: $dbStatusText | Auto Unlock: $auStatusText\n")
            append("Auto Click WA: $waCallStatusText")
            if (auLast.isNotEmpty()) {
                append("\nHasil unlock: $auLast")
            }
            if (lastCheck.isNotEmpty()) {
                append("\nCek suara: $lastCheck")
            }
            if (lastCrash.isNotEmpty()) {
                append("\nError terakhir: $lastCrash")
            }
        }
        tvStatus.text = status
    }
}
