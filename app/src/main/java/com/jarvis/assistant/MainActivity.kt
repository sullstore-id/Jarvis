package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE) }

    private lateinit var heroBanner: JarvisHudUi.HeroBannerView
    private lateinit var dotsView: JarvisHudUi.DotsIndicatorView

    private lateinit var serviceCard: JarvisHudUi.HudCardRefs
    private lateinit var guardCard: JarvisHudUi.HudCardRefs
    private lateinit var voiceLockCard: JarvisHudUi.HudCardRefs
    private lateinit var autoUnlockCard: JarvisHudUi.HudCardRefs
    private lateinit var waCallCard: JarvisHudUi.HudCardRefs
    private lateinit var permissionCard: JarvisHudUi.HudCardRefs

    companion object {
        private const val REQ_RUNTIME_PERMS = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        @Suppress("DEPRECATION")
        window.statusBarColor = Color.rgb(2, 10, 20)
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.rgb(1, 5, 11)

        val root = JarvisHudUi.HudBackgroundView(this)

        val outerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // Safe padding supaya tidak nabrak status bar / gesture bar
        ViewCompat.setOnApplyWindowInsetsListener(outerCol) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // ==================== HEADER ATAS ====================
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                JarvisHudUi.dp(this@MainActivity, 14),
                JarvisHudUi.dp(this@MainActivity, 12),
                JarvisHudUi.dp(this@MainActivity, 12),
                JarvisHudUi.dp(this@MainActivity, 10)
            )
        }

        val backBtn = TextView(this).apply {
            text = "←"
            setTextColor(JarvisHudUi.COLOR_TEXT_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(
                JarvisHudUi.dp(this@MainActivity, 4),
                0,
                JarvisHudUi.dp(this@MainActivity, 12),
                0
            )
            setOnClickListener { finish() }
        }
        val dividerPipe = TextView(this).apply {
            text = "|"
            setTextColor(Color.argb(120, 120, 225, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, JarvisHudUi.dp(this@MainActivity, 10), 0)
        }
        val headerTitle = TextView(this).apply {
            text = "Jarvis Control"
            setTextColor(JarvisHudUi.COLOR_TEXT_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        val topBadge = JarvisHudUi.TopBadgeView(this, JarvisHudUi.BRAND_TITLE)

        header.addView(backBtn)
        header.addView(dividerPipe)
        header.addView(headerTitle)
        header.addView(topBadge)
        outerCol.addView(header)

        // ==================== AREA SCROLL ====================
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padH = JarvisHudUi.dp(this@MainActivity, 14)
            setPadding(
                padH,
                JarvisHudUi.dp(this@MainActivity, 4),
                padH,
                JarvisHudUi.dp(this@MainActivity, 10)
            )
        }

        // Hero Banner + mini Dynamic Bar + watermark "PROJECT BY SULTHAN"
        heroBanner = JarvisHudUi.HeroBannerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            onSlideChanged = { idx -> dotsView.setSelected(idx) }
            onMiniBarClicked = { previewDynamicBar() }
        }
        content.addView(heroBanner)

        dotsView = JarvisHudUi.DotsIndicatorView(this, 4).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                JarvisHudUi.dp(this@MainActivity, 20)
            ).apply {
                topMargin = JarvisHudUi.dp(this@MainActivity, 4)
                bottomMargin = JarvisHudUi.dp(this@MainActivity, 8)
            }
        }
        content.addView(dotsView)

        // Kartu 1 (Utama / Featured): Sistem Utama Jarvis & Dynamic Bar
        serviceCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.ARC,
            title = "Jarvis & Dynamic Bar",
            subtitle = "Menyalakan asisten suara, kontrol otomatis, & bar animasi.",
            isFeatured = true,
            withToggle = true
        )
        serviceCard.toggleView?.onUserToggle = { wantOn ->
            toggleJarvisService(wantOn)
        }
        serviceCard.root.setOnClickListener {
            val next = !(serviceCard.toggleView?.isChecked() ?: false)
            serviceCard.toggleView?.setChecked(next, animate = true)
            toggleJarvisService(next)
        }
        content.addView(serviceCard.root)

        // Kartu 2: Mode Waspada & Perisai Sandi
        guardCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.SHIELD,
            title = "Mode Waspada",
            subtitle = "Tap untuk atur area blur & kode rahasia",
            withToggle = true
        )
        guardCard.toggleView?.onUserToggle = { isOn ->
            GuardModeManager.setEnabled(this, isOn)
            if (isOn) {
                GuardShieldController.syncMonitoring(this)
                Toast.makeText(this, "Mode Waspada aktif!", Toast.LENGTH_SHORT).show()
            } else {
                GuardShieldController.syncMonitoring(this)
                GuardShieldController.hideShieldImmediate()
                Toast.makeText(this, "Mode Waspada dimatikan.", Toast.LENGTH_SHORT).show()
            }
            refreshAllStatus()
        }
        guardCard.root.setOnClickListener {
            openActivitySafe(GuardShieldSetupActivity::class.java)
        }
        content.addView(guardCard.root)

        // Kartu 3: Voice Lock Pemilik
        voiceLockCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.VOICE,
            title = "Voice Lock Pemilik",
            subtitle = "Atur profil & sensitivitas suara pemilik"
        )
        voiceLockCard.root.setOnClickListener {
            openActivitySafe(VoiceLockSetupActivity::class.java)
        }
        content.addView(voiceLockCard.root)

        // Kartu 4: Auto Unlock Layar
        autoUnlockCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.UNLOCK,
            title = "Auto Unlock Layar",
            subtitle = "Atur titik & kecepatan buka kunci suara"
        )
        autoUnlockCard.root.setOnClickListener {
            openActivitySafe(UnlockSetupActivity::class.java)
        }
        content.addView(autoUnlockCard.root)

        // Kartu 5: Auto Clicker Telepon & VC WhatsApp
        waCallCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.PHONE,
            title = "Telepon & VC WhatsApp",
            subtitle = "Atur titik otomatis panggilan WhatsApp"
        )
        waCallCard.root.setOnClickListener {
            openActivitySafe(WaCallSetupActivity::class.java)
        }
        content.addView(waCallCard.root)

        // Kartu 6: Izin Sistem & Diagnostik
        permissionCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.PERMISSIONS,
            title = "Izin & Akses Sistem",
            subtitle = "Cek mikrofon, kontak, overlay, & aksesibilitas",
            badgeLabel = "CEK ›"
        )
        permissionCard.root.setOnClickListener {
            showPermissionsDialog()
        }
        content.addView(permissionCard.root)

        scroll.addView(content)
        outerCol.addView(scroll)

        // ==================== FOOTER WATERMARK ====================
        val footer = JarvisHudUi.FooterWatermarkView(this, JarvisHudUi.CREATOR_WATERMARK)
        outerCol.addView(footer)

        root.addView(outerCol)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshAllStatus()
    }

    private fun refreshAllStatus() {
        val micOk = hasPermission(Manifest.permission.RECORD_AUDIO)
        val running = isJarvisServiceRunning() || (prefs.getBoolean("jarvis_enabled", false) && micOk)
        val guardOn = GuardModeManager.isEnabled(this)

        serviceCard.toggleView?.setChecked(running, animate = false)
        serviceCard.subtitleView.text = if (running) {
            "Aktif mendengarkan 'Jarvis bangun' / 'Halo Jarvis'."
        } else {
            "Nonaktif. Geser saklar untuk menghidupkan layanan Jarvis."
        }

        guardCard.toggleView?.setChecked(guardOn, animate = false)
        val shieldStatus = if (GuardModeManager.isShieldEnabled(this)) "Blur ON" else "Blur OFF"
        guardCard.subtitleView.text = if (guardOn) {
            "AKTIF ($shieldStatus) • Tap kartu untuk atur kotak"
        } else {
            "Nonaktif • Tap kartu untuk atur kode & perisai"
        }

        val voiceEnabled = VoicePrintManager.isEnabled(this)
        val hasProfile = VoicePrintManager.loadOwnerProfile(this) != null
        voiceLockCard.subtitleView.text = when {
            voiceEnabled && hasProfile -> "Aktif • Batas cocok ${VoicePrintManager.getThreshold(this)}%"
            hasProfile -> "Profil tersimpan • Saklar sedang mati"
            else -> "Belum ada profil suara pemilik"
        }

        val unlockCfg = UnlockConfigManager.loadConfig(this)
        autoUnlockCard.subtitleView.text = when {
            unlockCfg.enabled && UnlockConfigManager.hasValidSequence(unlockCfg) -> "Siap digunakan dengan perintah suara"
            unlockCfg.enabled -> "Aktif • Titik buka kunci belum lengkap"
            else -> "Belum diaktifkan • Tap untuk atur titik"
        }

        val permItems = buildPermissionItems()
        val grantedCount = permItems.count { it.granted }
        permissionCard.actionBadge?.text = "$grantedCount/${permItems.size} ›"
        permissionCard.subtitleView.text = if (grantedCount == permItems.size) {
            "Semua izin lengkap • Tap untuk tes Dynamic Bar"
        } else {
            "${permItems.size - grantedCount} izin perlu diaktifkan • Tap untuk lengkapi"
        }

        val a11yTxt = if (JarvisAccessibilityService.instance != null) "ON" else "OFF"
        val overlayTxt = if (canDrawOverlay()) "ON" else "OFF"
        val micTxt = if (micOk) "ON" else "OFF"

        val statusLine = when {
            running && guardOn -> "ONLINE • MODE WASPADA AKTIF"
            running -> "ONLINE • STANDBY"
            else -> "SYSTEM OFFLINE"
        }

        val slides = listOf(
            JarvisHudUi.HeroSlideData(
                title = JarvisHudUi.BRAND_TITLE,
                subtitle = JarvisHudUi.CREATOR_WATERMARK,
                statusLine = statusLine
            ),
            JarvisHudUi.HeroSlideData(
                title = "STATUS SISTEM",
                subtitle = "Aksesibilitas: $a11yTxt • Overlay: $overlayTxt • Mic: $micTxt",
                statusLine = "$grantedCount/${permItems.size} IZIN TERPENUHI"
            ),
            JarvisHudUi.HeroSlideData(
                title = "MODE WASPADA",
                subtitle = GuardModeManager.getAuthMode(this).label,
                statusLine = if (guardOn) "PERISAI SIAP • $shieldStatus" else "NONAKTIF"
            ),
            JarvisHudUi.HeroSlideData(
                title = "PERINTAH CEPAT",
                subtitle = "\"Kirim WA...\" • \"Buka kunci\" • \"Matikan HP\"",
                statusLine = JarvisHudUi.CREATOR_WATERMARK
            )
        )
        heroBanner.updateState(running, guardOn, slides)
    }

    private fun toggleJarvisService(wantOn: Boolean) {
        if (wantOn) {
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                serviceCard.toggleView?.setChecked(false, animate = true)
                Toast.makeText(this, "Izinkan Mikrofon dulu ya bre.", Toast.LENGTH_LONG).show()
                requestRuntimePermissions()
                return
            }
            prefs.edit().putBoolean("jarvis_enabled", true).apply()
            try {
                val svcIntent = Intent(this, JarvisService::class.java)
                ContextCompat.startForegroundService(this, svcIntent)
                Toast.makeText(this, "J.A.R.V.I.S. dihidupkan!", Toast.LENGTH_SHORT).show()
                previewDynamicBar()
            } catch (e: Exception) {
                prefs.edit().putBoolean("jarvis_enabled", false).apply()
                serviceCard.toggleView?.setChecked(false, animate = true)
                Toast.makeText(this, "Gagal menyalakan Jarvis: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            prefs.edit().putBoolean("jarvis_enabled", false).apply()
            DynamicBarController.hideImmediate()
            try {
                stopService(Intent(this, JarvisService::class.java))
            } catch (_: Exception) {
            }
            Toast.makeText(this, "J.A.R.V.I.S. dimatikan.", Toast.LENGTH_SHORT).show()
        }
        refreshAllStatus()
    }

    private fun previewDynamicBar() {
        if (!canDrawOverlay()) {
            Toast.makeText(this, "Aktifkan izin Tampil di Atas Aplikasi dulu.", Toast.LENGTH_SHORT).show()
            openOverlaySettings()
            return
        }
        DynamicBarController.show(
            this,
            "J.A.R.V.I.S. • ${JarvisHudUi.CREATOR_WATERMARK}",
            DynamicBarController.STATE_SPEAKING
        )
        DynamicBarController.hideWithDelay(2600L)
    }

    // ==================== IZIN & DIAGNOSTIK ====================

    private data class PermItem(
        val label: String,
        val granted: Boolean,
        val action: () -> Unit
    )

    private fun buildPermissionItems(): List<PermItem> {
        val list = ArrayList<PermItem>(9)

        list.add(
            PermItem("Mikrofon", hasPermission(Manifest.permission.RECORD_AUDIO)) {
                requestRuntimePermissions()
            }
        )
        list.add(
            PermItem("Kontak (WA Chat & Call)", hasPermission(Manifest.permission.READ_CONTACTS)) {
                requestRuntimePermissions()
            }
        )
        list.add(
            PermItem("Kamera (Senter)", hasPermission(Manifest.permission.CAMERA)) {
                requestRuntimePermissions()
            }
        )
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        list.add(
            PermItem("Notifikasi", notifOk) {
                requestRuntimePermissions()
            }
        )
        list.add(
            PermItem("Tampil di Atas Aplikasi", canDrawOverlay()) {
                openOverlaySettings()
            }
        )
        list.add(
            PermItem("Aksesibilitas Jarvis", JarvisAccessibilityService.instance != null) {
                openSafeIntent(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        )
        val writeOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(this)
        } else {
            true
        }
        list.add(
            PermItem("Ubah Pengaturan Sistem", writeOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    openSafeIntent(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        )
        val dndOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.isNotificationPolicyAccessGranted
        } else {
            true
        }
        list.add(
            PermItem("Akses Jangan Ganggu (DND)", dndOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    openSafeIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
            }
        )
        val batteryOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } else {
            true
        }
        list.add(
            PermItem("Abaikan Optimasi Baterai", batteryOk) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    openSafeIntent(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        )

        return list
    }

    private fun showPermissionsDialog() {
        val items = buildPermissionItems()
        val labels = items.map {
            val mark = if (it.granted) "✓" else "✗"
            "$mark  ${it.label}"
        }.toTypedArray()

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Izin & Akses Sistem")
            .setItems(labels) { _, which ->
                items[which].action.invoke()
            }
            .setPositiveButton("Minta Izin Dasar") { _, _ ->
                requestRuntimePermissions()
            }
            .setNeutralButton("Tes Dynamic Bar") { _, _ ->
                previewDynamicBar()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun requestRuntimePermissions() {
        val wanted = ArrayList<String>(4)
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) wanted.add(Manifest.permission.RECORD_AUDIO)
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) wanted.add(Manifest.permission.READ_CONTACTS)
        if (!hasPermission(Manifest.permission.CAMERA)) wanted.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (wanted.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, wanted.toTypedArray(), REQ_RUNTIME_PERMS)
        } else {
            Toast.makeText(this, "Semua izin dasar sudah aktif!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RUNTIME_PERMS) {
            refreshAllStatus()
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun canDrawOverlay(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun openOverlaySettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            openSafeIntent(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    private fun openActivitySafe(target: Class<out Activity>) {
        try {
            startActivity(Intent(this, target))
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal membuka halaman: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openSafeIntent(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Menu tidak tersedia di perangkat ini.", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun isJarvisServiceRunning(): Boolean {
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getRunningServices(Int.MAX_VALUE).any {
                it.service.className == JarvisService::class.java.name
            }
        } catch (_: Exception) {
            false
        }
    }
}
