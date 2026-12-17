package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.roundToInt

object ControlPanelManager {

    private const val TAG = "JarvisControl"
    private const val TILE_TIMEOUT_MS = 4800L
    private const val POLL_INTERVAL_MS = 320L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val PERCENT_REGEX = Regex("""\b(\d{1,3})\s*(?:%|persen)?\b""")
    private val WORD_SS_REGEX = Regex("""\bss\b""")
    private val WORD_DATA_REGEX = Regex("""\bdata\b""")
    private val WORD_ON_REGEX = Regex("""\bon\b""")
    private val WORD_OFF_REGEX = Regex("""\boff\b""")

    private enum class TileTarget(
        val label: String,
        val keywords: List<String>,
        val blockedKeywords: List<String> = emptyList()
    ) {
        WIFI(
            label = "Wi-Fi",
            keywords = listOf("wi-fi", "wifi"),
            blockedKeywords = listOf("hotspot", "hospot", "tethering", "penambatan", "direct", "calling", "panggilan")
        ),
        MOBILE_DATA(
            label = "Data seluler",
            keywords = listOf("data seluler", "mobile data", "paket data", "cellular data", "data"),
            blockedKeywords = listOf("penggunaan data", "data usage", "hemat data", "data saver", "roaming")
        ),
        AIRPLANE(
            label = "Mode pesawat",
            keywords = listOf("mode pesawat", "airplane mode", "flight mode", "airplane", "pesawat")
        ),
        HOTSPOT(
            label = "Hotspot",
            keywords = listOf("wi-fi hotspot", "hotspot pribadi", "personal hotspot", "hotspot", "hospot", "tethering", "penambatan")
        ),
        BLUETOOTH(
            label = "Bluetooth",
            keywords = listOf("bluetooth", "blutut")
        ),
        LOCATION(
            label = "Lokasi",
            keywords = listOf("lokasi", "location", "gps")
        ),
        DARK_MODE(
            label = "Mode gelap",
            keywords = listOf("mode gelap", "tema gelap", "dark mode", "dark theme")
        ),
        AUTO_ROTATE(
            label = "Rotasi otomatis",
            keywords = listOf("rotasi otomatis", "putar otomatis", "auto-rotate", "auto rotate", "rotate")
        )
    }

    private data class PendingTileAction(
        val target: TileTarget,
        val turnOn: Boolean,
        val startedAtMs: Long,
        var usedSwipeFallback: Boolean = false,
        var clickAttempts: Int = 0,
        var waitingVerify: Boolean = false,
        val onReply: (String) -> Unit
    )

    private var activeTileAction: PendingTileAction? = null
    private var tilePollRunnable: Runnable? = null

