package com.jarvis.assistant

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
    private const val KEY_IP_JARVIS = "finder_last_ip_jarvis"
    private const val KEY_IP_FRIDAY = "finder_last_ip_friday"
    private const val DEFAULT_PIN = "7788"

    private const val UDP_PORT = 47777
    private const val TCP_PORT = 47778
    private const val PACKET_PREFIX = "JFIND"
    private const val SAMPLE_RATE = 22050

    // Volume setengah (~55%) agar terdengar jelas tanpa mengagetkan
    private const val VOLUME_RATIO = 0.55f

    private const val AUTO_STOP_MS = 30_000L
    private const val ACK_TIMEOUT_MS = 8_500L
    private const val ACK_MIN_SPEAK_DELAY_MS = 2_400L
    private const val HEARTBEAT_INTERVAL_MS = 45_000L
    private const val LISTENER_RESTART_MS = 2_000L

    private val FIND_VERB_REGEX = Regex("\\b(cari|dimana|di mana|mana|panggil|bunyikan|hilang|ping)\\b")
    private val STOP_VERB_REGEX = Regex("\\b(stop|berhenti|matikan|diam|ketemu|cukup|udah|sudah)\\b")

    private val instanceId: String = UUID.randomUUID().toString().take(8)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val isAlertingFlag = AtomicBoolean(false)
    private val activeFindSeq = AtomicLong(0L)

    @Volatile
    private var shouldKeepListening = false

    @Volatile
    private var speakCallback: ((String) -> Unit)? = null

    @Volatile
    private var pendingAckSpeak: ((String) -> Unit)? = null

    @Volatile
    private var waitingForTarget: String? = null

    @Volatile
    private var waitingReqId: String? = null

    @Volatile
    private var lastFindSentMs = 0L

    private var savedAlarmVolume = 0
    private var hasSavedAlarmVolume = false
    private var savedMusicVolume = 0
    private var hasSavedMusicVolume = false

    private var alertLoopThread: Thread? = null
    private var torchThread: Thread? = null
    private var udpListenerThread: Thread? = null
    private var tcpListenerThread: Thread? = null
    private var udpListenerSocket: DatagramSocket? = null
    private var tcpServerSocket: ServerSocket? = null

    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var alertWakeLock: PowerManager.WakeLock? = null
    private var sendWakeLock: PowerManager.WakeLock? = null

    private var autoStopRunnable: Runnable? = null
    private var ackTimeoutRunnable: Runnable? = null
    private var ackSpeakRunnable: Runnable? = null
    private var heartbeatRunnable: Runnable? = null

    private data class LanTargetInfo(
        val localAddresses: List<Inet4Address>,
        val broadcastTargets: Set<InetAddress>,
        val unicastTargets: Set<InetAddress>
    )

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

    fun isRunning(): Boolean = isAlertingFlag.get()

    private fun currentRole(context: Context? = null): String {
        if (context != null) {
            try {
                AssistantPersona.syncActiveTheme(context)
            } catch (_: Exception) {
            }
        }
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

    private fun savePeerIp(context: Context, role: String, addr: InetAddress?) {
        if (addr !is Inet4Address || addr.isLoopbackAddress || !addr.isSiteLocalAddress) return
        val ip = addr.hostAddress ?: return
        val key = when (role.uppercase()) {
            TARGET_FRIDAY -> KEY_IP_FRIDAY
            TARGET_JARVIS -> KEY_IP_JARVIS
            else -> return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(key, null) != ip) {
            prefs.edit().putString(key, ip).apply()
            Log.d(TAG, "Cache IP $role disimpan: $ip")
        }
    }

    private fun getCachedPeerIps(context: Context, targetRole: String): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return when (targetRole.uppercase()) {
            TARGET_FRIDAY -> listOfNotNull(prefs.getString(KEY_IP_FRIDAY, null))
            TARGET_JARVIS -> listOfNotNull(prefs.getString(KEY_IP_JARVIS, null))
            TARGET_ALL -> listOfNotNull(
                prefs.getString(KEY_IP_JARVIS, null),
                prefs.getString(KEY_IP_FRIDAY, null)
            ).distinct()
            else -> emptyList()
        }
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: ((String) -> Unit)? = null
    ): Boolean {
        val cmd = rawText.lowercase().trim()
        if (cmd.isEmpty()) return false

        val appCtx = context.applicationContext
        val myRole = currentRole(appCtx)
        val hasStop = STOP_VERB_REGEX.containsMatchIn(cmd)

        if (isAlertingFlag.get() && hasStop) {
            stop(appCtx, onSpeak)
            return true
        }

        val mentionsJarvis = hasJarvis(cmd)
        val mentionsFriday = hasFriday(cmd)
        val mentionsOther = cmd.contains("hp satu") ||
            cmd.contains("hp satunya") ||
            cmd.contains("hp kedua") ||
            cmd.contains("hp lain")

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

        if (FIND_VERB_REGEX.containsMatchIn(cmd)) {
            if (targetRole == myRole) {
                val speaker = onSpeak ?: speakCallback
                mainHandler.post { speaker?.invoke("Saya di sini, tuan.") }
                return true
            }
            sendRemoteFind(appCtx, targetRole, onSpeak)
            return true
        }

        return false
    }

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
        val senderRole = currentRole(appCtx)
        val reqId = UUID.randomUUID().toString().take(6)
        val payload = "$PACKET_PREFIX|FIND|$normTarget|$pin|$senderRole|$instanceId|$reqId"
        val cb = onSpeak ?: speakCallback

        val lanInfo = collectLanTargets()
        if (lanInfo.localAddresses.isEmpty()) {
            DynamicBarController.show(
                appCtx,
                "Wi-Fi / Hotspot tidak aktif",
                DynamicBarController.STATE_IDLE,
                forceIgnoreToggle = true
            )
            DynamicBarController.hideWithDelay(3500L)
            mainHandler.post {
                cb?.invoke("Wi-Fi atau hotspot tidak terdeteksi, tuan. Sambungkan kedua HP dulu.")
            }
            return
        }

        startListener(appCtx)
        acquireSendWakeLock(appCtx)

        val seq = activeFindSeq.incrementAndGet()
        pendingAckSpeak = cb
        waitingForTarget = normTarget
        waitingReqId = reqId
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
            if (seq != activeFindSeq.get()) return@Runnable
            val missing = waitingForTarget ?: return@Runnable
            val missSpoken = roleSpokenName(missing)
            val missBanner = roleBannerName(missing)
            activeFindSeq.incrementAndGet()
            waitingForTarget = null
            waitingReqId = null
            pendingAckSpeak = null
            releaseSendWakeLock()
            DynamicBarController.updateSubtitle("$missBanner tidak merespons.")
            DynamicBarController.hideWithDelay(4000L)
            mainHandler.post {
                cb?.invoke("$missSpoken belum merespons, tuan. Pastikan aplikasi di $missSpoken aktif dan baterai tidak dibatasi.")
            }
        }
        mainHandler.postDelayed(ackTimeoutRunnable!!, ACK_TIMEOUT_MS)

        val cachedIps = getCachedPeerIps(appCtx, normTarget)
        Thread {
            sendReliableFindLoop(appCtx, payload, lanInfo, cachedIps, seq)
        }.apply {
            name = "PhoneFinder-SendFind"
            isDaemon = true
            start()
        }
    }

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
        val senderRole = currentRole(appCtx)
        val reqId = UUID.randomUUID().toString().take(6)
        val payload = "$PACKET_PREFIX|STOP|$normTarget|$pin|$senderRole|$instanceId|$reqId"
        val lanInfo = collectLanTargets()
        val cachedIps = getCachedPeerIps(appCtx, normTarget)

        val seq = activeFindSeq.incrementAndGet()
        cancelAckTimeout()
        cancelAckSpeak()
        waitingForTarget = null
        waitingReqId = null
        pendingAckSpeak = null
        releaseSendWakeLock()

        DynamicBarController.show(
            appCtx,
            "Menghentikan $bannerTarget...",
            DynamicBarController.STATE_IDLE,
            forceIgnoreToggle = true
        )
        DynamicBarController.hideWithDelay(2200L)
        mainHandler.post { (onSpeak ?: speakCallback)?.invoke("Baik tuan, $spokenTarget dihentikan.") }

        for (ip in cachedIps) {
            trySendTcpAsync(appCtx, ip, payload, seq, expectAck = false)
        }
        Thread {
            val data = payload.toByteArray(Charsets.UTF_8)
            val cachedAddrs = parseIpList(cachedIps)
            sendUdpBurst(appCtx, data, lanInfo, cachedAddrs, includeSweep = false, seq = seq)
            sleepCheckingSeq(200L, seq)
            sendUdpBurst(appCtx, data, lanInfo, cachedAddrs, includeSweep = true, seq = seq)
        }.apply {
            name = "PhoneFinder-SendStop"
            isDaemon = true
            start()
        }
    }

    private fun startAlert(
        context: Context,
        callerRole: String,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (onSpeak != null) {
            speakCallback = onSpeak
        }
        if (!isAlertingFlag.compareAndSet(false, true)) return

        acquireAlertWakeLock(appCtx)
        val myRole = currentRole(appCtx)
        val isFriday = myRole == TARGET_FRIDAY
        val callerSpoken = roleSpokenName(callerRole)
        val callerBanner = roleBannerName(callerRole)

        mainHandler.post {
            DynamicBarController.show(
                appCtx,
                "Dipanggil $callerBanner • 'ketemu'",
                DynamicBarController.STATE_SPEAKING,
                forceIgnoreToggle = true
            )
        }

        applyHalfVolume(appCtx)
        startGentleVibration(appCtx)

        cancelAutoStop()
        autoStopRunnable = Runnable {
            autoStopRunnable = null
            stop(appCtx, null)
        }
        mainHandler.postDelayed(autoStopRunnable!!, AUTO_STOP_MS)

        alertLoopThread = Thread {
            runCallAndResponseLoop(isFriday, callerSpoken)
        }.apply {
            name = "PhoneFinder-Loop"
            isDaemon = true
            start()
        }

        torchThread = Thread {
            runSoftTorchBlink(appCtx)
        }.apply {
            name = "PhoneFinder-Torch"
            isDaemon = true
            start()
        }
    }

    fun stop(context: Context, onSpeak: ((String) -> Unit)? = null) {
        val wasAlerting = isAlertingFlag.getAndSet(false)
        cancelAutoStop()

        alertLoopThread?.interrupt()
        torchThread?.interrupt()
        alertLoopThread = null
        torchThread = null

        val appCtx = context.applicationContext
        stopVibration(appCtx)
        forceTorchOff(appCtx)
        restoreVolumes(appCtx)
        releaseAlertWakeLock()
        DynamicBarController.updateAudioLevel(0f)

        if (wasAlerting) {
            mainHandler.post {
                DynamicBarController.updateSubtitle("Siap tuan.")
                DynamicBarController.hideWithDelay(2000L)
                (onSpeak ?: speakCallback)?.invoke("Siap tuan, panggilan dihentikan.")
            }
        }
    }

    @Synchronized
    fun startListener(context: Context) {
        val appCtx = context.applicationContext
        shouldKeepListening = true
        acquireRadioLocks(appCtx)

        if (udpListenerThread?.isAlive != true) {
            udpListenerThread = Thread {
                runUdpListenerLoop(appCtx)
            }.apply {
                name = "PhoneFinder-UdpListener"
                isDaemon = true
                start()
            }
        }

        if (tcpListenerThread?.isAlive != true) {
            tcpListenerThread = Thread {
                runTcpListenerLoop(appCtx)
            }.apply {
                name = "PhoneFinder-TcpListener"
                isDaemon = true
                start()
            }
        }

        scheduleHeartbeat(appCtx, delayMs = 1_500L)
    }

    @Synchronized
    fun stopListener() {
        shouldKeepListening = false
        cancelHeartbeat()
        cancelAckTimeout()
        cancelAckSpeak()
        activeFindSeq.incrementAndGet()
        waitingForTarget = null
        waitingReqId = null
        pendingAckSpeak = null

        try {
            udpListenerSocket?.close()
        } catch (_: Exception) {
        }
        udpListenerSocket = null

        try {
            tcpServerSocket?.close()
        } catch (_: Exception) {
        }
        tcpServerSocket = null

        udpListenerThread?.interrupt()
        tcpListenerThread?.interrupt()
        udpListenerThread = null
        tcpListenerThread = null

        releaseRadioLocks()
        releaseSendWakeLock()
    }

    private fun runUdpListenerLoop(appCtx: Context) {
        val buf = ByteArray(512)
        while (shouldKeepListening && !Thread.currentThread().isInterrupted) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    receiveBufferSize = 64 * 1024
                    bind(InetSocketAddress(UDP_PORT))
                }
                udpListenerSocket = socket

                while (shouldKeepListening && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        handleIncomingPacket(appCtx, msg, packet.address, replyViaUdp = true)
                    } catch (_: SocketException) {
                        break
                    } catch (e: Exception) {
                        Log.w(TAG, "Paket UDP dilewati: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Listener UDP terputus, coba restart: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                if (udpListenerSocket === socket) udpListenerSocket = null
            }

            if (shouldKeepListening) {
                try {
                    Thread.sleep(LISTENER_RESTART_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun runTcpListenerLoop(appCtx: Context) {
        while (shouldKeepListening && !Thread.currentThread().isInterrupted) {
            var server: ServerSocket? = null
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(TCP_PORT))
                }
                tcpServerSocket = server

                while (shouldKeepListening && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    Thread {
                        handleTcpClient(appCtx, client)
                    }.apply {
                        name = "PhoneFinder-TcpClient"
                        isDaemon = true
                        start()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Listener TCP terputus, coba restart: ${e.message}")
            } finally {
                try {
                    server?.close()
                } catch (_: Exception) {
                }
                if (tcpServerSocket === server) tcpServerSocket = null
            }

            if (shouldKeepListening) {
                try {
                    Thread.sleep(LISTENER_RESTART_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun handleTcpClient(appCtx: Context, client: Socket) {
        try {
            client.soTimeout = 1_500
            val line = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                .readLine()
                ?.trim()
                ?: return
            if (line.length > 256) return
            val ackReply = handleIncomingPacket(appCtx, line, client.inetAddress, replyViaUdp = false)
            if (ackReply != null) {
                client.getOutputStream().apply {
                    write((ackReply + "\n").toByteArray(Charsets.UTF_8))
                    flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun scheduleHeartbeat(appCtx: Context, delayMs: Long) {
        cancelHeartbeat()
        heartbeatRunnable = Runnable {
            if (!shouldKeepListening) return@Runnable
            if (!isAlertingFlag.get()) {
                Thread {
                    sendHeartbeat(appCtx)
                }.apply {
                    name = "PhoneFinder-Heartbeat"
                    isDaemon = true
                    start()
                }
            }
            if (shouldKeepListening) {
                scheduleHeartbeat(appCtx, HEARTBEAT_INTERVAL_MS)
            }
        }
        mainHandler.postDelayed(heartbeatRunnable!!, delayMs)
    }

    private fun cancelHeartbeat() {
        heartbeatRunnable?.let { mainHandler.removeCallbacks(it) }
        heartbeatRunnable = null
    }

    private fun sendHeartbeat(appCtx: Context) {
        val info = collectLanTargets(includeUnicasts = false)
        if (info.localAddresses.isEmpty()) return
        val myRole = currentRole(appCtx)
        val pin = getSyncPin(appCtx)
        val payload = "$PACKET_PREFIX|HELLO|$myRole|$pin|$instanceId"
        val data = payload.toByteArray(Charsets.UTF_8)
        sendUdpBurst(
            context = appCtx,
            data = data,
            info = info,
            priorityAddrs = emptyList(),
            includeSweep = false,
            seq = null
        )
    }

    /**
     * Memproses paket masuk (UDP maupun TCP).
     * Mengembalikan string ACK jika paket berupa FIND valid untuk perangkat ini.
     */
    private fun handleIncomingPacket(
        appCtx: Context,
        raw: String,
        senderAddr: InetAddress,
        replyViaUdp: Boolean
    ): String? {
        val parts = raw.split("|")
        if (parts.size < 5 || parts[0] != PACKET_PREFIX) return null

        val action = parts[1].uppercase()
        val pin = getSyncPin(appCtx)

        when (action) {
            "HELLO" -> {
                val senderRole = parts[2].uppercase()
                val packetPin = parts[3]
                val senderId = parts[4]
                if (senderId == instanceId) return null
                if (!packetPin.equals(pin, ignoreCase = true)) return null

                savePeerIp(appCtx, senderRole, senderAddr)
                val myRole = currentRole(appCtx)
                val reply = "$PACKET_PREFIX|HERE|$myRole|$pin|$instanceId"
                if (replyViaUdp) {
                    sendSpacedDirectUdpAsync(appCtx, reply, senderAddr, repeats = 1, gapMs = 0L)
                }
                return reply
            }

            "HERE" -> {
                val responderRole = parts[2].uppercase()
                val packetPin = parts[3]
                val responderId = parts[4]
                if (responderId == instanceId) return null
                if (!packetPin.equals(pin, ignoreCase = true)) return null

                savePeerIp(appCtx, responderRole, senderAddr)
                return null
            }

            "FIND", "STOP" -> {
                if (parts.size < 6) return null
                val target = parts[2].uppercase()
                val packetPin = parts[3]
                val senderRole = parts[4].uppercase()
                val senderId = parts[5]
                val reqId = if (parts.size >= 7) parts[6] else ""

                if (senderId == instanceId) return null
                if (!packetPin.equals(pin, ignoreCase = true)) return null

                savePeerIp(appCtx, senderRole, senderAddr)
                val myRole = currentRole(appCtx)
                if (target != TARGET_ALL && target != myRole) return null

                return if (action == "FIND") {
                    val ack = if (reqId.isNotEmpty()) {
                        "$PACKET_PREFIX|ACK|$myRole|$pin|$instanceId|$reqId"
                    } else {
                        "$PACKET_PREFIX|ACK|$myRole|$pin|$instanceId"
                    }
                    if (replyViaUdp) {
                        sendSpacedDirectUdpAsync(appCtx, ack, senderAddr, repeats = 3, gapMs = 140L)
                    }
                    mainHandler.post {
                        startAlert(appCtx, senderRole)
                    }
                    ack
                } else {
                    mainHandler.post {
                        stop(appCtx, speakCallback)
                    }
                    null
                }
            }

            "ACK" -> {
                val responderRole = parts[2].uppercase()
                val packetPin = parts[3]
                val responderId = parts[4]
                val packetReqId = if (parts.size >= 6) parts[5] else ""

                if (responderId == instanceId) return null
                if (!packetPin.equals(pin, ignoreCase = true)) return null

                savePeerIp(appCtx, responderRole, senderAddr)

                mainHandler.post {
                    val expected = waitingForTarget ?: return@post
                    if (expected != TARGET_ALL && expected != responderRole) return@post
                    val expReq = waitingReqId
                    if (!expReq.isNullOrEmpty() && packetReqId.isNotEmpty() && packetReqId != expReq) {
                        return@post
                    }

                    val spoken = roleSpokenName(responderRole)
                    val banner = roleBannerName(responderRole)
                    val cb = pendingAckSpeak ?: speakCallback

                    activeFindSeq.incrementAndGet()
                    cancelAckTimeout()
                    waitingForTarget = null
                    waitingReqId = null
                    pendingAckSpeak = null
                    releaseSendWakeLock()

                    DynamicBarController.updateSubtitle("$banner menyahut!")
                    DynamicBarController.hideWithDelay(5000L)

                    val elapsed = SystemClock.uptimeMillis() - lastFindSentMs
                    val waitMs = max(0L, ACK_MIN_SPEAK_DELAY_MS - elapsed)
                    cancelAckSpeak()
                    ackSpeakRunnable = Runnable {
                        ackSpeakRunnable = null
                        cb?.invoke("$spoken ditemukan, tuan.")
                    }
                    mainHandler.postDelayed(ackSpeakRunnable!!, waitMs)
                }
                return null
            }
        }
        return null
    }

    private fun isExcludedInterface(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("rmnet") ||
            n.startsWith("ccmni") ||
            n.startsWith("pdp") ||
            n.startsWith("tun") ||
            n.startsWith("ppp") ||
            n.startsWith("dummy") ||
            n.startsWith("lo")
    }

    private fun collectLanTargets(includeUnicasts: Boolean = true): LanTargetInfo {
        val localAddrs = mutableListOf<Inet4Address>()
        val broadcasts = linkedSetOf<InetAddress>()
        val unicasts = linkedSetOf<InetAddress>()

        try {
            broadcasts.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback || iface.isPointToPoint) continue
                    if (isExcludedInterface(iface.name)) continue

                    for (ifaceAddr in iface.interfaceAddresses) {
                        val addr = ifaceAddr.address
                        if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                        if (!addr.isSiteLocalAddress) continue

                        localAddrs.add(addr)
                        ifaceAddr.broadcast?.let { broadcasts.add(it) }

                        if (includeUnicasts) {
                            val octets = addr.address
                            if (octets.size == 4) {
                                val b0 = octets[0].toInt() and 0xFF
                                val b1 = octets[1].toInt() and 0xFF
                                val b2 = octets[2].toInt() and 0xFF
                                val selfHost = octets[3].toInt() and 0xFF
                                for (host in 1..254) {
                                    if (host == selfHost) continue
                                    try {
                                        val ipBytes = byteArrayOf(
                                            b0.toByte(),
                                            b1.toByte(),
                                            b2.toByte(),
                                            host.toByte()
                                        )
                                        unicasts.add(InetAddress.getByAddress(ipBytes))
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membaca antarmuka jaringan: ${e.message}")
        }

        return LanTargetInfo(localAddrs, broadcasts, unicasts)
    }

    private fun parseIpList(ips: List<String>): List<InetAddress> {
        val out = mutableListOf<InetAddress>()
        for (ip in ips) {
            try {
                out.add(InetAddress.getByName(ip))
            } catch (_: Exception) {
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetworks(context: Context): List<Network> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return emptyList()
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return emptyList()
            val result = mutableListOf<Network>()
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    result.add(net)
                }
            }
            result
        } catch (_: SecurityException) {
            emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membaca jaringan Wi-Fi: ${e.message}")
            emptyList()
        }
    }

    private fun sendReliableFindLoop(
        context: Context,
        payload: String,
        info: LanTargetInfo,
        cachedIps: List<String>,
        seq: Long
    ) {
        val data = payload.toByteArray(Charsets.UTF_8)
        val cachedAddrs = parseIpList(cachedIps)

        // Gelombang 1: TCP paralel ke IP cache + UDP ringan (cache & broadcast)
        for (ip in cachedIps) {
            trySendTcpAsync(context, ip, payload, seq, expectAck = true)
        }
        sendUdpBurst(context, data, info, cachedAddrs, includeSweep = false, seq = seq)
        if (!sleepCheckingSeq(700L, seq)) return

        // Gelombang 2: UDP cache + broadcast + sapuan /24 berjeda halus
        sendUdpBurst(context, data, info, cachedAddrs, includeSweep = true, seq = seq)
        if (!sleepCheckingSeq(1_500L, seq)) return

        // Gelombang 3: ulang TCP + broadcast ringan
        for (ip in cachedIps) {
            trySendTcpAsync(context, ip, payload, seq, expectAck = true)
        }
        sendUdpBurst(context, data, info, cachedAddrs, includeSweep = false, seq = seq)
        if (!sleepCheckingSeq(1_800L, seq)) return

        // Gelombang 4: sapuan /24 terakhir kalau masih belum ada ACK
        sendUdpBurst(context, data, info, cachedAddrs, includeSweep = true, seq = seq)
    }

    private fun sendUdpBurst(
        context: Context,
        data: ByteArray,
        info: LanTargetInfo,
        priorityAddrs: List<InetAddress>,
        includeSweep: Boolean,
        seq: Long?
    ) {
        if (seq != null && seq != activeFindSeq.get()) return
        val wifiNetworks = findWifiNetworks(context)

        // Prioritaskan jalur Wi-Fi; jika tidak ada network Wi-Fi (misal mode hotspot), pakai local IP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 && wifiNetworks.isNotEmpty()) {
            for (net in wifiNetworks) {
                if (seq != null && seq != activeFindSeq.get()) return
                try {
                    DatagramSocket().use { socket ->
                        socket.broadcast = true
                        socket.sendBufferSize = 64 * 1024
                        net.bindSocket(socket)
                        sendToTargetsPaced(socket, data, priorityAddrs, info.broadcastTargets, info.unicastTargets, includeSweep, seq)
                    }
                } catch (_: Exception) {
                }
            }
        } else {
            for (localIp in info.localAddresses) {
                if (seq != null && seq != activeFindSeq.get()) return
                try {
                    DatagramSocket(null).use { socket ->
                        socket.reuseAddress = true
                        socket.broadcast = true
                        socket.sendBufferSize = 64 * 1024
                        socket.bind(InetSocketAddress(localIp, 0))
                        sendToTargetsPaced(socket, data, priorityAddrs, info.broadcastTargets, info.unicastTargets, includeSweep, seq)
                    }
                } catch (_: Exception) {
                }
            }
        }

        // Fallback broadcast ringan lewat socket default
        if (seq == null || seq == activeFindSeq.get()) {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.sendBufferSize = 64 * 1024
                    sendToTargetsPaced(socket, data, priorityAddrs, info.broadcastTargets, emptySet(), false, seq)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun sendToTargetsPaced(
        socket: DatagramSocket,
        data: ByteArray,
        priorityAddrs: List<InetAddress>,
        broadcasts: Set<InetAddress>,
        unicasts: Set<InetAddress>,
        includeSweep: Boolean,
        seq: Long?
    ) {
        val prioritySet = priorityAddrs.toSet()
        for (addr in priorityAddrs) {
            if (seq != null && seq != activeFindSeq.get()) return
            repeat(2) {
                try {
                    socket.send(DatagramPacket(data, data.size, addr, UDP_PORT))
                } catch (_: Exception) {
                }
            }
        }
        for (addr in broadcasts) {
            if (seq != null && seq != activeFindSeq.get()) return
            try {
                socket.send(DatagramPacket(data, data.size, addr, UDP_PORT))
            } catch (_: Exception) {
            }
        }

        if (!includeSweep) return

        var sentCount = 0
        for (addr in unicasts) {
            if (seq != null && seq != activeFindSeq.get()) return
            if (addr in prioritySet) continue
            try {
                socket.send(DatagramPacket(data, data.size, addr, UDP_PORT))
                sentCount++
                // Jeda halus tiap 8 paket agar buffer Wi-Fi & router tidak membuang paket/ACK
                if (sentCount % 8 == 0) {
                    try {
                        Thread.sleep(5L)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun trySendTcpAsync(
        context: Context,
        ip: String,
        payload: String,
        seq: Long,
        expectAck: Boolean
    ) {
        Thread {
            if (seq != activeFindSeq.get()) return@Thread
            val addr = try {
                InetAddress.getByName(ip)
            } catch (_: Exception) {
                return@Thread
            }
            val wifiNetworks = findWifiNetworks(context)
            val lineBytes = (payload + "\n").toByteArray(Charsets.UTF_8)

            fun attempt(net: Network?): Boolean {
                if (seq != activeFindSeq.get()) return true
                var sock: Socket? = null
                return try {
                    sock = Socket()
                    if (net != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                        net.bindSocket(sock)
                    }
                    sock.connect(InetSocketAddress(addr, TCP_PORT), 900)
                    sock.soTimeout = 1_300
                    sock.getOutputStream().apply {
                        write(lineBytes)
                        flush()
                    }
                    if (expectAck) {
                        val resp = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                            .readLine()
                            ?.trim()
                        if (!resp.isNullOrEmpty()) {
                            handleIncomingPacket(context, resp, addr, replyViaUdp = false)
                            return true
                        }
                        return false
                    }
                    true
                } catch (_: Exception) {
                    false
                } finally {
                    try {
                        sock?.close()
                    } catch (_: Exception) {
                    }
                }
            }

            if (wifiNetworks.isNotEmpty()) {
                for (net in wifiNetworks) {
                    if (attempt(net)) return@Thread
                }
            }
            attempt(null)
        }.apply {
            name = "PhoneFinder-TcpSend"
            isDaemon = true
            start()
        }
    }

    private fun sendSpacedDirectUdpAsync(
        context: Context,
        payload: String,
        targetAddr: InetAddress,
        repeats: Int,
        gapMs: Long
    ) {
        Thread {
            val data = payload.toByteArray(Charsets.UTF_8)
            val wifiNetworks = findWifiNetworks(context)
            repeat(repeats) { idx ->
                var sent = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 && wifiNetworks.isNotEmpty()) {
                    for (net in wifiNetworks) {
                        try {
                            DatagramSocket().use { socket ->
                                net.bindSocket(socket)
                                socket.send(DatagramPacket(data, data.size, targetAddr, UDP_PORT))
                                sent = true
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
                if (!sent) {
                    try {
                        DatagramSocket().use { socket ->
                            socket.send(DatagramPacket(data, data.size, targetAddr, UDP_PORT))
                        }
                    } catch (_: Exception) {
                    }
                }
                if (idx < repeats - 1 && gapMs > 0L) {
                    try {
                        Thread.sleep(gapMs)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                }
            }
        }.apply {
            name = "PhoneFinder-DirectAck"
            isDaemon = true
            start()
        }
    }

    private fun sleepCheckingSeq(totalMs: Long, seq: Long): Boolean {
        var slept = 0L
        while (slept < totalMs) {
            if (seq != activeFindSeq.get()) return false
            val step = min(50L, totalMs - slept)
            try {
                Thread.sleep(step)
            } catch (_: InterruptedException) {
                return false
            }
            slept += step
        }
        return seq == activeFindSeq.get()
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
            while (isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
                playSinglePing(pcm)
                if (!isAlertingFlag.get()) break

                Thread.sleep(160L)
                if (!isAlertingFlag.get()) break

                val line = replies[cycle % replies.size]
                cycle++
                mainHandler.post { speakCallback?.invoke(line) }

                var elapsed = 0L
                while (elapsed < 2800L && isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
                    val lvl = 0.34f + 0.30f * (0.5f + 0.5f * sin(elapsed * 0.011).toFloat())
                    DynamicBarController.updateAudioLevel(lvl)
                    Thread.sleep(80L)
                    elapsed += 80L
                }
                DynamicBarController.updateAudioLevel(0.10f)

                var pause = 0L
                while (pause < 1500L && isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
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
            while (offset < pcm.size && isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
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
            while (isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
                setTorch(cm, camId, true)
                Thread.sleep(180L)
                setTorch(cm, camId, false)
                var slept = 0L
                while (slept < 1050L && isAlertingFlag.get() && !Thread.currentThread().isInterrupted) {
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

    private fun acquireRadioLocks(context: Context) {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (multicastLock?.isHeld != true) {
                multicastLock = wm.createMulticastLock("jarvis_finder_mcast").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            if (wifiLock?.isHeld != true) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "JarvisAssistant:FinderWifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseRadioLocks() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null

        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun acquireAlertWakeLock(context: Context) {
        try {
            releaseAlertWakeLock()
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            alertWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisAssistant:FinderAlertLock").apply {
                setReferenceCounted(false)
                acquire(AUTO_STOP_MS + 5_000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseAlertWakeLock() {
        try {
            if (alertWakeLock?.isHeld == true) alertWakeLock?.release()
        } catch (_: Exception) {
        }
        alertWakeLock = null
    }

    private fun acquireSendWakeLock(context: Context) {
        try {
            releaseSendWakeLock()
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            sendWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JarvisAssistant:FinderSendLock").apply {
                setReferenceCounted(false)
                acquire(ACK_TIMEOUT_MS + 2_000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseSendWakeLock() {
        try {
            if (sendWakeLock?.isHeld == true) sendWakeLock?.release()
        } catch (_: Exception) {
        }
        sendWakeLock = null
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
