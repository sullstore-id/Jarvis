package com.jarvis.assistant

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object PhoneFinder {

    const val TARGET_JARVIS = "JARVIS"
    const val TARGET_FRIDAY = "FRIDAY"
    const val TARGET_ALL = "ALL"

    private const val TAG = "PhoneFinder"
    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_SYNC_PIN = "finder_sync_pin"
    private const val DEFAULT_PIN = "7788"

    private const val UDP_PORT = 47777
    private const val PACKET_PREFIX = "JFIND"
    private const val SAMPLE_RATE = 22050

    // Volume setengah (~55%) agar terdengar jelas tanpa mengagetkan
    private const val VOLUME_RATIO = 0.55f

    private const val AUTO_STOP_MS = 30_000L
    private const val ACK_TIMEOUT_MS = 4_000L
    private const val ACK_MIN_SPEAK_DELAY_MS = 2_400L

    private val FIND_VERB_REGEX = Regex("\\b(cari|dimana|di mana|mana|panggil|bunyikan|hilang|ping)\\b")
    private val STOP_VERB_REGEX = Regex("\\b(stop|berhenti|matikan|diam|ketemu|cukup|udah|sudah)\\b")

    // ID unik per proses agar HP pengirim tidak memicu dirinya sendiri
    private val instanceId: String = UUID.randomUUID().toString().take(8)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isAlerting = false

    @Volatile
    private var isListening = false

    @Volatile
    private var speakCallback: ((String) -> Unit)? = null

    @Volatile
    private var pendingAckSpeak: ((String) -> Unit)? = null

    @Volatile
    private var waitingForTarget: String? = null

    @Volatile
    private var lastFindSentMs = 0L

    private var savedAlarmVolume = 0
    private var hasSavedAlarmVolume = false
    private var savedMusicVolume = 0
    private var hasSavedMusicVolume = false

    private var alertLoopThread: Thread? = null
    private var torchThread: Thread? = null
    private var listenerThread: Thread? = null
    private var listenerSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private var autoStopRunnable: Runnable? = null
    private var ackTimeoutRunnable: Runnable? = null
    private var ackSpeakRunnable: Runnable? = null

    fun setSpeakCallback(callback: ((String) -> Unit)?) {
        speakCallback = callback
    }

    fun getSyncPin(context: Context): String {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SYNC_PIN, DEFAULT_PIN)
            ?.trim()
        return if (raw.isNullOrEmpty()) DEFAULT_PIN else raw
    }

    fun setSyncPin(context: Context, pin: String) {
        val cleaned = pin.trim().replace("|", "")
        if (cleaned.isEmpty()) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SYNC_PIN, cleaned)
            .apply()
    }

    fun isRunning(): Boolean = isAlerting

    private fun currentRole(): String {
        return if (AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY) {
            TARGET_FRIDAY
        } else {
            TARGET_JARVIS
        }
    }

    private fun roleSpokenName(role: String): String {
        return when (role.uppercase()) {
            TARGET_FRIDAY -> "Friday"
            TARGET_JARVIS -> "Jarvis"
            else -> "perangkat lain"
        }
    }

    private fun roleBannerName(role: String): String {
        return when (role.uppercase()) {
            TARGET_FRIDAY -> "F.R.I.D.A.Y."
            TARGET_JARVIS -> "J.A.R.V.I.S."
            else -> "perangkat lain"
        }
    }

    private fun hasJarvis(cmd: String): Boolean {
        return cmd.contains("jarvis") || cmd.contains("jarfiz") || cmd.contains("jarpis")
    }

    private fun hasFriday(cmd: String): Boolean {
        return cmd.contains("friday") || cmd.contains("fridey") || cmd.contains("fraiday")
    }

    private fun indexOfFirst(cmd: String, vararg words: String): Int {
        var best = Int.MAX_VALUE
        for (w in words) {
            val idx = cmd.indexOf(w)
            if (idx in 0 until best) best = idx
        }
        return best
    }

    /**
     * Panggil paling atas di pemroses perintah suara.
     * Mengembalikan true jika perintah sudah ditangani PhoneFinder.
     */
    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: ((String) -> Unit)? = null
    ): Boolean {
        val cmd = rawText.lowercase().trim()
        if (cmd.isEmpty()) return false

        val appCtx = context.applicationContext
        val myRole = currentRole()
        val hasStop = STOP_VERB_REGEX.containsMatchIn(cmd)

        // 1. Jika HP ini sedang nyahut, langsung hentikan saat user bilang "ketemu"/"stop"/dll
        if (isAlerting && hasStop) {
            stop(appCtx, onSpeak)
            return true
        }

        val mentionsJarvis = hasJarvis(cmd)
        val mentionsFriday = hasFriday(cmd)
        val mentionsOther = cmd.contains("hp satu") ||
            cmd.contains("hp satunya") ||
            cmd.contains("hp kedua") ||
            cmd.contains("hp lain")

        // Jika dua nama disebut sekaligus (contoh: "friday cari jarvis"),
        // pastikan hanya HP yang dipanggil duluan yang menjalankan perintah.
        if (mentionsJarvis && mentionsFriday) {
            val fridayIdx = indexOfFirst(cmd, "friday", "fridey", "fraiday")
            val jarvisIdx = indexOfFirst(cmd, "jarvis", "jarfiz", "jarpis")
            if (fridayIdx < jarvisIdx && myRole == TARGET_JARVIS) return false
            if (jarvisIdx < fridayIdx && myRole == TARGET_FRIDAY) return false
        }

        val targetRole = when {
            mentionsOther -> TARGET_ALL
            mentionsJarvis && myRole == TARGET_FRIDAY -> TARGET_JARVIS
            mentionsFriday && myRole == TARGET_JARVIS -> TARGET_FRIDAY
            mentionsJarvis && !mentionsFriday -> TARGET_JARVIS
            mentionsFriday && !mentionsJarvis -> TARGET_FRIDAY
            else -> null
        } ?: return false

        // 2. Perintah stop jarak jauh (contoh: "stop cari jarvis", "jarvis ketemu")
        val isStopOther = hasStop && (
            cmd.contains("cari") ||
                cmd.contains("alarm") ||
                cmd.contains("ketemu") ||
                cmd.contains("diam") ||
                cmd.contains("matikan")
            )
        if (isStopOther && targetRole != myRole) {
            sendRemoteStop(appCtx, targetRole, onSpeak)
            return true
        }

        // 3. Perintah cari perangkat lain (contoh: "friday cari jarvis" / "cari jarvis")
        if (FIND_VERB_REGEX.containsMatchIn(cmd)) {
            if (targetRole == myRole) {
                // Kalau salah sebut nama sendiri, tetap jawab sopan tanpa broadcast ke diri sendiri
                val speaker = onSpeak ?: speakCallback
                mainHandler.post { speaker?.invoke("Saya di sini, tuan.") }
                return true
            }
            sendRemoteFind(appCtx, targetRole, onSpeak)
            return true
        }

        return false
    }

    /**
     * Kirim sinyal pencarian ke HP lain di Wi-Fi / Hotspot yang sama.
     */
    fun sendRemoteFind(
        context: Context,
        targetRole: String,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val normTarget = targetRole.uppercase()
        val spokenTarget = roleSpokenName(normTarget)
        val bannerTarget = roleBannerName(normTarget)
        val pin = getSyncPin(appCtx)
        val senderRole = currentRole()
        val payload = "$PACKET_PREFIX|FIND|$normTarget|$pin|$senderRole|$instanceId"

        startListener(appCtx)
        val cb = onSpeak ?: speakCallback
        pendingAckSpeak = cb
        waitingForTarget = normTarget
        lastFindSentMs = SystemClock.uptimeMillis()

        cancelAckSpeak()
        DynamicBarController.show(
            appCtx,
            "Mencari $bannerTarget...",
            DynamicBarController.STATE_SPEAKING,
            forceIgnoreToggle = true
        )
        mainHandler.post { cb?.invoke("Baik tuan, sedang mencari $spokenTarget.") }

        cancelAckTimeout()
        ackTimeoutRunnable = Runnable {
            val missing = waitingForTarget ?: return@Runnable
            val missSpoken = roleSpokenName(missing)
            val missBanner = roleBannerName(missing)
            waitingForTarget = null
            pendingAckSpeak = null
            DynamicBarController.updateSubtitle("$missBanner tidak merespons.")
            DynamicBarController.hideWithDelay(3500L)
            mainHandler.post {
                cb?.invoke("$missSpoken belum merespons, tuan. Pastikan kedua HP di Wi-Fi atau hotspot yang sama.")
            }
        }
        mainHandler.postDelayed(ackTimeoutRunnable!!, ACK_TIMEOUT_MS)

        Thread {
            sendBroadcastBursts(payload)
        }.apply {
            name = "PhoneFinder-SendFind"
            isDaemon = true
            start()
        }
    }

    /**
     * Kirim perintah berhenti ke HP lain yang sedang menyahut.
     */
    fun sendRemoteStop(
        context: Context,
        targetRole: String,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val normTarget = targetRole.uppercase()
        val spokenTarget = roleSpokenName(normTarget)
        val bannerTarget = roleBannerName(normTarget)
        val pin = getSyncPin(appCtx)
        val senderRole = currentRole()
        val payload = "$PACKET_PREFIX|STOP|$normTarget|$pin|$senderRole|$instanceId"

        cancelAckTimeout()
        cancelAckSpeak()
        waitingForTarget = null
        pendingAckSpeak = null

        DynamicBarController.show(
            appCtx,
            "Menghentikan $bannerTarget...",
            DynamicBarController.STATE_IDLE,
            forceIgnoreToggle = true
        )
        DynamicBarController.hideWithDelay(2200L)
        mainHandler.post { (onSpeak ?: speakCallback)?.invoke("Baik tuan, $spokenTarget dihentikan.") }

        Thread {
            sendBroadcastBursts(payload)
        }.apply {
            name = "PhoneFinder-SendStop"
            isDaemon = true
            start()
        }
    }

    /**
     * Mulai mode "nyahut" di HP penerima (ping sonar pendek bergantian dengan suara TTS, volume 55%).
     */
    private fun startAlert(
        context: Context,
        callerRole: String,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (onSpeak != null) {
            speakCallback = onSpeak
        }
        if (isAlerting) return
        isAlerting = true

        val isFriday = AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY
        val callerSpoken = roleSpokenName(callerRole)
        val callerBanner = roleBannerName(callerRole)

        DynamicBarController.show(
            appCtx,
            "Dipanggil $callerBanner • 'ketemu'",
            DynamicBarController.STATE_SPEAKING,
            forceIgnoreToggle = true
        )

        applyHalfVolume(appCtx)
        startGentleVibration(appCtx)

        cancelAutoStop()
        autoStopRunnable = Runnable {
            autoStopRunnable = null
            stop(appCtx, null)
        }
        mainHandler.postDelayed(autoStopRunnable!!, AUTO_STOP_MS)

        // Satu loop bergantian: 1 ping sonar pendek -> TTS nyahut -> jeda tenang -> ulang
        alertLoopThread = Thread {
            runCallAndResponseLoop(isFriday, callerSpoken)
        }.apply {
            name = "PhoneFinder-Loop"
            isDaemon = true
            start()
        }

        // Kedip senter lembut agar mudah terlihat di ruangan gelap / bawah bantal
        torchThread = Thread {
            runSoftTorchBlink(appCtx)
        }.apply {
            name = "PhoneFinder-Torch"
            isDaemon = true
            start()
        }
    }

    /**
     * Hentikan mode nyahut dan kembalikan volume alarm + media ke semula.
     */
    fun stop(context: Context, onSpeak: ((String) -> Unit)? = null) {
        val wasAlerting = isAlerting
        isAlerting = false
        cancelAutoStop()

        alertLoopThread?.interrupt()
        torchThread?.interrupt()
        alertLoopThread = null
        torchThread = null

        val appCtx = context.applicationContext
        stopVibration(appCtx)
        forceTorchOff(appCtx)
        restoreVolumes(appCtx)
        DynamicBarController.updateAudioLevel(0f)

        if (wasAlerting) {
            DynamicBarController.updateSubtitle("Siap tuan.")
            DynamicBarController.hideWithDelay(2000L)
            mainHandler.post { (onSpeak ?: speakCallback)?.invoke("Siap tuan, panggilan dihentikan.") }
        }
    }

    /**
     * Jalankan listener UDP di background agar HP ini selalu siap dipanggil HP satunya.
     */
    fun startListener(context: Context) {
        if (isListening) return
        val appCtx = context.applicationContext
        isListening = true
        acquireMulticastLock(appCtx)

        listenerThread = Thread {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_PORT))
                }
                listenerSocket = socket
                val buf = ByteArray(512)

                while (isListening && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        handleIncomingPacket(appCtx, msg, packet.address)
                    } catch (_: SocketException) {
                        break
                    } catch (e: Exception) {
                        Log.w(TAG, "Paket UDP dilewati: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal membuka listener UDP: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                if (listenerSocket === socket) listenerSocket = null
                isListening = false
                releaseMulticastLock()
            }
        }.apply {
            name = "PhoneFinder-Listener"
            isDaemon = true
            start()
        }
    }

    fun stopListener() {
        isListening = false
        try {
            listenerSocket?.close()
        } catch (_: Exception) {
        }
        listenerSocket = null
        listenerThread?.interrupt()
        listenerThread = null
        releaseMulticastLock()
    }

    private fun handleIncomingPacket(appCtx: Context, raw: String, senderAddr: InetAddress) {
        val parts = raw.split("|")
        if (parts.size < 5 || parts[0] != PACKET_PREFIX) return

        val action = parts[1].uppercase()
        val pin = getSyncPin(appCtx)

        when (action) {
            "FIND", "STOP" -> {
                if (parts.size < 6) return
                val target = parts[2].uppercase()
                val packetPin = parts[3]
                val senderRole = parts[4].uppercase()
                val senderId = parts[5]

                if (senderId == instanceId) return
                if (!packetPin.equals(pin, ignoreCase = true)) return

                val myRole = currentRole()
                if (target != TARGET_ALL && target != myRole) return

                if (action == "FIND") {
                    val ack = "$PACKET_PREFIX|ACK|$myRole|$pin|$instanceId"
                    sendDirectUdp(ack, senderAddr)
                    mainHandler.post {
                        startAlert(appCtx, senderRole)
                    }
                } else {
                    mainHandler.post {
                        stop(appCtx, speakCallback)
                    }
                }
            }

            "ACK" -> {
                val responderRole = parts[2].uppercase()
                val packetPin = parts[3]
                val responderId = parts[4]

                if (responderId == instanceId) return
                if (!packetPin.equals(pin, ignoreCase = true)) return

                mainHandler.post {
                    val expected = waitingForTarget ?: return@post
                    if (expected != TARGET_ALL && expected != responderRole) return@post

                    val spoken = roleSpokenName(responderRole)
                    val banner = roleBannerName(responderRole)
                    val cb = pendingAckSpeak ?: speakCallback

                    cancelAckTimeout()
                    waitingForTarget = null
                    pendingAckSpeak = null

                    DynamicBarController.updateSubtitle("$banner menyahut!")
                    DynamicBarController.hideWithDelay(5000L)

                    // Jeda supaya kalimat "Baik tuan, sedang mencari..." tidak terpotong oleh ACK
                    val elapsed = SystemClock.uptimeMillis() - lastFindSentMs
                    val waitMs = max(0L, ACK_MIN_SPEAK_DELAY_MS - elapsed)
                    cancelAckSpeak()
                    ackSpeakRunnable = Runnable {
                        ackSpeakRunnable = null
                        cb?.invoke("$spoken ditemukan, tuan.")
                    }
                    mainHandler.postDelayed(ackSpeakRunnable!!, waitMs)
                }
            }
        }
    }

    private fun runCallAndResponseLoop(isFriday: Boolean, callerSpoken: String) {
        val pcm = buildSoftPingPcm(isFriday)
        val replies = if (isFriday) {
            arrayOf(
                "Saya di sini, tuan! Sinyal dari $callerSpoken sudah diterima.",
                "Di sini, tuan! Friday aktif di sebelah sini.",
                "Halo $callerSpoken, saya di sini."
            )
        } else {
            arrayOf(
                "Saya di sini, tuan! Sinyal dari $callerSpoken sudah diterima.",
                "Di sini, tuan! Jarvis aktif di sebelah sini.",
                "Halo $callerSpoken, saya di sini."
            )
        }

        var cycle = 0
        try {
            while (isAlerting && !Thread.currentThread().isInterrupted) {
                // 1. Putar 1 ping sci-fi lembut sebagai penanda awal
                playSinglePing(pcm)
                if (!isAlerting) break

                Thread.sleep(160L)
                if (!isAlerting) break

                // 2. Nyahut lewat suara TTS (tidak tertimpa bunyi sirine)
                val line = replies[cycle % replies.size]
                cycle++
                mainHandler.post { speakCallback?.invoke(line) }

                // Animasi gelombang equalizer halus saat TTS berbicara (~2.8 detik)
                var elapsed = 0L
                while (elapsed < 2800L && isAlerting && !Thread.currentThread().isInterrupted) {
                    val lvl = 0.34f + 0.30f * (0.5f + 0.5f * sin(elapsed * 0.011).toFloat())
                    DynamicBarController.updateAudioLevel(lvl)
                    Thread.sleep(80L)
                    elapsed += 80L
                }
                DynamicBarController.updateAudioLevel(0.10f)

                // 3. Jeda tenang sebentar sebelum nyahut lagi
                var pause = 0L
                while (pause < 1500L && isAlerting && !Thread.currentThread().isInterrupted) {
                    Thread.sleep(60L)
                    pause += 60L
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            DynamicBarController.updateAudioLevel(0f)
        }
    }

    private fun playSinglePing(pcm: ShortArray) {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufBytes = maxOf(minBuf, 4096)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        var track: AudioTrack? = null
        try {
            track = AudioTrack(
                attrs,
                format,
                bufBytes,
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            if (track.state != AudioTrack.STATE_INITIALIZED) return
            track.play()

            val chunkSize = 1024
            var offset = 0
            while (offset < pcm.size && isAlerting && !Thread.currentThread().isInterrupted) {
                val count = min(chunkSize, pcm.size - offset)
                val written = track.write(pcm, offset, count)
                if (written <= 0) break
                val progress = offset.toFloat() / pcm.size.toFloat()
                val level = if (progress < 0.8f) 0.55f + 0.25f * sin(progress * PI).toFloat() else 0.20f
                DynamicBarController.updateAudioLevel(level.coerceIn(0.15f, 0.88f))
                offset += written
            }
            Thread.sleep(120L)
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.e(TAG, "Error AudioTrack ping: ${e.message}")
        } finally {
            try {
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildSoftPingPcm(isFriday: Boolean): ShortArray {
        val totalSamples = (SAMPLE_RATE * 0.52).toInt()
        val out = ShortArray(totalSamples)
        var phase1 = 0.0
        var phase2 = 0.0

        val f1Start = if (isFriday) 660.0 else 880.0
        val f1End = if (isFriday) 990.0 else 1320.0
        val f2Start = if (isFriday) 820.0 else 1100.0
        val f2End = if (isFriday) 1180.0 else 1560.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / SAMPLE_RATE.toDouble()
            var sample = 0.0

            if (t in 0.0..0.22) {
                val freq = f1Start + (f1End - f1Start) * (t / 0.22)
                phase1 += 2.0 * PI * freq / SAMPLE_RATE
                val attack = min(1.0, t / 0.01)
                val decay = exp(-t * 10.5)
                sample += (sin(phase1) + 0.20 * sin(phase1 * 2.0)) * attack * decay * 0.72
            }

            if (t in 0.24..0.48) {
                val localT = t - 0.24
                val freq = f2Start + (f2End - f2Start) * (localT / 0.24)
                phase2 += 2.0 * PI * freq / SAMPLE_RATE
                val attack = min(1.0, localT / 0.01)
                val decay = exp(-localT * 11.0)
                sample += (sin(phase2) + 0.16 * sin(phase2 * 2.0)) * attack * decay * 0.52
            }

            out[i] = (sample * 32767.0 * 0.75).coerceIn(-32767.0, 32767.0).toInt().toShort()
        }
        return out
    }

    private fun runSoftTorchBlink(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val camId = findTorchCameraId(cm) ?: return
        try {
            while (isAlerting && !Thread.currentThread().isInterrupted) {
                setTorch(cm, camId, true)
                Thread.sleep(180L)
                setTorch(cm, camId, false)
                var slept = 0L
                while (slept < 1050L && isAlerting && !Thread.currentThread().isInterrupted) {
                    Thread.sleep(70L)
                    slept += 70L
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            setTorch(cm, camId, false)
        }
    }

    private fun forceTorchOff(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
        val camId = findTorchCameraId(cm) ?: return
        setTorch(cm, camId, false)
    }

    private fun findTorchCameraId(cm: CameraManager): String? {
        return try {
            var fallback: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) != true) continue
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    return id
                }
                if (fallback == null) fallback = id
            }
            fallback
        } catch (_: Exception) {
            null
        }
    }

    private fun setTorch(cm: CameraManager, camId: String, on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            cm.setTorchMode(camId, on)
        } catch (_: Exception) {
        }
    }

    private fun applyHalfVolume(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (!hasSavedAlarmVolume) {
                savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                hasSavedAlarmVolume = true
            }
            val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val targetAlarm = (maxAlarm * VOLUME_RATIO).roundToInt().coerceIn(1, maxAlarm)
            am.setStreamVolume(AudioManager.STREAM_ALARM, targetAlarm, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Volume alarm tidak diubah: ${e.message}")
        }

        try {
            if (!hasSavedMusicVolume) {
                savedMusicVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                hasSavedMusicVolume = true
            }
            val maxMusic = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val targetMusic = (maxMusic * VOLUME_RATIO).roundToInt().coerceIn(1, maxMusic)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, targetMusic, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Volume media tidak diubah: ${e.message}")
        }
    }

    private fun restoreVolumes(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (hasSavedAlarmVolume) {
            try {
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0)
            } catch (_: Exception) {
            } finally {
                hasSavedAlarmVolume = false
            }
        }
        if (hasSavedMusicVolume) {
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0)
            } catch (_: Exception) {
            } finally {
                hasSavedMusicVolume = false
            }
        }
    }

    private fun startGentleVibration(context: Context) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() != true) return
            val pattern = longArrayOf(0L, 180L, 120L, 180L, 1100L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, 0)
            }
        } catch (_: Exception) {
        }
    }

    private fun stopVibration(context: Context) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.cancel()
        } catch (_: Exception) {
        }
    }

    private fun sendBroadcastBursts(payload: String) {
        val data = payload.toByteArray(Charsets.UTF_8)
        val targets = linkedSetOf<InetAddress>()
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ifaceAddr in iface.interfaceAddresses) {
                        val bcast = ifaceAddr.broadcast ?: continue
                        targets.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                repeat(3) {
                    for (addr in targets) {
                        try {
                            socket.send(DatagramPacket(data, data.size, addr, UDP_PORT))
                        } catch (_: Exception) {
                        }
                    }
                    try {
                        Thread.sleep(100L)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengirim broadcast UDP: ${e.message}")
        }
    }

    private fun sendDirectUdp(payload: String, targetAddr: InetAddress) {
        try {
            val data = payload.toByteArray(Charsets.UTF_8)
            DatagramSocket().use { socket ->
                repeat(2) {
                    socket.send(DatagramPacket(data, data.size, targetAddr, UDP_PORT))
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun acquireMulticastLock(context: Context) {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            multicastLock = wm.createMulticastLock("jarvis_finder_lock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun cancelAutoStop() {
        autoStopRunnable?.let { mainHandler.removeCallbacks(it) }
        autoStopRunnable = null
    }

    private fun cancelAckTimeout() {
        ackTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        ackTimeoutRunnable = null
    }

    private fun cancelAckSpeak() {
        ackSpeakRunnable?.let { mainHandler.removeCallbacks(it) }
        ackSpeakRunnable = null
    }
}
