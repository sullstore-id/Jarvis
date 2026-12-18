package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.NotificationManager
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
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.graphics.Typeface

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootBg: JarvisHudUi.HudBackgroundView
    private lateinit var backBtn: TextView
    private lateinit var dividerPipe: TextView
    private lateinit var headerTitle: TextView
    private lateinit var topBadge: JarvisHudUi.TopBadgeView
    private lateinit var heroBanner: JarvisHudUi.HeroBannerView
    private lateinit var dotsView: JarvisHudUi.DotsIndicatorView
    private lateinit var footer: JarvisHudUi.FooterWatermarkView

    private lateinit var serviceCard: JarvisHudUi.HudCardRefs
    private lateinit var dynamicBarCard: JarvisHudUi.HudCardRefs
    private lateinit var fridayModeCard: JarvisHudUi.HudCardRefs
    private lateinit var guardCard: JarvisHudUi.HudCardRefs
    private lateinit var voiceLockCard: JarvisHudUi.HudCardRefs
    private lateinit var autoUnlockCard: JarvisHudUi.HudCardRefs
    private lateinit var waCallCard: JarvisHudUi.HudCardRefs
    private lateinit var githubBotCard: JarvisHudUi.HudCardRefs
    private lateinit var permissionCard: JarvisHudUi.HudCardRefs

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission()
        if (micGranted) {
            checkSpecialPermissions()
        } else {
            Toast.makeText(
                this,
                "Izin Mikrofon wajib diaktifkan agar asisten bisa mendengar!",
                Toast.LENGTH_LONG
            ).show()
        }
        updateStatusText()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        AssistantPersona.syncActiveTheme(this)
        VoicePrintManager.installCrashLogger(this)

        val p = AssistantPersona.activePalette
        @Suppress("DEPRECATION")
        window.statusBarColor = p.statusBarColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = p.navBarColor

        rootBg = JarvisHudUi.HudBackgroundView(this)

        val outerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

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

        backBtn = TextView(this).apply {
            text = "←"
            setTextColor(p.textWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(
                JarvisHudUi.dp(this@MainActivity, 4),
                0,
                JarvisHudUi.dp(this@MainActivity, 12),
                0
            )
            setOnClickListener { finish() }
        }
        dividerPipe = TextView(this).apply {
            text = "|"
            setTextColor(p.pipeColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, JarvisHudUi.dp(this@MainActivity, 10), 0)
        }
        headerTitle = TextView(this).apply {
            text = AssistantPersona.getControlHeaderTitle(this@MainActivity)
            setTextColor(p.textWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        topBadge = JarvisHudUi.TopBadgeView(this, AssistantPersona.getBrandTitle(this))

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

        heroBanner = JarvisHudUi.HeroBannerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            onSlideChanged = { idx -> dotsView.setSelected(idx) }
            onMiniBarClicked = { runDynamicBarPreview() }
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

        // Kartu 1 (Featured): Start / Stop Service Asisten
        serviceCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.ARC,
            title = "${AssistantPersona.getDisplayName(this)} Assistant",
            subtitle = "Menyalakan asisten suara di background.",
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

        // Kartu 2: Saklar Dynamic Bar asli (setEnabled + preview)
        dynamicBarCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.ARC,
            title = "Dynamic Bar",
            subtitle = "Tap kartu untuk tes animasi • Geser saklar untuk aktifkan",
            withToggle = true
        )
        dynamicBarCard.toggleView?.onUserToggle = { isChecked ->
            applyDynamicBarToggle(isChecked)
        }
        dynamicBarCard.root.setOnClickListener {
            runDynamicBarPreview()
        }
        content.addView(dynamicBarCard.root)

        // Kartu 3: Mode F.R.I.D.A.Y. (ubah nama, tema oranye-teal, suara, & wake word)
        fridayModeCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.PERSONA,
            title = "Mode F.R.I.D.A.Y.",
            subtitle = "Ubah tampilan & panggilan menjadi F.R.I.D.A.Y.",
            withToggle = true
        )
        fridayModeCard.toggleView?.onUserToggle = { enableFriday ->
            applyFridayModeToggle(enableFriday)
        }
        fridayModeCard.root.setOnClickListener {
            val next = !(fridayModeCard.toggleView?.isChecked() ?: false)
            fridayModeCard.toggleView?.setChecked(next, animate = true)
            applyFridayModeToggle(next)
        }
        content.addView(fridayModeCard.root)

        // Kartu 4: Mode Waspada & Perisai Sandi
        guardCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.SHIELD,
            title = "Mode Waspada",
            subtitle = "Tap untuk atur area blur & kode rahasia",
            withToggle = true
        )
        guardCard.toggleView?.onUserToggle = { isOn ->
            GuardModeManager.setEnabled(this, isOn)
            GuardShieldController.syncMonitoring(this)
            if (isOn) {
                Toast.makeText(this, "Mode Waspada aktif!", Toast.LENGTH_SHORT).show()
            } else {
                GuardShieldController.hideShieldImmediate()
                Toast.makeText(this, "Mode Waspada dimatikan.", Toast.LENGTH_SHORT).show()
            }
            updateStatusText()
        }
        guardCard.root.setOnClickListener {
            openActivitySafe(GuardShieldSetupActivity::class.java)
        }
        content.addView(guardCard.root)

        // Kartu 5: Voice Lock Pemilik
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

        // Kartu 6: Auto Unlock Layar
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

        // Kartu 7: Auto Clicker Telepon & VC WhatsApp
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

        // Kartu 8: GitHub Auto Create & Paste
        githubBotCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.ARC,
            title = "GitHub Auto Create & Paste",
            subtitle = "Atur 7 pin, navigasi, & alur buat file baru"
        )
        githubBotCard.root.setOnClickListener {
            openActivitySafe(GitHubCreateBotActivity::class.java)
        }
        content.addView(githubBotCard.root)

        // Kartu 9: Izin Sistem & Diagnostik Lengkap
        permissionCard = JarvisHudUi.createHudCard(
            context = this,
            icon = JarvisHudUi.HudIcon.PERMISSIONS,
            title = "Izin & Status Sistem",
            subtitle = "Cek izin, aksesibilitas, & log diagnostik",
            badgeLabel = "CEK ›"
        )
        permissionCard.root.setOnClickListener {
            showPermissionsDialog()
        }
        content.addView(permissionCard.root)

        scroll.addView(content)
        outerCol.addView(scroll)

        // ==================== FOOTER WATERMARK ====================
        footer = JarvisHudUi.FooterWatermarkView(this, JarvisHudUi.CREATOR_WATERMARK)
        outerCol.addView(footer)

        rootBg.addView(outerCol)
        setContentView(rootBg)

        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        AssistantPersona.syncActiveTheme(this)
        applyPersonaThemeNow()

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

    // ==================== SWITCH MODE F.R.I.D.A.Y. ====================

    private fun applyFridayModeToggle(enableFriday: Boolean) {
        AssistantPersona.setFriday(this, enableFriday)
        applyPersonaThemeNow()
        updateStatusText()

        if (isJarvisServiceRunning()) {
            try {
                val refreshIntent = Intent(this, JarvisService::class.java).apply {
                    action = JarvisService.ACTION_REFRESH_PERSONA
                }
                ContextCompat.startForegroundService(this, refreshIntent)
            } catch (_: Exception) {
            }
        }

        val toastText = if (enableFriday) {
            "Mode F.R.I.D.A.Y. aktif! Panggil 'Halo Friday'."
        } else {
            "Kembali ke Mode J.A.R.V.I.S.! Panggil 'Halo Jarvis'."
        }
        Toast.makeText(this, toastText, Toast.LENGTH_SHORT).show()
    }

    private fun applyPersonaThemeNow() {
        val p = AssistantPersona.activePalette
        @Suppress("DEPRECATION")
        window.statusBarColor = p.statusBarColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = p.navBarColor

        backBtn.setTextColor(p.textWhite)
        dividerPipe.setTextColor(p.pipeColor)
        headerTitle.text = AssistantPersona.getControlHeaderTitle(this)
        headerTitle.setTextColor(p.textWhite)
        topBadge.setLabel(AssistantPersona.getBrandTitle(this))
        topBadge.refreshTheme()

        rootBg.refreshTheme()
        dotsView.refreshTheme()
        footer.refreshTheme()

        val allCards = listOf(
            serviceCard,
            dynamicBarCard,
            fridayModeCard,
            guardCard,
            voiceLockCard,
            autoUnlockCard,
            waCallCard,
            githubBotCard,
            permissionCard
        )
        for (card in allCards) {
            JarvisHudUi.applyCardTheme(this, card)
        }
    }

    // ==================== KONTROL SERVICE & DYNAMIC BAR ====================

    private fun toggleJarvisService(wantOn: Boolean) {
        val name = AssistantPersona.getDisplayName(this)
        if (wantOn) {
            if (!hasMicPermission()) {
                serviceCard.toggleView?.setChecked(false, animate = true)
                Toast.makeText(
                    this,
                    "Klik izin dulu untuk mengizinkan Mikrofon!",
                    Toast.LENGTH_SHORT
                ).show()
                requestAllRequiredPermissions()
                return
            }
            if (!Settings.canDrawOverlays(this)) {
                serviceCard.toggleView?.setChecked(false, animate = true)
                Toast.makeText(
                    this,
                    "Aktifkan izin 'Tampil di atas aplikasi lain' untuk $name!",
                    Toast.LENGTH_LONG
                ).show()
                openOverlaySettings()
                return
            }

            VoicePrintManager.clearLastCrash(this)
            VoicePrintManager.setRestartPending(this, false)
            prefs.edit().putBoolean("jarvis_enabled", true).apply()

            startJarvisServiceSafe(showToast = true)
        } else {
            VoicePrintManager.setRestartPending(this, false)
            prefs.edit().putBoolean("jarvis_enabled", false).apply()
            DynamicBarController.hideImmediate()
            try {
                stopService(Intent(this, JarvisService::class.java))
            } catch (_: Exception) {
            }
            Toast.makeText(this, "$name dimatikan.", Toast.LENGTH_SHORT).show()
        }
        updateStatusText()
    }

    private fun startJarvisServiceSafe(showToast: Boolean) {
        val name = AssistantPersona.getDisplayName(this)
        try {
            val serviceIntent = Intent(this, JarvisService::class.java)
            ContextCompat.startForegroundService(this, serviceIntent)
            if (showToast) {
                Toast.makeText(this, "$name aktif di background!", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            val msg = "Start gagal: ${e.javaClass.simpleName}: ${e.message}"
            VoicePrintManager.saveLastCrash(this, msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun applyDynamicBarToggle(isChecked: Boolean) {
        if (isChecked &&
            JarvisAccessibilityService.instance == null &&
            !Settings.canDrawOverlays(this)
        ) {
            Toast.makeText(
                this,
                "Aktifkan izin Overlay atau Aksesibilitas dulu!",
                Toast.LENGTH_LONG
            ).show()
        }
        DynamicBarController.setEnabled(this, isChecked)
        if (isChecked) {
            runDynamicBarPreview()
        } else {
            DynamicBarController.hideImmediate()
        }
        updateStatusText()
    }

    private fun runDynamicBarPreview() {
        if (JarvisAccessibilityService.instance == null && !Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Aktifkan izin Overlay atau Aksesibilitas dulu!",
                Toast.LENGTH_LONG
            ).show()
            openOverlaySettings()
            return
        }
        try {
            DynamicBarController.preview(this)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Error Dynamic Bar: ${e.javaClass.simpleName}: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ==================== STATUS & DIAGNOSTIK ====================

    private fun updateStatusText() {
        val isFriday = AssistantPersona.isFriday(this)
        val displayName = AssistantPersona.getDisplayName(this)
        val brandTitle = AssistantPersona.getBrandTitle(this)
        val wakeHint = AssistantPersona.getWakeHint(this)

        val micOk = hasMicPermission()
        val overlayOk = Settings.canDrawOverlays(this)
        val accessOk = JarvisAccessibilityService.instance != null
        val enabled = prefs.getBoolean("jarvis_enabled", false)
        val runningNow = isJarvisServiceRunning()

        serviceCard.titleView.text = "$displayName Assistant"
        serviceCard.toggleView?.setChecked(enabled && (runningNow || micOk), animate = false)
        serviceCard.subtitleView.text = when {
            enabled && runningNow -> "Aktif mendengarkan $wakeHint."
            enabled -> "Status aktif tersimpan, tapi service belum terdeteksi jalan."
            else -> "Nonaktif. Geser saklar untuk menghidupkan $displayName."
        }

        val dbEnabled = DynamicBarController.isEnabled(this)
        dynamicBarCard.toggleView?.setChecked(dbEnabled, animate = false)
        dynamicBarCard.subtitleView.text = if (dbEnabled) {
            "AKTIF • Tap kartu untuk tes animasi Dynamic Bar"
        } else {
            "Nonaktif • Geser saklar ke ON agar bar muncul!"
        }

        fridayModeCard.toggleView?.setChecked(isFriday, animate = false)
        fridayModeCard.subtitleView.text = if (isFriday) {
            "AKTIF • Panggilan: $wakeHint (tema oranye-teal)"
        } else {
            "Nonaktif • Geser untuk ubah ke F.R.I.D.A.Y."
        }

        val guardOn = GuardModeManager.isEnabled(this)
        val shieldStatus = if (GuardModeManager.isShieldEnabled(this)) "Blur ON" else "Blur OFF"
        guardCard.toggleView?.setChecked(guardOn, animate = false)
        guardCard.subtitleView.text = if (guardOn) {
            "AKTIF ($shieldStatus) • Tap kartu untuk atur kotak"
        } else {
            "Nonaktif • Tap kartu untuk atur kode & perisai"
        }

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
        voiceLockCard.subtitleView.text = vlStatusText

        val auCfg = UnlockConfigManager.loadConfig(this)
        val auStatusText = if (auCfg.enabled) {
            "AKTIF (${auCfg.taps.size} ketuk, ${UnlockConfigManager.speedLabel(auCfg)})"
        } else {
            "Nonaktif"
        }
        autoUnlockCard.subtitleView.text = auStatusText

        val waCfg = WaCallConfigManager.loadConfig(this)
        val waCallStatusText = when {
            !waCfg.enabled -> "Nonaktif"
            waCfg.hasVoicePoint() && waCfg.hasVideoPoint() -> "AKTIF (TEL & VC)"
            waCfg.hasVoicePoint() -> "AKTIF (TEL saja)"
            waCfg.hasVideoPoint() -> "AKTIF (VC saja)"
            else -> "AKTIF (Titik belum diatur)"
        }
        waCallCard.subtitleView.text = waCallStatusText

        val ghCfg = GitHubCreateBot.loadConfig(this)
        val ghFlow = if (ghCfg.autoCopyInGemini) "Full Auto" else "Manual Copy"
        val ghOpen = if (ghCfg.useDirectNewUrl) "Direct /new" else "Pin ⋯"
        githubBotCard.subtitleView.text = "${ghCfg.repo} (${ghCfg.branch}) • $ghOpen • $ghFlow"

        val permItems = buildPermissionItems()
        val grantedCount = permItems.count { it.granted }
        permissionCard.actionBadge?.text = "$grantedCount/${permItems.size} ›"
        permissionCard.subtitleView.text = if (grantedCount == permItems.size) {
            "Semua izin lengkap • Tap untuk lihat log diagnostik"
        } else {
            "${permItems.size - grantedCount} izin perlu diaktifkan • Tap untuk cek"
        }

        val statusLine = when {
            enabled && guardOn -> "ONLINE • MODE WASPADA AKTIF"
            enabled -> "ONLINE • ${if (dbEnabled) "BAR ON" else "BAR OFF"}"
            else -> "SYSTEM OFFLINE"
        }

        val slides = listOf(
            JarvisHudUi.HeroSlideData(
                title = brandTitle,
                subtitle = JarvisHudUi.CREATOR_WATERMARK,
                statusLine = statusLine
            ),
            JarvisHudUi.HeroSlideData(
                title = "STATUS SISTEM",
                subtitle = "Akses: ${if (accessOk) "ON" else "OFF"} • Overlay: ${if (overlayOk) "ON" else "OFF"} • Bar: ${if (dbEnabled) "ON" else "OFF"}",
                statusLine = "$grantedCount/${permItems.size} IZIN TERPENUHI"
            ),
            JarvisHudUi.HeroSlideData(
                title = "MODE WASPADA",
                subtitle = GuardModeManager.getAuthMode(this).label,
                statusLine = if (guardOn) "PERISAI SIAP • $shieldStatus" else "NONAKTIF"
            ),
            JarvisHudUi.HeroSlideData(
                title = "VOICE & UNLOCK",
                subtitle = "VL: $vlStatusText",
                statusLine = "Unlock: $auStatusText"
            )
        )
        heroBanner.updateState(enabled, guardOn, slides)
    }

    private fun buildDiagnosticText(): String {
        val micOk = hasMicPermission()
        val contactsOk = hasContactsPermission()
        val overlayOk = Settings.canDrawOverlays(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val accessOk = JarvisAccessibilityService.instance != null
        val locOk = LocationShareManager.hasLocationPermission(this)
        val secureOk = LocationShareManager.hasWriteSecureSettings(this)
        val notifListenerOk = NotificationReplyManager.isAccessGranted(this)
        val enabled = prefs.getBoolean("jarvis_enabled", false)
        val runningNow = isJarvisServiceRunning()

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

        val ghCfg = GitHubCreateBot.loadConfig(this)
        val dbStatusText = if (DynamicBarController.isEnabled(this)) "AKTIF" else "Nonaktif"
        val auLast = UnlockConfigManager.getLastResult(this)
        val lastCheck = VoicePrintManager.getLastCheck(this)
        val lastCrash = VoicePrintManager.getLastCrash(this)

        return buildString {
            append("Mode Asisten: ${AssistantPersona.getBrandTitle(this@MainActivity)}\n")
            append(if (enabled) "Status Service: AKTIF DI BACKGROUND" else "Status Service: NONAKTIF")
            append(if (runningNow) " (Berjalan)\n" else " (Tidak terdeteksi)\n")
            append("Mic: ${if (micOk) "OK" else "Belum"} | ")
            append("Kontak: ${if (contactsOk) "OK" else "Belum"} | ")
            append("Overlay: ${if (overlayOk) "OK" else "Belum"} | ")
            append("Baterai: ${if (batteryOk) "OK" else "Belum"}\n")
            append("Lokasi: ${if (locOk) "OK" else "Belum"} (Senyap: ${if (secureOk) "OK" else "ADB"}) | ")
            append("Akses Notif: ${if (notifListenerOk) "AKTIF" else "Belum"}\n")
            append("Aksesibilitas: ${if (accessOk) "AKTIF" else "Belum"} | ")
            append("Voice Lock: $vlStatusText\n")
            append("Dynamic Bar: $dbStatusText | Auto Unlock: $auStatusText\n")
            append("Auto Click WA: $waCallStatusText\n")
            append("GitHub Bot: ${ghCfg.repo} (${ghCfg.branch})")
            if (auLast.isNotEmpty()) append("\nHasil unlock: $auLast")
            if (lastCheck.isNotEmpty()) append("\nCek suara: $lastCheck")
            if (lastCrash.isNotEmpty()) append("\nError terakhir: $lastCrash")
        }
    }

    // ==================== IZIN ====================

    private data class PermItem(
        val label: String,
        val granted: Boolean,
        val action: () -> Unit
    )

    private fun buildPermissionItems(): List<PermItem> {
        val list = ArrayList<PermItem>(11)

        list.add(PermItem("Mikrofon", hasMicPermission()) {
            requestAllRequiredPermissions()
        })
        list.add(PermItem("Kontak (WA Chat & Call)", hasContactsPermission()) {
            requestAllRequiredPermissions()
        })
        list.add(
            PermItem(
                "Kamera (Senter)",
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            }
        )
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        list.add(PermItem("Notifikasi", notifOk) {
            requestAllRequiredPermissions()
        })
        list.add(PermItem("Tampil di Atas Aplikasi (Overlay)", Settings.canDrawOverlays(this)) {
            openOverlaySettings()
        })
        list.add(PermItem("Aksesibilitas Jarvis", JarvisAccessibilityService.instance != null) {
            Toast.makeText(
                this,
                "Cari 'Jarvis Assistant' di Layanan Terinstal lalu aktifkan",
                Toast.LENGTH_LONG
            ).show()
            openSafeIntent(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        val writeOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(this)
        } else {
            true
        }
        list.add(PermItem("Ubah Pengaturan Sistem", writeOk) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                openSafeIntent(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        })
        val dndOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.isNotificationPolicyAccessGranted
        } else {
            true
        }
        list.add(PermItem("Akses Jangan Ganggu (DND)", dndOk) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                openSafeIntent(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
        })
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        list.add(PermItem("Abaikan Optimasi Baterai", pm.isIgnoringBatteryOptimizations(packageName)) {
            openSafeIntent(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        })
        list.add(
            PermItem("Lokasi (Kirim Cepat)", LocationShareManager.hasLocationPermission(this)) {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        )
        list.add(
            PermItem("Akses Notifikasi (Baca/Balas WA)", NotificationReplyManager.isAccessGranted(this)) {
                openSafeIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        )

        return list
    }

    private fun showPermissionsDialog() {
        val items = buildPermissionItems()
        val labels = items.map { "${if (it.granted) "✓" else "✗"}  ${it.label}" }.toTypedArray()

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Izin & Akses Sistem")
            .setItems(labels) { _, which ->
                items[which].action.invoke()
            }
            .setPositiveButton("Minta Izin Dasar") { _, _ ->
                requestAllRequiredPermissions()
            }
            .setNeutralButton("Diagnostik") { _, _ ->
                AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Status Diagnostik ${AssistantPersona.getDisplayName(this)}")
                    .setMessage(buildDiagnosticText())
                    .setPositiveButton("Tes Dynamic Bar") { _, _ ->
                        runDynamicBarPreview()
                    }
                    .setNegativeButton("Tutup", null)
                    .show()
            }
            .setNegativeButton("Tutup", null)
            .show()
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
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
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
            Toast.makeText(
                this,
                "Pilih 'Izinkan' agar asisten tidak dimatikan sistem di background",
                Toast.LENGTH_LONG
            ).show()
            openSafeIntent(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        } else {
            Toast.makeText(this, "Izin dasar lengkap!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlaySettings() {
        openSafeIntent(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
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
        } catch (_: Exception) {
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
