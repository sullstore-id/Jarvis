package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs

class JarvisAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayController: UnlockOverlayController? = null

    @Volatile
    private var isUnlockRunning = false

    private data class PendingSearch(
        val targetPackage: String,
        val query: String,
        val appHint: String,
        val startedAtMs: Long,
        var stage: Int = STAGE_FIND_OR_TYPE,
        var clicksDone: Int = 0,
        var submitAttempts: Int = 0,
        var lastClickRect: Rect? = null,
        var typedEditRect: Rect? = null
    )

    private data class AutoScrollState(
        var enabled: Boolean = false,
        var fallbackTimerSec: Int = 0,
        var currentPkg: String = "",
        var videoStartedAtMs: Long = 0L,
        var lastSwipeAtMs: Long = 0L,
        var lastRatio: Float = -1f,
        var minRatioSeen: Float = 2f,
        var maxRatioSeen: Float = -1f,
        var ratioSawValidBar: Boolean = false,
        var lastTimerSec: Int = -1,
        var minTimerSecSeen: Int = Int.MAX_VALUE,
        var maxTimerSecSeen: Int = -1,
        var totalDurationSec: Int = -1,
        var noBarNoticeShown: Boolean = false,
        var endConfirmCount: Int = 0,
        var videoFingerprint: String = ""
    )

    private var activeSearch: PendingSearch? = null
    private var searchPollRunnable: Runnable? = null

    private val autoScroll = AutoScrollState()
    private var autoScrollRunnable: Runnable? = null

    companion object {
        private const val TAG = "JarvisAccess"
        private const val STAGE_FIND_OR_TYPE = 0
        private const val STAGE_SUBMIT = 1
        private const val SEARCH_TIMEOUT_MS = 13500L
        private const val AUTO_SCROLL_POLL_MS = 380L
        private const val AUTO_SCROLL_COOLDOWN_MS = 2300L

        private val SUPPORTED_VIDEO_PACKAGES = setOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.google.android.youtube",
            "com.instagram.android",
            "com.instagram.lite"
        )

        private val TIME_RATIO_REGEX = Regex("""(\d{1,2}):(\d{2})\s*/\s*(\d{1,2}):(\d{2})""")
        private val NON_LETTER_REGEX = Regex("""[^a-zA-Z]""")

        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun goHome(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_HOME)
        }

        fun goBack(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_BACK)
        }

        fun openRecents(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_RECENTS)
        }

        fun openNotifications(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        }

        fun lockScreenNow(): Boolean {
            val svc = instance ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
        }

        fun scrollNext(): Boolean {
            val svc = instance ?: return false
            svc.resetAutoScrollVideoTracking()
            return svc.dispatchVerticalSwipe(swipeUp = true)
        }

        fun scrollPrev(): Boolean {
            val svc = instance ?: return false
            svc.resetAutoScrollVideoTracking()
            return svc.dispatchVerticalSwipe(swipeUp = false)
        }

        fun likeCurrentVideo(): Boolean {
            val svc = instance ?: return false
            return svc.performLikeAction()
        }

        fun togglePlayPauseVideo(): Boolean {
            val svc = instance ?: return false
            return svc.performPlayPauseAction()
        }

        fun openCommentsPanel(): Boolean {
            val svc = instance ?: return false
            return svc.performOpenComments()
        }

        fun startAutoScroll(timerSeconds: Int = 0): Boolean {
            val svc = instance ?: return false
            svc.mainHandler.post {
                svc.enableAutoScrollInternal(timerSeconds)
            }
            return true
        }

        fun stopAutoScroll(): Boolean {
            val svc = instance ?: return false
            svc.mainHandler.post {
                svc.disableAutoScrollInternal()
            }
            return true
        }

        fun showUnlockOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                if (svc.overlayController == null) {
                    svc.overlayController = UnlockOverlayController(svc)
                }
                svc.overlayController?.show()
            }
        }

        fun hideUnlockOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.overlayController?.hide()
            }
        }

        fun runAutoUnlock(
            includeWakeDelay: Boolean,
            onFinished: ((Boolean, String) -> Unit)? = null
        ): Boolean {
            val svc = instance ?: run {
                onFinished?.invoke(false, "Aksesibilitas Jarvis belum aktif")
                return false
            }
            return svc.executeAutoUnlock(includeWakeDelay, fromOverlay = false, onFinished = onFinished)
        }

        fun scheduleAutoSearch(
            targetPackage: String,
            query: String,
            appHint: String
        ) {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.startAutoSearchSession(targetPackage, query, appHint)
            }
        }

        fun cancelAutoSearch() {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.stopAutoSearchSession()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlayController = UnlockOverlayController(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        disableAutoScrollInternal()
        stopAutoSearchSession()
        overlayController?.hide()
        DynamicBarController.onAccessibilityServiceStopping()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disableAutoScrollInternal()
        stopAutoSearchSession()
        overlayController?.hide()
        DynamicBarController.onAccessibilityServiceStopping()
        mainHandler.removeCallbacksAndMessages(null)
        instance = null
        super.onDestroy()
    }

    fun runAutoUnlockFromOverlay() {
        executeAutoUnlock(includeWakeDelay = false, fromOverlay = true, onFinished = null)
    }

    // ==================== VIDEO GESTURES & MEDIA CONTROL ====================

    private fun dispatchVerticalSwipe(swipeUp: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val (w, h) = getRealScreenSize()
        val x = (w * 0.48f).coerceIn(1f, (w - 1).toFloat())
        val startY = if (swipeUp) h * 0.78f else h * 0.24f
        val endY = if (swipeUp) h * 0.18f else h * 0.80f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    private fun performLikeAction(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val root = rootInActiveWindow
        val activePkg = root?.packageName?.toString() ?: ""

        // Jika di halaman video YouTube biasa (bukan Shorts), klik tombol Suka agar tidak malah lompat +10 detik
        if (root != null && activePkg == "com.google.android.youtube") {
            val (_, screenH) = getRealScreenSize()
            val nodes = collectVisibleNodes(root, maxNodes = 220)
            val isShorts = isYouTubeShortsScreen(nodes, screenH)
            if (!isShorts) {
                val likeBtn = findRegularLikeButton(nodes)
                if (likeBtn != null) {
                    return performClickOnNode(likeBtn)
                }
            }
        }

        // Di TikTok, IG Reels, dan YouTube Shorts: double-tap di tengah tidak pernah un-like
        val (w, h) = getRealScreenSize()
        val cx = (w * 0.48f).coerceIn(1f, (w - 1).toFloat())
        val cy = (h * 0.48f).coerceIn(1f, (h - 1).toFloat())
        return dispatchDoubleTap(cx, cy)
    }

    private fun dispatchDoubleTap(cx: Float, cy: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val tap1Path = Path().apply { moveTo(cx, cy) }
        val tap1Stroke = GestureDescription.StrokeDescription(tap1Path, 0L, 45L)
        val tap1 = GestureDescription.Builder().addStroke(tap1Stroke).build()

        return dispatchGesture(tap1, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.postDelayed({
                    val tap2Path = Path().apply { moveTo(cx, cy) }
                    val tap2Stroke = GestureDescription.StrokeDescription(tap2Path, 0L, 45L)
                    val tap2 = GestureDescription.Builder().addStroke(tap2Stroke).build()
                    dispatchGesture(tap2, null, mainHandler)
                }, 85L)
            }
        }, mainHandler)
    }

    private fun performPlayPauseAction(): Boolean {
        val root = rootInActiveWindow
        val activePkg = root?.packageName?.toString() ?: ""

        // Di Instagram Reels tap tengah biasanya mute/unmute, jadi kirim tombol media sistem dulu
        if (activePkg == "com.instagram.android" || activePkg == "com.instagram.lite") {
            return sendMediaPlayPauseKey()
        }

        // Di YouTube reguler coba klik tombol jeda/putar eksplisit dulu
        if (root != null && activePkg == "com.google.android.youtube") {
            val nodes = collectVisibleNodes(root, maxNodes = 200)
            val toggleBtn = findPlayPauseButton(nodes)
            if (toggleBtn != null && performClickOnNode(toggleBtn)) {
                return true
            }
        }

        // TikTok / YT Shorts: tap tunggal di tengah langsung jeda atau lanjut
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return sendMediaPlayPauseKey()
        }
        val (w, h) = getRealScreenSize()
        val cx = (w * 0.48f).coerceIn(1f, (w - 1).toFloat())
        val cy = (h * 0.48f).coerceIn(1f, (h - 1).toFloat())
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    private fun sendMediaPlayPauseKey(): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Gagal kirim tombol media play/pause: ${e.message}")
            false
        }
    }

    private fun performOpenComments(): Boolean {
        val root = rootInActiveWindow ?: return false
        val (screenW, screenH) = getRealScreenSize()
        val nodes = collectVisibleNodes(root, maxNodes = 240)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        for (node in nodes) {
            if (node.isEditable) continue
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$desc $txt $id"

            if (combined.contains("tulis") || combined.contains("tambah") ||
                combined.contains("add comment") || combined.contains("kirim") ||
                combined.contains("send")
            ) {
                continue
            }

            if (combined.contains("komentar") || combined.contains("comment") || combined.contains("komen")) {
                var score = 50
                if (rect.centerX() > screenW * 0.60f) score += 45
                if (rect.centerY() > screenH * 0.30f && rect.centerY() < screenH * 0.90f) score += 25
                if (node.isClickable || (node.parent?.isClickable == true)) score += 15
                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                }
            }
        }

        return if (bestNode != null) performClickOnNode(bestNode) else false
    }

    // ==================== AUTO SCROLL ENGINE ====================

    private fun enableAutoScrollInternal(timerSeconds: Int) {
        autoScroll.enabled = true
        autoScroll.fallbackTimerSec = timerSeconds.coerceIn(0, 180)
        autoScroll.currentPkg = ""
        autoScroll.lastSwipeAtMs = 0L
        resetAutoScrollVideoTracking()
        scheduleNextAutoScrollPoll(500L)
        Log.d(TAG, "Auto Scroll AKTIF (timerSeconds=${autoScroll.fallbackTimerSec})")
    }

    private fun disableAutoScrollInternal() {
        autoScroll.enabled = false
        autoScrollRunnable?.let { mainHandler.removeCallbacks(it) }
        autoScrollRunnable = null
        Log.d(TAG, "Auto Scroll DIMATIKAN")
    }

    private fun resetAutoScrollVideoTracking() {
        val now = SystemClock.elapsedRealtime()
        autoScroll.videoStartedAtMs = now
        autoScroll.lastRatio = -1f
        autoScroll.minRatioSeen = 2f
        autoScroll.maxRatioSeen = -1f
        autoScroll.ratioSawValidBar = false
        autoScroll.lastTimerSec = -1
        autoScroll.minTimerSecSeen = Int.MAX_VALUE
        autoScroll.maxTimerSecSeen = -1
        autoScroll.totalDurationSec = -1
        autoScroll.noBarNoticeShown = false
        autoScroll.endConfirmCount = 0
        autoScroll.videoFingerprint = ""
    }

    private fun scheduleNextAutoScrollPoll(delayMs: Long) {
        autoScrollRunnable?.let { mainHandler.removeCallbacks(it) }
        if (!autoScroll.enabled) return
        autoScrollRunnable = Runnable {
            autoScrollRunnable = null
            pollAutoScrollStep()
        }
        mainHandler.postDelayed(autoScrollRunnable!!, delayMs)
    }

    private fun pollAutoScrollStep() {
        if (!autoScroll.enabled) return

        // Jangan tabrakan dengan Auto Search
        if (activeSearch != null) {
            scheduleNextAutoScrollPoll(650L)
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            scheduleNextAutoScrollPoll(600L)
            return
        }

        val activePkg = root.packageName?.toString() ?: ""
        if (activePkg == packageName) {
            scheduleNextAutoScrollPoll(650L)
            return
        }

        // Jeda otomatis jika user pindah ke aplikasi selain TikTok / YouTube / Instagram
        if (activePkg !in SUPPORTED_VIDEO_PACKAGES) {
            if (autoScroll.currentPkg.isNotEmpty()) {
                autoScroll.currentPkg = ""
                resetAutoScrollVideoTracking()
            }
            scheduleNextAutoScrollPoll(700L)
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (activePkg != autoScroll.currentPkg) {
            autoScroll.currentPkg = activePkg
            resetAutoScrollVideoTracking()
        }

        if (now - autoScroll.lastSwipeAtMs < AUTO_SCROLL_COOLDOWN_MS) {
            scheduleNextAutoScrollPoll(400L)
            return
        }

        val (screenW, screenH) = getRealScreenSize()
        val nodes = collectVisibleNodes(root, maxNodes = 260)

        // Jeda otomatis jika user sedang mengetik di kotak komentar/pencarian
        if (isUserTypingInApp(nodes, screenW, screenH)) {
            autoScroll.videoStartedAtMs = now
            scheduleNextAutoScrollPoll(650L)
            return
        }

        // Di YouTube, khusus jalankan Auto Scroll di halaman Shorts (hindari scroll komentar video reguler)
        if (activePkg == "com.google.android.youtube" && !isYouTubeShortsScreen(nodes, screenH)) {
            autoScroll.videoStartedAtMs = now
            scheduleNextAutoScrollPoll(700L)
            return
        }

        // Deteksi apakah user sudah geser manual ke video lain (tanpa terpengaruh angka timer/like)
        val fp = extractVideoFingerprint(nodes, screenH)
        if (fp.isNotEmpty() && autoScroll.videoFingerprint.isNotEmpty() && fp != autoScroll.videoFingerprint) {
            if (now - autoScroll.videoStartedAtMs > 1200L) {
                resetAutoScrollVideoTracking()
            }
        }
        if (fp.isNotEmpty()) {
            autoScroll.videoFingerprint = fp
        }

        val elapsed = now - autoScroll.videoStartedAtMs

        // MODE 1: Timer manual sesuai angka yang diucapkan user ("auto scroll 15 detik")
        if (autoScroll.fallbackTimerSec > 0) {
            if (elapsed >= autoScroll.fallbackTimerSec * 1000L) {
                triggerAutoScrollNext(now, "Timer ${autoScroll.fallbackTimerSec}d → Lanjut")
                scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
                return
            }
            scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
            return
        }

        // MODE 2: Pintar — tunggu video habis atau mulai mengulang (loop)
        val ratio = findBottomVideoProgressRatio(nodes, screenW, screenH)
        if (ratio != null) {
            autoScroll.ratioSawValidBar = true
            autoScroll.noBarNoticeShown = false
            autoScroll.minRatioSeen = minOf(autoScroll.minRatioSeen, ratio)

            val movedEnough = (maxOf(autoScroll.maxRatioSeen, ratio) - autoScroll.minRatioSeen) >= 0.14f
            val reachedEnd = movedEnough && autoScroll.lastRatio >= 0.72f && ratio >= 0.96f && elapsed >= 2500L
            val justLooped = movedEnough && autoScroll.maxRatioSeen >= 0.78f && ratio <= 0.22f && elapsed >= 2500L

            if (justLooped || (reachedEnd && (ratio >= 0.985f || autoScroll.endConfirmCount >= 1))) {
                Log.d(TAG, "Auto Scroll trigger (SeekBar) di $activePkg: ratio=$ratio, max=${autoScroll.maxRatioSeen}, min=${autoScroll.minRatioSeen}")
                triggerAutoScrollNext(now, "Video habis → Lanjut")
                scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
                return
            }

            if (reachedEnd) {
                autoScroll.endConfirmCount++
            } else {
                autoScroll.endConfirmCount = 0
            }

            autoScroll.lastRatio = ratio
            autoScroll.maxRatioSeen = maxOf(autoScroll.maxRatioSeen, ratio)
            scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
            return
        }

        // Sinyal B: Teks durasi "0:14 / 0:15" jika tersedia
        val timerInfo = findTimestampProgress(nodes)
        if (timerInfo != null) {
            val (curSec, totalSec) = timerInfo
            autoScroll.totalDurationSec = totalSec
            autoScroll.noBarNoticeShown = false
            autoScroll.minTimerSecSeen = minOf(autoScroll.minTimerSecSeen, curSec)

            val movedEnough = (maxOf(autoScroll.maxTimerSecSeen, curSec) - autoScroll.minTimerSecSeen) >= 2
            val reachedEnd = movedEnough && totalSec >= 4 && curSec >= totalSec - 1 && elapsed >= 2500L
            val justLooped = movedEnough && autoScroll.maxTimerSecSeen >= totalSec - 2 && curSec <= 1 && elapsed >= 2500L

            if (reachedEnd || justLooped) {
                Log.d(TAG, "Auto Scroll trigger (Timestamp) di $activePkg: $curSec/$totalSec")
                triggerAutoScrollNext(now, "Video habis → Lanjut")
                scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
                return
            }

            autoScroll.lastTimerSec = curSec
            autoScroll.maxTimerSecSeen = maxOf(autoScroll.maxTimerSecSeen, curSec)
            scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
            return
        }

        // Jika video ini menyembunyikan progress bar & durasi dari Aksesibilitas, beri tahu sekali secara sopan
        if (elapsed >= 4500L && !autoScroll.ratioSawValidBar && autoScroll.totalDurationSec < 0 && !autoScroll.noBarNoticeShown) {
            autoScroll.noBarNoticeShown = true
            DynamicBarController.show(
                this,
                "Durasi disembunyikan app. Ucap: auto scroll 15 detik",
                DynamicBarController.STATE_LISTENING
            )
            DynamicBarController.hideWithDelay(2600L)
        }

        scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
    }

    private fun triggerAutoScrollNext(now: Long, hudText: String) {
        val ok = dispatchVerticalSwipe(swipeUp = true)
        if (ok) {
            autoScroll.lastSwipeAtMs = now
            resetAutoScrollVideoTracking()
            DynamicBarController.show(this, hudText, DynamicBarController.STATE_LISTENING)
            DynamicBarController.hideWithDelay(1100L)
        }
    }

    private fun findBottomVideoProgressRatio(
        nodes: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int
    ): Float? {
        var bestNodeRatio: Float? = null
        var bestBottom = -1
        val rect = Rect()

        for (node in nodes) {
            val range = node.rangeInfo ?: continue
            val min = range.min
            val max = range.max
            val cur = range.current
            if (min.isNaN() || max.isNaN() || cur.isNaN() || max <= min) continue

            val id = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            if (id.contains("volume") || id.contains("brightness") || id.contains("rating")) continue

            node.getBoundsInScreen(rect)
            if (rect.width() < screenW * 0.55f) continue
            if (rect.height() <= 0 || rect.height() > screenH * 0.12f) continue
            if (rect.centerY() < screenH * 0.72f || rect.centerY() > screenH * 0.995f) continue

            val ratio = ((cur - min) / (max - min)).coerceIn(0f, 1f)
            if (rect.bottom > bestBottom) {
                bestBottom = rect.bottom
                bestNodeRatio = ratio
            }
        }
        return bestNodeRatio
    }

    private fun findTimestampProgress(nodes: List<AccessibilityNodeInfo>): Pair<Int, Int>? {
        for (node in nodes) {
            val raw = node.text?.toString() ?: node.contentDescription?.toString() ?: continue
            if (raw.length > 26 || !raw.contains(":")) continue
            val m = TIME_RATIO_REGEX.find(raw) ?: continue
            val curMin = m.groupValues[1].toIntOrNull() ?: continue
            val curSecPart = m.groupValues[2].toIntOrNull() ?: continue
            val totMin = m.groupValues[3].toIntOrNull() ?: continue
            val totSecPart = m.groupValues[4].toIntOrNull() ?: continue

            val curTotal = curMin * 60 + curSecPart
            val durTotal = totMin * 60 + totSecPart
            if (durTotal >= 3 && curTotal <= durTotal) {
                return Pair(curTotal, durTotal)
            }
        }
        return null
    }

    private fun isYouTubeShortsScreen(nodes: List<AccessibilityNodeInfo>, screenH: Int): Boolean {
        val rect = Rect()
        for (node in nodes) {
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            if (id.contains("reel_player") || id.contains("reel_progress") ||
                id.contains("reel_recycler") || id.contains("shorts_player")
            ) {
                return true
            }
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (desc.contains("remix") && desc.contains("video")) {
                return true
            }
            val range = node.rangeInfo
            if (range != null) {
                node.getBoundsInScreen(rect)
                if (rect.centerY() > screenH * 0.78f && rect.height() <= screenH * 0.10f) {
                    return true
                }
            }
        }
        return false
    }

    private fun isUserTypingInApp(
        nodes: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int
    ): Boolean {
        val rect = Rect()
        for (node in nodes) {
            val cls = node.className?.toString() ?: ""
            val isEdit = node.isEditable || cls.contains("EditText", ignoreCase = true)
            if (!isEdit) continue
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (node.isFocused || (rect.width() > screenW * 0.45f && rect.top < screenH * 0.94f)) {
                return true
            }
        }
        return false
    }

    private fun findRegularLikeButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        for (node in nodes) {
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT) ?: ""
            if ((desc.contains("suka video ini") || desc.contains("like this video")) && !node.isSelected) {
                return node
            }
        }
        return null
    }

    private fun findPlayPauseButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        for (node in nodes) {
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (desc == "jeda video" || desc == "pause video" ||
                desc == "putar video" || desc == "play video"
            ) {
                return node
            }
        }
        return null
    }

    private fun extractVideoFingerprint(nodes: List<AccessibilityNodeInfo>, screenH: Int): String {
        val rect = Rect()
        var best = ""
        for (node in nodes) {
            val raw = node.text?.toString() ?: continue
            if (raw.length < 6 || raw.length > 80 || raw.contains(":")) continue
            node.getBoundsInScreen(rect)
            if (rect.centerY() < screenH * 0.50f || rect.centerY() > screenH * 0.92f) continue
            val letters = NON_LETTER_REGEX.replace(raw, "").lowercase(Locale.ROOT)
            if (letters.length >= 6 && letters.length > best.length) {
                best = letters.take(28)
            }
        }
        return best
    }

    // ==================== AUTO SEARCH AUTOMATION ====================

    private fun startAutoSearchSession(targetPackage: String, query: String, appHint: String) {
        stopAutoSearchSession()
        activeSearch = PendingSearch(
            targetPackage = targetPackage,
            query = query,
            appHint = appHint,
            startedAtMs = SystemClock.elapsedRealtime()
        )
        scheduleNextSearchPoll(950L)
    }

    private fun stopAutoSearchSession() {
        searchPollRunnable?.let { mainHandler.removeCallbacks(it) }
        searchPollRunnable = null
        activeSearch = null
    }

    private fun scheduleNextSearchPoll(delayMs: Long) {
        searchPollRunnable?.let { mainHandler.removeCallbacks(it) }
        searchPollRunnable = Runnable {
            searchPollRunnable = null
            processAutoSearchStep()
        }
        mainHandler.postDelayed(searchPollRunnable!!, delayMs)
    }

    private fun processAutoSearchStep() {
        val session = activeSearch ?: return
        val elapsed = SystemClock.elapsedRealtime() - session.startedAtMs
        if (elapsed > SEARCH_TIMEOUT_MS) {
            Log.w(TAG, "Auto search timeout untuk ${session.targetPackage}")
            stopAutoSearchSession()
            DynamicBarController.updateSubtitle("Kolom cari tidak ditemukan.")
            DynamicBarController.hideWithDelay(1800L)
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            scheduleNextSearchPoll(650L)
            return
        }

        val activePkg = root.packageName?.toString() ?: ""
        if (activePkg != session.targetPackage) {
            scheduleNextSearchPoll(650L)
            return
        }

        val (screenW, screenH) = getRealScreenSize()
        val nodes = collectVisibleNodes(root, maxNodes = 260)

        if (session.stage == STAGE_FIND_OR_TYPE) {
            val editNode = findBestSearchEditText(nodes, screenH)
            if (editNode != null) {
                val editRect = Rect()
                editNode.getBoundsInScreen(editRect)

                if (!editNode.isFocused) {
                    editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        session.query
                    )
                }
                val typed = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (typed) {
                    session.stage = STAGE_SUBMIT
                    session.typedEditRect = editRect
                    DynamicBarController.show(
                        this,
                        "Mengetik: ${session.query}",
                        DynamicBarController.STATE_LISTENING
                    )
                    scheduleNextSearchPoll(500L)
                    return
                } else {
                    performClickOnNode(editNode)
                    scheduleNextSearchPoll(650L)
                    return
                }
            }

            if (session.clicksDone < 3) {
                val trigger = findBestSearchTrigger(
                    nodes = nodes,
                    screenW = screenW,
                    screenH = screenH,
                    appHint = session.appHint,
                    clicksDone = session.clicksDone,
                    lastClickRect = session.lastClickRect
                )
                if (trigger != null) {
                    val triggerRect = Rect()
                    trigger.getBoundsInScreen(triggerRect)
                    val clicked = performClickOnNode(trigger)
                    Log.d(TAG, "Klik pemicu cari ke-${session.clicksDone + 1} di ${session.targetPackage}: ok=$clicked rect=$triggerRect")
                    if (clicked) {
                        session.clicksDone++
                        session.lastClickRect = triggerRect
                        scheduleNextSearchPoll(900L)
                        return
                    }
                }
            }

            scheduleNextSearchPoll(750L)
            return
        }

        if (session.stage == STAGE_SUBMIT) {
            val submitBtn = findTopSubmitButton(nodes, screenH, session.typedEditRect)
            if (submitBtn != null) {
                val clicked = performClickOnNode(submitBtn)
                Log.d(TAG, "Klik tombol submit Cari di ${session.targetPackage}: ok=$clicked")
                if (clicked) {
                    stopAutoSearchSession()
                    DynamicBarController.updateSubtitle("Selesai mencari!")
                    DynamicBarController.hideWithDelay(1800L)
                    return
                }
            }

            val editNode = findBestSearchEditText(nodes, screenH)
            val imeSubmitted = if (editNode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                editNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                false
            }
            if (imeSubmitted) {
                Log.d(TAG, "Submit via ACTION_IME_ENTER berhasil di ${session.targetPackage}")
                stopAutoSearchSession()
                DynamicBarController.updateSubtitle("Selesai mencari!")
                DynamicBarController.hideWithDelay(1800L)
                return
            }

            session.submitAttempts++
            if (session.submitAttempts < 2) {
                scheduleNextSearchPoll(500L)
            } else {
                stopAutoSearchSession()
                DynamicBarController.updateSubtitle("Sudah diketik, Tuan.")
                DynamicBarController.hideWithDelay(2000L)
            }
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
            if (node.isVisibleToUser) {
                result.add(node)
            }
            val childCount = node.childCount
            for (i in 0 until childCount) {
                val child = node.getChild(i) ?: continue
                queue.add(Pair(child, depth + 1))
            }
        }
        return result
    }

    private fun findBestSearchEditText(
        nodes: List<AccessibilityNodeInfo>,
        screenH: Int
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = -1
        val rect = Rect()

        for (node in nodes) {
            val cls = node.className?.toString() ?: ""
            val isEdit = node.isEditable || cls.contains("EditText", ignoreCase = true)
            if (!isEdit) continue

            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            } else {
                ""
            }
            val combined = "$desc $txt $id $hint"

            var score = 0
            if (rect.centerY() < screenH * 0.30f) score += 100
            if (combined.contains("search") || combined.contains("cari") || combined.contains("telusuri")) {
                score += 60
            }
            if (node.isFocused) score += 20

            if (combined.contains("komentar") || combined.contains("comment") ||
                combined.contains("pesan") || combined.contains("message") ||
                combined.contains("chat") || combined.contains("balas") ||
                combined.contains("reply") || combined.contains("tulis")
            ) {
                score -= 100
            }

            if (score > bestScore && score >= 20) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
    }

    private fun findBestSearchTrigger(
        nodes: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int,
        appHint: String,
        clicksDone: Int,
        lastClickRect: Rect?
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        val blockedWords = listOf(
            "hapus", "clear", "batal", "cancel", "kembali", "back", "tutup", "close",
            "filter", "suara", "voice", "kamera", "camera", "scan", "qr", "notif",
            "notification", "bagikan", "share", "suka", "like", "komentar", "comment",
            "simpan", "save", "ikuti", "follow", "profil", "profile", "keranjang", "cart"
        )

        for (node in nodes) {
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue

            if (lastClickRect != null &&
                abs(rect.centerX() - lastClickRect.centerX()) < 36 &&
                abs(rect.centerY() - lastClickRect.centerY()) < 36
            ) {
                continue
            }

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (txt.length > 30) continue

            val combined = "$desc $txt $id"
            if (blockedWords.any { combined.contains(it) }) continue

            val isTopZone = rect.centerY() < screenH * 0.25f
            val isBottomZone = rect.centerY() > screenH * 0.80f
            val isTopRight = isTopZone && rect.centerX() > screenW * 0.62f

            var score = 0
            when (appHint) {
                "instagram" -> {
                    if (clicksDone == 0) {
                        if (desc.contains("cari dan jelajahi") || desc.contains("search and explore") || id.contains("search_tab")) {
                            score = 120
                        } else if (isTopZone && (id.contains("action_bar_search") || id.contains("search_edit_text") || id.contains("search_bar"))) {
                            score = 110
                        } else if (isBottomZone && (desc == "cari" || desc == "search" || desc == "jelajahi" || desc == "explore")) {
                            score = 85
                        }
                    } else {
                        if (isTopZone && (id.contains("search") || txt.contains("cari") || txt.contains("search") || desc.contains("cari") || desc.contains("search") || txt.contains("tanya meta") || txt.contains("ask meta"))) {
                            score = 120
                        } else if (id.contains("action_bar_search") || id.contains("search_bar")) {
                            score = 80
                        }
                    }
                }
                "tiktok" -> {
                    if (isTopRight && (desc == "cari" || desc == "search" || id.contains("search"))) {
                        score = 130
                    } else if (isTopZone && (desc == "cari" || desc == "search" || id.contains("search_bar") || id.contains("search_icon") || id.contains("btn_search") || id.contains("et_search"))) {
                        score = 110
                    } else if (isTopZone && (desc.contains("cari") || desc.contains("search") || txt == "cari" || txt == "search")) {
                        score = 85
                    }
                }
                else -> {
                    if (isTopZone && (id.contains("search") || desc == "cari" || desc == "search" || desc == "telusuri" || txt == "cari" || txt == "search" || txt.contains("cari ") || txt.contains("search "))) {
                        score = 115
                    } else if (isBottomZone && (id.contains("search_tab") || id.contains("nav_search") || desc == "cari" || desc == "search" || desc.contains("cari dan jelajahi"))) {
                        score = 85
                    } else if (id.contains("search_bar") || id.contains("btn_search") || id.contains("search_icon") || desc == "cari" || desc == "search") {
                        score = 65
                    }
                }
            }

            if (score > 0 && (node.isClickable || (node.parent?.isClickable == true))) {
                score += 10
            }

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
    }

    private fun findTopSubmitButton(
        nodes: List<AccessibilityNodeInfo>,
        screenH: Int,
        editRect: Rect?
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        val blockedWords = listOf(
            "hapus", "clear", "batal", "cancel", "tutup", "close", "kembali", "back", "voice", "suara", "scan", "kamera"
        )

        for (node in nodes) {
            if (node.isEditable) continue
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.centerY() > screenH * 0.24f) continue
            if (editRect != null && editRect.contains(rect.centerX(), rect.centerY())) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$desc $txt $id"
            if (blockedWords.any { combined.contains(it) }) continue

            val isRightOfEdit = editRect == null || rect.centerX() > editRect.centerX()
            var score = 0
            if (isRightOfEdit && (txt == "cari" || txt == "search" || txt == "telusuri" || txt == "go")) {
                score = 120
            } else if (isRightOfEdit && (desc == "cari" || desc == "search" || id.contains("search_btn") || id.contains("btn_search") || id.contains("tv_search") || id.contains("search_submit") || id.contains("action_search"))) {
                score = 100
            }

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
    }

    private fun performClickOnNode(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return tapNodeCenter(node)
    }

    private fun tapNodeCenter(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false

        val (w, h) = getRealScreenSize()
        val cx = rect.centerX().toFloat().coerceIn(1f, (w - 1).toFloat())
        val cy = rect.centerY().toFloat().coerceIn(1f, (h - 1).toFloat())

        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    // ==================== AUTO UNLOCK ====================

    private fun executeAutoUnlock(
        includeWakeDelay: Boolean,
        fromOverlay: Boolean,
        onFinished: ((Boolean, String) -> Unit)?
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            val msg = "Gagal: Butuh Android 7.0 ke atas"
            UnlockConfigManager.saveLastResult(this, msg)
            onFinished?.invoke(false, msg)
            return false
        }

        if (isUnlockRunning) {
            return false
        }

        val config = UnlockConfigManager.loadConfig(this)
        if (!UnlockConfigManager.hasValidSequence(config)) {
            val msg = "Gagal: Belum ada titik tersimpan"
            UnlockConfigManager.saveLastResult(this, msg)
            onFinished?.invoke(false, msg)
            return false
        }

        isUnlockRunning = true
        if (fromOverlay) {
            mainHandler.post { overlayController?.setDotsPassThrough(true) }
        }

        val finishAll: (Boolean, String) -> Unit = { ok, msg ->
            isUnlockRunning = false
            UnlockConfigManager.saveLastResult(this, msg)
            if (fromOverlay) {
                mainHandler.post { overlayController?.setDotsPassThrough(false) }
            }
            onFinished?.invoke(ok, msg)
        }

        val initialDelay = if (includeWakeDelay) config.wakeDelayMs else 350L
        mainHandler.postDelayed({
            if (config.swipeEnabled && config.swipeStartY > 0f && config.swipeEndY > 0f) {
                dispatchSwipeStep(config) { swipeOk, swipeMsg ->
                    if (!swipeOk) {
                        finishAll(false, swipeMsg)
                        return@dispatchSwipeStep
                    }
                    if (config.taps.isEmpty()) {
                        finishAll(true, "SUKSES: Geser selesai")
                    } else {
                        mainHandler.postDelayed({
                            dispatchTapSequence(config, 0, finishAll)
                        }, config.afterSwipeDelayMs)
                    }
                }
            } else {
                dispatchTapSequence(config, 0, finishAll)
            }
        }, initialDelay)

        return true
    }

    private fun dispatchSwipeStep(
        config: UnlockConfigManager.UnlockConfig,
        onDone: (Boolean, String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onDone(false, "Butuh Android 7+")
            return
        }

        val (w, h) = getRealScreenSize()
        val sx = config.swipeStartX.coerceIn(1f, (w - 1).toFloat())
        val sy = config.swipeStartY.coerceIn(1f, (h - 1).toFloat())
        val ex = config.swipeEndX.coerceIn(1f, (w - 1).toFloat())
        val ey = config.swipeEndY.coerceIn(1f, (h - 1).toFloat())

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            config.swipeDurationMs.coerceIn(80L, 3000L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.post { onDone(true, "OK") }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post { onDone(false, "GAGAL: Geser dibatalkan sistem") }
            }
        }, mainHandler)

        if (!dispatched) {
            onDone(false, "GAGAL: Sistem menolak perintah geser")
        }
    }

    private fun dispatchTapSequence(
        config: UnlockConfigManager.UnlockConfig,
        index: Int,
        finishAll: (Boolean, String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            finishAll(false, "Butuh Android 7+")
            return
        }

        if (index >= config.taps.size) {
            val swipeText = if (config.swipeEnabled) "Geser + " else ""
            finishAll(true, "SUKSES: $swipeText${config.taps.size} ketuk selesai")
            return
        }

        val (w, h) = getRealScreenSize()
        val pt = config.taps[index]
        val tx = pt.x.coerceIn(1f, (w - 1).toFloat())
        val ty = pt.y.coerceIn(1f, (h - 1).toFloat())
        val stepNum = if (config.swipeEnabled) index + 2 else index + 1

        val path = Path().apply {
            moveTo(tx, ty)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            config.tapDurationMs.coerceIn(40L, 600L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (index + 1 >= config.taps.size) {
                    val swipeText = if (config.swipeEnabled) "Geser + " else ""
                    mainHandler.post {
                        finishAll(true, "SUKSES: $swipeText${config.taps.size} ketuk selesai")
                    }
                } else {
                    mainHandler.postDelayed({
                        dispatchTapSequence(config, index + 1, finishAll)
                    }, config.tapGapMs)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post {
                    finishAll(false, "GAGAL di titik $stepNum (dibatalkan layar kunci)")
                }
            }
        }, mainHandler)

        if (!dispatched) {
            finishAll(false, "GAGAL: Sistem menolak ketuk titik $stepNum")
        }
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
}
