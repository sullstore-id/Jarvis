package com.jarvis.assistant

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class WaCallSetupActivity : AppCompatActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var tvStatus: TextView
    private lateinit var swEnabled: Switch
    private lateinit var swConfirm: Switch
    private lateinit var tvTapDelay: TextView
    private lateinit var tvConfirmDelay: TextView
    private lateinit var sbTapDelay: SeekBar
    private lateinit var sbConfirmDelay: SeekBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        loadValues()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusText()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0E17"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(28))
        }

        val title = TextView(this).apply {
            text = "Auto Clicker Telepon WA"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#00E5FF"))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "Pasang titik klik langsung di atas ikon Telepon Suara (TEL) dan Video Call (VC) WhatsApp. Dynamic Bar otomatis disembunyikan sebelum Jarvis menekan tombol."
            textSize = 13f
            setTextColor(Color.parseColor("#B0BEC5"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        root.addView(subtitle)

        // Kartu Status
        val statusCard = makeCard()
        tvStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#ECEFF1"))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        statusCard.addView(tvStatus)
        root.addView(statusCard)

        // Kartu Toggle & Jeda
        val settingsCard = makeCard()

        swEnabled = Switch(this).apply {
            text = "Aktifkan Titik Klik Manual (Auto Clicker)"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setOnCheckedChangeListener { _, checked ->
                WaCallConfigManager.saveEnabled(this@WaCallSetupActivity, checked)
                refreshStatusText()
            }
        }
        settingsCard.addView(swEnabled)

        swConfirm = Switch(this).apply {
            text = "Pakai Titik ke-3 (OK Konfirmasi Pop-up)"
            setTextColor(Color.parseColor("#FFD740"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            setOnCheckedChangeListener { _, checked ->
                WaCallConfigManager.saveConfirmEnabled(this@WaCallSetupActivity, checked)
                refreshStatusText()
            }
        }
        settingsCard.addView(swConfirm)

        tvTapDelay = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#ECEFF1"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        settingsCard.addView(tvTapDelay)

        sbTapDelay = SeekBar(this).apply {
            max = 1800 // 200ms - 2000ms
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val ms = (progress + 200).toLong()
                    tvTapDelay.text = "Jeda setelah chat terbuka sebelum klik TEL/VC: $ms ms"
                    if (fromUser) {
                        val cfg = WaCallConfigManager.loadConfig(this@WaCallSetupActivity)
                        WaCallConfigManager.saveDelays(this@WaCallSetupActivity, ms, cfg.confirmDelayMs)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        settingsCard.addView(sbTapDelay)

        tvConfirmDelay = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#ECEFF1"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        settingsCard.addView(tvConfirmDelay)

        sbConfirmDelay = SeekBar(this).apply {
            max = 2200 // 300ms - 2500ms
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val ms = (progress + 300).toLong()
                    tvConfirmDelay.text = "Jeda sebelum klik konfirmasi OK: $ms ms"
                    if (fromUser) {
                        val cfg = WaCallConfigManager.loadConfig(this@WaCallSetupActivity)
                        WaCallConfigManager.saveDelays(this@WaCallSetupActivity, cfg.tapDelayMs, ms)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        settingsCard.addView(sbConfirmDelay)

        root.addView(settingsCard)

        // Tombol Pasang Titik di Atas WhatsApp
        val btnShowOverlay = makeButton("Pasang Titik di Atas WhatsApp", "#00E5FF", "#0A0E17") {
            launchWhatsAppWithOverlay()
        }
        root.addView(btnShowOverlay)

        val btnHideOverlay = makeButton("Sembunyikan Target Melayang", "#1E2738", "#B8F9FF") {
            JarvisAccessibilityService.hideWaCallOverlay()
            Toast.makeText(this, "Target disembunyikan", Toast.LENGTH_SHORT).show()
        }
        root.addView(btnHideOverlay)

        val btnReset = makeButton("Reset Semua Titik", "#263238", "#CFD8DC") {
            JarvisAccessibilityService.hideWaCallOverlay()
            WaCallConfigManager.resetPoints(this)
            loadValues()
            Toast.makeText(this, "Semua titik dihapus", Toast.LENGTH_SHORT).show()
        }
        root.addView(btnReset)

        // Kartu Panduan Singkat
        val guideCard = makeCard()
        val tvGuide = TextView(this).apply {
            text = "Cara Pasang:\n" +
                "1. Tekan 'Pasang Titik di Atas WhatsApp'.\n" +
                "2. Buka salah satu chat di WA (biar ikon telepon & VC muncul di kanan atas).\n" +
                "3. Geser titik tengah lingkaran TEL tepat ke ikon Telepon, dan VC tepat ke ikon Video Call.\n" +
                "4. Kalau WA lu memunculkan pop-up 'Mulai panggilan?' setelah klik ikon, aktifkan toggle Titik ke-3 (OK) lalu geser ke tombol Panggil.\n" +
                "5. Tekan 'Simpan'."
            textSize = 12f
            setTextColor(Color.parseColor("#CFD8DC"))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        guideCard.addView(tvGuide)
        root.addView(guideCard)

        scroll.addView(root)
        return scroll
    }

    private fun launchWhatsAppWithOverlay() {
        if (JarvisAccessibilityService.instance == null) {
            Toast.makeText(this, "Aktifkan Aksesibilitas Jarvis dulu!", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }

        val waPkg = WhatsAppCallManager.resolveWhatsAppPackage(this, preferBusiness = false)
        if (waPkg == null) {
            Toast.makeText(this, "WhatsApp tidak ditemukan", Toast.LENGTH_SHORT).show()
            return
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(waPkg)
        if (launchIntent == null) {
            Toast.makeText(this, "Gagal membuka WhatsApp", Toast.LENGTH_SHORT).show()
            return
        }

        DynamicBarController.hideImmediate()
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(launchIntent)

        mainHandler.postDelayed({
            JarvisAccessibilityService.showWaCallOverlay()
        }, 700L)

        Toast.makeText(
            this,
            "Buka salah satu chat, lalu geser dot TEL & VC tepat ke ikonnya!",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun loadValues() {
        val cfg = WaCallConfigManager.loadConfig(this)
        swEnabled.isChecked = cfg.enabled
        swConfirm.isChecked = cfg.confirmEnabled
        sbTapDelay.progress = (cfg.tapDelayMs - 200L).toInt().coerceIn(0, sbTapDelay.max)
        sbConfirmDelay.progress = (cfg.confirmDelayMs - 300L).toInt().coerceIn(0, sbConfirmDelay.max)
        tvTapDelay.text = "Jeda setelah chat terbuka sebelum klik TEL/VC: ${cfg.tapDelayMs} ms"
        tvConfirmDelay.text = "Jeda sebelum klik konfirmasi OK: ${cfg.confirmDelayMs} ms"
        refreshStatusText()
    }

    private fun refreshStatusText() {
        val cfg = WaCallConfigManager.loadConfig(this)
        val accessStatus = if (JarvisAccessibilityService.instance != null) "Aktif" else "BELUM AKTIF"
        val voiceText = if (cfg.hasVoicePoint()) "(${cfg.voiceX.toInt()}, ${cfg.voiceY.toInt()})" else "Belum diatur"
        val videoText = if (cfg.hasVideoPoint()) "(${cfg.videoX.toInt()}, ${cfg.videoY.toInt()})" else "Belum diatur"
        val okText = if (!cfg.confirmEnabled) {
            "Nonaktif (pakai deteksi otomatis)"
        } else if (cfg.hasConfirmPoint()) {
            "(${cfg.confirmX.toInt()}, ${cfg.confirmY.toInt()})"
        } else {
            "Belum diatur"
        }

        tvStatus.text = "Aksesibilitas Jarvis: $accessStatus\n" +
            "Mode Klik Manual: ${if (cfg.enabled) "AKTIF" else "Nonaktif"}\n" +
            "Titik TEL (Suara): $voiceText\n" +
            "Titik VC (Video): $videoText\n" +
            "Titik OK (Konfirmasi): $okText"
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#131A2A"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
    }

    private fun makeButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply { topMargin = dp(12) }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