    /**
     * Panggil ini di router perintah suara SEBELUM pencarian nama aplikasi.
     * Return true kalau perintah dikenali sebagai perintah Control Panel.
     */
    fun handleCommand(
        context: Context,
        rawCommand: String,
        onReply: (String) -> Unit
    ): Boolean {
        val appCtx = context.applicationContext
        val clean = normalizeCommand(rawCommand)
        if (clean.isEmpty()) return false

        // 1. Buka / tutup Control Panel itu sendiri
        if (clean.contains("buka control panel") || clean.contains("buka panel kontrol") ||
            clean.contains("tarik panel") || clean.contains("buka quick setting")
        ) {
            val svc = JarvisAccessibilityService.instance
            if (svc == null) {
                replyAndShow(appCtx, "Aktifkan Aksesibilitas Jarvis dulu ya, Tuan.", onReply)
                return true
            }
            DynamicBarController.hideImmediate()
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            onReply("Baik Tuan, panel kontrol dibuka.")
            return true
        }
        if (clean.contains("tutup control panel") || clean.contains("tutup panel kontrol") ||
            clean.contains("tutup panel")
        ) {
            val svc = JarvisAccessibilityService.instance ?: return false
            closePanel(svc)
            replyAndShow(appCtx, "Baik Tuan, panel kontrol ditutup.", onReply)
            return true
        }

        // 2. Screenshot
        if (clean.contains("screenshot") || clean.contains("screen shot") ||
            clean.contains("tangkap layar") || clean.contains("foto layar") ||
            WORD_SS_REGEX.containsMatchIn(clean)
        ) {
            takeScreenshot(appCtx, onReply)
            return true
        }

        // 3. Senter / Flashlight
        if (clean.contains("senter") || clean.contains("flashlight") || clean.contains("flash")) {
            val turnOn = detectTurnOn(clean)
            if (turnOn != null) {
                setFlashlight(appCtx, turnOn, onReply)
                return true
            }
        }

        // 4. Mode suara (Getar / Senyap / Normal)
        if (clean.contains("mode getar") || clean.contains("aktifkan getar")) {
            setRingerMode(appCtx, AudioManager.RINGER_MODE_VIBRATE, "Mode getar", onReply)
            return true
        }
        if (clean.contains("mode senyap") || clean.contains("mode diam") || clean.contains("mode silent")) {
            setRingerMode(appCtx, AudioManager.RINGER_MODE_SILENT, "Mode senyap", onReply)
            return true
        }
        if (clean.contains("mode normal") || clean.contains("mode dering") || clean.contains("aktifkan dering")) {
            setRingerMode(appCtx, AudioManager.RINGER_MODE_NORMAL, "Mode dering normal", onReply)
            return true
        }

        // 5. Kecerahan layar (Brightness)
        if (clean.contains("kecerahan") || clean.contains("brightness") ||
            clean.contains("terangkan layar") || clean.contains("redupkan layar") ||
            clean.contains("gelapkan layar") || clean.contains("layar lebih terang") ||
            clean.contains("layar lebih redup")
        ) {
            handleBrightnessCommand(appCtx, clean, onReply)
            return true
        }

        // 6. Volume / Suara
        val isVolume = (clean.contains("volume") || clean.contains("volum") ||
            (clean.contains("suara") && !clean.contains("telepon") &&
                !clean.contains("telpon") && !clean.contains("panggilan"))) ||
            clean.contains("bisukan") || clean.contains("mute") || clean.contains("unmute")
        if (isVolume) {
            handleVolumeCommand(appCtx, clean, onReply)
            return true
        }

        // 7. Toggle Panel Kontrol (urutan penting: Hotspot dicek sebelum Wi-Fi!)
        val desiredState = detectTurnOn(clean)
        if (desiredState != null) {
            when {
                clean.contains("hotspot") || clean.contains("hospot") ||
                    clean.contains("tethering") || clean.contains("penambatan") -> {
                    startTileToggle(appCtx, TileTarget.HOTSPOT, desiredState, onReply)
                    return true
                }
                clean.contains("mode pesawat") || clean.contains("pesawat") ||
                    clean.contains("airplane") || clean.contains("flight mode") -> {
                    startTileToggle(appCtx, TileTarget.AIRPLANE, desiredState, onReply)
                    return true
                }
                clean.contains("wi-fi") || clean.contains("wifi") -> {
                    startTileToggle(appCtx, TileTarget.WIFI, desiredState, onReply)
                    return true
                }
                clean.contains("data seluler") || clean.contains("mobile data") ||
                    clean.contains("paket data") || clean.contains("cellular") ||
                    WORD_DATA_REGEX.containsMatchIn(clean) -> {
                    startTileToggle(appCtx, TileTarget.MOBILE_DATA, desiredState, onReply)
                    return true
                }
                clean.contains("bluetooth") || clean.contains("blutut") -> {
                    startTileToggle(appCtx, TileTarget.BLUETOOTH, desiredState, onReply)
                    return true
                }
                clean.contains("rotasi") || clean.contains("putar otomatis") || clean.contains("rotate") -> {
                    handleAutoRotate(appCtx, desiredState, onReply)
                    return true
                }
                clean.contains("lokasi") || clean.contains("location") || clean.contains("gps") -> {
                    startTileToggle(appCtx, TileTarget.LOCATION, desiredState, onReply)
                    return true
                }
                clean.contains("mode gelap") || clean.contains("tema gelap") || clean.contains("dark mode") -> {
                    startTileToggle(appCtx, TileTarget.DARK_MODE, desiredState, onReply)
                    return true
                }
            }
        }

        return false
    }

    fun cancelPending() {
        tilePollRunnable?.let { mainHandler.removeCallbacks(it) }
        tilePollRunnable = null
        activeTileAction = null
    }

    // ==================== KECERAHAN LAYAR ====================

