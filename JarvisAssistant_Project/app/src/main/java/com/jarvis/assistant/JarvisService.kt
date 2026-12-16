package com.jarvis.assistant

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Locale

class JarvisService : Service(), RecognitionListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerIntent: Intent? = null
    private var tts: TextToSpeech? = null

    private var isSpeaking = false
    private var isListeningCommand = false
    private var commandTimeoutRunnable: Runnable? = null

    companion object {
        private const val TAG = "JarvisService"
        private const val CHANNEL_ID = "jarvis_foreground_channel"
        private const val NOTIFICATION_ID = 101
        private const val COMMAND_WINDOW_MS = 8500L
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundJarvis()
        initTextToSpeech()
        mainHandler.post {
            initSpeechRecognizer()
            startListeningSafe(300L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundJarvis()
        if (speechRecognizer == null) {
            mainHandler.post {
                initSpeechRecognizer()
                startListeningSafe(300L)
            }
        }
        // START_STICKY memaksa Android menghidupkan ulang service jika terhenti
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Saat aplikasi dihapus/di-swipe dari Recent Apps, otomatis bangkitkan service lagi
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

    private fun startForegroundJarvis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Jarvis Background Assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Menjaga Jarvis tetap aktif mendengarkan panggilan suara"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

        val openAppIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jarvis Aktif")
            .setContentText("Siap mendengarkan: "Jarvis bangun" / "Halo Jarvis"")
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
    }

    private fun initTextToSpeech() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("id", "ID"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
                tts?.setSpeechRate(1.05f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking = true
                        mainHandler.post {
                            try {
                                speechRecognizer?.cancel()
                            } catch (_: Exception) {
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        isSpeaking = false
                        startListeningSafe(250L)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        startListeningSafe(300L)
                    }
                })
            }
        }
    }

    private fun speak(message: String, enterCommandModeAfter: Boolean) {
        isListeningCommand = enterCommandModeAfter
        if (enterCommandModeAfter) {
            scheduleCommandTimeout()
        } else {
            cancelCommandTimeout()
        }

        val params = Bundle()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, params, "JARVIS_REPLY")
    }

    private fun scheduleCommandTimeout() {
        cancelCommandTimeout()
        commandTimeoutRunnable = Runnable {
            isListeningCommand = false
            Log.d(TAG, "Waktu perintah habis, kembali ke mode standby wake-word")
        }
        mainHandler.postDelayed(commandTimeoutRunnable!!, COMMAND_WINDOW_MS)
    }

    private fun cancelCommandTimeout() {
        commandTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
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

        recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
    }

    private fun startListeningSafe(delayMs: Long) {
        mainHandler.postDelayed({
            if (isSpeaking) return@postDelayed
            try {
                if (speechRecognizer == null) {
                    initSpeechRecognizer()
                }
                speechRecognizer?.startListening(recognizerIntent)
            } catch (e: Exception) {
                Log.e(TAG, "Gagal startListening: ${e.message}")
                initSpeechRecognizer()
                mainHandler.postDelayed({
                    try {
                        speechRecognizer?.startListening(recognizerIntent)
                    } catch (_: Exception) {
                    }
                }, 1000L)
            }
        }, delayMs)
    }

    private fun processSpokenText(rawText: String, isFinal: Boolean) {
        val text = rawText.lowercase(Locale("id", "ID")).trim()
        if (text.isEmpty() || isSpeaking) return
        Log.d(TAG, "Terdeteksi (final=$isFinal): $text")

        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenLockedOrOff = keyguardManager.isKeyguardLocked || !powerManager.isInteractive

        // 1. Cek Wake-Word saat layar mati / terkunci: "jarvis bangun"
        if (text.contains("jarvis bangun") || text.contains("bangun jarvis")) {
            wakeUpDeviceScreen()
            val extraCommand = extractCommandAfterWakeWord(text, listOf("jarvis bangun", "bangun jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Siap tuan", enterCommandModeAfter = false)
                mainHandler.postDelayed({ executeVoiceCommand(extraCommand) }, 1200L)
            } else {
                speak("Siap tuan", enterCommandModeAfter = true)
            }
            return
        }

        // 2. Cek Wake-Word saat layar menyala: "halo jarvis"
        if (text.contains("halo jarvis") || text.contains("hallo jarvis") || text.contains("hai jarvis")) {
            if (isScreenLockedOrOff) {
                wakeUpDeviceScreen()
            }
            val extraCommand = extractCommandAfterWakeWord(text, listOf("halo jarvis", "hallo jarvis", "hai jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Iya tuan", enterCommandModeAfter = false)
                mainHandler.postDelayed({ executeVoiceCommand(extraCommand) }, 1100L)
            } else {
                speak("Iya tuan", enterCommandModeAfter = true)
            }
            return
        }

        // 3. Jika Jarvis sedang menunggu perintah setelah menjawab "Siap tuan" / "Iya tuan"
        if (isListeningCommand && isFinal) {
            cancelCommandTimeout()
            isListeningCommand = false
            executeVoiceCommand(text)
        }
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

    private fun wakeUpDeviceScreen() {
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
            }
            startActivity(wakeIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menyalakan layar: ${e.message}")
        }
    }

    private fun executeVoiceCommand(command: String) {
        Log.d(TAG, "Eksekusi perintah: $command")
        when {
            command.startsWith("buka ") || command.contains("buka ") -> {
                val appQuery = command.substringAfter("buka ").trim()
                if (appQuery.isNotEmpty()) {
                    openRequestedApp(appQuery)
                }
            }
            command.contains("tiktok") || command.contains("tik tok") -> openRequestedApp("tiktok")
            command.contains("youtube") -> openRequestedApp("youtube")
            command.contains("whatsapp") || command.contains("wa") -> openRequestedApp("whatsapp")
            command.contains("instagram") -> openRequestedApp("instagram")
            else -> {
                // Coba cocokkan langsung nama aplikasi meskipun user tidak menyebut kata "buka"
                openRequestedApp(command)
            }
        }
    }

    private fun openRequestedApp(query: String) {
        val cleanQuery = query.lowercase(Locale("id", "ID")).trim()

        // Daftar alias aplikasi populer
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

        // 1. Cek daftar alias dulu
        for ((key, packages) in knownPackages) {
            if (cleanQuery.contains(key)) {
                for (pkg in packages) {
                    if (launchPackage(pkg)) {
                        speak("Membuka $key tuan", enterCommandModeAfter = false)
                        return
                    }
                }
            }
        }

        // 2. Cari dinamis ke semua aplikasi terinstal di HP berdasarkan nama labelnya
        val pm = packageManager
        val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        for (appInfo in installedApps) {
            val appLabel = pm.getApplicationLabel(appInfo).toString().lowercase(Locale("id", "ID"))
            if (appLabel.contains(cleanQuery) || cleanQuery.contains(appLabel)) {
                if (launchPackage(appInfo.packageName)) {
                    speak("Membuka $appLabel tuan", enterCommandModeAfter = false)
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
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}

    override fun onError(error: Int) {
        val delay = when (error) {
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 800L
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 200L
            else -> 600L
        }
        startListeningSafe(delay)
    }

    override fun onResults(results: Bundle?) {
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            processSpokenText(matches[0], isFinal = true)
        }
        if (!isSpeaking) {
            startListeningSafe(250L)
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        if (!matches.isNullOrEmpty()) {
            processSpokenText(matches[0], isFinal = false)
        }
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        cancelCommandTimeout()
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
