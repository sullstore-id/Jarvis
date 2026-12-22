package com.jarvis.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.Equalizer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.OutputStream
import java.util.Calendar
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class JarvisService : Service(), RecognitionListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerIntent: Intent? = null
    private var tts: TextToSpeech? = null
    private var defaultVoiceBackup: Voice? = null
    private var lastAppliedPersonaMode: AssistantPersona.Mode? = null
    private var jarvisAudioSessionId: Int = AudioManager.ERROR
    private var jarvisEqualizer: Equalizer? = null

    @Volatile
    private var isSpeaking = false
    private var isListeningCommand = false
    private var isServiceInitialized = false
    private var isScreenStateReceiverRegistered = false
    private var lastWakeTriggerTime = 0L
    private var lastMediaTriggerTime = 0L
    private var lastListenStartTime = 0L
    private var guardAuthenticatedUntilMs = 0L
    private var pendingAfterSpeakAction: (() -> Unit)? = null
    private var commandTimeoutRunnable: Runnable? = null
    private var speakingWatchdogRunnable: Runnable? = null
    private var startListenRunnable: Runnable? = null
    private var pendingLockRunnable: Runnable? = null
    private var isTtsReady = false
    private var pendingSpecialDaySpeech: String? = null

    // Antrean perintah berantai yang menunggu langkah sebelumnya benar-benar selesai
    private val chainQueue = mutableListOf<String>()
    private var isChainActive = false
    private var chainStepRunnable: Runnable? = null
    private var chainWatchdogRunnable: Runnable? = null
    private var chainGeneration = 0
    private var currentChainStepSpoke = false
    private var currentChainStepWaitsExternal = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    cancelLocalChain()
                    cancelPendingLock()
                    cancelCommandTimeout()
                    isListeningCommand = false
                    guardAuthenticatedUntilMs = 0L
                    WhatsAppChatManager.clearPendingPrompt()
                    NotificationReplyManager.clearPendingReply()
                    DynamicBarController.hideImmediate()
                    GuardShieldController.onScreenOff()
                }
                Intent.ACTION_SCREEN_ON -> {
                    GuardShieldController.onScreenOn(this@JarvisService)
                }
                Intent.ACTION_USER_PRESENT -> {
                    GuardShieldController.onUserPresent()
                }
            }
        }
    }

    private val ringBufferSize = VoicePrintManager.SAMPLE_RATE * 3
    private val ringBuffer = ShortArray(ringBufferSize)
    private var ringWritePos = 0
    private var ringFilled = false
    private val ringLock = Any()

    private val pipeLock = Any()
    private var currentReadFd: ParcelFileDescriptor? = null
    private var pipeOutputStream: OutputStream? = null

    @Volatile
    private var isAudioLoopRunning = false
    private var audioThread: Thread? = null
    private var useAudioPipe = false
    private var pipeErrorCount = 0

    companion object {
        private const val TAG = "JarvisService"
        private const val CHANNEL_ID = "jarvis_foreground_channel"
        private const val NOTIFICATION_ID = 101
        private const val COMMAND_WINDOW_MS = 9500L
        private const val GUARD_AUTH_WINDOW_MS = 12500L
        private const val WAKE_COOLDOWN_MS = 3500L
        private const val MEDIA_COOLDOWN_MS = 900L
        private const val MAX_PIPE_ERRORS = 8

        private const val CHAIN_GREETING_GAP_MS = 250L
        private const val CHAIN_SPEECH_GAP_MS = 450L
        private const val CHAIN_EXTERNAL_TIMEOUT_MS = 15000L

        const val ACTION_REFRESH_PERSONA = "com.jarvis.assistant.ACTION_REFRESH_PERSONA"
        const val ACTION_SPECIAL_DAY_EVENT = "com.jarvis.assistant.ACTION_SPECIAL_DAY_EVENT"

        // Setelan khusus suara J.A.R.V.I.S. (F.R.I.D.A.Y. tidak diubah)
        private const val JARVIS_MALE_TTS_PITCH = 0.90f     // crisp mid-low pria (kisaran 0.86f - 0.95f)
        private const val JARVIS_MALE_TTS_RATE = 0.96f      // tenang & artikulatif (kisaran 0.92f - 1.00f)
        private const val JARVIS_FALLBACK_TTS_PITCH = 0.80f // cadangan bila masih jatuh ke suara bawaan
        private const val JARVIS_FALLBACK_TTS_RATE = 0.94f
        private const val JARVIS_PREFERRED_VOICE_NAME = ""  // opsional: salin name suara pria dari Logcat
        private val TTS_MALE_TOKENS = setOf("male", "pria", "laki", "cowok", "man")
        private val TTS_FEMALE_TOKENS = setOf("female", "wanita", "perempuan", "cewek", "woman")
        private val NON_ALPHA_REGEX = Regex("""[^a-z]+""")

        private val CTRL_WORD_SS_REGEX = Regex("""\bss\b""")
        private val CTRL_WORD_DATA_REGEX = Regex("""\bdata\b""")
        private val CTRL_WORD_ON_REGEX = Regex("""\bon\b""")
        private val CTRL_WORD_OFF_REGEX = Regex("""\boff\b""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val FINDER_VERB_REGEX = Regex("""\b(cari|dimana|di mana|mana|panggil|bunyikan|hilang|ping)\b""")
        private val FINDER_STOP_REGEX = Regex("""\b(stop|berhenti|matikan|diam|ketemu|cukup|udah|sudah)\b""")
        private val GH_AUTO_PASTE_REGEX = Regex("""\b(update|ganti|paste|tempel|timpa|perbarui|ubah|replace)\b""")
        private val GH_OPEN_REGEX = Regex("""\b(buka|cari|edit|lihat|tampilkan|open)\b""")
        private val GH_FILE_CONTEXT_REGEX = Regex("""\b(github|git hub|repo|file|kode|code|script|skrip)\b|\.(kt|java|xml|json|gradle|kts|md|txt)\b""")
        private val GH_CODE_EXT_REGEX = Regex("""\.(kt|java|xml|json|gradle|kts|md|txt)\b""")
        private val GH_SPEED_REGEX = Regex("""\b(santai|pelan|lambat|cepat|ngebut|kencang|normal|sedang)\b""")

        // Regex bantu untuk CommandChain (perintah berantai "dan" / "lalu" / dst.)
        private val LEADING_WAKE_REGEX = Regex(
            """^\s*(?:(?:halo|hallo|hai|hey|hei|oke|ok|ya|eh)[,.:;\s]+)?(?:bangun[,.:;\s]+)?(?:jarvis|jarfiz|jarfis|jarpis|jarvish|javis|friday|fridey|fraiday|feriday)(?:\s+bangun)?\s*[,.:;\-]*\s*""",
            RegexOption.IGNORE_CASE
        )
        private val CHAIN_CANCEL_REGEX = Regex(
            """^batal(?:kan)?(?:\s+perintah|\s+semua|\s+rangkaian)?$""",
            RegexOption.IGNORE_CASE
        )
        private val CHAIN_DATE_COMBO_REGEX = Regex(
            """\b(?:hari\s+dan\s+tanggal|tanggal\s+dan\s+hari)\b""",
            RegexOption.IGNORE_CASE
        )
        private val CHAIN_OTHER_ACTION_REGEX = Regex(
            """\b(senter|wifi|wi-fi|bluetooth|blutut|data|hotspot|pesawat|kecerahan|volume|mute|screenshot|ss|buka|tutup|keluar|kunci|matikan|baterai|batre|jam|pukul|tanggal|hari apa|kirim|telepon|telpon|vc|video call|balas|baca|cari|putar|like|scroll|laptop|github|anti[- ]?scam|mode waspada)\b""",
            RegexOption.IGNORE_CASE
        )
    }

    override fun onCreate() {
        super.onCreate()
        AssistantPersona.syncActiveTheme(this)
        VoicePrintManager.installCrashLogger(this)
        if (!startForegroundJarvis()) return

        registerScreenStateReceiver()
        initTextToSpeech()
        PhoneFinder.setSpeakCallback { teks ->
            mainHandler.post {
                speak(teks, enterCommandModeAfter = false)
            }
        }
        PhoneFinder.startListener(this)
        LanFileShare.setIncomingCallback { file ->
            mainHandler.post {
                val honor = AssistantPersona.getHonorific(this).lowercase(Locale("id", "ID"))
                speak(
                    "Ada file masuk dari ${file.senderName}, $honor: ${file.displayName}. Tekan download untuk menyimpan.",
                    enterCommandModeAfter = false
                )
            }
        }
        LanFileShare.startServer(this)
        SpecialDayManager.scheduleAll(this)
        WeatherManager.prefetchIfStaleOnWifi(this)
        isServiceInitialized = true
        mainHandler.post {
            configureVoiceLockAudioMode()
            initSpeechRecognizer()
            startListeningSafe(450L)
            GuardShieldController.syncMonitoring(this)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AssistantPersona.syncActiveTheme(this)
        if (!startForegroundJarvis()) return START_NOT_STICKY

        registerScreenStateReceiver()
        if (tts == null) {
            initTextToSpeech()
        } else {
            applyTtsVoiceSettings()
        }
        PhoneFinder.setSpeakCallback { teks ->
            mainHandler.post {
                speak(teks, enterCommandModeAfter = false)
            }
        }
        PhoneFinder.startListener(this)
        LanFileShare.setIncomingCallback { file ->
            mainHandler.post {
                val honor = AssistantPersona.getHonorific(this).lowercase(Locale("id", "ID"))
                speak(
                    "Ada file masuk dari ${file.senderName}, $honor: ${file.displayName}. Tekan download untuk menyimpan.",
                    enterCommandModeAfter = false
                )
            }
        }
        LanFileShare.startServer(this)

        if (!isServiceInitialized) {
            isServiceInitialized = true
            mainHandler.post {
                configureVoiceLockAudioMode()
                initSpeechRecognizer()
                startListeningSafe(450L)
            }
        } else if (speechRecognizer == null) {
            mainHandler.post {
                initSpeechRecognizer()
                startListeningSafe(350L)
            }
        }
        GuardShieldController.syncMonitoring(this)
        if (intent?.action == ACTION_SPECIAL_DAY_EVENT) {
            handleSpecialDayTrigger(intent)
        }
        return START_STICKY
    }

    private fun registerScreenStateReceiver() {
        if (isScreenStateReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenStateReceiver, filter)
            }
            isScreenStateReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mendaftarkan screenStateReceiver: ${e.message}")
        }
    }

    private fun unregisterScreenStateReceiver() {
        if (!isScreenStateReceiverRegistered) return
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {
        } finally {
            isScreenStateReceiverRegistered = false
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("jarvis_enabled", true)) {
            val restartIntent = Intent(applicationContext, RestartReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                applicationContext,
                202,
                restartIntent,
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 1000L,
                pendingIntent
            )
            sendBroadcast(restartIntent)
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun startForegroundJarvis(): Boolean {
        return try {
            val displayName = AssistantPersona.getDisplayName(this)
            val wakeHint = AssistantPersona.getWakeHint(this)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Jarvis Background Assistant",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Menjaga asisten tetap aktif mendengarkan panggilan suara"
                    setShowBadge(false)
                }
                val manager = getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(channel)
            }

            val openAppIntent = Intent(this, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                this, 0, openAppIntent, PendingIntent.FLAG_IMMUTABLE
            )

            val modeTag = when {
                GuardModeManager.isEnabled(this) -> " [Mode Waspada]"
                VoicePrintManager.isEnabled(this) -> " [Voice Lock Aktif]"
                else -> ""
            }
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("$displayName Aktif$modeTag")
                .setContentText("Siap mendengarkan: $wakeHint")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            val msg = "FGS Mic gagal: ${e.javaClass.simpleName}: ${e.message}"
            Log.e(TAG, msg)
            VoicePrintManager.saveLastCrash(this, msg)
            stopSelf()
            false
        }
    }

    private fun configureVoiceLockAudioMode() {
        val lockActive = VoicePrintManager.isEnabled(this)
        if (!lockActive) {
            useAudioPipe = false
            pipeErrorCount = 0
            VoicePrintManager.setPipeStatus(this, "off")
            stopAudioEngine()
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            useAudioPipe = false
            VoicePrintManager.setPipeStatus(this, "unsupported_sdk")
            stopAudioEngine()
            return
        }

        val hasMic = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            useAudioPipe = false
            VoicePrintManager.setPipeStatus(this, "mic_error")
            return
        }

        useAudioPipe = true
        pipeErrorCount = 0
        VoicePrintManager.setPipeStatus(this, "active")
        startAudioEngine()
    }

    @SuppressLint("MissingPermission")
    private fun startAudioEngine() {
        if (isAudioLoopRunning) return
        clearRingBuffer()
        isAudioLoopRunning = true

        audioThread = Thread {
            val sr = VoicePrintManager.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                isAudioLoopRunning = false
                useAudioPipe = false
                VoicePrintManager.setPipeStatus(this, "mic_error")
                return@Thread
            }

            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 2, 4096)
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    isAudioLoopRunning = false
                    useAudioPipe = false
                    VoicePrintManager.setPipeStatus(this, "mic_error")
                    return@Thread
                }

                recorder.startRecording()
                val shortBuf = ShortArray(512)
                val byteBuf = ByteArray(shortBuf.size * 2)

                while (isAudioLoopRunning) {
                    val readCount = recorder.read(shortBuf, 0, shortBuf.size)
                    if (readCount > 0) {
                        if (!isSpeaking) {
                            var sumSq = 0.0
                            for (i in 0 until readCount) {
                                val norm = shortBuf[i] / 32768.0
                                sumSq += norm * norm
                            }
                            val rms = sqrt(sumSq / readCount.toDouble())
                            val barLevel = ((rms - 0.012) / 0.16).toFloat().coerceIn(0f, 1f)
                            DynamicBarController.updateAudioLevel(barLevel)

                            writeRingBuffer(shortBuf, readCount)
                            shortsToLittleEndianBytes(shortBuf, readCount, byteBuf)
                            synchronized(pipeLock) {
                                val out = pipeOutputStream
                                if (out != null) {
                                    try {
                                        out.write(byteBuf, 0, readCount * 2)
                                    } catch (_: Exception) {
                                        try {
                                            out.close()
                                        } catch (_: Exception) {
                                        }
                                        pipeOutputStream = null
                                    }
                                }
                            }
                        }
                    } else if (readCount < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error AudioRecord Voice Lock: ${e.message}")
                useAudioPipe = false
                VoicePrintManager.setPipeStatus(this, "mic_error")
            } finally {
                isAudioLoopRunning = false
                closePipeStreams()
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }.apply {
            name = "JarvisVoiceLockAudio"
            isDaemon = true
            start()
        }
    }

    private fun stopAudioEngine() {
        isAudioLoopRunning = false
        closePipeStreams()
        audioThread = null
    }

    private fun createNewAudioPipe(): ParcelFileDescriptor? {
        closePipeStreams()
        return try {
            val pipe = ParcelFileDescriptor.createPipe()
            synchronized(pipeLock) {
                currentReadFd = pipe[0]
                pipeOutputStream = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            }
            pipe[0]
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuat pipe audio: ${e.message}")
            null
        }
    }

    private fun closePipeWriteOnly() {
        synchronized(pipeLock) {
            try {
                pipeOutputStream?.close()
            } catch (_: Exception) {
            }
            pipeOutputStream = null
        }
    }

    private fun closePipeStreams() {
        synchronized(pipeLock) {
            try {
                pipeOutputStream?.close()
            } catch (_: Exception) {
            }
            pipeOutputStream = null
            try {
                currentReadFd?.close()
            } catch (_: Exception) {
            }
            currentReadFd = null
        }
    }

    private fun writeRingBuffer(src: ShortArray, count: Int) {
        synchronized(ringLock) {
            for (i in 0 until count) {
                ringBuffer[ringWritePos] = src[i]
                ringWritePos++
                if (ringWritePos >= ringBufferSize) {
                    ringWritePos = 0
                    ringFilled = true
                }
            }
        }
    }

    private fun clearRingBuffer() {
        synchronized(ringLock) {
            ringWritePos = 0
            ringFilled = false
        }
    }

    private fun audioRingSnapshot(seconds: Float): ShortArray {
        val wantSamples = (VoicePrintManager.SAMPLE_RATE * seconds).toInt().coerceAtMost(ringBufferSize)
        synchronized(ringLock) {
            val available = if (ringFilled) ringBufferSize else ringWritePos
            val count = minOf(wantSamples, available)
            if (count <= 0) return ShortArray(0)
            val out = ShortArray(count)
            var start = ringWritePos - count
            if (start < 0) start += ringBufferSize
            for (i in 0 until count) {
                out[i] = ringBuffer[(start + i) % ringBufferSize]
            }
            return out
        }
    }

    private fun shortsToLittleEndianBytes(src: ShortArray, count: Int, dst: ByteArray) {
        for (i in 0 until count) {
            val s = src[i].toInt()
            dst[i * 2] = (s and 0xFF).toByte()
            dst[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
    }

    private fun verifyCurrentVoice(isPartial: Boolean): Boolean {
        return verifyVoiceWithThreshold(isPartial, thresholdOverride = null)
    }

    private fun verifyVoiceWithThreshold(isPartial: Boolean, thresholdOverride: Int?): Boolean {
        if (!VoicePrintManager.isEnabled(this) && thresholdOverride == null) return true

        if (!useAudioPipe) {
            VoicePrintManager.saveLastCheck(this, "Ditolak: Google tolak jalur Pipe")
            return false
        }

        val ownerProfile = VoicePrintManager.loadOwnerProfile(this) ?: run {
            VoicePrintManager.saveLastCheck(this, "Ditolak: profil belum ada")
            return false
        }

        val pcm = audioRingSnapshot(if (isPartial) 1.6f else 2.2f)
        val testProfile = VoicePrintManager.extractProfile(pcm) ?: run {
            if (!isPartial) {
                VoicePrintManager.saveLastCheck(this, "Ditolak: suara terlalu pelan/pendek")
            }
            return false
        }

        val threshold = thresholdOverride ?: VoicePrintManager.getThreshold(this)
        val result = VoicePrintManager.compareProfiles(ownerProfile, testProfile, threshold)
        val matched = VoicePrintManager.isMatch(result, threshold)

        val f0Text = if (result.testF0 > 0) "${result.testF0.toInt()}Hz" else "non-tonal"
        val verdict = when {
            matched -> "COCOK"
            result.pitchBlocked -> "DITOLAK (Beda Nada)"
            else -> "DITOLAK"
        }
        val info = "${result.score}% ($f0Text vs ${result.ownerF0.toInt()}Hz) -> $verdict"
        VoicePrintManager.saveLastCheck(this, info)
        Log.d(TAG, "Voice Lock (partial=$isPartial, batas=$threshold%): $info")
        return matched
    }

    private fun shouldEnforceVoiceInGuard(): Boolean {
        val mode = GuardModeManager.getAuthMode(this)
        if (mode == GuardModeManager.AuthMode.CODE_ONLY) return false
        if (mode == GuardModeManager.AuthMode.VOICE_ONLY) return true
        return VoicePrintManager.isEnabled(this) &&
            VoicePrintManager.loadOwnerProfile(this) != null
    }

    private fun initJarvisEqualizer() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        if (jarvisEqualizer != null) return
        try {
            if (jarvisAudioSessionId == AudioManager.ERROR) {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                jarvisAudioSessionId = am.generateAudioSessionId()
            }
            if (jarvisAudioSessionId == AudioManager.ERROR) return

            val eq = Equalizer(0, jarvisAudioSessionId)
            val range = eq.bandLevelRange
            if (range != null && range.size >= 2) {
                val minLevel = range[0].toInt()
                val maxLevel = range[1].toInt()
                val bandCount = eq.numberOfBands.toInt()
                for (i in 0 until bandCount) {
                    val band = i.toShort()
                    val hz = eq.getCenterFreq(band) / 1000
                    // Kurangi dentuman bawah, sedikit hangat di baritone bawah, angkat kejelasan vokal atas
                    val targetMb = when {
                        hz < 180 -> -200
                        hz <= 450 -> 200
                        hz <= 1200 -> -150
                        hz <= 6000 -> 280
                        else -> 100
                    }
                    eq.setBandLevel(band, targetMb.coerceIn(minLevel, maxLevel).toShort())
                }
            }
            eq.enabled = (AssistantPersona.activeMode == AssistantPersona.Mode.JARVIS)
            jarvisEqualizer = eq
            Log.d(TAG, "Equalizer suara JARVIS aktif pada sessionId=$jarvisAudioSessionId")
        } catch (e: Exception) {
            Log.w(TAG, "Equalizer TTS tidak didukung di perangkat ini: ${e.message}")
            releaseJarvisEqualizer()
        }
    }

    private fun releaseJarvisEqualizer() {
        try {
            jarvisEqualizer?.release()
        } catch (_: Exception) {
        }
        jarvisEqualizer = null
        jarvisAudioSessionId = AudioManager.ERROR
    }

    private fun applyTtsVoiceSettings() {
        val engine = tts ?: return
        try {
            val currentMode = AssistantPersona.activeMode
            lastAppliedPersonaMode = currentMode

            if (currentMode == AssistantPersona.Mode.JARVIS) {
                val chosenVoice = pickJarvisIndonesianVoice(engine)
                if (chosenVoice != null) {
                    engine.voice = chosenVoice
                    engine.setPitch(JARVIS_MALE_TTS_PITCH)
                    engine.setSpeechRate(JARVIS_MALE_TTS_RATE)
                    Log.d(TAG, "Suara JARVIS aktif: ${chosenVoice.name}")
                } else {
                    val res = engine.setLanguage(Locale("id", "ID"))
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.language = Locale.getDefault()
                    }
                    engine.setPitch(JARVIS_FALLBACK_TTS_PITCH)
                    engine.setSpeechRate(JARVIS_FALLBACK_TTS_RATE)
                    Log.d(TAG, "Suara pria belum terdeteksi otomatis; memakai tuning cadangan JARVIS.")
                }
                jarvisEqualizer?.enabled = true
            } else {
                // Mode F.R.I.D.A.Y. tetap memakai suara & setelan bawaan
                jarvisEqualizer?.enabled = false
                val res = engine.setLanguage(Locale("id", "ID"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.language = Locale.getDefault()
                }
                defaultVoiceBackup?.let { engine.voice = it }
                engine.setPitch(AssistantPersona.getTtsPitch(this))
                engine.setSpeechRate(AssistantPersona.getTtsSpeechRate(this))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengatur suara TTS: ${e.message}")
        }
    }

    private fun pickJarvisIndonesianVoice(engine: TextToSpeech): Voice? {
        val allVoices = try {
            engine.voices
        } catch (_: Exception) {
            null
        } ?: return null

        val idVoices = allVoices.filter { voice ->
            val lang = voice.locale?.language?.lowercase(Locale.ROOT).orEmpty()
            lang == "id" || lang == "in"
        }
        if (idVoices.isEmpty()) return null

        if (JARVIS_PREFERRED_VOICE_NAME.isNotBlank()) {
            val exact = idVoices.firstOrNull {
                it.name.equals(JARVIS_PREFERRED_VOICE_NAME.trim(), ignoreCase = true)
            }
            if (exact != null) return exact
        }

        val maleCandidates = idVoices.filter { voice ->
            val rawMeta = (voice.name + " " + voice.features.orEmpty().joinToString(" "))
                .lowercase(Locale.ROOT)
            val tokens = rawMeta.split(NON_ALPHA_REGEX).filter { it.isNotEmpty() }
            tokens.any { it in TTS_MALE_TOKENS } && tokens.none { it in TTS_FEMALE_TOKENS }
        }

        if (maleCandidates.isNotEmpty()) {
            return maleCandidates.firstOrNull { !it.isNetworkConnectionRequired }
                ?: maleCandidates.first()
        }

        return null
    }

    private fun logAvailableIndonesianVoices(engine: TextToSpeech) {
        try {
            val voices = engine.voices.orEmpty().filter { v ->
                val lang = v.locale?.language?.lowercase(Locale.ROOT).orEmpty()
                lang == "id" || lang == "in"
            }
            Log.d(TAG, "Daftar suara Bahasa Indonesia terpasang (${voices.size}):")
            voices.forEach { v ->
                val mode = if (v.isNetworkConnectionRequired) "online" else "offline"
                Log.d(TAG, " -> name=${v.name} | locale=${v.locale} | $mode | features=${v.features}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membaca daftar suara TTS: ${e.message}")
        }
    }

    private fun initTextToSpeech() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("id", "ID"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
                if (defaultVoiceBackup == null) {
                    defaultVoiceBackup = tts?.voice ?: tts?.defaultVoice
                }
                tts?.let { logAvailableIndonesianVoices(it) }
                initJarvisEqualizer()
                applyTtsVoiceSettings()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking = true
                        mainHandler.post {
                            closePipeWriteOnly()
                            try {
                                speechRecognizer?.cancel()
                            } catch (_: Exception) {
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            finishSpeakingAndResume()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            finishSpeakingAndResume()
                        }
                    }
                })
                mainHandler.post {
                    isTtsReady = true
                    val queuedSpeech = pendingSpecialDaySpeech
                    pendingSpecialDaySpeech = null
                    if (!queuedSpeech.isNullOrBlank()) {
                        playCelebrationChime {
                            speak(queuedSpeech, enterCommandModeAfter = false)
                        }
                    }
                }
            }
        }
    }

    private fun finishSpeakingAndResume() {
        cancelSpeakingWatchdog()
        isSpeaking = false
        clearRingBuffer()
        val action = pendingAfterSpeakAction
        pendingAfterSpeakAction = null
        if (action != null) {
            action.invoke()
        } else if (isChainActive && currentChainStepSpoke) {
            currentChainStepSpoke = false
            if (chainQueue.isEmpty()) {
                finishLocalChain(hideDelayMs = 1800L)
            } else {
                scheduleNextChainStep(chainGeneration, CHAIN_SPEECH_GAP_MS)
            }
            return
        } else if (isListeningCommand) {
            DynamicBarController.show(this, "Mendengarkan...", DynamicBarController.STATE_LISTENING)
        } else if (!PhoneFinder.isRunning()) {
            DynamicBarController.hideWithDelay(1800L)
        }
        if (!isChainActive) {
            startListeningSafe(300L)
        }
    }

    private fun speak(
        message: String,
        enterCommandModeAfter: Boolean,
        onFinished: (() -> Unit)? = null
    ) {
        if (lastAppliedPersonaMode != AssistantPersona.activeMode) {
            applyTtsVoiceSettings()
        }

        if (isChainActive && onFinished == null) {
            currentChainStepSpoke = true
            currentChainStepWaitsExternal = false
            cancelChainStepWatchdog()
        }

        isSpeaking = true
        isListeningCommand = enterCommandModeAfter
        pendingAfterSpeakAction = onFinished
        closePipeWriteOnly()

        DynamicBarController.show(this, message, DynamicBarController.STATE_SPEAKING)

        val watchdogMs = maxOf(5500L, (message.length * 105L).coerceAtMost(18000L))
        if (enterCommandModeAfter) {
            val windowMs = if (GuardModeManager.isEnabled(this)) GUARD_AUTH_WINDOW_MS else COMMAND_WINDOW_MS
            if (GuardModeManager.isEnabled(this)) {
                guardAuthenticatedUntilMs = SystemClock.elapsedRealtime() + windowMs + watchdogMs
            }
            scheduleCommandTimeout(windowMs + watchdogMs)
        } else {
            cancelCommandTimeout()
        }

        scheduleSpeakingWatchdog(watchdogMs)
        val params = Bundle()
        if (AssistantPersona.activeMode == AssistantPersona.Mode.JARVIS &&
            jarvisAudioSessionId != AudioManager.ERROR
        ) {
            params.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, jarvisAudioSessionId)
        }
        val result = tts?.speak(
            message,
            TextToSpeech.QUEUE_FLUSH,
            params,
            "JARVIS_REPLY_${SystemClock.elapsedRealtime()}"
        )
        if (result == null || result == TextToSpeech.ERROR) {
            scheduleSpeakingWatchdog(350L)
        }
    }

    private fun speakActionConfirm(message: String, isFromChain: Boolean) {
        if (!isFromChain) {
            speak(message, enterCommandModeAfter = false)
        } else {
            Log.d(TAG, "[Chain] $message")
        }
    }

    private fun scheduleSpeakingWatchdog(timeoutMs: Long = 5500L) {
        cancelSpeakingWatchdog()
        speakingWatchdogRunnable = Runnable {
            if (isSpeaking) {
                finishSpeakingAndResume()
            }
        }
        mainHandler.postDelayed(speakingWatchdogRunnable!!, timeoutMs)
    }

    private fun cancelSpeakingWatchdog() {
        speakingWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
    }

    private fun scheduleCommandTimeout(timeoutMs: Long = COMMAND_WINDOW_MS) {
        cancelCommandTimeout()
        commandTimeoutRunnable = Runnable {
            isListeningCommand = false
            guardAuthenticatedUntilMs = 0L
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            DynamicBarController.hide()
            Log.d(TAG, "Waktu perintah habis, kembali ke mode standby")
        }
        mainHandler.postDelayed(commandTimeoutRunnable!!, timeoutMs)
    }

    private fun cancelCommandTimeout() {
        commandTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
    }

    private fun cancelPendingLock() {
        pendingLockRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLockRunnable = null
    }

    // ==================== HELPER COMMAND CHAIN (ANTRIAN TUNGGU SELESAI) ====================

    private fun stripWakePhraseForChain(rawText: String): String {
        return rawText.trim().replace(LEADING_WAKE_REGEX, "").trim()
    }

    private fun shouldBypassChain(cleaned: String): Boolean {
        val lower = cleaned.lowercase(Locale("id", "ID"))
        if (CHAIN_DATE_COMBO_REGEX.containsMatchIn(lower)) return true

        val steps = CommandChain.splitSteps(cleaned)
        if (steps.size < 2) return true

        val firstLower = steps[0].lowercase(Locale("id", "ID"))
        val secondLower = steps[1].lowercase(Locale("id", "ID"))

        // Cegah pemecahan pertanyaan cuaca tunggal seperti "apakah hari ini mendung dan hujan?"
        if (WeatherManager.isWeatherCommand(lower) &&
            steps.size == 2 &&
            !CHAIN_OTHER_ACTION_REGEX.containsMatchIn(secondLower)
        ) {
            return true
        }

        // Cegah pemecahan kata kerja tunggal tanpa objek, mis. "cari dan bunyikan hp adek"
        if (firstLower in setOf("cari", "buka", "kirim")) {
            return true
        }

        // Cegah pemecahan 1 perintah GitHub seperti "buka github JarvisService.kt dan paste"
        if (isGitHubCommand(firstLower) &&
            GH_AUTO_PASTE_REGEX.containsMatchIn(secondLower) &&
            !secondLower.contains("senter") &&
            !secondLower.contains("wifi") &&
            !secondLower.contains("data") &&
            !secondLower.contains("bluetooth") &&
            !secondLower.contains("buka ")
        ) {
            return true
        }

        return false
    }

    private fun tryHandleCommandChain(rawCandidate: String): Boolean {
        val cleaned = rawCandidate.trim()
        if (cleaned.isEmpty() || shouldBypassChain(cleaned)) return false

        val steps = CommandChain.splitSteps(cleaned)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (steps.size < 2) return false

        cancelLocalChain()
        chainQueue.addAll(steps)
        isChainActive = true
        val gen = chainGeneration
        val honorLower = AssistantPersona.getHonorific(this).lowercase(Locale("id", "ID"))

        Log.d(TAG, "[Chain] Memulai ${steps.size} langkah berurutan: $steps")
        speak("Baik $honorLower.", enterCommandModeAfter = false) {
            scheduleNextChainStep(gen, CHAIN_GREETING_GAP_MS)
        }
        return true
    }

    private fun scheduleNextChainStep(gen: Int, delayMs: Long) {
        if (gen != chainGeneration || !isChainActive) return
        chainStepRunnable?.let { mainHandler.removeCallbacks(it) }
        chainStepRunnable = Runnable {
            chainStepRunnable = null
            runNextChainStep(gen)
        }
        mainHandler.postDelayed(chainStepRunnable!!, delayMs)
    }

    private fun runNextChainStep(gen: Int) {
        if (gen != chainGeneration || !isChainActive) return
        if (isSpeaking) {
            scheduleNextChainStep(gen, 250L)
            return
        }
        if (chainQueue.isEmpty()) {
            finishLocalChain(hideDelayMs = 1500L)
            return
        }

        val step = chainQueue.removeAt(0)
        currentChainStepSpoke = false
        currentChainStepWaitsExternal = false
        cancelChainStepWatchdog()

        Log.d(TAG, "[Chain] Menjalankan langkah: '$step' (sisa: ${chainQueue.size})")
        executeVoiceCommand(step, isFromChain = true)

        if (gen != chainGeneration || !isChainActive) return

        when {
            currentChainStepWaitsExternal -> {
                scheduleChainStepWatchdog(gen, CHAIN_EXTERNAL_TIMEOUT_MS)
            }
            currentChainStepSpoke -> {
                // Dilanjutkan otomatis oleh finishSpeakingAndResume() tepat setelah onDone TTS
            }
            else -> {
                if (chainQueue.isEmpty()) {
                    finishLocalChain(hideDelayMs = 1200L)
                } else {
                    scheduleNextChainStep(gen, computeNonSpeechStepDelayMs(step))
                }
            }
        }
    }

    private fun advanceChainFromExternal(gen: Int, delayMs: Long) {
        if (gen != chainGeneration || !isChainActive) return
        currentChainStepWaitsExternal = false
        cancelChainStepWatchdog()
        if (chainQueue.isEmpty()) {
            finishLocalChain(hideDelayMs = 1500L)
        } else {
            scheduleNextChainStep(gen, delayMs)
        }
    }

    private fun scheduleChainStepWatchdog(gen: Int, timeoutMs: Long) {
        cancelChainStepWatchdog()
        chainWatchdogRunnable = Runnable {
            chainWatchdogRunnable = null
            if (gen == chainGeneration && isChainActive && currentChainStepWaitsExternal) {
                Log.w(TAG, "[Chain] Watchdog callback eksternal habis, lanjut ke langkah berikutnya.")
                advanceChainFromExternal(gen, 250L)
            }
        }
        mainHandler.postDelayed(chainWatchdogRunnable!!, timeoutMs)
    }

    private fun cancelChainStepWatchdog() {
        chainWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        chainWatchdogRunnable = null
    }

    private fun finishLocalChain(hideDelayMs: Long) {
        chainGeneration++
        chainQueue.clear()
        isChainActive = false
        currentChainStepSpoke = false
        currentChainStepWaitsExternal = false
        chainStepRunnable?.let { mainHandler.removeCallbacks(it) }
        chainStepRunnable = null
        cancelChainStepWatchdog()
        CommandChain.cancel()
        if (!PhoneFinder.isRunning()) {
            DynamicBarController.hideWithDelay(hideDelayMs)
        }
        startListeningSafe(300L)
    }

    private fun cancelLocalChain() {
        chainGeneration++
        chainQueue.clear()
        isChainActive = false
        currentChainStepSpoke = false
        currentChainStepWaitsExternal = false
        chainStepRunnable?.let { mainHandler.removeCallbacks(it) }
        chainStepRunnable = null
        cancelChainStepWatchdog()
        CommandChain.cancel()
    }

    private fun computeNonSpeechStepDelayMs(step: String): Long {
        val lower = step.lowercase(Locale("id", "ID"))
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOff = !pm.isInteractive
        return when {
            isScreenOff && needsWakeBeforePanel(lower) -> 1150L
            lower.startsWith("buka ") ||
                lower.contains("tiktok") ||
                lower.contains("tik tok") ||
                lower.contains("youtube") ||
                lower.contains("whatsapp") ||
                lower.contains("instagram") ||
                lower.contains("chrome") ||
                lower.contains("spotify") -> 1200L
            isControlPanelCommand(lower) -> 700L
            lower.contains("kunci layar") || lower.contains("kunci hp") || lower.contains("matikan hp") -> 650L
            else -> 550L
        }
    }

    private fun initSpeechRecognizer() {
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.e(TAG, "SpeechRecognizer tidak tersedia di perangkat ini")
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(this@JarvisService)
        }

        recognizerIntent = buildBaseRecognizerIntent()
    }

    private fun buildBaseRecognizerIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
    }

    private fun cancelPendingStartListen() {
        startListenRunnable?.let { mainHandler.removeCallbacks(it) }
        startListenRunnable = null
    }

    private fun startListeningSafe(delayMs: Long) {
        cancelPendingStartListen()
        startListenRunnable = Runnable {
            startListenRunnable = null
            if (isSpeaking || isChainActive) return@Runnable
            try {
                if (speechRecognizer == null) {
                    initSpeechRecognizer()
                }
                val intent = buildBaseRecognizerIntent()
                if (useAudioPipe && isAudioLoopRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val readFd = createNewAudioPipe()
                    if (readFd != null) {
                        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
                        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoicePrintManager.SAMPLE_RATE)
                    }
                }
                recognizerIntent = intent
                lastListenStartTime = SystemClock.elapsedRealtime()
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Gagal startListening: ${e.message}")
                closePipeStreams()
                initSpeechRecognizer()
                startListeningSafe(1000L)
            }
        }
        mainHandler.postDelayed(startListenRunnable!!, delayMs)
    }

    private fun isFinderStopPhrase(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        return FINDER_STOP_REGEX.containsMatchIn(lower)
    }

    private fun firstIndexOfAny(text: String, vararg words: String): Int {
        var best = Int.MAX_VALUE
        for (w in words) {
            val idx = text.indexOf(w)
            if (idx in 0 until best) best = idx
        }
        return best
    }

    private fun isAddressedToOtherPersonaForFinder(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        val hasFindOrStop = FINDER_VERB_REGEX.containsMatchIn(lower) ||
            FINDER_STOP_REGEX.containsMatchIn(lower)
        if (!hasFindOrStop) return false

        val mentionsJarvis = lower.contains("jarvis") || lower.contains("jarfiz") || lower.contains("jarpis")
        val mentionsFriday = lower.contains("friday") || lower.contains("fridey") || lower.contains("fraiday")
        if (!mentionsJarvis || !mentionsFriday) return false

        val jarvisIdx = firstIndexOfAny(lower, "jarvis", "jarfiz", "jarpis")
        val fridayIdx = firstIndexOfAny(lower, "friday", "fridey", "fraiday")
        return when (AssistantPersona.activeMode) {
            AssistantPersona.Mode.FRIDAY -> jarvisIdx < fridayIdx
            AssistantPersona.Mode.JARVIS -> fridayIdx < jarvisIdx
        }
    }

    private fun shouldInvokePhoneFinder(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        val hasFind = FINDER_VERB_REGEX.containsMatchIn(lower)
        val hasStop = FINDER_STOP_REGEX.containsMatchIn(lower) && (
            lower.contains("cari") ||
                lower.contains("alarm") ||
                lower.contains("ketemu") ||
                lower.contains("diam") ||
                lower.contains("matikan")
            )
        if (!hasFind && !hasStop) return false

        if (lower.contains("terjemah") || lower.contains("translate") || lower.contains("arti kata")) {
            return false
        }

        val mentionsJarvis = lower.contains("jarvis") || lower.contains("jarfiz") || lower.contains("jarpis")
        val mentionsFriday = lower.contains("friday") || lower.contains("fridey") || lower.contains("fraiday")
        val mentionsOther = lower.contains("hp satu") ||
            lower.contains("hp satunya") ||
            lower.contains("hp kedua") ||
            lower.contains("hp lain")

        if (mentionsOther) return true

        return when (AssistantPersona.activeMode) {
            AssistantPersona.Mode.FRIDAY -> mentionsJarvis
            AssistantPersona.Mode.JARVIS -> mentionsFriday
        }
    }

    private fun isCloseGitHubPanelCommand(lower: String): Boolean {
        return (lower.contains("tutup") || lower.contains("hilangkan") || lower.contains("sembunyi")) &&
            (lower.contains("panel github") ||
                lower.contains("tombol github") ||
                lower.contains("panel paste") ||
                lower.contains("navigasi github") ||
                lower.contains("bot github") ||
                lower.contains("panel buat file"))
    }

    private fun isGitHubCommand(rawText: String): Boolean {
        val cmd = rawText.lowercase(Locale("id", "ID")).trim()
        if (cmd.isEmpty()) return false

        if (GitHubCreateBot.isCreateCommand(cmd)) return true

        if (isCloseGitHubPanelCommand(cmd)) return true
        if ((cmd.contains("buka") || cmd.contains("munculkan") || cmd.contains("tampilkan")) &&
            (cmd.contains("panel github") || cmd.contains("tombol github") || cmd.contains("panel paste"))
        ) {
            return true
        }

        if (cmd.contains("kecepatan") &&
            (cmd.contains("paste") || cmd.contains("github") || cmd.contains("git hub")) &&
            GH_SPEED_REGEX.containsMatchIn(cmd)
        ) {
            return true
        }

        val wantsAutoPaste = GH_AUTO_PASTE_REGEX.containsMatchIn(cmd)
        val wantsOpen = GH_OPEN_REGEX.containsMatchIn(cmd)
        if (!wantsAutoPaste && !wantsOpen) return false
        if (!GH_FILE_CONTEXT_REGEX.containsMatchIn(cmd)) return false

        val isExplicitGithub = cmd.contains("github") || cmd.contains("git hub") || cmd.contains("repo")
        val hasCodeHint = cmd.contains("kode") || cmd.contains("code") ||
            GH_CODE_EXT_REGEX.containsMatchIn(cmd) ||
            cmd.contains("titik kt") || cmd.contains("dot kt") ||
            cmd.contains("titik xml") || cmd.contains("dot xml") ||
            cmd.contains("phone finder") || cmd.contains("phonefinder") ||
            cmd.contains("jarvis service") || cmd.contains("jarvisservice") ||
            cmd.contains("android manifest") || cmd.contains("androidmanifest")
        return isExplicitGithub || hasCodeHint
    }

    private fun handleGitHubVoiceCommand(
        rawText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!isGitHubCommand(lower)) return false

        if (isScreenLockedOrOff && !isCloseGitHubPanelCommand(lower)) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya tuan sebelum membuka GitHub.", enterCommandModeAfter = false)
            return true
        }

        if (GitHubCreateBot.handleVoiceCommand(this, rawText) { msg ->
                mainHandler.post {
                    speakActionConfirm(msg, isFromChain)
                }
            }
        ) {
            return true
        }

        return GitHubCodeHelper.handleVoiceCommand(this, rawText) { msg ->
            mainHandler.post {
                speakActionConfirm(msg, isFromChain)
            }
        }
    }

    private fun handleFileShareVoiceCommand(
        rawText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!LanFileShare.isFileShareCommand(lower)) return false

        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya sebelum berbagi file.", enterCommandModeAfter = false)
            return true
        }

        if (LanFileShare.isShareScreenOpen && LanFileShare.hasSelectedFile() && LanFileShare.isSendNowPhrase(lower)) {
            LanFileShare.triggerVoiceSend(this) { msg ->
                mainHandler.post { speakActionConfirm(msg, isFromChain) }
            }
            return true
        }

        try {
            val intent = Intent(this, FileShareActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka FileShareActivity: ${e.message}")
            speak("Gagal membuka menu berbagi file.", enterCommandModeAfter = false)
            return true
        }

        if (LanFileShare.isIncomingListPhrase(lower)) {
            val count = LanFileShare.getReceivedFiles(this).size
            speakActionConfirm(
                if (count > 0) "Membuka daftar file masuk. Ada $count file." else "Belum ada file masuk.",
                isFromChain
            )
        } else {
            val target = if (AssistantPersona.isFriday(this)) "Jarvis" else "Friday"
            speakActionConfirm(
                "Membuka menu berbagi file ke $target. Pilih file dulu, lalu bilang kirim.",
                isFromChain
            )
        }
        return true
    }

    private fun handleFamilyFinderVoiceCommand(
        rawText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!FamilyFinder.isFamilyFinderCommand(this, lower)) return false

        val gen = chainGeneration
        if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
        }

        val handled = FamilyFinder.handleVoiceCommand(
            context = this,
            rawText = rawText,
            onSpeak = { msg ->
                mainHandler.post { speak(msg, enterCommandModeAfter = false) }
            },
            onOpenSetup = {
                mainHandler.post {
                    if (isScreenLockedOrOff) {
                        wakeUpDeviceScreen(unlock = false)
                        speak("Buka kunci layar dulu sebelum mengatur perangkat keluarga.", enterCommandModeAfter = false)
                    } else {
                        try {
                            val intent = Intent(this, FamilyFinderActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            startActivity(intent)
                            if (isFromChain) {
                                Log.d(TAG, "[Chain] Membuka menu perangkat keluarga.")
                                advanceChainFromExternal(gen, 900L)
                            } else {
                                speak("Membuka menu perangkat keluarga.", enterCommandModeAfter = false)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Gagal membuka FamilyFinderActivity: ${e.message}")
                            speak("Gagal membuka menu perangkat keluarga.", enterCommandModeAfter = false)
                        }
                    }
                }
            }
        )
        if (!handled && isFromChain) {
            currentChainStepWaitsExternal = false
        }
        return handled
    }

    private fun handleAntiScamVoiceCommand(
        rawText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!AntiScamAnalyzer.isAntiScamCommand(lower)) return false

        val gen = chainGeneration
        if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
        }

        val handled = AntiScamAnalyzer.handleVoiceCommand(
            context = this,
            rawText = rawText,
            screenTextProvider = {
                if (isScreenLockedOrOff) {
                    null
                } else {
                    val root = try {
                        JarvisAccessibilityService.instance?.rootInActiveWindow
                    } catch (_: Exception) {
                        null
                    }
                    AntiScamAnalyzer.extractVisibleText(root)
                }
            },
            onSpeak = { msg ->
                mainHandler.post { speak(msg, enterCommandModeAfter = false) }
            },
            onShowBanner = null,
            onOpenMenu = {
                mainHandler.post {
                    if (isScreenLockedOrOff) {
                        wakeUpDeviceScreen(unlock = false)
                        speak("Buka kunci layar dulu sebelum membuka menu Anti-Scam.", enterCommandModeAfter = false)
                    } else {
                        try {
                            val intent = Intent(this, AntiScamActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                            if (isFromChain) {
                                Log.d(TAG, "[Chain] Membuka menu Anti-Scam.")
                                advanceChainFromExternal(gen, 900L)
                            } else {
                                speak("Membuka menu Anti-Scam.", enterCommandModeAfter = false)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Gagal membuka AntiScamActivity: ${e.message}")
                            speak("Gagal membuka menu Anti-Scam.", enterCommandModeAfter = false)
                        }
                    }
                }
            }
        )
        if (!handled && isFromChain) {
            currentChainStepWaitsExternal = false
        }
        return handled
    }

    private fun handleLaptopBridgeVoiceCommand(
        rawText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!LaptopBridge.isLaptopCommand(lower)) return false

        val gen = chainGeneration
        if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
        }

        val handled = LaptopBridge.handleVoiceCommand(
            context = this,
            rawText = rawText,
            onSpeak = { msg ->
                mainHandler.post { speak(msg, enterCommandModeAfter = false) }
            },
            onOpenMenu = { focusAction ->
                mainHandler.post {
                    if (isScreenLockedOrOff) {
                        wakeUpDeviceScreen(unlock = false)
                        speak("Buka kunci layar dulu sebelum membuka menu laptop.", enterCommandModeAfter = false)
                    } else {
                        try {
                            val intent = Intent(this, LaptopBridgeActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                if (focusAction != null) putExtra("FOCUS_ACTION", focusAction)
                            }
                            startActivity(intent)
                            if (isFromChain) {
                                Log.d(TAG, "[Chain] Membuka menu laptop.")
                                advanceChainFromExternal(gen, 900L)
                            } else if (focusAction == null) {
                                speak("Membuka menu sambungan laptop.", enterCommandModeAfter = false)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Gagal membuka LaptopBridgeActivity: ${e.message}")
                            speak("Gagal membuka menu laptop.", enterCommandModeAfter = false)
                        }
                    }
                }
            }
        )
        if (!handled && isFromChain) {
            currentChainStepWaitsExternal = false
        }
        return handled
    }

    private fun handleWeatherVoiceCommand(
        rawText: String,
        isFromChain: Boolean = false
    ): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!WeatherManager.isWeatherCommand(lower)) return false

        val gen = chainGeneration
        if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
        }

        val handled = WeatherManager.handleVoiceCommand(
            context = this,
            rawText = rawText
        ) { reply ->
            mainHandler.post {
                if (isFromChain && gen != chainGeneration) return@post
                speak(reply, enterCommandModeAfter = false)
            }
        }
        if (!handled && isFromChain) {
            currentChainStepWaitsExternal = false
        }
        return handled
    }

    private fun handleSpecialDayTrigger(intent: Intent) {
        val title = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_TITLE) ?: "Hari Spesial!"
        val dateLabel = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_DATE_LABEL) ?: ""
        val speech = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_SPEECH) ?: ""
        if (speech.isBlank()) return

        cancelLocalChain()
        cancelCommandTimeout()
        cancelPendingStartListen()
        isListeningCommand = false
        closePipeWriteOnly()
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }

        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "JarvisAssistant:SpecialDayServiceWake"
            )
            wl.acquire(6000L)
        } catch (_: Exception) {
        }

        SpecialDayManager.launchCelebrationUI(
            context = this,
            title = title,
            dateLabel = dateLabel,
            speech = speech,
            autoSpeakFallback = false
        )

        if (isTtsReady && tts != null) {
            playCelebrationChime {
                speak(speech, enterCommandModeAfter = false)
            }
        } else {
            pendingSpecialDaySpeech = speech
        }
    }

    private fun playCelebrationChime(onDone: () -> Unit) {
        Thread {
            var track: AudioTrack? = null
            try {
                val sampleRate = 22050
                val notes = doubleArrayOf(523.25, 659.25, 783.99, 1046.50) // C5-E5-G5-C6
                val noteSamples = (sampleRate * 0.14).toInt()
                val totalSamples = noteSamples * notes.size + (sampleRate * 0.25).toInt()
                val pcm = ShortArray(totalSamples)

                for (n in notes.indices) {
                    val freq = notes[n]
                    val start = n * noteSamples
                    val dur = if (n == notes.lastIndex) {
                        noteSamples + (sampleRate * 0.25).toInt()
                    } else {
                        (noteSamples * 1.4).toInt()
                    }
                    for (i in 0 until dur) {
                        val idx = start + i
                        if (idx >= totalSamples) break
                        val t = i.toDouble() / sampleRate
                        val attack = (i / (sampleRate * 0.015)).coerceIn(0.0, 1.0)
                        val decay = exp(-4.5 * (i.toDouble() / dur))
                        val wave = sin(2.0 * Math.PI * freq * t) + 0.25 * sin(4.0 * Math.PI * freq * t)
                        val mixed = pcm[idx].toInt() + (wave * attack * decay * 9000.0).toInt()
                        pcm[idx] = mixed.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                }

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                track = AudioTrack(
                    attrs,
                    format,
                    maxOf(minBuf, pcm.size * 2),
                    AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((totalSamples * 1000L / sampleRate) + 40L)
            } catch (e: Exception) {
                Log.w(TAG, "Chime dilewati: ${e.message}")
            } finally {
                try {
                    track?.stop()
                    track?.release()
                } catch (_: Exception) {
                }
                mainHandler.post { onDone() }
            }
        }.start()
    }

    private fun processSpokenText(rawText: String, isFinal: Boolean) {
        val rawTrimmed = rawText.trim()
        if (rawTrimmed.isEmpty() || isSpeaking) return

        // Normalisasi satu pintu berdasarkan persona aktif (Jarvis / Friday)
        val norm = AssistantPersona.normalizeForActiveMode(this, rawTrimmed)
        val text = norm.lower
        val honor = AssistantPersona.getHonorific(this)
        Log.d(TAG, "Terdeteksi [${AssistantPersona.activeMode.id}] (final=$isFinal, wake=${norm.hasWakeWord}): $rawTrimmed")

        // Jika HP ini sedang nyahut dipanggil HP satunya, hentikan langsung saat user bilang "ketemu"/"stop"
        if (isFinal && PhoneFinder.isRunning() && isFinderStopPhrase(rawTrimmed)) {
            cancelLocalChain()
            cancelCommandTimeout()
            isListeningCommand = false
            PhoneFinder.stop(this) { teks ->
                mainHandler.post {
                    speak(teks, enterCommandModeAfter = false)
                }
            }
            return
        }

        val now = SystemClock.elapsedRealtime()
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOff = !powerManager.isInteractive
        val isScreenLockedOrOff = keyguardManager.isKeyguardLocked || isScreenOff

        // ========== GERBANG MODE WASPADA (GHOST MODE) ==========
        if (GuardModeManager.isEnabled(this)) {
            handleGuardModeSpokenText(norm.raw, text, norm.hasWakeWord, isFinal, now, isScreenOff, isScreenLockedOrOff)
            return
        }

        // 0-CHAIN-CANCEL. Pembatalan cepat rangkaian perintah berantai
        if (isFinal && norm.hasWakeWord) {
            val stripped = stripWakePhraseForChain(norm.raw)
            if (CHAIN_CANCEL_REGEX.matches(stripped)) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                isListeningCommand = false
                cancelLocalChain()
                speak("Rangkaian perintah dibatalkan.", enterCommandModeAfter = false)
                return
            }
        }

        // 0-CHAIN. Perintah berantai ("dan", "lalu", "terus", "kemudian", "habis itu", "setelah itu")
        // Dicek sebelum 0-GH..0F agar "halo jarvis, buka kunci dan buka tiktok" tidak terpotong oleh blok 0.
        if (isFinal && norm.hasWakeWord && !isAddressedToOtherPersonaForFinder(rawTrimmed)) {
            val chainCandidate = stripWakePhraseForChain(norm.raw)
            if (!shouldBypassChain(chainCandidate)) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                if (tryHandleCommandChain(chainCandidate)) {
                    return
                }
            }
        }

        // 0-GH. Perintah GitHub Auto-Edit & Paste (WAJIB di atas PhoneFinder, AutoSearch & ControlPanel)
        if (isFinal && norm.hasWakeWord && isGitHubCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleGitHubVoiceCommand(norm.raw, isScreenLockedOrOff)) {
                return
            }
        }

        // 0-SHARE. Berbagi file LAN antar J.A.R.V.I.S. <-> F.R.I.D.A.Y.
        if (isFinal && norm.hasWakeWord && LanFileShare.isFileShareCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleFileShareVoiceCommand(norm.raw, isScreenLockedOrOff)) {
                return
            }
        }

        // 0-FAMILY-FINDER. Cari HP/tablet keluarga di Wi-Fi rumah
        if (isFinal && norm.hasWakeWord && FamilyFinder.isFamilyFinderCommand(this, text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleFamilyFinderVoiceCommand(norm.raw, isScreenLockedOrOff)) {
                return
            }
        }

        // 0-ANTI-SCAM. Analisis link & pesan penipuan secara offline
        if (isFinal && norm.hasWakeWord && AntiScamAnalyzer.isAntiScamCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleAntiScamVoiceCommand(norm.raw, isScreenLockedOrOff)) {
                return
            }
        }

        // 0-LAPTOP. Kontrol & sambungan Wi-Fi ke JarvisDesktop (Windows 11)
        if (isFinal && norm.hasWakeWord && LaptopBridge.isLaptopCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleLaptopBridgeVoiceCommand(norm.raw, isScreenLockedOrOff)) {
                return
            }
        }

        // 0-SPECIAL. Tes cepat ucapan & animasi hari spesial
        if (isFinal && norm.hasWakeWord && SpecialDayManager.isPreviewCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            SpecialDayManager.triggerPreviewNow(this)
            return
        }

        // 0-WEATHER. Cek prakiraan cuaca & hujan (hemat baterai, cache offline)
        if (isFinal && norm.hasWakeWord && WeatherManager.isWeatherCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (handleWeatherVoiceCommand(norm.raw)) {
                return
            }
        }

        // 0-FINDER. Cari J.A.R.V.I.S. <-> F.R.I.D.A.Y. lintas 2 HP (WAJIB di atas Auto Search Google)
        if (isFinal) {
            if (isAddressedToOtherPersonaForFinder(rawTrimmed)) {
                return
            }
            if (shouldInvokePhoneFinder(rawTrimmed)) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                if (PhoneFinder.handleVoiceCommand(this, rawTrimmed) { teks ->
                        mainHandler.post {
                            speak(teks, enterCommandModeAfter = false)
                        }
                    }
                ) {
                    return
                }
            }
        }

        // 0-GUARD. Aktifkan Mode Waspada / Buka Pengaturan Mode Waspada langsung
        if (isFinal && norm.hasWakeWord && GuardModeManager.isOpenGuardSetupCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            openGuardSetupScreen()
            return
        }
        if (isFinal && norm.hasWakeWord && GuardModeManager.isActivateGuardCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            activateGuardMode()
            return
        }

        // 0. Perintah Auto Unlock langsung
        if (isFinal && norm.hasWakeWord && isUnlockCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            performVoiceUnlock(isScreenLockedOrOff)
            return
        }

        // 0-LOC. Perintah Kirim Lokasi Cepat
        if (isFinal && norm.hasWakeWord) {
            val locReq = LocationShareManager.parseCommand(text)
            if (locReq != null) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                performLocationShare(locReq, isScreenLockedOrOff)
                return
            }
        }

        // 0-MSG. Cek Pesan Masuk WhatsApp
        if (isFinal && norm.hasWakeWord && NotificationReplyManager.isCheckMessagesCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            isListeningCommand = false
            readIncomingMessages()
            return
        }

        // 0-REPLY. Balas langsung pesan masuk tanpa buka WA
        if (isFinal && norm.hasWakeWord) {
            val replyReq = NotificationReplyManager.parseDirectReplyCommand(norm.raw)
            if (replyReq != null) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                isListeningCommand = false
                handleDirectReplyCommand(replyReq, isScreenLockedOrOff)
                return
            }
        }

        // 0*. Perintah Auto Search langsung
        if (isFinal && norm.hasWakeWord) {
            val searchReq = AutoSearchManager.parseCommand(this, text)
            if (searchReq != null) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                performVoiceSearch(searchReq, isScreenLockedOrOff)
                return
            }
        }

        // 0**. Perintah Kirim Chat WhatsApp otomatis
        if (isFinal && norm.hasWakeWord) {
            val chatRes = WhatsAppChatManager.parseCommand(this, norm.raw)
            if (chatRes != null) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                handleWhatsAppChatResult(chatRes, isScreenLockedOrOff)
                return
            }
        }

        // 0***. Perintah Telepon / Video Call WhatsApp otomatis
        if (isFinal && norm.hasWakeWord) {
            val callReq = WhatsAppCallManager.parseCommand(text)
            if (callReq != null) {
                if (!verifyCurrentVoice(isPartial = false)) return
                lastWakeTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                performWhatsAppCall(callReq, isScreenLockedOrOff)
                return
            }
        }

        // 0****. Perintah Kontrol Video & Auto Scroll
        if (isFinal && norm.hasWakeWord) {
            val mediaCmd = MediaControlManager.parseCommand(text)
            if (mediaCmd != null) {
                if (now - lastMediaTriggerTime < MEDIA_COOLDOWN_MS) return
                if (!verifyCurrentVoice(isPartial = false)) return
                lastMediaTriggerTime = now
                cancelCommandTimeout()
                WhatsAppChatManager.clearPendingPrompt()
                NotificationReplyManager.clearPendingReply()
                isListeningCommand = false
                performMediaCommand(mediaCmd, isScreenLockedOrOff)
                return
            }
        }

        // 0*****. Perintah Control Panel
        if (isFinal && norm.hasWakeWord && isControlPanelCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            performControlPanelCommand(text, isScreenOff)
            return
        }

        // 0-CALC. Kalkulator Suara, Diskon, Pajak & Split Bill
        if (isFinal && norm.hasWakeWord && VoiceCalculator.isCalculatorCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            if (VoiceCalculator.handleVoiceCommand(this, norm.raw) { reply ->
                    mainHandler.post { speak(reply, enterCommandModeAfter = false) }
                }
            ) {
                return
            }
        }

        // 0A. Perintah cek baterai langsung
        if (isFinal && norm.hasWakeWord && isBatteryCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            tellBatteryStatus()
            return
        }

        // 0B. Perintah cek hari & tanggal langsung
        if (isFinal && norm.hasWakeWord && isDateCommand(text)) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            tellCurrentDate()
            return
        }

        // 0C. Perintah senter langsung
        if (isFinal && norm.hasWakeWord &&
            (text.contains("hidupkan senter") || text.contains("nyalakan senter") || text.contains("buka senter"))
        ) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            toggleFlashlight(true)
            return
        }

        if (isFinal && (text.contains("matikan senter") || text.contains("tutup senter"))) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            toggleFlashlight(false)
            return
        }

        // 0D. Perintah keluar aplikasi
        if (isFinal && norm.hasWakeWord &&
            (text.contains("keluar aplikasi") ||
                text.contains("keluar dari aplikasi") ||
                text.contains("tutup aplikasi") ||
                text.contains("keluar app"))
        ) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            exitCurrentApplication()
            return
        }

        // 0E. Perintah kunci HP
        if (isFinal && norm.hasWakeWord &&
            (text.contains("matikan hp") || text.contains("kunci hp") || text.contains("kunci layar"))
        ) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            lockDeviceScreen()
            return
        }

        // 0F. Pertanyaan jam langsung
        if (isFinal && norm.hasWakeWord && (text.contains("jam berapa") || text.contains("pukul berapa"))) {
            if (!verifyCurrentVoice(isPartial = false)) return
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()
            isListeningCommand = false
            tellCurrentTime()
            return
        }

        // 1. Wake-Word saat layar mati / terkunci: "jarvis bangun" / "friday bangun"
        if (norm.hasWakeWord && (text.contains("jarvis bangun") || text.contains("bangun jarvis"))) {
            if (now - lastWakeTriggerTime < WAKE_COOLDOWN_MS) return
            if (!verifyCurrentVoice(isPartial = !isFinal)) return
            lastWakeTriggerTime = now
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()

            wakeUpDeviceScreen(unlock = false)
            val extraCommand = extractCommandAfterWakeWord(text, listOf("jarvis bangun", "bangun jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Siap ${honor.lowercase(Locale("id", "ID"))}.", enterCommandModeAfter = false) {
                    executeVoiceCommand(extraCommand)
                }
            } else {
                speak("Siap ${honor.lowercase(Locale("id", "ID"))}.", enterCommandModeAfter = true)
            }
            return
        }

        // 2. Wake-Word saat layar menyala: "halo jarvis" / "halo friday"
        if (norm.hasWakeWord &&
            (text.contains("halo jarvis") || text.contains("hallo jarvis") || text.contains("hai jarvis"))
        ) {
            if (now - lastWakeTriggerTime < WAKE_COOLDOWN_MS) return
            if (!verifyCurrentVoice(isPartial = !isFinal)) return
            lastWakeTriggerTime = now
            WhatsAppChatManager.clearPendingPrompt()
            NotificationReplyManager.clearPendingReply()

            if (isScreenLockedOrOff) {
                wakeUpDeviceScreen(unlock = false)
            }
            val extraCommand = extractCommandAfterWakeWord(text, listOf("halo jarvis", "hallo jarvis", "hai jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Iya ${honor.lowercase(Locale("id", "ID"))}.", enterCommandModeAfter = false) {
                    executeVoiceCommand(extraCommand)
                }
            } else {
                speak("Iya ${honor.lowercase(Locale("id", "ID"))}.", enterCommandModeAfter = true)
            }
            return
        }

        // 3. Tampilkan ucapan live & eksekusi perintah setelah asisten menjawab
        if (isListeningCommand) {
            if (now - lastWakeTriggerTime < 900L) return
            if (!isFinal) {
                if (rawTrimmed.length >= 2) {
                    DynamicBarController.updateSubtitle(rawTrimmed)
                }
                return
            }
            if (!verifyCurrentVoice(isPartial = false)) return
            cancelCommandTimeout()
            isListeningCommand = false
            executeVoiceCommand(norm.raw.trim())
        }
    }

    // ==================== FITUR: KIRIM LOKASI CEPAT ====================

    private fun performLocationShare(
        req: LocationShareManager.ShareRequest,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya tuan sebelum mengirim lokasi ke ${req.rawTarget}.", enterCommandModeAfter = false)
            return
        }
        if (!LocationShareManager.hasLocationPermission(this)) {
            speak("Izin lokasi belum aktif, Tuan. Aktifkan lewat menu izin di aplikasi.", enterCommandModeAfter = false)
            return
        }

        when (val resolved = LocationShareManager.resolveTarget(this, req)) {
            is LocationShareManager.ResolveResult.NoContactsPermission -> {
                speak("Izin kontak belum aktif, Tuan. Aktifkan lewat menu izin di aplikasi.", enterCommandModeAfter = false)
            }
            is LocationShareManager.ResolveResult.NotFound -> {
                speak("Maaf tuan, kontak ${resolved.query} tidak ditemukan.", enterCommandModeAfter = false)
            }
            is LocationShareManager.ResolveResult.Found -> {
                val target = resolved.target
                val doShare = {
                    LocationShareManager.shareLocation(
                        context = this,
                        target = target,
                        onStatus = { status ->
                            DynamicBarController.show(this, status, DynamicBarController.STATE_LISTENING)
                        },
                        onDone = { resultMsg ->
                            mainHandler.post {
                                speak(resultMsg, enterCommandModeAfter = false)
                            }
                        }
                    )
                }
                if (isFromChain) {
                    if (isChainActive) currentChainStepWaitsExternal = true
                    Log.d(TAG, "[Chain] Mengirim lokasi ke ${target.displayName}")
                    doShare()
                } else {
                    speak("Siap tuan, mengirim lokasi ke ${target.displayName}.", enterCommandModeAfter = false) {
                        doShare()
                    }
                }
            }
        }
    }

    // ==================== FITUR: BACA & BALAS PESAN WA ====================

    private fun readIncomingMessages() {
        if (!NotificationReplyManager.isAccessGranted(this)) {
            speak(
                "Akses notifikasi belum aktif, Tuan. Aktifkan di menu izin aplikasi.",
                enterCommandModeAfter = false
            )
            return
        }

        val count = NotificationReplyManager.getUnreadCount()
        val latest = NotificationReplyManager.getLatestMessage()
        if (count == 0 || latest == null) {
            NotificationReplyManager.clearPendingReply()
            speak("Belum ada pesan WhatsApp baru, Tuan.", enterCommandModeAfter = false)
            return
        }

        NotificationReplyManager.setPendingReply(latest)
        val preview = NotificationReplyManager.formatForSpeech(latest)
        val replyText = if (count == 1) {
            "Ada pesan dari ${latest.senderLabel}: $preview. Mau dibalas apa, Tuan?"
        } else {
            "Ada $count pesan baru. Yang terbaru dari ${latest.senderLabel}: $preview. Mau dibalas apa, atau bilang berikutnya?"
        }
        speak(replyText, enterCommandModeAfter = true)
    }

    private fun readNextIncomingMessage() {
        val next = NotificationReplyManager.getNextUnreadMessage()
        if (next == null) {
            val latest = NotificationReplyManager.getLatestMessage()
            if (latest != null) {
                NotificationReplyManager.setPendingReply(latest)
                speak("Hanya ada satu pesan itu dari ${latest.senderLabel}, Tuan. Mau dibalas apa?", enterCommandModeAfter = true)
            } else {
                speak("Tidak ada pesan lain, Tuan.", enterCommandModeAfter = false)
            }
            return
        }
        NotificationReplyManager.setPendingReply(next)
        val preview = NotificationReplyManager.formatForSpeech(next)
        speak("Dari ${next.senderLabel}: $preview. Mau dibalas apa, Tuan?", enterCommandModeAfter = true)
    }

    private fun handleDirectReplyCommand(
        req: NotificationReplyManager.DirectReplyRequest,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (!NotificationReplyManager.isAccessGranted(this)) {
            speak("Akses notifikasi belum aktif, Tuan.", enterCommandModeAfter = false)
            return
        }
        val targetMsg = if (!req.targetName.isNullOrEmpty()) {
            NotificationReplyManager.findMessageByName(req.targetName)
        } else {
            NotificationReplyManager.getLatestMessage()
        }
        if (targetMsg == null) {
            speak("Maaf tuan, tidak ada notifikasi pesan yang bisa dibalas.", enterCommandModeAfter = false)
            return
        }
        if (req.replyText.isEmpty()) {
            if (isFromChain) cancelLocalChain()
            NotificationReplyManager.setPendingReply(targetMsg)
            speak("Mau balas apa ke ${targetMsg.senderLabel}, Tuan?", enterCommandModeAfter = true)
            return
        }
        sendReplyToMessage(targetMsg, req.replyText, isScreenLockedOrOff, isFromChain)
    }

    private fun sendReplyToMessage(
        targetMsg: NotificationReplyManager.IncomingMessage,
        replyText: String,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        when (val res = NotificationReplyManager.sendDirectReply(this, targetMsg, replyText)) {
            is NotificationReplyManager.SendResult.SentSilent -> {
                speakActionConfirm("Siap tuan, balasan terkirim ke ${res.senderLabel}.", isFromChain)
            }
            is NotificationReplyManager.SendResult.GroupFallbackUnavailable -> {
                speak(
                    "Maaf tuan, notifikasi grup ${res.groupLabel} sudah tertutup. Balas langsung di WhatsApp ya.",
                    enterCommandModeAfter = false
                )
            }
            is NotificationReplyManager.SendResult.FallbackNeeded -> {
                if (isScreenLockedOrOff) {
                    wakeUpDeviceScreen(unlock = false)
                    speak(
                        "Notifikasi sudah tertutup. Buka kunci layar dulu ya tuan untuk membalas ${res.contactName}.",
                        enterCommandModeAfter = false
                    )
                    return
                }
                val doFallback = {
                    LocationShareManager.sendWhatsAppTextByName(this, res.contactName, res.replyText) { doneMsg ->
                        mainHandler.post {
                            speak(doneMsg, enterCommandModeAfter = false)
                        }
                    }
                }
                if (isFromChain) {
                    if (isChainActive) currentChainStepWaitsExternal = true
                    Log.d(TAG, "[Chain] Notifikasi tertutup, membalas ${res.contactName} lewat WhatsApp")
                    doFallback()
                } else {
                    speak("Notifikasi tertutup, mengirim lewat WhatsApp ke ${res.contactName}.", enterCommandModeAfter = false) {
                        doFallback()
                    }
                }
            }
        }
    }

    // ==================== LOGIKA MODE WASPADA ====================

    private fun handleGuardModeSpokenText(
        rawText: String,
        lowerText: String,
        hasWakeWord: Boolean,
        isFinal: Boolean,
        now: Long,
        isScreenOff: Boolean,
        isScreenLockedOrOff: Boolean
    ) {
        val guardThreshold = GuardModeManager.getVoiceThreshold(this)
        val authMode = GuardModeManager.getAuthMode(this)
        val secretCode = GuardModeManager.getSecretCode(this)

        if (isListeningCommand && now <= guardAuthenticatedUntilMs) {
            if (now - lastWakeTriggerTime < 750L) return
            if (!isFinal) {
                if (rawText.trim().length >= 2) {
                    DynamicBarController.updateSubtitle(rawText.trim())
                }
                return
            }
            if (shouldEnforceVoiceInGuard() &&
                !verifyVoiceWithThreshold(isPartial = false, thresholdOverride = guardThreshold)
            ) {
                cancelCommandTimeout()
                isListeningCommand = false
                guardAuthenticatedUntilMs = 0L
                NotificationReplyManager.clearPendingReply()
                DynamicBarController.hideImmediate()
                return
            }
            cancelCommandTimeout()
            isListeningCommand = false
            guardAuthenticatedUntilMs = 0L
            val stripped = GuardModeManager.stripSecretCode(rawText, secretCode)
            executeVoiceCommand(stripped.ifEmpty { rawText.trim() })
            return
        }

        if (!isFinal) return

        val passed = when (authMode) {
            GuardModeManager.AuthMode.CODE_ONLY -> {
                GuardModeManager.containsSecretCode(rawText, secretCode)
            }
            GuardModeManager.AuthMode.HYBRID -> {
                val hasCode = GuardModeManager.containsSecretCode(rawText, secretCode)
                if (!hasCode) return
                if (shouldEnforceVoiceInGuard()) {
                    verifyVoiceWithThreshold(isPartial = false, thresholdOverride = guardThreshold)
                } else {
                    true
                }
            }
            GuardModeManager.AuthMode.VOICE_ONLY -> {
                if (!hasWakeWord) return
                verifyVoiceWithThreshold(isPartial = false, thresholdOverride = guardThreshold)
            }
        }

        if (!passed) {
            Log.d(TAG, "Mode Waspada menolak input (bungkam).")
            return
        }

        lastWakeTriggerTime = now
        val withoutCode = GuardModeManager.stripSecretCode(rawText, secretCode)
        val remainderLower = withoutCode.lowercase(Locale("id", "ID"))
            .replace("jarvis bangun", " ")
            .replace("bangun jarvis", " ")
            .replace("halo jarvis", " ")
            .replace("hallo jarvis", " ")
            .replace("hai jarvis", " ")
            .replace("jarvis", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim(',', '.', ':', ';', '-', ' ')

        if (remainderLower.isEmpty() || remainderLower == "halo" || remainderLower == "hai" || remainderLower == "bangun") {
            if (isScreenOff || isScreenLockedOrOff) {
                wakeUpDeviceScreen(unlock = false)
            }
            guardAuthenticatedUntilMs = now + GUARD_AUTH_WINDOW_MS
            val reply = if (isScreenOff) "Siap tuan." else "Iya tuan."
            speak(reply, enterCommandModeAfter = true)
            return
        }

        cancelCommandTimeout()
        isListeningCommand = false
        guardAuthenticatedUntilMs = 0L
        executeVoiceCommand(withoutCode.trim())
    }

    private fun activateGuardMode(isFromChain: Boolean = false) {
        GuardModeManager.setEnabled(this, true)
        GuardShieldController.syncMonitoring(this)
        speakActionConfirm("Baik tuan, mode waspada aktif. Perisai sandi siap.", isFromChain)
    }

    private fun deactivateGuardMode(isFromChain: Boolean = false) {
        GuardModeManager.setEnabled(this, false)
        guardAuthenticatedUntilMs = 0L
        GuardShieldController.syncMonitoring(this)
        GuardShieldController.hideShieldImmediate()
        speakActionConfirm("Baik tuan, mode waspada dimatikan.", isFromChain)
    }

    private fun openGuardSetupScreen(isFromChain: Boolean = false) {
        try {
            val intent = Intent(this, GuardShieldSetupActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
            speakActionConfirm("Baik tuan, membuka pengaturan mode waspada.", isFromChain)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka pengaturan mode waspada: ${e.message}")
            speak("Maaf tuan, gagal membuka pengaturan mode waspada.", enterCommandModeAfter = false)
        }
    }

    private fun handleWhatsAppChatResult(
        result: WhatsAppChatManager.ParseResult,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        when (result) {
            is WhatsAppChatManager.ParseResult.NoContactsPermission -> {
                speak("Izin kontak belum aktif, Tuan. Aktifkan lewat menu izin aplikasi.", enterCommandModeAfter = false)
            }
            is WhatsAppChatManager.ParseResult.ContactNotFound -> {
                speak("Maaf tuan, kontak ${result.query} tidak ditemukan.", enterCommandModeAfter = false)
            }
            is WhatsAppChatManager.ParseResult.NeedMessage -> {
                if (isScreenLockedOrOff) {
                    wakeUpDeviceScreen(unlock = false)
                    speak("Buka kunci layar dulu ya tuan sebelum mengirim pesan ke ${result.contact.displayName}.", enterCommandModeAfter = false)
                    return
                }
                if (isFromChain) cancelLocalChain()
                WhatsAppChatManager.setPendingPrompt(result.contact)
                speak("Mau kirim pesan apa ke ${result.contact.displayName}, Tuan?", enterCommandModeAfter = true)
            }
            is WhatsAppChatManager.ParseResult.Ready -> {
                if (isScreenLockedOrOff) {
                    wakeUpDeviceScreen(unlock = false)
                    speak("Buka kunci layar dulu ya tuan sebelum mengirim pesan ke ${result.contact.displayName}.", enterCommandModeAfter = false)
                    return
                }
                val reply = WhatsAppChatManager.sendChat(this, result.contact, result.message)
                speakActionConfirm(reply, isFromChain)
            }
        }
    }

    private fun performControlPanelCommand(
        command: String,
        isScreenOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (isScreenOff && needsWakeBeforePanel(command)) {
            wakeUpDeviceScreen(unlock = false)
            mainHandler.postDelayed({
                if (!isSpeaking || isFromChain) {
                    ControlPanelManager.handleCommand(this, command) { reply ->
                        speakActionConfirm(reply, isFromChain)
                    }
                }
            }, 450L)
            return
        }

        ControlPanelManager.handleCommand(this, command) { reply ->
            speakActionConfirm(reply, isFromChain)
        }
    }

    private fun isControlPanelCommand(rawText: String): Boolean {
        val clean = rawText.lowercase(Locale("id", "ID"))
            .replace("jarvis", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (clean.isEmpty()) return false

        if (clean.contains("buka control panel") || clean.contains("buka panel kontrol") ||
            clean.contains("tarik panel") || clean.contains("buka quick setting") ||
            clean.contains("tutup control panel") || clean.contains("tutup panel kontrol") ||
            clean.contains("tutup panel")
        ) {
            return true
        }

        if (clean.contains("screenshot") || clean.contains("screen shot") ||
            clean.contains("tangkap layar") || clean.contains("foto layar") ||
            CTRL_WORD_SS_REGEX.containsMatchIn(clean)
        ) {
            return true
        }

        val desiredState = detectControlTurnOn(clean)
        if ((clean.contains("senter") || clean.contains("flashlight") || clean.contains("flash")) &&
            desiredState != null
        ) {
            return true
        }

        if (clean.contains("mode getar") || clean.contains("aktifkan getar") ||
            clean.contains("mode senyap") || clean.contains("mode diam") || clean.contains("mode silent") ||
            clean.contains("mode normal") || clean.contains("mode dering") || clean.contains("aktifkan dering")
        ) {
            return true
        }

        if (clean.contains("kecerahan") || clean.contains("brightness") ||
            clean.contains("terangkan layar") || clean.contains("redupkan layar") ||
            clean.contains("gelapkan layar") || clean.contains("layar lebih terang") ||
            clean.contains("layar lebih redup")
        ) {
            return true
        }

        val isVolume = (clean.contains("volume") || clean.contains("volum") ||
            (clean.contains("suara") && !clean.contains("telepon") &&
                !clean.contains("telpon") && !clean.contains("panggilan"))) ||
            clean.contains("bisukan") || clean.contains("mute") || clean.contains("unmute")
        if (isVolume) return true

        if (desiredState != null) {
            if (clean.contains("hotspot") || clean.contains("hospot") ||
                clean.contains("tethering") || clean.contains("penambatan") ||
                clean.contains("mode pesawat") || clean.contains("pesawat") ||
                clean.contains("airplane") || clean.contains("flight mode") ||
                clean.contains("wi-fi") || clean.contains("wifi") ||
                clean.contains("data seluler") || clean.contains("mobile data") ||
                clean.contains("paket data") || clean.contains("cellular") ||
                CTRL_WORD_DATA_REGEX.containsMatchIn(clean) ||
                clean.contains("bluetooth") || clean.contains("blutut") ||
                clean.contains("rotasi") || clean.contains("putar otomatis") || clean.contains("rotate") ||
                clean.contains("lokasi") || clean.contains("location") || clean.contains("gps") ||
                clean.contains("mode gelap") || clean.contains("tema gelap") || clean.contains("dark mode")
            ) {
                return true
            }
        }

        return false
    }

    private fun detectControlTurnOn(clean: String): Boolean? {
        val turnOff = clean.contains("matikan") || clean.contains("matiin") ||
            clean.contains("nonaktifkan") || clean.contains("tutup ") ||
            clean.contains("mati") || CTRL_WORD_OFF_REGEX.containsMatchIn(clean)
        val turnOn = clean.contains("hidupkan") || clean.contains("hidupin") ||
            clean.contains("nyalakan") || clean.contains("nyalain") ||
            clean.contains("aktifkan") || clean.contains("nyala") ||
            CTRL_WORD_ON_REGEX.containsMatchIn(clean)
        return when {
            turnOff && !turnOn -> false
            turnOn && !turnOff -> true
            else -> null
        }
    }

    private fun needsWakeBeforePanel(rawText: String): Boolean {
        val clean = rawText.lowercase(Locale("id", "ID"))
            .replace("jarvis", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return clean.contains("wifi") || clean.contains("wi-fi") ||
            clean.contains("hotspot") || clean.contains("hospot") ||
            clean.contains("tethering") || clean.contains("penambatan") ||
            clean.contains("pesawat") || clean.contains("airplane") ||
            clean.contains("flight mode") || clean.contains("bluetooth") ||
            clean.contains("blutut") || clean.contains("data seluler") ||
            clean.contains("mobile data") || clean.contains("paket data") ||
            clean.contains("cellular") || CTRL_WORD_DATA_REGEX.containsMatchIn(clean) ||
            clean.contains("lokasi") || clean.contains("location") ||
            clean.contains("gps") || clean.contains("mode gelap") ||
            clean.contains("tema gelap") || clean.contains("dark mode") ||
            clean.contains("screenshot") || clean.contains("screen shot") ||
            clean.contains("tangkap layar") || clean.contains("foto layar") ||
            CTRL_WORD_SS_REGEX.containsMatchIn(clean) ||
            clean.contains("control panel") || clean.contains("panel kontrol") ||
            clean.contains("tarik panel") || clean.contains("quick setting") ||
            clean.contains("tutup panel")
    }

    private fun performWhatsAppCall(
        req: WhatsAppCallManager.CallRequest,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya tuan sebelum menelepon ${req.contactName}", enterCommandModeAfter = false)
            return
        }
        val prepared = WhatsAppCallManager.prepareCall(this, req)
        if (isFromChain) {
            Log.d(TAG, "[Chain] ${prepared.replyMessage}")
            DynamicBarController.hideWithDelay(1800L)
            prepared.launchAction?.invoke()
        } else {
            speak(prepared.replyMessage, enterCommandModeAfter = false) {
                DynamicBarController.hideWithDelay(1800L)
                prepared.launchAction?.invoke()
            }
        }
    }

    private fun performMediaCommand(
        cmd: MediaControlManager.MediaCommand,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (cmd.type == MediaControlManager.ActionType.AUTO_SCROLL_OFF) {
            JarvisAccessibilityService.stopAutoScroll()
            speakActionConfirm("Auto scroll dimatikan", isFromChain)
            return
        }

        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya tuan", enterCommandModeAfter = false)
            return
        }

        if (JarvisAccessibilityService.instance == null) {
            speak("Aksesibilitas belum aktif, Tuan", enterCommandModeAfter = false)
            return
        }

        when (cmd.type) {
            MediaControlManager.ActionType.AUTO_SCROLL_SMART -> {
                JarvisAccessibilityService.startAutoScroll(timerSeconds = 0)
                speakActionConfirm("Auto scroll aktif, tunggu video habis", isFromChain)
            }
            MediaControlManager.ActionType.AUTO_SCROLL_TIMER -> {
                JarvisAccessibilityService.startAutoScroll(timerSeconds = cmd.timerSeconds)
                speakActionConfirm("Auto scroll setiap ${cmd.timerSeconds} detik aktif", isFromChain)
            }
            MediaControlManager.ActionType.AUTO_SCROLL_OFF -> {
                JarvisAccessibilityService.stopAutoScroll()
                speakActionConfirm("Auto scroll dimatikan", isFromChain)
            }
            MediaControlManager.ActionType.SCROLL_NEXT -> {
                JarvisAccessibilityService.scrollNext()
                showHudFlash("Video berikutnya")
            }
            MediaControlManager.ActionType.SCROLL_PREV -> {
                JarvisAccessibilityService.scrollPrev()
                showHudFlash("Video sebelumnya")
            }
            MediaControlManager.ActionType.DOUBLE_TAP_LIKE -> {
                JarvisAccessibilityService.likeCurrentVideo()
                showHudFlash("Like!")
            }
            MediaControlManager.ActionType.TOGGLE_PLAY_PAUSE -> {
                JarvisAccessibilityService.togglePlayPauseVideo()
                showHudFlash("Jeda / Putar")
            }
            MediaControlManager.ActionType.OPEN_COMMENTS -> {
                val ok = JarvisAccessibilityService.openCommentsPanel()
                showHudFlash(if (ok) "Membuka komentar" else "Ikon komentar tidak ditemukan")
            }
            MediaControlManager.ActionType.NAV_BACK -> {
                JarvisAccessibilityService.goBack()
                showHudFlash("Kembali")
            }
            MediaControlManager.ActionType.NAV_RECENTS -> {
                JarvisAccessibilityService.openRecents()
                showHudFlash("Aplikasi terbaru")
            }
            MediaControlManager.ActionType.NAV_NOTIFICATIONS -> {
                JarvisAccessibilityService.openNotifications()
                showHudFlash("Panel notifikasi")
            }
        }
    }

    private fun showHudFlash(message: String) {
        DynamicBarController.show(this, message, DynamicBarController.STATE_LISTENING)
        DynamicBarController.hideWithDelay(1000L)
    }

    private fun performVoiceSearch(
        req: AutoSearchManager.SearchRequest,
        isScreenLockedOrOff: Boolean,
        isFromChain: Boolean = false
    ) {
        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
            speak("Buka kunci layar dulu ya tuan sebelum mencari di ${req.displayName}", enterCommandModeAfter = false)
            return
        }
        val reply = AutoSearchManager.executeSearch(this, req)
        speakActionConfirm(reply, isFromChain)
    }

    private fun isUnlockCommand(text: String): Boolean {
        return text.contains("buka kunci") ||
            text.contains("buka hp") ||
            text.contains("buka layar") ||
            text.contains("unlock hp") ||
            text.contains("buka akses") ||
            text.contains("masuk sistem")
    }

    private fun performVoiceUnlock(isScreenLockedOrOff: Boolean, isFromChain: Boolean = false) {
        val cfg = UnlockConfigManager.loadConfig(this)
        if (!cfg.enabled) {
            if (isFromChain) cancelLocalChain()
            speak("Auto unlock belum diaktifkan di pengaturan, Tuan", enterCommandModeAfter = false)
            return
        }
        if (!UnlockConfigManager.hasValidSequence(cfg)) {
            if (isFromChain) cancelLocalChain()
            speak("Titik auto unlock belum diatur, Tuan", enterCommandModeAfter = false)
            return
        }
        if (JarvisAccessibilityService.instance == null) {
            if (isFromChain) cancelLocalChain()
            speak("Aksesibilitas belum aktif, Tuan", enterCommandModeAfter = false)
            return
        }

        if (GuardModeManager.isEnabled(this) && GuardModeManager.isShieldEnabled(this)) {
            GuardShieldController.showShield(this, autoHideAfterMs = 18000L)
        }

        if (isScreenLockedOrOff) {
            wakeUpDeviceScreen(unlock = false)
        }

        val gen = chainGeneration
        if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
        }
        speakActionConfirm("Membuka kunci tuan", isFromChain)

        JarvisAccessibilityService.runAutoUnlock(includeWakeDelay = isScreenLockedOrOff) { ok, msg ->
            Log.d(TAG, "Hasil Auto Unlock: ok=$ok, msg=$msg")
            mainHandler.post {
                if (!ok) {
                    if (isFromChain && gen == chainGeneration) cancelLocalChain()
                    speak("Maaf tuan, layar kunci menolak sentuhan otomatis", enterCommandModeAfter = false)
                } else if (isFromChain && gen == chainGeneration) {
                    advanceChainFromExternal(gen, 750L)
                }
            }
        }
    }

    private fun isBatteryCommand(text: String): Boolean {
        return text.contains("baterai") ||
            text.contains("batre") ||
            text.contains("batrai") ||
            text.contains("batere") ||
            text.contains("daya hp")
    }

    private fun isDateCommand(text: String): Boolean {
        return text.contains("tanggal berapa") ||
            text.contains("hari apa") ||
            text.contains("hari ini tanggal") ||
            text.contains("hari dan tanggal") ||
            text.contains("cek tanggal") ||
            text.contains("bulan apa") ||
            text.contains("tahun berapa")
    }

    private fun tellBatteryStatus() {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1

        if (level < 0 || scale <= 0) {
            speak("Maaf tuan, status baterai tidak terbaca", enterCommandModeAfter = false)
            return
        }

        val pct = (level * 100) / scale
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val reply = when {
            pct >= 100 && isCharging -> "Baterai sudah penuh seratus persen, Tuan"
            isCharging -> "Sisa baterai saat ini $pct persen dan sedang diisi daya, Tuan"
            pct <= 20 -> "Sisa baterai saat ini tinggal $pct persen, Tuan. Sebaiknya segera diisi daya"
            else -> "Sisa baterai saat ini $pct persen, Tuan"
        }
        speak(reply, enterCommandModeAfter = false)
    }

    private fun tellCurrentDate() {
        val cal = Calendar.getInstance()
        val days = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")
        val months = arrayOf(
            "Januari", "Februari", "Maret", "April", "Mei", "Juni",
            "Juli", "Agustus", "September", "Oktober", "November", "Desember"
        )
        val dayName = days[cal.get(Calendar.DAY_OF_WEEK) - 1]
        val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        val monthName = months[cal.get(Calendar.MONTH)]
        val year = cal.get(Calendar.YEAR)

        speak("Hari ini hari $dayName, tanggal $dayOfMonth $monthName $year, Tuan", enterCommandModeAfter = false)
    }

    private fun extractCommandAfterWakeWord(fullText: String, wakeWords: List<String>): String {
        for (w in wakeWords) {
            val idx = fullText.indexOf(w)
            if (idx != -1) {
                val after = fullText.substring(idx + w.length).trim()
                if (after.length >= 4) return after
            }
        }
        return ""
    }

    private fun wakeUpDeviceScreen(unlock: Boolean) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "JarvisAssistant:WakeLock"
            )
            wakeLock.acquire(5000L)

            val wakeIntent = Intent(this, WakeScreenActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("UNLOCK_DEVICE", unlock)
            }
            startActivity(wakeIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menyalakan layar: ${e.message}")
        }
    }

    private fun toggleFlashlight(turnOn: Boolean, isFromChain: Boolean = false) {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var targetCameraId: String? = null
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val lensFacing = chars.get(CameraCharacteristics.LENS_FACING)
                if (hasFlash && lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    targetCameraId = id
                    break
                }
                if (hasFlash && targetCameraId == null) {
                    targetCameraId = id
                }
            }

            if (targetCameraId != null) {
                cameraManager.setTorchMode(targetCameraId, turnOn)
                if (turnOn) {
                    speakActionConfirm("Siap tuan, senter dihidupkan", isFromChain)
                } else {
                    speakActionConfirm("Senter dimatikan", isFromChain)
                }
            } else {
                speak("Maaf tuan, senter tidak ditemukan di perangkat ini", enterCommandModeAfter = false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengatur senter: ${e.message}")
            speak("Maaf tuan, gagal mengatur senter", enterCommandModeAfter = false)
        }
    }

    private fun exitCurrentApplication(isFromChain: Boolean = false) {
        speakActionConfirm("Sudah tuan", isFromChain)
        mainHandler.postDelayed({
            val wentHome = JarvisAccessibilityService.goHome()
            if (!wentHome) {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(homeIntent)
            }
        }, 250L)
    }

    private fun lockDeviceScreen(isFromChain: Boolean = false) {
        cancelPendingLock()
        val doLock = {
            DynamicBarController.hideImmediate()
            cancelPendingLock()
            pendingLockRunnable = Runnable {
                pendingLockRunnable = null
                val locked = JarvisAccessibilityService.lockScreenNow()
                if (!locked) {
                    Log.w(TAG, "Gagal mengunci layar: pastikan Aksesibilitas Jarvis aktif")
                }
            }
            mainHandler.postDelayed(pendingLockRunnable!!, if (isFromChain) 350L else 150L)
        }
        if (isFromChain) {
            doLock()
        } else {
            speak("Siap tuan, HP telah dikunci", enterCommandModeAfter = false) {
                doLock()
            }
        }
    }

    private fun tellCurrentTime() {
        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12

        val timeReply = if (minute == 0) {
            "Sekarang jam $hour12 pas, Tuan"
        } else {
            "Sekarang jam $hour12 lewat $minute menit, Tuan"
        }
        speak(timeReply, enterCommandModeAfter = false)
    }

    private fun executeVoiceCommand(rawCommand: String, isFromChain: Boolean = false) {
        val command = rawCommand.lowercase(Locale("id", "ID")).trim()
        Log.d(TAG, "Eksekusi perintah (chain=$isFromChain): $rawCommand")
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOff = !powerManager.isInteractive
        val isScreenLockedOrOff = keyguardManager.isKeyguardLocked || isScreenOff

        // Lanjutan mode 2 langkah: "Mau dibalas apa, Tuan?"
        val pendingReply = NotificationReplyManager.consumePendingReply(rawCommand)
        if (pendingReply != null) {
            when (pendingReply) {
                is NotificationReplyManager.PendingReplyAction.Cancel -> {
                    speak("Baik tuan, balasan dibatalkan.", enterCommandModeAfter = false)
                }
                is NotificationReplyManager.PendingReplyAction.NextMessage -> {
                    readNextIncomingMessage()
                }
                is NotificationReplyManager.PendingReplyAction.Send -> {
                    sendReplyToMessage(pendingReply.message, pendingReply.replyText, isScreenLockedOrOff)
                }
            }
            return
        }

        // Lanjutan mode 2 langkah: "Mau kirim pesan apa ke [Nama]?"
        val pendingChat = WhatsAppChatManager.consumePendingMessage(rawCommand)
        if (pendingChat != null) {
            val (contact, msg) = pendingChat
            if (msg.isEmpty()) {
                speak("Baik tuan, pengiriman pesan dibatalkan.", enterCommandModeAfter = false)
            } else if (isScreenLockedOrOff) {
                wakeUpDeviceScreen(unlock = false)
                speak("Buka kunci layar dulu ya tuan sebelum mengirim pesan ke ${contact.displayName}.", enterCommandModeAfter = false)
            } else {
                val reply = WhatsAppChatManager.sendChat(this, contact, msg)
                speak(reply, enterCommandModeAfter = false)
            }
            return
        }

        // Pembatalan rangkaian perintah berantai
        if (!isFromChain && CHAIN_CANCEL_REGEX.matches(command)) {
            cancelLocalChain()
            speak("Rangkaian perintah dibatalkan.", enterCommandModeAfter = false)
            return
        }

        // Perintah berantai dari mode dengar ("halo jarvis" -> "Iya tuan" -> "buka kunci dan buka tiktok")
        // maupun dari Mode Waspada
        if (!isFromChain && tryHandleCommandChain(rawCommand)) {
            return
        }

        // Perintah Mode Waspada
        if (GuardModeManager.isOpenGuardSetupCommand(command)) {
            openGuardSetupScreen(isFromChain)
            return
        }
        if (GuardModeManager.isDeactivateGuardCommand(command)) {
            deactivateGuardMode(isFromChain)
            return
        }
        if (GuardModeManager.isActivateGuardCommand(command)) {
            activateGuardMode(isFromChain)
            return
        }

        if (isUnlockCommand(command)) {
            performVoiceUnlock(isScreenLockedOrOff, isFromChain)
            return
        }

        val locReq = LocationShareManager.parseCommand(command)
        if (locReq != null) {
            performLocationShare(locReq, isScreenLockedOrOff, isFromChain)
            return
        }

        if (NotificationReplyManager.isCheckMessagesCommand(command)) {
            readIncomingMessages()
            return
        }
        val replyReq = NotificationReplyManager.parseDirectReplyCommand(rawCommand)
        if (replyReq != null) {
            handleDirectReplyCommand(replyReq, isScreenLockedOrOff, isFromChain)
            return
        }

        if (handleGitHubVoiceCommand(rawCommand, isScreenLockedOrOff, isFromChain)) {
            return
        }

        if (handleFileShareVoiceCommand(rawCommand, isScreenLockedOrOff, isFromChain)) {
            return
        }

        if (handleFamilyFinderVoiceCommand(rawCommand, isScreenLockedOrOff, isFromChain)) {
            return
        }

        if (handleAntiScamVoiceCommand(rawCommand, isScreenLockedOrOff, isFromChain)) {
            return
        }

        if (handleLaptopBridgeVoiceCommand(rawCommand, isScreenLockedOrOff, isFromChain)) {
            return
        }

        if (SpecialDayManager.isPreviewCommand(command)) {
            SpecialDayManager.triggerPreviewNow(this)
            return
        }

        if (handleWeatherVoiceCommand(rawCommand, isFromChain)) {
            return
        }

        if (!isAddressedToOtherPersonaForFinder(rawCommand) && shouldInvokePhoneFinder(rawCommand)) {
            if (PhoneFinder.handleVoiceCommand(this, rawCommand) { teks ->
                    mainHandler.post {
                        speakActionConfirm(teks, isFromChain)
                    }
                }
            ) {
                return
            }
        }

        val searchReq = AutoSearchManager.parseCommand(this, command)
        if (searchReq != null) {
            performVoiceSearch(searchReq, isScreenLockedOrOff, isFromChain)
            return
        }

        val chatRes = WhatsAppChatManager.parseCommand(this, rawCommand)
        if (chatRes != null) {
            handleWhatsAppChatResult(chatRes, isScreenLockedOrOff, isFromChain)
            return
        }

        val callReq = WhatsAppCallManager.parseCommand(command)
        if (callReq != null) {
            performWhatsAppCall(callReq, isScreenLockedOrOff, isFromChain)
            return
        }

        val mediaCmd = MediaControlManager.parseCommand(command)
        if (mediaCmd != null) {
            performMediaCommand(mediaCmd, isScreenLockedOrOff, isFromChain)
            return
        }

        if (isControlPanelCommand(command)) {
            performControlPanelCommand(command, isScreenOff, isFromChain)
            return
        }

        val calcHandled = if (isFromChain && isChainActive) {
            currentChainStepWaitsExternal = true
            val ok = VoiceCalculator.handleVoiceCommand(this, rawCommand) { reply ->
                mainHandler.post { speak(reply, enterCommandModeAfter = false) }
            }
            if (!ok) {
                currentChainStepWaitsExternal = false
            }
            ok
        } else {
            VoiceCalculator.handleVoiceCommand(this, rawCommand) { reply ->
                mainHandler.post { speak(reply, enterCommandModeAfter = false) }
            }
        }
        if (calcHandled) return

        when {
            isBatteryCommand(command) -> tellBatteryStatus()
            isDateCommand(command) -> tellCurrentDate()
            command.contains("hidupkan senter") ||
                command.contains("nyalakan senter") ||
                command.contains("buka senter") -> {
                toggleFlashlight(true, isFromChain)
            }
            command.contains("matikan senter") ||
                command.contains("tutup senter") -> {
                toggleFlashlight(false, isFromChain)
            }
            command.contains("keluar aplikasi") ||
                command.contains("keluar dari aplikasi") ||
                command.contains("tutup aplikasi") ||
                command.contains("keluar app") ||
                command == "keluar" -> {
                exitCurrentApplication(isFromChain)
            }
            command.contains("matikan hp") ||
                command.contains("kunci hp") ||
                command.contains("kunci layar") ||
                command.contains("lock screen") ||
                command.contains("lockscreen") -> {
                lockDeviceScreen(isFromChain)
            }
            command.contains("jam berapa") || command.contains("pukul berapa") || command.contains("sekarang jam") -> {
                tellCurrentTime()
            }
            command.startsWith("buka ") || command.contains("buka ") -> {
                val appQuery = command.substringAfter("buka ").trim()
                if (appQuery.isNotEmpty()) {
                    openRequestedApp(appQuery, isFromChain)
                }
            }
            command.contains("tiktok") || command.contains("tik tok") -> openRequestedApp("tiktok", isFromChain)
            command.contains("youtube") -> openRequestedApp("youtube", isFromChain)
            command.contains("whatsapp") || command.contains("wa") -> openRequestedApp("whatsapp", isFromChain)
            command.contains("instagram") -> openRequestedApp("instagram", isFromChain)
            else -> {
                openRequestedApp(command, isFromChain)
            }
        }
    }

    private fun openRequestedApp(query: String, isFromChain: Boolean = false) {
        val cleanQuery = query.lowercase(Locale("id", "ID")).trim()

        val knownPackages = mapOf(
            "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "tik tok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "youtube" to listOf("com.google.android.youtube"),
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "wa" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "instagram" to listOf("com.instagram.android"),
            "ig" to listOf("com.instagram.android"),
            "facebook" to listOf("com.facebook.katana", "com.facebook.lite"),
            "fb" to listOf("com.facebook.katana", "com.facebook.lite"),
            "telegram" to listOf("org.telegram.messenger"),
            "chrome" to listOf("com.android.chrome"),
            "google" to listOf("com.google.android.googlequicksearchbox"),
            "maps" to listOf("com.google.android.apps.maps"),
            "spotify" to listOf("com.spotify.music"),
            "mobile legends" to listOf("com.mobile.legends"),
            "free fire" to listOf("com.dts.freefireth", "com.dts.freefiremax")
        )

        for ((key, packages) in knownPackages) {
            if (cleanQuery.contains(key)) {
                for (pkg in packages) {
                    if (launchPackage(pkg)) {
                        speakActionConfirm("Membuka $key tuan", isFromChain)
                        return
                    }
                }
            }
        }

        val pm = packageManager
        val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (appInfo in installedApps) {
            val appLabel = pm.getApplicationLabel(appInfo).toString().lowercase(Locale("id", "ID"))
            if (appLabel.contains(cleanQuery) || cleanQuery.contains(appLabel)) {
                if (launchPackage(appInfo.packageName)) {
                    speakActionConfirm("Membuka $appLabel tuan", isFromChain)
                    return
                }
            }
        }

        speak("Maaf tuan, aplikasi $cleanQuery tidak ditemukan", enterCommandModeAfter = false)
    }

    private fun launchPackage(packageName: String): Boolean {
        return try {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                startActivity(launchIntent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka $packageName: ${e.message}")
            false
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}

    override fun onRmsChanged(rmsdB: Float) {
        if (!isSpeaking) {
            val norm = ((rmsdB - 1.0f) / 8.0f).coerceIn(0f, 1f)
            DynamicBarController.updateAudioLevel(norm)
        }
    }

    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}

    override fun onError(error: Int) {
        if (isSpeaking) return
        closePipeWriteOnly()

        val elapsedSinceStart = SystemClock.elapsedRealtime() - lastListenStartTime
        if (useAudioPipe && isAudioLoopRunning && elapsedSinceStart > 150L &&
            (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_AUDIO)
        ) {
            pipeErrorCount++
            if (pipeErrorCount >= MAX_PIPE_ERRORS) {
                Log.w(TAG, "Google App menolak EXTRA_AUDIO_SOURCE, Voice Lock menahan perintah")
                useAudioPipe = false
                VoicePrintManager.setPipeStatus(this, "fallback_google")
                stopAudioEngine()
            }
        }

        val delay = when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 800L
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 250L
            else -> 650L
        }
        startListeningSafe(delay)
    }

    override fun onResults(results: Bundle?) {
        closePipeWriteOnly()
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            pipeErrorCount = 0
            processSpokenText(matches[0], isFinal = true)
        }
        if (!isSpeaking && !isChainActive) {
            startListeningSafe(250L)
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            pipeErrorCount = 0
            processSpokenText(matches[0], isFinal = false)
        }
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        cancelLocalChain()
        JarvisAccessibilityService.stopAutoScroll()
        JarvisAccessibilityService.cancelWhatsAppCall()
        ControlPanelManager.cancelPending()
        WhatsAppChatManager.cancelAll()
        LocationShareManager.cancelAll()
        NotificationReplyManager.clearPendingReply()
        GuardShieldController.onServiceDestroyed()
        PhoneFinder.stop(this)
        PhoneFinder.stopListener()
        PhoneFinder.setSpeakCallback(null)
        LanFileShare.setIncomingCallback(null)
        LanFileShare.stopServer()
        cancelPendingLock()
        cancelPendingStartListen()
        cancelCommandTimeout()
        cancelSpeakingWatchdog()
        isTtsReady = false
        pendingSpecialDaySpeech = null
        unregisterScreenStateReceiver()
        DynamicBarController.hideImmediate()
        stopAudioEngine()
        releaseJarvisEqualizer()
        try {
            speechRecognizer?.destroy()
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
