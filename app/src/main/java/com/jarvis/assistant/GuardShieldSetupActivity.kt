package com.jarvis.assistant

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class GuardShieldSetupActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var rectInfoText: TextView

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private lateinit var guardSwitch: Switch

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private lateinit var shieldSwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bg = Color.rgb(7, 14, 22)
        val cardBg = Color.rgb(14, 26, 40)
        val cyan = Color.rgb(0, 229, 255)
        val textDim = Color.rgb(160, 185, 205)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(18)
            setPadding(p, dp(24), p, dp(32))
        }

        // Judul
        root.addView(TextView(this).apply {
            text = "MODE WASPADA & PERISAI SANDI"
            setTextColor(cyan)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
        })

        root.addView(TextView(this).apply {
            text = "Saat aktif, Jarvis diam total bagi orang lain dan otomatis memblur area tombol sandi yang lu tandai."
            setTextColor(textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(14))
        })

        // Kartu Status
        val statusCard = createCard(cardBg)
        statusText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        statusCard.addView(statusText)
        root.addView(statusCard)

        // Kartu Saklar Utama Mode Waspada
        val mainToggleCard = createCard(cardBg)
        guardSwitch = createSwitchRow("Aktifkan Mode Waspada", GuardModeManager.isEnabled(this))
        guardSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && GuardModeManager.getAuthMode(this) == GuardModeManager.AuthMode.VOICE_ONLY) {
                val ready = VoicePrintManager.isEnabled(this) &&
                    VoicePrintManager.loadOwnerProfile(this) != null
                if (!ready) {
                    Toast.makeText(
                        this,
                        "Profil Voice Lock belum siap. Disarankan pilih Hybrid / Kode Rahasia dulu.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            GuardModeManager.setEnabled(this, isChecked)
            GuardShieldController.syncMonitoring(this)
            refreshStatus()
        }
        mainToggleCard.addView(guardSwitch)
        root.addView(mainToggleCard)

        // Kartu Metode Verifikasi & Kode Rahasia
        val authCard = createCard(cardBg)
        authCard.addView(createSectionTitle("Metode Verifikasi Pemilik"))

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }
        val currentMode = GuardModeManager.getAuthMode(this)
        GuardModeManager.AuthMode.values().forEach { mode ->
            val rb = RadioButton(this).apply {
                id = mode.ordinal + 1001
                text = mode.label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                isChecked = (mode == currentMode)
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            radioGroup.addView(rb)
        }
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val picked = GuardModeManager.AuthMode.values().firstOrNull { it.ordinal + 1001 == checkedId }
                ?: return@setOnCheckedChangeListener
            GuardModeManager.setAuthMode(this, picked)
            refreshStatus()
        }
        authCard.addView(radioGroup)

        authCard.addView(createSectionTitle("Kode Rahasia"))
        val codeInput = EditText(this).apply {
            setText(GuardModeManager.getSecretCode(this@GuardShieldSetupActivity))
            hint = "Contoh: kode alpha"
            setHintTextColor(Color.rgb(110, 130, 150))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setSingleLine(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.rgb(9, 18, 28))
                setStroke(dp(1), Color.argb(120, 0, 229, 255))
            }
        }
        authCard.addView(codeInput, marginLp(top = 6, bottom = 8))

        val saveCodeBtn = createButton("Simpan Kode Rahasia", Color.rgb(0, 180, 215), Color.rgb(5, 16, 26))
        saveCodeBtn.setOnClickListener {
            val entered = codeInput.text.toString().trim()
            if (entered.length < 2) {
                Toast.makeText(this, "Kode rahasia minimal 2 huruf.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            GuardModeManager.setSecretCode(this, entered)
            Toast.makeText(this, "Kode rahasia diperbarui.", Toast.LENGTH_SHORT).show()
        }
        authCard.addView(saveCodeBtn)

        // Slider Sensitivitas Suara Khusus Mode Waspada
        val voiceLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(14), 0, dp(4))
        }
        val curThreshold = GuardModeManager.getVoiceThreshold(this)
        voiceLabel.text = "Batas Voice Lock Waspada: $curThreshold%"
        val voiceSeek = SeekBar(this).apply {
            max = 65 // 30..95
            progress = (curThreshold - 30).coerceIn(0, 65)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = progress + 30
                    voiceLabel.text = "Batas Voice Lock Waspada: $value%"
                    if (fromUser) GuardModeManager.setVoiceThreshold(this@GuardShieldSetupActivity, value)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        authCard.addView(voiceLabel)
        authCard.addView(voiceSeek)
        authCard.addView(TextView(this).apply {
            text = "Tips: kalau suara dari jarak agak jauh sering ditolak di kelas, turunkan sedikit angkanya."
            setTextColor(textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(2), 0, 0)
        })
        root.addView(authCard)

        // Kartu Perisai Blur Area Sandi
        val shieldCard = createCard(cardBg)
        shieldCard.addView(createSectionTitle("Perisai Sudut Bulat (Area Sandi)"))

        shieldSwitch = createSwitchRow("Tutup area sandi saat layar kunci digeser", GuardModeManager.isShieldEnabled(this))
        shieldSwitch.setOnCheckedChangeListener { _, isChecked ->
            GuardModeManager.setShieldEnabled(this, isChecked)
            GuardShieldController.syncMonitoring(this)
            refreshStatus()
        }
        shieldCard.addView(shieldSwitch, marginLp(top = 4, bottom = 8))

        // Slider Opacity (Kepekatan)
        val opacityLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val curOpacity = GuardModeManager.getShieldOpacity(this)
        opacityLabel.text = "Kepekatan Tutup: $curOpacity%"
        val opacitySeek = SeekBar(this).apply {
            max = 45 // 55..100
            progress = (curOpacity - 55).coerceIn(0, 45)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress + 55
                    opacityLabel.text = "Kepekatan Tutup: $v%"
                    if (fromUser) GuardModeManager.setShieldOpacity(this@GuardShieldSetupActivity, v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        shieldCard.addView(opacityLabel)
        shieldCard.addView(opacitySeek)

        // Slider Sudut Bulat
        val cornerLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(10), 0, 0)
        }
        val curCorner = GuardModeManager.getShieldCornerDp(this)
        cornerLabel.text = "Lengkungan Sudut: ${curCorner}dp"
        val cornerSeek = SeekBar(this).apply {
            max = 40 // 8..48
            progress = (curCorner - 8).coerceIn(0, 40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress + 8
                    cornerLabel.text = "Lengkungan Sudut: ${v}dp"
                    if (fromUser) GuardModeManager.setShieldCornerDp(this@GuardShieldSetupActivity, v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        shieldCard.addView(cornerLabel)
        shieldCard.addView(cornerSeek)

        rectInfoText = TextView(this).apply {
            setTextColor(textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(10), 0, dp(10))
        }
        shieldCard.addView(rectInfoText)

        // Tombol Geser Kotak Mengambang
        val editBtn = createButton("Atur Kotak Mengambang (Geser di Layar)", cyan, Color.rgb(5, 16, 26))
        editBtn.setOnClickListener {
            if (JarvisAccessibilityService.instance == null && !Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Aktifkan Aksesibilitas Jarvis terlebih dahulu.",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            GuardShieldController.openEditOverlay(this) {
                runOnUiThread { refreshStatus() }
            }
            Toast.makeText(
                this,
                "Kotak siap! Kunci HP lalu geser ke tombol sandi, posisikan, dan tekan Simpan ✓.",
                Toast.LENGTH_LONG
            ).show()
        }
        shieldCard.addView(editBtn, marginLp(top = 2, bottom = 8))

        // Tombol Tes 8 Detik di Layar Kunci
        val testBtn = createButton("Tes Perisai 8 Detik (Cek di Layar Kunci)", Color.rgb(28, 72, 102), Color.WHITE)
        testBtn.setOnClickListener {
            if (JarvisAccessibilityService.instance == null && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Aktifkan Aksesibilitas Jarvis dulu.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            GuardShieldController.showShield(this, autoHideAfterMs = 8000L)
            Toast.makeText(
                this,
                "Perisai tampil 8 detik! Tekan power & geser layar kunci ke atas untuk tes.",
                Toast.LENGTH_LONG
            ).show()
        }
        shieldCard.addView(testBtn, marginLp(top = 0, bottom = 8))

        val resetBtn = createButton("Reset Posisi Kotak ke Default", Color.rgb(34, 46, 58), Color.rgb(210, 225, 240))
        resetBtn.setOnClickListener {
            GuardModeManager.resetShieldRect(this)
            refreshStatus()
            Toast.makeText(this, "Posisi kotak dikembalikan ke default.", Toast.LENGTH_SHORT).show()
        }
        shieldCard.addView(resetBtn)

        root.addView(shieldCard)

        // Tombol Kembali
        val backBtn = createButton("Selesai / Kembali", Color.rgb(24, 38, 52), Color.WHITE)
        backBtn.setOnClickListener { finish() }
        root.addView(backBtn, marginLp(top = 4, bottom = 12))

        scroll.addView(root)
        setContentView(scroll)
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val guardOn = GuardModeManager.isEnabled(this)
        val a11yOn = JarvisAccessibilityService.instance != null
        val voiceEnabled = VoicePrintManager.isEnabled(this)
        val hasProfile = VoicePrintManager.loadOwnerProfile(this) != null
        val voiceDesc = when {
            voiceEnabled && hasProfile -> "SIAP (batas normal ${VoicePrintManager.getThreshold(this)}%)"
            hasProfile -> "Profil ada, saklar Voice Lock mati"
            else -> "Belum ada profil (kode rahasia tetap aktif)"
        }
        statusText.text = "Status Mode Waspada : ${if (guardOn) "AKTIF" else "NONAKTIF"}\n" +
            "Aksesibilitas      : ${if (a11yOn) "AKTIF" else "BELUM AKTIF"}\n" +
            "Voice Lock         : $voiceDesc"

        val rect = GuardModeManager.getShieldRect(this)
        rectInfoText.text = "Posisi tersimpan: X=${(rect.xPct * 100).roundToInt()}%  " +
            "Y=${(rect.yPct * 100).roundToInt()}%  " +
            "L=${(rect.wPct * 100).roundToInt()}%  " +
            "T=${(rect.hPct * 100).roundToInt()}%"

        guardSwitch.isChecked = guardOn
        shieldSwitch.isChecked = GuardModeManager.isShieldEnabled(this)
    }

    private fun createCard(bgColor: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(bgColor)
                setStroke(dp(1), Color.argb(65, 0, 229, 255))
            }
            layoutParams = marginLp(top = 0, bottom = 12)
        }
    }

    private fun createSectionTitle(title: String): TextView {
        return TextView(this).apply {
            text = title
            setTextColor(Color.rgb(0, 229, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(4))
        }
    }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun createSwitchRow(label: String, checked: Boolean): Switch {
        return Switch(this).apply {
            text = label
            isChecked = checked
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
        }
    }

    private fun createButton(label: String, bgColor: Int, textColor: Int): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val pv = dp(11)
            setPadding(dp(12), pv, dp(12), pv)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(bgColor)
            }
        }
    }

    private fun marginLp(top: Int, bottom: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()
    }
}
