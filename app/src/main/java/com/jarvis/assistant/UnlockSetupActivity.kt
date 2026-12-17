package com.jarvis.assistant

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class UnlockSetupActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var swEnable: Switch
    private lateinit var tvWakeDelay: TextView
    private lateinit var sbWakeDelay: SeekBar
    private lateinit var tvSwipeDur: TextView
    private lateinit var sbSwipeDur: SeekBar
    private lateinit var tvAfterSwipe: TextView
    private lateinit var sbAfterSwipe: SeekBar
    private lateinit var tvTapDur: TextView
    private lateinit var sbTapDur: SeekBar
    private lateinit var tvTapGap: TextView
    private lateinit var sbTapGap: SeekBar

    private var updatingSliders = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VoicePrintManager.installCrashLogger(this)
        buildUi()
        loadValuesIntoUi()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusText()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0E17"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(52, 60, 52, 60)
        }

        root.addView(TextView(this).apply {
            text = "AUTO UNLOCK"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        })

        tvStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#B0BEC5"))
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 24)
        }
        root.addView(tvStatus)

        val guideCard = makeCard().apply {
            addView(TextView(this@UnlockSetupActivity).apply {
                text = "Cara Pakai:\n" +
                    "1. Pastikan Aksesibilitas Jarvis aktif.\n" +
                    "2. Tekan 'Tampilkan Target di Layar'.\n" +
                    "3. Kunci lalu nyalakan HP → geser titik 1 (awal) & ▲ (akhir) di layar kunci.\n" +
                    "4. Tekan + untuk titik ketuk (2, 3, 4, 5...). Titik boleh ditumpuk.\n" +
                    "5. Tekan ▶ untuk tes, lalu OK untuk simpan & sembunyikan."
                setTextColor(Color.parseColor("#ECEFF1"))
                textSize = 13f
                setLineSpacing(6f, 1f)
            })
        }
        root.addView(guideCard)

        swEnable = Switch(this).apply {
            text = "Aktifkan Perintah 'Jarvis buka kunci'"
            setTextColor(Color.parseColor("#ECEFF1"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(16, 28, 16, 12)
            setOnCheckedChangeListener { _, isChecked ->
                UnlockConfigManager.setEnabled(this@UnlockSetupActivity, isChecked)
                refreshStatusText()
            }
        }
        root.addView(swEnable)

        root.addView(makeButton("Tampilkan Target di Layar (Atur Titik)", "#00E5FF", "#0A0E17") {
            if (JarvisAccessibilityService.instance == null) {
                Toast.makeText(
                    this,
                    "Aktifkan Aksesibilitas 'Jarvis Assistant' dulu!",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                JarvisAccessibilityService.showUnlockOverlay()
                refreshStatusText()
            }
        })

        root.addView(makeButton("Sembunyikan Target (Kalau Masih Tampil)", "#1E2738", "#00E5FF") {
            JarvisAccessibilityService.hideUnlockOverlay()
        })

        val speedCard = makeCard().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 26
            addView(TextView(this@UnlockSetupActivity).apply {
                text = "Kecepatan Gerakan (Mulai dari Santai):"
                setTextColor(Color.parseColor("#00E5FF"))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            })

            val presetRow = LinearLayout(this@UnlockSetupActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 14 }
            }

            presetRow.addView(makePresetButton("Santai") {
                applyPreset(1000L, 450L, 850L, 120L, 500L)
            })
            presetRow.addView(makePresetButton("Normal") {
                applyPreset(700L, 300L, 550L, 90L, 300L)
            })
            presetRow.addView(makePresetButton("Cepat") {
                applyPreset(450L, 180L, 350L, 60L, 140L)
            })
            addView(presetRow)

            val w = createSliderRow(this, "Tunggu layar nyala", 300, 2500, 50)
            tvWakeDelay = w.first; sbWakeDelay = w.second

            val sd = createSliderRow(this, "Durasi geser ke atas", 100, 1200, 50)
            tvSwipeDur = sd.first; sbSwipeDur = sd.second

            val asw = createSliderRow(this, "Tunggu keypad PIN muncul", 200, 2000, 50)
            tvAfterSwipe = asw.first; sbAfterSwipe = asw.second

            val td = createSliderRow(this, "Durasi tekan per ketuk", 40, 400, 10)
            tvTapDur = td.first; sbTapDur = td.second

            val tg = createSliderRow(this, "Jeda antar ketuk angka", 60, 1500, 20)
            tvTapGap = tg.first; sbTapGap = tg.second
        }
        root.addView(speedCard)

        root.addView(makeButton("Hapus Semua Titik Tersimpan", "#263238", "#CFD8DC") {
            JarvisAccessibilityService.hideUnlockOverlay()
            UnlockConfigManager.clearPoints(this)
            loadValuesIntoUi()
            Toast.makeText(this, "Semua titik Auto Unlock dihapus.", Toast.LENGTH_SHORT).show()
        })

        root.addView(makeButton("Selesai & Kembali", "#1E2738", "#ECEFF1") {
            finish()
        })

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun createSliderRow(
        parent: LinearLayout,
        label: String,
        minVal: Int,
        maxVal: Int,
        step: Int
    ): Pair<TextView, SeekBar> {
        val tv = TextView(this).apply {
            text = "$label: - ms"
            setTextColor(Color.parseColor("#ECEFF1"))
            textSize = 12f
            setPadding(0, 18, 0, 4)
        }
        val sb = SeekBar(this).apply {
            max = (maxVal - minVal) / step
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val valueMs = minVal + (progress * step)
                    tv.text = "$label: $valueMs ms"
                    if (!updatingSliders && fromUser) {
                        saveSlidersToPrefs()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        parent.addView(tv)
        parent.addView(sb)
        return Pair(tv, sb)
    }

    private fun applyPreset(
        wakeMs: Long,
        swipeDurMs: Long,
        afterSwipeMs: Long,
        tapDurMs: Long,
        tapGapMs: Long
    ) {
        UnlockConfigManager.saveTimings(this, wakeMs, swipeDurMs, afterSwipeMs, tapDurMs, tapGapMs)
        loadValuesIntoUi()
        Toast.makeText(this, "Kecepatan diperbarui!", Toast.LENGTH_SHORT).show()
    }

    private fun saveSlidersToPrefs() {
        val wake = 300L + (sbWakeDelay.progress * 50L)
        val swipeDur = 100L + (sbSwipeDur.progress * 50L)
        val afterSwipe = 200L + (sbAfterSwipe.progress * 50L)
        val tapDur = 40L + (sbTapDur.progress * 10L)
        val tapGap = 60L + (sbTapGap.progress * 20L)
        UnlockConfigManager.saveTimings(this, wake, swipeDur, afterSwipe, tapDur, tapGap)
        refreshStatusText()
    }

    private fun loadValuesIntoUi() {
        val cfg = UnlockConfigManager.loadConfig(this)
        updatingSliders = true
        swEnable.isChecked = cfg.enabled
        sbWakeDelay.progress = ((cfg.wakeDelayMs - 300L) / 50L).toInt().coerceIn(0, sbWakeDelay.max)
        sbSwipeDur.progress = ((cfg.swipeDurationMs - 100L) / 50L).toInt().coerceIn(0, sbSwipeDur.max)
        sbAfterSwipe.progress = ((cfg.afterSwipeDelayMs - 200L) / 50L).toInt().coerceIn(0, sbAfterSwipe.max)
        sbTapDur.progress = ((cfg.tapDurationMs - 40L) / 10L).toInt().coerceIn(0, sbTapDur.max)
        sbTapGap.progress = ((cfg.tapGapMs - 60L) / 20L).toInt().coerceIn(0, sbTapGap.max)
        tvWakeDelay.text = "Tunggu layar nyala: ${cfg.wakeDelayMs} ms"
        tvSwipeDur.text = "Durasi geser ke atas: ${cfg.swipeDurationMs} ms"
        tvAfterSwipe.text = "Tunggu keypad PIN muncul: ${cfg.afterSwipeDelayMs} ms"
        tvTapDur.text = "Durasi tekan per ketuk: ${cfg.tapDurationMs} ms"
        tvTapGap.text = "Jeda antar ketuk angka: ${cfg.tapGapMs} ms"
        updatingSliders = false
        refreshStatusText()
    }

    private fun refreshStatusText() {
        val cfg = UnlockConfigManager.loadConfig(this)
        val accessOk = JarvisAccessibilityService.instance != null
        val swipeLabel = if (cfg.swipeEnabled) "Geser" else "Tanpa Geser"
        val last = UnlockConfigManager.getLastResult(this)
        tvStatus.text = buildString {
            append("Aksesibilitas: ${if (accessOk) "AKTIF" else "Belum Aktif"}\n")
            append("Status: ${if (cfg.enabled) "AKTIF" else "Nonaktif"} | $swipeLabel + ${cfg.taps.size} ketuk (${UnlockConfigManager.speedLabel(cfg)})")
            if (last.isNotEmpty()) {
                append("\nHasil terakhir: $last")
            }
        }
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 30, 36, 30)
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(Color.parseColor("#131A2A"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun makeButton(
        label: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            background = GradientDrawable().apply {
                cornerRadius = 20f
                setColor(Color.parseColor(bgHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                126
            ).apply { topMargin = 16 }
            setOnClickListener { onClick() }
        }
    }

    private fun makePresetButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#00E5FF"))
            background = GradientDrawable().apply {
                cornerRadius = 16f
                setColor(Color.parseColor("#1E2738"))
            }
            layoutParams = LinearLayout.LayoutParams(0, 108, 1f).apply {
                setMargins(6, 0, 6, 0)
            }
            setOnClickListener { onClick() }
        }
    }
}
