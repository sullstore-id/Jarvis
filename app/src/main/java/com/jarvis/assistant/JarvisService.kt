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
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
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
import java.util.Calendar
import java.util.Locale

class JarvisService : Service(), RecognitionListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerIntent: Intent? = null
    private var tts: TextToSpeech? = null

    @Volatile
    private var isSpeaking = false
    private var isListeningCommand = false
    private var lastWakeTriggerTime = 0L
    private var pendingAfterSpeakAction: (() -> Unit)? = null
    private var commandTimeoutRunnable: Runnable? = null
    private var speakingWatchdogRunnable: Runnable? = null

    companion object {
        private const val TAG = "JarvisService"
        private const val CHANNEL_ID = "jarvis_foreground_channel"
        private const val NOTIFICATION_ID = 101
        private const val COMMAND_WINDOW_MS = 8500L
        private const val WAKE_COOLDOWN_MS = 3500L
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
        if (tts == null) {
            initTextToSpeech()
        }
        if (speechRecognizer == null) {
            mainHandler.post {
                initSpeechRecognizer()
                startListeningSafe(300L)
            }
        }
        return START_STICKY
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
            .setContentText("Siap mendengarkan: 'Jarvis bangun' / 'Halo Jarvis'")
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
            }
        }
    }

    private fun finishSpeakingAndResume() {
        cancelSpeakingWatchdog()
        isSpeaking = false
        val action = pendingAfterSpeakAction
        pendingAfterSpeakAction = null
        action?.invoke()
        startListeningSafe(250L)
    }

    private fun speak(
        message: String,
        enterCommandModeAfter: Boolean,
        onFinished: (() -> Unit)? = null
    ) {
        isSpeaking = true
        isListeningCommand = enterCommandModeAfter
        pendingAfterSpeakAction = onFinished

        if (enterCommandModeAfter) {
            scheduleCommandTimeout()
        } else {
            cancelCommandTimeout()
        }

        scheduleSpeakingWatchdog()
        val params = Bundle()
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, params, "JARVIS_REPLY_${SystemClock.elapsedRealtime()}")
    }

    private fun scheduleSpeakingWatchdog() {
        cancelSpeakingWatchdog()
        speakingWatchdogRunnable = Runnable {
            if (isSpeaking) {
                finishSpeakingAndResume()
            }
        }
        mainHandler.postDelayed(speakingWatchdogRunnable!!, 4000L)
    }

    private fun cancelSpeakingWatchdog() {
        speakingWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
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
                    if (!isSpeaking) {
                        try {
                            speechRecognizer?.startListening(recognizerIntent)
                        } catch (_: Exception) {
                        }
                    }
                }, 1000L)
            }
        }, delayMs)
    }

    private fun processSpokenText(rawText: String, isFinal: Boolean) {
        val text = rawText.lowercase(Locale("id", "ID")).trim()
        if (text.isEmpty() || isSpeaking) return
        Log.d(TAG, "Terdeteksi (final=$isFinal): $text")

        val now = SystemClock.elapsedRealtime()
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenLockedOrOff = keyguardManager.isKeyguardLocked || !powerManager.isInteractive

        // 0A. Perintah senter langsung (bisa dengan atau tanpa kata "jarvis" untuk matikan senter)
        if (isFinal && text.contains("jarvis") &&
            (text.contains("hidupkan senter") || text.contains("nyalakan senter") || text.contains("buka senter"))
        ) {
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            toggleFlashlight(true)
            return
        }

        if (isFinal && (text.contains("matikan senter") || text.contains("tutup senter"))) {
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            toggleFlashlight(false)
            return
        }

        // 0B. Perintah keluar aplikasi yang menyebut "jarvis"
        if (isFinal && text.contains("jarvis") &&
            (text.contains("keluar aplikasi") ||
                text.contains("keluar dari aplikasi") ||
                text.contains("tutup aplikasi") ||
                text.contains("keluar app"))
        ) {
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            exitCurrentApplication()
            return
        }

        // 0C. Perintah langsung kunci HP yang menyebut "jarvis"
        if (isFinal && text.contains("jarvis") &&
            (text.contains("matikan hp") || text.contains("kunci hp") || text.contains("kunci layar"))
        ) {
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            lockDeviceScreen()
            return
        }

        // 0D. Pertanyaan langsung tentang jam yang menyebut "jarvis"
        if (isFinal && text.contains("jarvis") && (text.contains("jam berapa") || text.contains("pukul berapa"))) {
            lastWakeTriggerTime = now
            cancelCommandTimeout()
            isListeningCommand = false
            tellCurrentTime()
            return
        }

        // 1. Wake-Word saat layar mati / terkunci: "jarvis bangun"
        if (text.contains("jarvis bangun") || text.contains("bangun jarvis")) {
            if (now - lastWakeTriggerTime < WAKE_COOLDOWN_MS) return
            lastWakeTriggerTime = now

            wakeUpDeviceScreen(unlock = false)
            val extraCommand = extractCommandAfterWakeWord(text, listOf("jarvis bangun", "bangun jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Siap tuan", enterCommandModeAfter = false) {
                    executeVoiceCommand(extraCommand)
                }
            } else {
                speak("Siap tuan", enterCommandModeAfter = true)
            }
            return
        }

        // 2. Wake-Word saat layar menyala: "halo jarvis"
        if (text.contains("halo jarvis") || text.contains("hallo jarvis") || text.contains("hai jarvis")) {
            if (now - lastWakeTriggerTime < WAKE_COOLDOWN_MS) return
            lastWakeTriggerTime = now

            if (isScreenLockedOrOff) {
                wakeUpDeviceScreen(unlock = false)
            }
            val extraCommand = extractCommandAfterWakeWord(text, listOf("halo jarvis", "hallo jarvis", "hai jarvis"))
            if (extraCommand.isNotEmpty() && isFinal) {
                speak("Iya tuan", enterCommandModeAfter = false) {
                    executeVoiceCommand(extraCommand)
                }
            } else {
                speak("Iya tuan", enterCommandModeAfter = true)
            }
            return
        }

        // 3. Eksekusi perintah setelah Jarvis menjawab "Siap tuan" / "Iya tuan"
        if (isListeningCommand && isFinal) {
            if (now - lastWakeTriggerTime < 900L) return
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

    private fun toggleFlashlight(turnOn: Boolean) {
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
                    speak("Siap tuan, senter dihidupkan", enterCommandModeAfter = false)
                } else {
                    speak("Senter dimatikan", enterCommandModeAfter = false)
                }
            } else {
                speak("Maaf tuan, senter tidak ditemukan di perangkat ini", enterCommandModeAfter = false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengatur senter: ${e.message}")
            speak("Maaf tuan, gagal mengatur senter", enterCommandModeAfter = false)
        }
    }

    private fun exitCurrentApplication() {
        speak("Sudah tuan", enterCommandModeAfter = false)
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

    private fun lockDeviceScreen() {
        speak("Siap tuan, HP telah dikunci", enterCommandModeAfter = false) {
            val locked = JarvisAccessibilityService.lockScreenNow()
            if (!locked) {
                Log.w(TAG, "Gagal mengunci layar: pastikan Aksesibilitas Jarvis aktif")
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

    private fun executeVoiceCommand(command: String) {
        Log.d(TAG, "Eksekusi perintah: $command")
        when {
            command.contains("hidupkan senter") ||
                command.contains("nyalakan senter") ||
                command.contains("buka senter") -> {
                toggleFlashlight(true)
            }
            command.contains("matikan senter") ||
                command.contains("tutup senter") -> {
                toggleFlashlight(false)
            }
            command.contains("keluar aplikasi") ||
                command.contains("keluar dari aplikasi") ||
                command.contains("tutup aplikasi") ||
                command.contains("keluar app") ||
                command == "keluar" -> {
                exitCurrentApplication()
            }
            command.contains("matikan hp") ||
                command.contains("kunci hp") ||
                command.contains("kunci layar") ||
                command.contains("lock screen") ||
                command.contains("lockscreen") -> {
                lockDeviceScreen()
            }
            command.contains("jam berapa") || command.contains("pukul berapa") || command.contains("sekarang jam") -> {
                tellCurrentTime()
            }
            command.contains("buka hp") ||
                command.contains("buka lockscreen") ||
                command.contains("buka lock screen") ||
                command.contains("buka kunci") ||
                command.contains("buka layar") -> {
                speak("Membuka kunci layar, Tuan", enterCommandModeAfter = false) {
                    wakeUpDeviceScreen(unlock = true)
                }
            }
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
                openRequestedApp(command)
            }
        }
    }

    private fun openRequestedApp(query: String) {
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
                        speak("Membuka $key tuan", enterCommandModeAfter = false)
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
        if (isSpeaking) return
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
        cancelSpeakingWatchdog()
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