    private fun handleBrightnessCommand(
        context: Context,
        clean: String,
        onReply: (String) -> Unit
    ) {
        if (!Settings.System.canWrite(context)) {
            openWriteSettingsPermission(context)
            replyAndShow(
                context,
                "Baik Tuan, izinkan ubah setelan sistem dulu agar saya bisa atur kecerahan.",
                onReply
            )
            return
        }

        val resolver = context.contentResolver
        if (clean.contains("otomatis") || clean.contains("auto")) {
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
            replyAndShow(context, "Baik Tuan, kecerahan otomatis diaktifkan.", onReply)
            return
        }

        Settings.System.putInt(
            resolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )

        val currentRaw = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            .coerceIn(0, 255)
        val currentPercent = (currentRaw / 2.55f).roundToInt().coerceIn(0, 100)

        val explicitPercent = PERCENT_REGEX.find(clean)?.groupValues?.get(1)?.toIntOrNull()
        val targetPercent = when {
            explicitPercent != null -> explicitPercent.coerceIn(5, 100)
            clean.contains("maksimal") || clean.contains("penuh") || clean.contains("full") || clean.contains("paling terang") -> 100
            clean.contains("minimal") || clean.contains("paling redup") || clean.contains("paling gelap") -> 8
            clean.contains("setengah") || clean.contains("sedang") -> 50
            clean.contains("naik") || clean.contains("tambah") || clean.contains("terang") ||
                clean.contains("besar") || clean.contains("tinggi") -> (currentPercent + 20).coerceAtMost(100)
            clean.contains("turun") || clean.contains("kurang") || clean.contains("redup") ||
                clean.contains("gelap") || clean.contains("kecil") || clean.contains("rendah") -> (currentPercent - 20).coerceAtLeast(5)
            else -> {
                replyAndShow(context, "Kecerahan layar saat ini $currentPercent persen, Tuan.", onReply)
                return
            }
        }

        val targetRaw = (targetPercent * 2.55f).roundToInt().coerceIn(1, 255)
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, targetRaw)
        replyAndShow(context, "Baik Tuan, kecerahan layar diatur ke $targetPercent persen.", onReply)
    }

    // ==================== VOLUME & MODE SUARA ====================

    private fun handleVolumeCommand(
        context: Context,
        clean: String,
        onReply: (String) -> Unit
    ) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val (streamType, streamLabel) = when {
            clean.contains("alarm") -> Pair(AudioManager.STREAM_ALARM, "alarm")
            clean.contains("notifikasi") || clean.contains("notif") -> Pair(AudioManager.STREAM_NOTIFICATION, "notifikasi")
            clean.contains("dering") || clean.contains("ringtone") -> Pair(AudioManager.STREAM_RING, "dering")
            else -> Pair(AudioManager.STREAM_MUSIC, "media")
        }

        val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val curVol = am.getStreamVolume(streamType)
        val curPct = (curVol * 100f / maxVol).roundToInt()

        val explicitPercent = PERCENT_REGEX.find(clean)?.groupValues?.get(1)?.toIntOrNull()
        val targetVol = when {
            clean.contains("unmute") || clean.contains("nyalakan suara") -> {
                if (curVol > 0) curVol else (maxVol * 0.5f).roundToInt().coerceAtLeast(1)
            }
            clean.contains("bisukan") || clean.contains("mute") || clean.contains("senyap") || clean.contains("nol") -> 0
            explicitPercent != null -> ((explicitPercent.coerceIn(0, 100) / 100f) * maxVol).roundToInt()
            clean.contains("maksimal") || clean.contains("penuh") || clean.contains("full") -> maxVol
            clean.contains("minimal") -> (maxVol * 0.1f).roundToInt().coerceAtLeast(1)
            clean.contains("setengah") || clean.contains("sedang") -> (maxVol * 0.5f).roundToInt()
            clean.contains("naik") || clean.contains("besar") || clean.contains("keras") ||
                clean.contains("tambah") || clean.contains("tinggi") -> {
                val step = (maxVol * 0.2f).roundToInt().coerceAtLeast(1)
                (curVol + step).coerceAtMost(maxVol)
            }
            clean.contains("turun") || clean.contains("kecil") || clean.contains("pelan") ||
                clean.contains("kurang") || clean.contains("rendah") -> {
                val step = (maxVol * 0.2f).roundToInt().coerceAtLeast(1)
                (curVol - step).coerceAtLeast(0)
            }
            else -> {
                replyAndShow(context, "Volume $streamLabel saat ini $curPct persen, Tuan.", onReply)
                return
            }
        }

        try {
            am.setStreamVolume(streamType, targetVol, AudioManager.FLAG_SHOW_UI)
            val newPct = (targetVol * 100f / maxVol).roundToInt()
            val msg = if (targetVol == 0) {
                "Baik Tuan, volume $streamLabel dibisukan."
            } else {
                "Baik Tuan, volume $streamLabel diatur ke $newPct persen."
            }
            replyAndShow(context, msg, onReply)
        } catch (e: SecurityException) {
            replyAndShow(
                context,
                "Maaf Tuan, akses ubah volume $streamLabel ditahan sistem. Aktifkan izin Jangan Ganggu dulu.",
                onReply
            )
        }
    }

    private fun setRingerMode(
        context: Context,
        mode: Int,
        label: String,
        onReply: (String) -> Unit
    ) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (mode == AudioManager.RINGER_MODE_SILENT) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.isNotificationPolicyAccessGranted) {
                try {
                    val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {
                }
                replyAndShow(
                    context,
                    "Baik Tuan, aktifkan izin Akses Jangan Ganggu dulu untuk mode senyap.",
                    onReply
                )
                return
            }
        }

        try {
            am.ringerMode = mode
            replyAndShow(context, "Baik Tuan, $label diaktifkan.", onReply)
        } catch (_: SecurityException) {
            replyAndShow(context, "Maaf Tuan, sistem menolak ubah mode suara.", onReply)
        }
    }

    // ==================== SENTER, ROTASI & SCREENSHOT ====================

    private fun setFlashlight(
        context: Context,
        turnOn: Boolean,
        onReply: (String) -> Unit
    ) {
        try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var rearCamId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val isBack = chars.get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
                if (hasFlash && isBack) {
                    rearCamId = id
                    break
                }
            }
            if (rearCamId == null) {
                replyAndShow(context, "Maaf Tuan, lampu senter tidak ditemukan di perangkat ini.", onReply)
                return
            }
            cm.setTorchMode(rearCamId, turnOn)
            val word = if (turnOn) "dihidupkan" else "dimatikan"
            replyAndShow(context, "Baik Tuan, senter sudah $word.", onReply)
        } catch (e: Exception) {
            Log.w(TAG, "Gagal toggle senter: ${e.message}")
            replyAndShow(context, "Maaf Tuan, gagal mengatur senter.", onReply)
        }
    }

    private fun handleAutoRotate(
        context: Context,
        turnOn: Boolean,
        onReply: (String) -> Unit
    ) {
        if (Settings.System.canWrite(context)) {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (turnOn) 1 else 0
            )
            val word = if (turnOn) "dihidupkan" else "dimatikan"
            replyAndShow(context, "Baik Tuan, rotasi otomatis sudah $word.", onReply)
            return
        }
        startTileToggle(context, TileTarget.AUTO_ROTATE, turnOn, onReply)
    }

    private fun takeScreenshot(
        context: Context,
        onReply: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            replyAndShow(context, "Maaf Tuan, screenshot otomatis butuh Android 9 ke atas.", onReply)
            return
        }
        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            replyAndShow(context, "Aktifkan Aksesibilitas Jarvis dulu untuk screenshot, Tuan.", onReply)
            return
        }

        DynamicBarController.hideImmediate()
        mainHandler.postDelayed({
            val ok = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            mainHandler.postDelayed({
                if (ok) {
                    replyAndShow(context, "Baik Tuan, tangkapan layar sudah diambil.", onReply)
                } else {
                    replyAndShow(context, "Maaf Tuan, sistem gagal mengambil tangkapan layar.", onReply)
                }
            }, 600L)
        }, 350L)
    }

    // ==================== QUICK SETTINGS TILE AUTO-TOGGLE ====================

    private fun startTileToggle(
        context: Context,
        target: TileTarget,
        turnOn: Boolean,
        onReply: (String) -> Unit
    ) {
        // Cek kondisi sistem langsung (jika didukung Android) sebelum menarik panel
        val currentState = readSystemState(context, target)
        if (currentState == turnOn) {
            val statusWord = if (turnOn) "menyala" else "mati"
            replyAndShow(context, "Baik Tuan, ${target.label} sudah $statusWord.", onReply)
            return
        }

        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            openFallbackSettings(context, target)
            replyAndShow(
                context,
                "Baik Tuan, pengaturan ${target.label} dibuka. Aktifkan Aksesibilitas agar otomatis.",
                onReply
            )
            return
        }

        cancelPending()
        activeTileAction = PendingTileAction(
            target = target,
            turnOn = turnOn,
            startedAtMs = SystemClock.elapsedRealtime(),
            onReply = onReply
        )

        DynamicBarController.hideImmediate()
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        scheduleNextTilePoll(context, 650L)
    }

    private fun scheduleNextTilePoll(context: Context, delayMs: Long) {
        tilePollRunnable?.let { mainHandler.removeCallbacks(it) }
        tilePollRunnable = Runnable {
            tilePollRunnable = null
            processTileStep(context)
        }
        mainHandler.postDelayed(tilePollRunnable!!, delayMs)
    }

    private fun processTileStep(context: Context) {
        val action = activeTileAction ?: return
        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            cancelPending()
            replyAndShow(context, "Maaf Tuan, Aksesibilitas Jarvis terputus.", action.onReply)
            return
        }

        val elapsed = SystemClock.elapsedRealtime() - action.startedAtMs
        if (action.waitingVerify) {
            val afterState = readSystemState(context, action.target)
            closePanel(svc)
            cancelPending()
            val word = if (action.turnOn) "dihidupkan" else "dimatikan"
            if (afterState == action.turnOn || afterState == null) {
                replyAndShow(context, "Baik Tuan, ${action.target.label} sudah $word.", action.onReply)
            } else {
                replyAndShow(
                    context,
                    "Baik Tuan, tombol ${action.target.label} sudah ditekan. Cek layar jika perlu dibuka kunci atau konfirmasi.",
                    action.onReply
                )
            }
            return
        }

        if (elapsed > TILE_TIMEOUT_MS) {
            closePanel(svc)
            cancelPending()
            openFallbackSettings(context, action.target)
            replyAndShow(
                context,
                "Baik Tuan, saya bukakan pengaturan ${action.target.label} langsung.",
                action.onReply
            )
            return
        }

        val root = svc.rootInActiveWindow
        if (root == null) {
            scheduleNextTilePoll(context, POLL_INTERVAL_MS)
            return
        }

        val (screenW, screenH) = getRealScreenSize(context)
        val nodes = collectVisibleNodes(root, maxNodes = 260)
        val tileNode = findTileNode(nodes, action.target, screenH)

        if (tileNode == null) {
            // Pada beberapa HP (Control Center terpisah di kanan atas), tarik gesture 1x sebagai cadangan
            if (!action.usedSwipeFallback && elapsed >= 1200L) {
                action.usedSwipeFallback = true
                dispatchPullDownRight(svc, screenW, screenH)
                scheduleNextTilePoll(context, 750L)
                return
            }
            scheduleNextTilePoll(context, POLL_INTERVAL_MS)
            return
        }

        // Cek status tile bila tidak tersedia lewat pembaca sistem
        val sysState = readSystemState(context, action.target)
        val uiState = sysState ?: detectNodeToggleState(tileNode)
        if (uiState == action.turnOn) {
            closePanel(svc)
            cancelPending()
            val statusWord = if (action.turnOn) "menyala" else "mati"
            replyAndShow(context, "Baik Tuan, ${action.target.label} sudah $statusWord.", action.onReply)
            return
        }

        val clicked = performClickOrTap(svc, tileNode, forceTap = action.clickAttempts > 0)
        Log.d(TAG, "Klik tile ${action.target.label} (turnOn=${action.turnOn}): ok=$clicked")
        if (clicked) {
            action.clickAttempts++
            action.waitingVerify = true
            scheduleNextTilePoll(context, 650L)
        } else {
            scheduleNextTilePoll(context, POLL_INTERVAL_MS)
        }
    }

    private fun readSystemState(context: Context, target: TileTarget): Boolean? {
        return when (target) {
            TileTarget.WIFI -> {
                try {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    wm.isWifiEnabled
                } catch (_: Exception) {
                    null
                }
            }
            TileTarget.AIRPLANE -> {
                try {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                } catch (_: Exception) {
                    null
                }
            }
            TileTarget.BLUETOOTH -> {
                try {
                    val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    bm?.adapter?.isEnabled
                } catch (_: Exception) {
                    null
                }
            }
            TileTarget.AUTO_ROTATE -> {
                try {
                    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        }
    }

    private fun findTileNode(
        nodes: List<AccessibilityNodeInfo>,
        target: TileTarget,
        screenH: Int
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        for (node in nodes) {
            node.getBoundsInScreen(rect)
            if (rect.width() < 44 || rect.height() < 44) continue
            // Hindari ikon kecil di status bar paling atas
            if (rect.centerY() < screenH * 0.11f || rect.centerY() > screenH * 0.90f) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (desc.isEmpty() && txt.isEmpty()) continue
            val combined = "$desc $txt"

            if (target.blockedKeywords.any { combined.contains(it) }) continue

            var score = 0
            for (kw in target.keywords) {
                val exactMatch = desc == kw || txt == kw
                val wordMatch = if (kw == "data") {
                    WORD_DATA_REGEX.containsMatchIn(combined)
                } else {
                    combined.contains(kw)
                }
                if (exactMatch) {
                    score = maxOf(score, 120)
                } else if (wordMatch) {
                    score = maxOf(score, 90)
                }
            }

            if (score > 0) {
                if (node.isClickable) score += 20
                else if (node.parent?.isClickable == true) score += 10
                if (node.isCheckable) score += 10
                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                }
            }
        }
        return bestNode
    }

    private fun detectNodeToggleState(node: AccessibilityNodeInfo): Boolean? {
        val offTokens = listOf("nonaktif", "tidak aktif", "mati", "terputus", "disabled", "disconnected")
        val onTokens = listOf("aktif", "nyala", "hidup", "tersambung", "terhubung", "connected", "enabled")

        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 3) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val stateDesc = cur.stateDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                if (stateDesc.isNotEmpty()) {
                    if (WORD_OFF_REGEX.containsMatchIn(stateDesc) || offTokens.any { stateDesc.contains(it) }) {
                        return false
                    }
                    if (WORD_ON_REGEX.containsMatchIn(stateDesc) || onTokens.any { stateDesc.contains(it) }) {
                        return true
                    }
                }
            }

            val desc = cur.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (desc.isNotEmpty()) {
                val hasOff = WORD_OFF_REGEX.containsMatchIn(desc) || offTokens.any { desc.contains(it) }
                val hasOn = WORD_ON_REGEX.containsMatchIn(desc) || onTokens.any { desc.contains(it) }
                if (hasOff && !hasOn) return false
                if (hasOn && !hasOff) return true
            }

            if (cur.isCheckable) {
                return cur.isChecked
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun closePanel(svc: JarvisAccessibilityService) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    private fun dispatchPullDownRight(svc: JarvisAccessibilityService, screenW: Int, screenH: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val x = (screenW * 0.80f).coerceIn(1f, (screenW - 1).toFloat())
        val path = Path().apply {
            moveTo(x, screenH * 0.01f)
            lineTo(x, screenH * 0.52f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, mainHandler)
    }

    private fun openFallbackSettings(context: Context, target: TileTarget) {
        val intent = when (target) {
            TileTarget.WIFI -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }
            TileTarget.MOBILE_DATA -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIRELESS_SETTINGS)
                }
            }
            TileTarget.AIRPLANE -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            TileTarget.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            TileTarget.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            TileTarget.DARK_MODE, TileTarget.AUTO_ROTATE -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            TileTarget.HOTSPOT -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membuka settings fallback: ${e.message}")
        }
    }

    private fun openWriteSettingsPermission(context: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    // ==================== HELPER ====================

    private fun normalizeCommand(raw: String): String {
        return raw.lowercase(Locale("id", "ID"))
            .replace("jarvis", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun detectTurnOn(clean: String): Boolean? {
        val turnOff = clean.contains("matikan") || clean.contains("matiin") ||
            clean.contains("nonaktifkan") || clean.contains("tutup ") ||
            clean.contains("mati") || WORD_OFF_REGEX.containsMatchIn(clean)
        val turnOn = clean.contains("hidupkan") || clean.contains("hidupin") ||
            clean.contains("nyalakan") || clean.contains("nyalain") ||
            clean.contains("aktifkan") || clean.contains("nyala") ||
            WORD_ON_REGEX.containsMatchIn(clean)
        return when {
            turnOff && !turnOn -> false
            turnOn && !turnOff -> true
            else -> null
        }
    }

    private fun collectVisibleNodes(
        root: AccessibilityNodeInfo,
        maxNodes: Int
    ): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>(64)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        while (queue.isNotEmpty() && result.size < maxNodes) {
            val (node, depth) = queue.removeFirst()
            if (depth > 24) continue
            if (node.isVisibleToUser) result.add(node)
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(Pair(child, depth + 1))
            }
        }
        return result
    }

    private fun performClickOrTap(
        svc: JarvisAccessibilityService,
        node: AccessibilityNodeInfo,
        forceTap: Boolean
    ): Boolean {
        if (!forceTap) {
            var cur: AccessibilityNodeInfo? = node
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                cur = cur.parent
                depth++
            }
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return svc.dispatchSingleTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 80L)
    }

    private fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun replyAndShow(
        context: Context,
        message: String,
        onReply: (String) -> Unit
    ) {
        DynamicBarController.show(context, message, DynamicBarController.STATE_LISTENING)
        DynamicBarController.hideWithDelay(2200L)
        onReply(message)
    }
}
