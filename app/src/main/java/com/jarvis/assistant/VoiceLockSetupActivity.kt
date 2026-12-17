package com.jarvis.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.math.sqrt

class VoiceLockSetupActivity : AppCompatActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sampleProfiles = arrayOfNulls<VoicePrintManager.VoiceProfile>(3)

    private lateinit var tvHeaderStatus: TextView
    private lateinit var tvRecordFeedback: TextView
    private lateinit var progressLevel: ProgressBar
    private lateinit var btnSamples: Array<Button>
    private lateinit var btnToggleLock: Button
    private lateinit var btnTestVoice: Button
    private lateinit var btnClearData: Button
    private lateinit var btnBack: Button
    private lateinit var rgSensitivity: RadioGroup

    @Volatile
    private var isRecording = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(this, "Izin mikrofon dibutuhkan untuk merekam suara!", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VoicePrintManager.installCrashLogger(this)

        // Jeda JarvisService agar mic 100% bebas saat rekam.
        // Restart akan dilakukan secara aman oleh MainActivity.onResume() saat kembali.
        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("jarvis_enabled", false)) {
            VoicePrintManager.setRestartPending(this, true)
            try {
                stopService(Intent(this, JarvisService::class.java))
            } catch (_: Exception) {
            }
        }

        buildUi()
        refreshUiStatus()

        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onDestroy() {
        isRecording = false
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0A0E17"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 64, 56, 64)
        }

        val tvTitle = TextView(this).apply {
            text = "VOICE LOCK"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }
        container.addView(tvTitle)

        tvHeaderStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#B0BEC5"))
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 28)
        }
        container.addView(tvHeaderStatus)

        val guideCard = makeCard().apply {
            addView(TextView(this@VoiceLockSetupActivity).apply {
                text = "Rekam 3 sampel suara asli kamu (masing-masing 2,5 detik) dengan kalimat berbeda:\n" +
                    "• Sampel 1: \"Jarvis bangun, siap tuan\"\n" +
                    "• Sampel 2: \"Halo Jarvis, sekarang jam berapa\"\n" +
                    "• Sampel 3: \"Jarvis cek baterai dan hidupkan senter\""
                setTextColor(Color.parseColor("#ECEFF1"))
                textSize = 13f
                setLineSpacing(6f, 1f)
            })
        }
        container.addView(guideCard)

        progressLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                28
            ).apply { topMargin = 28 }
        }
        container.addView(progressLevel)

        tvRecordFeedback = TextView(this).apply {
            text = "Siap merekam. Tekan tombol sampel di bawah lalu langsung bicara."
            setTextColor(Color.parseColor("#80DEEA"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 20)
        }
        container.addView(tvRecordFeedback)

        val labels = arrayOf(
            "Rekam Sampel 1 (2,5 detik)",
            "Rekam Sampel 2 (2,5 detik)",
            "Rekam Sampel 3 (2,5 detik)"
        )
        btnSamples = Array(3) { idx ->
            makeButton(labels[idx], "#1E2738", "#00E5FF").apply {
                setOnClickListener { startRecordingForSample(idx) }
                container.addView(this)
            }
        }

        val sensCard = makeCard().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 24
            addView(TextView(this@VoiceLockSetupActivity).apply {
                text = "Sensitivitas Pengenalan Suara:"
                setTextColor(Color.parseColor("#00E5FF"))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            })

            rgSensitivity = RadioGroup(this@VoiceLockSetupActivity).apply {
                orientation = RadioGroup.VERTICAL
                setPadding(0, 8, 0, 0)
            }
            val rbLoose = makeRadio("Longgar (58%) - Aman kalau agak serak/jauh", VoicePrintManager.THRESHOLD_LOOSE)
            val rbNormal = makeRadio("Normal (68%) - Rekomendasi seimbang", VoicePrintManager.THRESHOLD_NORMAL)
            val rbStrict = makeRadio("Ketat (78%) - Lebih ketat menolak suara lain", VoicePrintManager.THRESHOLD_STRICT)
            rgSensitivity.addView(rbLoose)
            rgSensitivity.addView(rbNormal)
            rgSensitivity.addView(rbStrict)

            val savedThreshold = VoicePrintManager.getThreshold(this@VoiceLockSetupActivity)
            when (savedThreshold) {
                VoicePrintManager.THRESHOLD_LOOSE -> rbLoose.isChecked = true
                VoicePrintManager.THRESHOLD_STRICT -> rbStrict.isChecked = true
                else -> rbNormal.isChecked = true
            }

            rgSensitivity.setOnCheckedChangeListener { _, checkedId ->
                val rb = findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
                val threshold = rb.tag as? Int ?: VoicePrintManager.THRESHOLD_NORMAL
                VoicePrintManager.setThreshold(this@VoiceLockSetupActivity, threshold)
                Toast.makeText(
                    this@VoiceLockSetupActivity,
                    "Batas kecocokan disetel ke $threshold%",
                    Toast.LENGTH_SHORT
                ).show()
                refreshUiStatus()
            }
            addView(rgSensitivity)
        }
        container.addView(sensCard)

        btnToggleLock = makeButton("Simpan & Aktifkan Voice Lock", "#00E5FF", "#0A0E17").apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = 28
            setOnClickListener { onToggleVoiceLockClicked() }
        }
        container.addView(btnToggleLock)

        btnTestVoice = makeButton("Tes Suara Sekarang (2,5 detik)", "#131A2A", "#00E5FF").apply {
            setOnClickListener { startVoiceTest() }
        }
        container.addView(btnTestVoice)

        btnClearData = makeButton("Hapus Data Suara Pemilik", "#263238", "#CFD8DC").apply {
            setOnClickListener {
                VoicePrintManager.clearOwnerProfile(this@VoiceLockSetupActivity)
                for (i in sampleProfiles.indices) sampleProfiles[i] = null
                tvRecordFeedback.text = "Data sidik suara telah dihapus. Voice Lock dinonaktifkan."
                refreshUiStatus()
            }
        }
        container.addView(btnClearData)

        btnBack = makeButton("Selesai & Kembali", "#1E2738", "#ECEFF1").apply {
            setOnClickListener { finish() }
        }
        container.addView(btnBack)

        scroll.addView(container)
        setContentView(scroll)
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 32, 40, 32)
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

    private fun makeButton(label: String, bgHex: String, textHex: String): Button {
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
                132
            ).apply {
                topMargin = 18
            }
        }
    }

    private fun makeRadio(label: String, value: Int): RadioButton {
        return RadioButton(this).apply {
            text = label
            tag = value
            setTextColor(Color.parseColor("#ECEFF1"))
            textSize = 13f
            setPadding(8, 8, 8, 8)
        }
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        btnSamples.forEach { it.isEnabled = enabled }
        btnToggleLock.isEnabled = enabled
        btnTestVoice.isEnabled = enabled
        btnClearData.isEnabled = enabled
        btnBack.isEnabled = enabled
    }

    private fun startRecordingForSample(index: Int) {
        if (isRecording) return
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        isRecording = true
        setButtonsEnabled(false)
        tvRecordFeedback.text = "Merekam Sampel ${index + 1}... Silakan bicara sekarang!"

        recordPcmClip(durationMs = 2500L) { pcm ->
            val profile = if (pcm != null) VoicePrintManager.extractProfile(pcm) else null
            mainHandler.post {
                isRecording = false
                progressLevel.progress = 0
                setButtonsEnabled(true)
                if (profile != null) {
                    sampleProfiles[index] = profile
                    val f0Info = if (profile.medianF0 > 0) "${profile.medianF0.toInt()} Hz" else "non-tonal"
                    tvRecordFeedback.text = "Sampel ${index + 1} berhasil direkam! (Nada dasar: $f0Info)"
                } else {
                    tvRecordFeedback.text = "Suara terlalu pelan/hening di Sampel ${index + 1}. Ulangi bicara lebih jelas."
                }
                refreshUiStatus()
            }
        }
    }

    private fun onToggleVoiceLockClicked() {
        val readySamples = sampleProfiles.filterNotNull()
        val hasSavedProfile = VoicePrintManager.loadOwnerProfile(this) != null

        if (readySamples.size == 3) {
            val merged = VoicePrintManager.mergeProfiles(readySamples)
            if (merged != null) {
                VoicePrintManager.saveOwnerProfile(this, merged, 3)
                VoicePrintManager.setEnabled(this, true)
                Toast.makeText(this, "Profil suara disimpan & Voice Lock AKTIF!", Toast.LENGTH_LONG).show()
                tvRecordFeedback.text = "Voice Lock aktif! Coba klik 'Tes Suara Sekarang' pakai suaramu & suara adikmu."
                refreshUiStatus()
                return
            }
        }

        if (hasSavedProfile) {
            val nextEnabled = !VoicePrintManager.isEnabled(this)
            VoicePrintManager.setEnabled(this, nextEnabled)
            val msg = if (nextEnabled) "Voice Lock diaktifkan!" else "Voice Lock dimatikan sementara."
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            refreshUiStatus()
        } else {
            Toast.makeText(this, "Rekam ketiga sampel suara dulu (baru ${readySamples.size}/3)!", Toast.LENGTH_LONG).show()
        }
    }

    private fun startVoiceTest() {
        if (isRecording) return
        val owner = VoicePrintManager.loadOwnerProfile(this)
        if (owner == null) {
            Toast.makeText(this, "Rekam 3 sampel & simpan profil suara dulu sebelum tes!", Toast.LENGTH_LONG).show()
            return
        }
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        isRecording = true
        setButtonsEnabled(false)
        tvRecordFeedback.text = "Mendengarkan tes suara... Ucapkan 'Jarvis bangun' atau kalimat lain."

        recordPcmClip(durationMs = 2500L) { pcm ->
            val testProfile = if (pcm != null) VoicePrintManager.extractProfile(pcm) else null
            mainHandler.post {
                isRecording = false
                progressLevel.progress = 0
                setButtonsEnabled(true)
                if (testProfile == null) {
                    tvRecordFeedback.text = "Suara tidak terdengar jelas saat tes. Coba ulangi."
                    return@post
                }
                val threshold = VoicePrintManager.getThreshold(this)
                val result = VoicePrintManager.compareProfiles(owner, testProfile, threshold)
                val matched = VoicePrintManager.isMatch(result, threshold)
                val statusText = when {
                    matched -> "COCOK (Pemilik)"
                    result.pitchBlocked -> "DITOLAK (Nada Berbeda Jauh)"
                    else -> "DITOLAK (Suara Berbeda)"
                }
                val f0Info = if (result.testF0 > 0 && result.ownerF0 > 0) {
                    "${result.testF0.toInt()} Hz vs ${result.ownerF0.toInt()} Hz"
                } else {
                    "non-tonal"
                }
                tvRecordFeedback.text = "Hasil Tes: ${result.score}% (batas $threshold%) -> $statusText\n" +
                    "Nada: $f0Info | Tekstur: ${result.cepstralScore}% | Pola: ${result.cosineScore}%"
            }
        }
    }

    private fun refreshUiStatus() {
        val owner = VoicePrintManager.loadOwnerProfile(this)
        val enabled = VoicePrintManager.isEnabled(this)
        val readyCount = sampleProfiles.count { it != null }
        val pipeStatus = VoicePrintManager.getPipeStatus(this)
        val lastCheck = VoicePrintManager.getLastCheck(this)

        btnSamples.forEachIndexed { idx, btn ->
            btn.text = if (sampleProfiles[idx] != null) {
                "✓ Sampel ${idx + 1} Tersimpan (Rekam Ulang)"
            } else {
                "Rekam Sampel ${idx + 1} (2,5 detik)"
            }
        }

        val pipeLabel = when (pipeStatus) {
            "active" -> "Pipe Aktif"
            "fallback_google" -> "Google Menolak Pipe"
            "unsupported_sdk" -> "Butuh Android 13+"
            "mic_error" -> "Error Mic"
            else -> "Standby"
        }

        val header = buildString {
            append(if (enabled) "Status: VOICE LOCK AKTIF" else "Status: NONAKTIF")
            if (owner != null) {
                val f0Text = if (owner.medianF0 > 0) "${owner.medianF0.toInt()} Hz" else "terkalibrasi"
                append("\nProfil Pemilik Tersimpan (Nada: $f0Text)")
            } else {
                append("\nProfil Pemilik: Belum Tersimpan ($readyCount/3 sampel)")
            }
            append("\nJalur Mic Background: $pipeLabel")
            if (lastCheck.isNotEmpty()) {
                append("\nCek terakhir: $lastCheck")
            }
        }
        tvHeaderStatus.text = header

        btnToggleLock.text = when {
            readyCount == 3 -> "Simpan 3 Sampel & Aktifkan Voice Lock"
            owner != null && enabled -> "Matikan Voice Lock Sementara"
            owner != null && !enabled -> "Aktifkan Kembali Voice Lock"
            else -> "Simpan & Aktifkan Voice Lock ($readyCount/3)"
        }
    }

    @SuppressLint("MissingPermission")
    private fun recordPcmClip(durationMs: Long, onDone: (ShortArray?) -> Unit) {
        Thread {
            val sr = VoicePrintManager.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                onDone(null)
                return@Thread
            }
            val totalSamples = ((sr * durationMs) / 1000L).toInt()
            val result = ShortArray(totalSamples)
            val chunk = ShortArray(512)
            var record: AudioRecord? = null
            try {
                record = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 2, 4096)
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    onDone(null)
                    return@Thread
                }
                record.startRecording()
                var written = 0
                while (written < totalSamples && isRecording) {
                    val toRead = minOf(chunk.size, totalSamples - written)
                    val read = record.read(chunk, 0, toRead)
                    if (read > 0) {
                        System.arraycopy(chunk, 0, result, written, read)
                        written += read
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val v = chunk[i] / 32768.0
                            sumSq += v * v
                        }
                        val rmsPct = (sqrt(sumSq / read) * 320.0).toInt().coerceIn(0, 100)
                        mainHandler.post { progressLevel.progress = rmsPct }
                    } else if (read < 0) {
                        break
                    }
                }
                onDone(if (written >= sr / 2) result.copyOf(written) else null)
            } catch (_: Exception) {
                onDone(null)
            } finally {
                try {
                    record?.stop()
                } catch (_: Exception) {
                }
                try {
                    record?.release()
                } catch (_: Exception) {
                }
            }
        }.start()
    }
}
