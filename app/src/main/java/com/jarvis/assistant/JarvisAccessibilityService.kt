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
    private var waCallOverlayController: WaCallOverlayController? = null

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

    private data class PendingWhatsAppCall(
        val targetPackage: String,
        val contactName: String,
        val isVideo: Boolean,
        val startAtConfirmOnly: Boolean,
        val startedAtMs: Long,
        var stage: Int,
        var searchClicks: Int = 0,
        var typedEditBottom: Int = 0,
        var searchResultPolls: Int = 0,
        var contactClickAttempts: Int = 0,
        var useTapFallbackContact: Boolean = false,
        var waitChatPolls: Int = 0,
        var headerCleared: Boolean = false,
        var callIconAttempts: Int = 0,
        var useTapFallbackCallIcon: Boolean = false,
        var manualCallTapped: Boolean = false,
        var manualConfirmTapped: Boolean = false,
        var chooserClicks: Int = 0,
        var confirmClicks: Int = 0,
        var useTapFallbackConfirm: Boolean = false,
        var confirmPolls: Int = 0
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

    private var activeWaCall: PendingWhatsAppCall? = null
    private var waCallPollRunnable: Runnable? = null

    private val autoScroll = AutoScrollState()
    private var autoScrollRunnable: Runnable? = null

    companion object {
        private const val TAG = "JarvisAccess"
        private const val STAGE_FIND_OR_TYPE = 0
        private const val STAGE_SUBMIT = 1
        private const val SEARCH_TIMEOUT_MS = 13500L

        private const val STAGE_WA_OPEN_SEARCH = 0
        private const val STAGE_WA_TYPE_CONTACT = 1
        private const val STAGE_WA_PICK_CHAT = 2
        private const val STAGE_WA_CLICK_CALL_ICON = 3
        private const val STAGE_WA_CONFIRM_CALL = 4
        private const val WA_CALL_TIMEOUT_FULL_MS = 20000L
        private const val WA_CALL_TIMEOUT_CONFIRM_MS = 10000L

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

        fun showWaCallOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                if (svc.waCallOverlayController == null) {
                    svc.waCallOverlayController = WaCallOverlayController(svc)
                }
                svc.waCallOverlayController?.show()
            }
        }

        fun hideWaCallOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.waCallOverlayController?.hide()
            }
        }

        fun isWaCallOverlayShowing(): Boolean {
            return instance?.waCallOverlayController?.isOverlayShowing() == true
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

        fun scheduleWhatsAppCall(
            targetPackage: String,
            contactName: String,
            isVideo: Boolean,
            startAtConfirmOnly: Boolean
        ) {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.startWhatsAppCallSession(targetPackage, contactName, isVideo, startAtConfirmOnly)
            }
        }

        fun cancelWhatsAppCall() {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.stopWhatsAppCallSession()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlayController = UnlockOverlayController(this)
        waCallOverlayController = WaCallOverlayController(this)
        GitHubAutoPasteManager.attachService(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        disableAutoScrollInternal()
        stopAutoSearchSession()
        stopWhatsAppCallSession()
        overlayController?.hide()
        waCallOverlayController?.hide()
        GitHubAutoPasteManager.detachService(this)
        DynamicBarController.onAccessibilityServiceStopping()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disableAutoScrollInternal()
        stopAutoSearchSession()
        stopWhatsAppCallSession()
        overlayController?.hide()
        waCallOverlayController?.hide()
        GitHubAutoPasteManager.detachService(this)
        DynamicBarController.onAccessibilityServiceStopping()
        mainHandler.removeCallbacksAndMessages(null)
        instance = null
        super.onDestroy()
    }

    fun runAutoUnlockFromOverlay() {
        executeAutoUnlock(includeWakeDelay = false, fromOverlay = true, onFinished = null)
    }

    fun dispatchSingleTap(x: Float, y: Float, durationMs: Long = 80L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val (w, h) = getRealScreenSize()
        val cx = x.coerceIn(1f, (w - 1).toFloat())
        val cy = y.coerceIn(1f, (h - 1).toFloat())
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 400L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    // ==================== WHATSAPP AUTO CALL AUTOMATION ====================

    private fun startWhatsAppCallSession(
        targetPackage: String,
        contactName: String,
        isVideo: Boolean,
        startAtConfirmOnly: Boolean
    ) {
        waCallOverlayController?.hide()
        stopAutoSearchSession()
        stopWhatsAppCallSession()
        activeWaCall = PendingWhatsAppCall(
            targetPackage = targetPackage,
            contactName = contactName,
            isVideo = isVideo,
            startAtConfirmOnly = startAtConfirmOnly,
            startedAtMs = SystemClock.elapsedRealtime(),
            stage = if (startAtConfirmOnly) STAGE_WA_CONFIRM_CALL else STAGE_WA_OPEN_SEARCH
        )
        val initialDelay = if (startAtConfirmOnly) 550L else 950L
        scheduleNextWaCallPoll(initialDelay)
    }

    private fun stopWhatsAppCallSession() {
        waCallPollRunnable?.let { mainHandler.removeCallbacks(it) }
        waCallPollRunnable = null
        activeWaCall = null
    }

    private fun scheduleNextWaCallPoll(delayMs: Long) {
        waCallPollRunnable?.let { mainHandler.removeCallbacks(it) }
        waCallPollRunnable = Runnable {
            waCallPollRunnable = null
            processWhatsAppCallStep()
        }
        mainHandler.postDelayed(waCallPollRunnable!!, delayMs)
    }

    private fun processWhatsAppCallStep() {
        val session = activeWaCall ?: return
        val maxTimeout = if (session.startAtConfirmOnly) {
            WA_CALL_TIMEOUT_CONFIRM_MS
        } else {
            WA_CALL_TIMEOUT_FULL_MS
        }
        val elapsed = SystemClock.elapsedRealtime() - session.startedAtMs
        if (elapsed > maxTimeout) {
            Log.w(TAG, "Auto call WA timeout di stage=${session.stage}")
            stopWhatsAppCallSession()
            DynamicBarController.show(
                this,
                "Timeout di tahap ${session.stage} (${session.contactName})",
                DynamicBarController.STATE_LISTENING
            )
            DynamicBarController.hideWithDelay(2200L)
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            scheduleNextWaCallPoll(550L)
            return
        }

        val (screenW, screenH) = getRealScreenSize()
        val nodes = collectVisibleNodes(root, maxNodes = 260)
        val activePkg = root.packageName?.toString() ?: ""

        if (activePkg != session.targetPackage) {
            if (isSystemChooserOrContactDialog(activePkg) && session.chooserClicks < 3) {
                val chooserBtn = findSystemWhatsAppChooserButton(nodes, session.targetPackage)
                if (chooserBtn != null) {
                    val clicked = performClickOrTap(chooserBtn, forceTap = session.chooserClicks > 0)
                    Log.d(TAG, "Klik chooser sistem ($activePkg): ok=$clicked")
                    if (clicked) {
                        session.chooserClicks++
                        scheduleNextWaCallPoll(850L)
                        return
                    }
                }
            }
            scheduleNextWaCallPoll(550L)
            return
        }

        // Pengaman utama: jika layar panggilan aktif sudah terbuka, langsung berhenti
        if (isWhatsAppCallScreenActive(nodes)) {
            Log.d(TAG, "Layar panggilan WA aktif ke ${session.contactName}, watcher berhenti.")
            stopWhatsAppCallSession()
            return
        }

        when (session.stage) {
            STAGE_WA_OPEN_SEARCH -> {
                if (findWaSearchEditText(nodes, screenH) != null) {
                    session.stage = STAGE_WA_TYPE_CONTACT
                    scheduleNextWaCallPoll(250L)
                    return
                }

                if (session.searchClicks < 3) {
                    val trigger = findWaSearchTrigger(nodes, screenW, screenH)
                    if (trigger != null && performClickOrTap(trigger, forceTap = session.searchClicks > 0)) {
                        session.searchClicks++
                        session.stage = STAGE_WA_TYPE_CONTACT
                        DynamicBarController.show(
                            this,
                            "Mencari ${session.contactName}...",
                            DynamicBarController.STATE_LISTENING
                        )
                        scheduleNextWaCallPoll(800L)
                        return
                    }
                }
                scheduleNextWaCallPoll(650L)
            }

            STAGE_WA_TYPE_CONTACT -> {
                val editNode = findWaSearchEditText(nodes, screenH)
                if (editNode == null) {
                    if (session.searchClicks < 3) {
                        session.stage = STAGE_WA_OPEN_SEARCH
                    }
                    scheduleNextWaCallPoll(600L)
                    return
                }

                val editRect = Rect()
                editNode.getBoundsInScreen(editRect)
                session.typedEditBottom = editRect.bottom

                if (!editNode.isFocused) {
                    editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        session.contactName
                    )
                }
                val typed = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (typed) {
                    session.stage = STAGE_WA_PICK_CHAT
                    session.searchResultPolls = 0
                    DynamicBarController.show(
                        this,
                        "Mengetik: ${session.contactName}",
                        DynamicBarController.STATE_LISTENING
                    )
                    scheduleNextWaCallPoll(1100L)
                } else {
                    performClickOrTap(editNode, forceTap = true)
                    scheduleNextWaCallPoll(600L)
                }
            }

            STAGE_WA_PICK_CHAT -> {
                val contactNode = findWaContactRow(nodes, screenH, session.contactName, session.typedEditBottom)
                if (contactNode != null && session.contactClickAttempts < 3) {
                    val clicked = performClickOrTap(contactNode, forceTap = session.useTapFallbackContact)
                    Log.d(
                        TAG,
                        "Klik hasil kontak WA '${session.contactName}' (tap=${session.useTapFallbackContact}): ok=$clicked"
                    )
                    if (clicked) {
                        // Sembunyikan Dynamic Bar agar tidak menutupi ikon Telepon / VC di header chat WA
                        DynamicBarController.hideImmediate()
                        session.contactClickAttempts++
                        session.useTapFallbackContact = true
                        session.stage = STAGE_WA_CLICK_CALL_ICON
                        session.waitChatPolls = 0
                        session.headerCleared = false
                        scheduleNextWaCallPoll(900L)
                        return
                    }
                }

                session.searchResultPolls++
                if (session.searchResultPolls >= 8) {
                    stopWhatsAppCallSession()
                    DynamicBarController.show(
                        this,
                        "Kontak ${session.contactName} tidak bisa diklik.",
                        DynamicBarController.STATE_LISTENING
                    )
                    DynamicBarController.hideWithDelay(2200L)
                    return
                }
                scheduleNextWaCallPoll(650L)
            }

            STAGE_WA_CLICK_CALL_ICON -> {
                if (findWaCallConfirmOrMenuButton(nodes, screenH, session.isVideo) != null) {
                    session.stage = STAGE_WA_CONFIRM_CALL
                    session.confirmPolls = 0
                    scheduleNextWaCallPoll(200L)
                    return
                }

                if (!isInsideWhatsAppChatOrContact(nodes, screenH)) {
                    session.waitChatPolls++
                    if (session.waitChatPolls >= 2 && session.contactClickAttempts < 3) {
                        session.stage = STAGE_WA_PICK_CHAT
                    }
                    scheduleNextWaCallPoll(650L)
                    return
                }

                val waCfg = WaCallConfigManager.loadConfig(this)

                // Pastikan Dynamic Bar benar-benar hilang & transisi buka chat selesai sebelum mengetuk header
                DynamicBarController.hideImmediate()
                if (!session.headerCleared) {
                    session.headerCleared = true
                    scheduleNextWaCallPoll(waCfg.tapDelayMs)
                    return
                }

                // PRIORITAS 1: Titik klik manual (Auto Clicker) yang dipasang pengguna
                val hasManualPoint = waCfg.enabled && (
                    (session.isVideo && waCfg.hasVideoPoint()) ||
                        (!session.isVideo && waCfg.hasVoicePoint())
                    )

                if (hasManualPoint && session.callIconAttempts < 2) {
                    val tx = if (session.isVideo) waCfg.videoX else waCfg.voiceX
                    val ty = if (session.isVideo) waCfg.videoY else waCfg.voiceY
                    val tapped = dispatchSingleTap(tx, ty, waCfg.tapDurationMs)
                    Log.d(
                        TAG,
                        "Auto-Clicker WA manual (video=${session.isVideo}) di ($tx, $ty): ok=$tapped"
                    )
                    if (tapped) {
                        session.callIconAttempts++
                        session.manualCallTapped = true
                        session.stage = STAGE_WA_CONFIRM_CALL
                        session.confirmPolls = 0
                        scheduleNextWaCallPoll(waCfg.confirmDelayMs)
                        return
                    }
                }

                // PRIORITAS 2 (Cadangan): Cari node ikon telepon/VC otomatis
                val callIcon = findWaCallIcon(nodes, screenW, screenH, session.isVideo)
                if (callIcon != null && session.callIconAttempts < 3) {
                    val clicked = performClickOrTap(callIcon, forceTap = session.useTapFallbackCallIcon)
                    Log.d(
                        TAG,
                        "Klik ikon telepon WA otomatis (video=${session.isVideo}, tap=${session.useTapFallbackCallIcon}): ok=$clicked"
                    )
                    if (clicked) {
                        session.callIconAttempts++
                        session.useTapFallbackCallIcon = true
                        session.stage = STAGE_WA_CONFIRM_CALL
                        session.confirmPolls = 0
                        scheduleNextWaCallPoll(750L)
                        return
                    }
                }

                scheduleNextWaCallPoll(600L)
            }

            STAGE_WA_CONFIRM_CALL -> {
                val waCfg = WaCallConfigManager.loadConfig(this)

                // Jika pengguna mengaktifkan titik ke-3 (OK konfirmasi pop-up)
                if (waCfg.enabled &&
                    waCfg.confirmEnabled &&
                    waCfg.hasConfirmPoint() &&
                    !session.manualConfirmTapped
                ) {
                    val tappedOk = dispatchSingleTap(
                        waCfg.confirmX,
                        waCfg.confirmY,
                        waCfg.tapDurationMs
                    )
                    Log.d(
                        TAG,
                        "Auto-Clicker WA konfirmasi OK di (${waCfg.confirmX}, ${waCfg.confirmY}): ok=$tappedOk"
                    )
                    if (tappedOk) {
                        session.manualConfirmTapped = true
                        scheduleNextWaCallPoll(850L)
                        return
                    }
                }

                // Deteksi otomatis dialog / BottomSheet konfirmasi panggilan
                val confirmBtn = findWaCallConfirmOrMenuButton(nodes, screenH, session.isVideo)
                if (confirmBtn != null && session.confirmClicks < 3) {
                    val clicked = performClickOrTap(confirmBtn, forceTap = session.useTapFallbackConfirm)
                    Log.d(
                        TAG,
                        "Klik tombol konfirmasi WA (tap=${session.useTapFallbackConfirm}): ok=$clicked"
                    )
                    if (clicked) {
                        session.confirmClicks++
                        session.useTapFallbackConfirm = true
                        scheduleNextWaCallPoll(750L)
                        return
                    }
                }

                // Jika Jalur 1 langsung membuka halaman chat/info kontak (tanpa pop-up), arahkan ke tahap klik
                if (session.startAtConfirmOnly &&
                    session.confirmClicks == 0 &&
                    session.callIconAttempts < 2 &&
                    isInsideWhatsAppChatOrContact(nodes, screenH)
                ) {
                    session.stage = STAGE_WA_CLICK_CALL_ICON
                    session.headerCleared = false
                    session.waitChatPolls = 0
                    scheduleNextWaCallPoll(300L)
                    return
                }

                // Jika ketukan pertama belum meninggalkan halaman chat, ulangi 1x lagi
                if (!session.startAtConfirmOnly &&
                    session.confirmClicks == 0 &&
                    !session.manualConfirmTapped &&
                    session.callIconAttempts == 1 &&
                    session.confirmPolls >= 2 &&
                    isInsideWhatsAppChatOrContact(nodes, screenH)
                ) {
                    session.stage = STAGE_WA_CLICK_CALL_ICON
                    session.headerCleared = true
                    scheduleNextWaCallPoll(300L)
                    return
                }

                session.confirmPolls++
                if (session.confirmPolls >= 5) {
                    stopWhatsAppCallSession()
                    return
                }
                scheduleNextWaCallPoll(650L)
            }
        }
    }

    private fun isSystemChooserOrContactDialog(pkg: String): Boolean {
        val lower = pkg.lowercase(Locale.ROOT)
        return lower == "android" ||
            lower.contains("intentresolver") ||
            lower.contains("contacts") ||
            lower.contains("dialer") ||
            lower.contains("telecom")
    }

    private fun findSystemWhatsAppChooserButton(
        nodes: List<AccessibilityNodeInfo>,
        targetPackage: String
    ): AccessibilityNodeInfo? {
        val isBiz = targetPackage == "com.whatsapp.w4b"
        var hasWhatsAppOnScreen = false
        for (n in nodes) {
            val t = "${n.text ?: ""} ${n.contentDescription ?: ""}".lowercase(Locale.ROOT)
            if (t.contains("whatsapp")) {
                hasWhatsAppOnScreen = true
                break
            }
        }
        if (!hasWhatsAppOnScreen) return null

        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        val blocked = setOf("batal", "batalkan", "cancel", "tidak", "no", "tutup", "close", "tolak", "hapus")

        for (node in nodes) {
            if (node.isEditable) continue
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$txt $desc".trim()
            if (combined.isEmpty() || txt.length > 42) continue
            if (txt in blocked || desc in blocked) continue

            var score = 0
            if (combined.contains("panggilan suara") && combined.contains("whatsapp")) {
                score = 140
            } else if (isBiz && combined.contains("whatsapp") &&
                (combined.contains("business") || combined.contains("bisnis"))
            ) {
                score = 135
            } else if (!isBiz && combined == "whatsapp") {
                score = 125
            } else if (combined.contains("hanya sekali") || combined.contains("just once")) {
                score = 120
            } else if (combined.contains("selalu") || combined.contains("always")) {
                score = 110
            } else if (combined.contains("whatsapp")) {
                score = 100
            }

            if (score > 0 && (node.isClickable || node.parent?.isClickable == true)) {
                score += 10
            }
            if (score > bestScore) {
                bestScore = score
                best = node
            }
        }
        return best
    }

    private fun isWhatsAppCallScreenActive(nodes: List<AccessibilityNodeInfo>): Boolean {
        var hasCancelDialogBtn = false
        var hasActiveCallSignal = false
        var hasCallControls = false

        for (node in nodes) {
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$txt $desc $id"

            if (txt == "batal" || txt == "batalkan" || txt == "cancel" ||
                desc == "batal" || desc == "cancel"
            ) {
                hasCancelDialogBtn = true
            }
            if (combined.contains("akhiri panggilan") || combined.contains("end call") ||
                combined.contains("tutup telepon") || combined.contains("hang up") ||
                combined.contains("bisukan") || combined.contains("unmute") ||
                combined.contains("pengeras suara") ||
                combined.contains("balik kamera") || combined.contains("flip camera") ||
                combined.contains("matikan kamera") || combined.contains("turn off camera") ||
                id.contains("call_control") || id.contains("end_call_btn") ||
                id.contains("mute_btn") || id.contains("speaker_btn") ||
                id.contains("audio_route")
            ) {
                hasCallControls = true
            }
            if (txt == "memanggil" || txt.startsWith("memanggil...") ||
                txt == "berdering" || txt.startsWith("berdering...") ||
                txt == "menghubungkan" || txt.startsWith("menghubungkan...") ||
                txt == "calling" || txt.startsWith("calling...") ||
                txt == "ringing" || txt.startsWith("ringing...") ||
                txt == "connecting" || txt.startsWith("connecting...")
            ) {
                hasActiveCallSignal = true
            }
        }

        if (hasCancelDialogBtn) return false
        return hasCallControls || hasActiveCallSignal
    }

    private fun findWaSearchEditText(
        nodes: List<AccessibilityNodeInfo>,
        screenH: Int
    ): AccessibilityNodeInfo? {
        val rect = Rect()
        for (node in nodes) {
            val cls = node.className?.toString() ?: ""
            val isEdit = node.isEditable || cls.contains("EditText", ignoreCase = true)
            if (!isEdit) continue

            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.centerY() > screenH * 0.28f) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (desc.contains("ketik pesan") || desc.contains("type a message") || id.contains("entry")) {
                continue
            }
            return node
        }
        return null
    }

    private fun findWaSearchTrigger(
        nodes: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        for (node in nodes) {
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.centerY() > screenH * 0.28f) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$desc $txt $id"

            if (combined.contains("kamera") || combined.contains("camera") ||
                combined.contains("opsi lainnya") || combined.contains("more options") ||
                combined.contains("kembali") || combined.contains("back")
            ) {
                continue
            }

            var score = 0
            if (id.contains("menuitem_search") || id.contains("my_search_bar") || id.contains("search_bar")) {
                score = 130
            } else if (rect.centerX() > screenW * 0.55f && (desc == "cari" || desc == "search")) {
                score = 120
            } else if (txt.contains("tanya meta ai atau cari") || txt.contains("ask meta ai or search") ||
                txt == "cari..." || txt == "search..." || txt == "cari" || txt == "search"
            ) {
                score = 115
            } else if (desc.contains("cari") || desc.contains("search")) {
                score = 80
            }

            if (score > 0 && (node.isClickable || node.parent?.isClickable == true)) {
                score += 10
            }

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
    }

    private fun findWaContactRow(
        nodes: List<AccessibilityNodeInfo>,
        screenH: Int,
        contactQuery: String,
        minTopY: Int
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestTop = Int.MAX_VALUE
        val rect = Rect()

        val skipExact = setOf(
            "semua", "belum dibaca", "favorit", "grup", "unread", "all", "groups",
            "foto", "video", "tautan", "links", "gif", "audio", "dokumen", "documents",
            "polling", "polls", "chat", "chats", "kontak", "contacts", "pesan", "messages",
            "kontak di whatsapp", "contacts on whatsapp", "lainnya", "more", "meta ai",
            "tanya meta ai", "ask meta ai", "batal", "cancel", "hapus", "clear"
        )

        val safeEditBottom = if (minTopY in 1..(screenH * 0.35f).toInt()) {
            minTopY
        } else {
            (screenH * 0.14f).toInt()
        }
        val effectiveTop = maxOf(safeEditBottom, (screenH * 0.12f).toInt())

        for (node in nodes) {
            if (node.isEditable) continue
            val rawText = if (!node.text.isNullOrBlank()) {
                node.text.toString().trim()
            } else {
                node.contentDescription?.toString()?.substringBefore(",")?.trim() ?: ""
            }
            if (rawText.length < 2 || rawText.length > 56) continue

            val lower = rawText.lowercase(Locale("id", "ID"))
            if (lower in skipExact) continue
            if (lower.startsWith("anda:") || lower.startsWith("you:") || lower.contains("meta ai")) continue

            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.top < effectiveTop || rect.centerY() > screenH * 0.88f) continue

            val id = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            if (id.contains("single_msg") || id.contains("row_message") ||
                id.contains("snippet") || id.contains("message_text") ||
                id.contains("subtitle") || id.contains("date") ||
                id.contains("filter") || id.contains("chip") ||
                id.contains("meta_ai")
            ) {
                continue
            }

            var score = WhatsAppCallManager.scoreNameMatch(rawText, contactQuery)
            if (score < 55) continue

            if (id.contains("conversations_row_contact_name") ||
                id.contains("contactpicker_row_name") ||
                id.contains("contact_name") ||
                id.contains("title") ||
                id.contains("name")
            ) {
                score += 25
            }

            if (score > bestScore || (score == bestScore && rect.top < bestTop)) {
                bestScore = score
                bestTop = rect.top
                bestNode = node
            }
        }
        return bestNode
    }

    private fun isInsideWhatsAppChatOrContact(nodes: List<AccessibilityNodeInfo>, screenH: Int): Boolean {
        val rect = Rect()
        for (node in nodes) {
            node.getBoundsInScreen(rect)
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val cls = node.className?.toString() ?: ""

            if (rect.centerY() < screenH * 0.22f && (node.isEditable || cls.contains("EditText", ignoreCase = true))) {
                return false
            }
            if (id.contains("conversation_contact_name") || id.contains("entry") ||
                id.contains("voice_note_btn") || id.contains("compose") ||
                id.contains("contact_info") || id.contains("action_call") ||
                txt == "info kontak" || txt == "contact info"
            ) {
                return true
            }
            if ((node.isEditable || cls.contains("EditText", ignoreCase = true)) &&
                rect.centerY() > screenH * 0.50f
            ) {
                return true
            }
        }
        return false
    }

    private fun findWaCallIcon(
        nodes: List<AccessibilityNodeInfo>,
        screenW: Int,
        screenH: Int,
        isVideo: Boolean
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        for (node in nodes) {
            if (node.isEditable) continue
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue

            val inTopRightBar = rect.centerY() <= screenH * 0.20f && rect.centerX() >= screenW * 0.38f
            val inContactProfileArea = rect.centerY() > screenH * 0.20f && rect.centerY() <= screenH * 0.62f
            if (!inTopRightBar && !inContactProfileArea) continue

            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            val combined = "$desc $txt $id"

            if (combined.contains("kembali") || combined.contains("back") ||
                combined.contains("opsi lainnya") || combined.contains("more options") ||
                combined.contains("cari") || combined.contains("search")
            ) {
                continue
            }

            var score = 0
            if (isVideo) {
                if (inTopRightBar && (id.contains("menuitem_video") || id.contains("video_call"))) {
                    score = 135
                } else if (inTopRightBar && (desc.contains("panggilan video") || desc.contains("video call"))) {
                    score = 125
                } else if (inContactProfileArea && (txt == "video" || desc == "video" || desc.contains("video call") || desc.contains("panggilan video"))) {
                    score = 115
                }
            } else {
                if (combined.contains("video")) continue
                if (inTopRightBar && (id.contains("menuitem_call") || id.contains("audio_call") || id.contains("voice_call") || id.contains("action_call"))) {
                    score = 135
                } else if (inTopRightBar && (desc.contains("panggilan suara") || desc.contains("voice call") || desc.contains("audio call"))) {
                    score = 128
                } else if (inTopRightBar && (desc == "panggilan" || desc == "telepon" || desc == "telpon" || desc == "call")) {
                    score = 112
                } else if (inContactProfileArea && (txt == "audio" || txt == "suara" || txt == "telepon" || txt == "panggilan" || txt == "call" || id.contains("call_btn") || id.contains("action_call"))) {
                    score = 110
                } else if (inTopRightBar && (desc.contains("panggilan") || desc.contains("call"))) {
                    score = 90
                }
            }

            if (score > 0 && (node.isClickable || node.parent?.isClickable == true)) {
                score += 10
            }

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
    }

    private fun findWaCallConfirmOrMenuButton(
        nodes: List<AccessibilityNodeInfo>,
        screenH: Int,
        isVideo: Boolean
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val rect = Rect()

        val blockedExact = setOf(
            "batal", "batalkan", "cancel", "tidak", "no", "tolak", "decline",
            "akhiri", "end", "tutup", "close", "hapus", "clear"
        )

        var hasCancelDialog = false
        for (n in nodes) {
            val t = n.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (t == "batal" || t == "batalkan" || t == "cancel" ||
                d == "batal" || d == "cancel" ||
                t.contains("mulai panggilan") || t.contains("start voice call") ||
                t.contains("start video call") || t.contains("pilih jenis panggilan")
            ) {
                hasCancelDialog = true
                break
            }
        }

        for (node in nodes) {
            if (node.isEditable) continue
            val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
            val id = node.viewIdResourceName?.lowercase(Locale.ROOT)?.trim() ?: ""
            if (txt.isEmpty() && desc.isEmpty()) continue
            if (txt.length > 32) continue

            if (txt in blockedExact || desc in blockedExact) continue

            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.centerY() < screenH * 0.14f) continue

            val combined = "$txt $desc $id"
            var score = 0

            if (hasCancelDialog) {
                if (isVideo) {
                    if (txt.contains("panggilan video") || txt.contains("video call") || txt == "video") {
                        score = 135
                    } else if (txt == "panggil" || txt == "mulai" || txt == "start" || txt == "ya" || txt == "oke" || txt == "ok" || txt == "lanjut" || txt == "lanjutkan") {
                        score = 128
                    }
                } else {
                    if (!combined.contains("video")) {
                        if (txt == "panggil" || txt == "telepon" || txt == "telpon" || txt == "call" ||
                            txt == "mulai" || txt == "start" || txt == "hubungi" ||
                            txt == "panggilan suara" || txt == "voice call"
                        ) {
                            score = 135
                        } else if (txt == "ya" || txt == "yes" || txt == "oke" || txt == "ok" ||
                            txt == "lanjut" || txt == "lanjutkan" || txt == "continue"
                        ) {
                            score = 124
                        } else if (id.contains("button1") || id.contains("positive") ||
                            id.contains("confirm") || id.contains("call_button") ||
                            id.contains("start_call")
                        ) {
                            score = 120
                        }
                    }
                }
            } else {
                if (isVideo) {
                    if (txt.contains("panggilan video") || txt.contains("video call") ||
                        desc.contains("panggilan video") || desc.contains("video call")
                    ) {
                        score = 125
                    }
                } else {
                    if (!combined.contains("video") &&
                        (txt.contains("panggilan suara") || txt.contains("voice call") ||
                            txt.contains("audio call") || desc.contains("panggilan suara") ||
                            desc.contains("voice call"))
                    ) {
                        score = 125
                    }
                }
            }

            if (score > 0 && (node.isClickable || node.parent?.isClickable == true)) {
                score += 10
            }

            if (score > bestScore) {
                bestScore = score
                bestNode = node
            }
        }
        return bestNode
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

        if (activePkg == "com.instagram.android" || activePkg == "com.instagram.lite") {
            return sendMediaPlayPauseKey()
        }

        if (root != null && activePkg == "com.google.android.youtube") {
            val nodes = collectVisibleNodes(root, maxNodes = 200)
            val toggleBtn = findPlayPauseButton(nodes)
            if (toggleBtn != null && performClickOnNode(toggleBtn)) {
                return true
            }
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return sendMediaPlayPauseKey()
        }
        val (w, h) = getRealScreenSize()
        val cx = (w * 0.48f).coerceIn(1f, (w - 1).toFloat())
        val cy = (h * 0.48f).coerceIn(1f, (h - 1).toFloat())
        return dispatchSingleTap(cx, cy, 55L)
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

        if (activeSearch != null || activeWaCall != null) {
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

        if (isUserTypingInApp(nodes, screenW, screenH)) {
            autoScroll.videoStartedAtMs = now
            scheduleNextAutoScrollPoll(650L)
            return
        }

        if (activePkg == "com.google.android.youtube" && !isYouTubeShortsScreen(nodes, screenH)) {
            autoScroll.videoStartedAtMs = now
            scheduleNextAutoScrollPoll(700L)
            return
        }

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

        if (autoScroll.fallbackTimerSec > 0) {
            if (elapsed >= autoScroll.fallbackTimerSec * 1000L) {
                triggerAutoScrollNext(now, "Timer ${autoScroll.fallbackTimerSec}d → Lanjut")
                scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
                return
            }
            scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
            return
        }

        val ratio = findBottomVideoProgressRatio(nodes, screenW, screenH)
        if (ratio != null) {
            autoScroll.ratioSawValidBar = true
            autoScroll.noBarNoticeShown = false
            autoScroll.minRatioSeen = minOf(autoScroll.minRatioSeen, ratio)

            val movedEnough = (maxOf(autoScroll.maxRatioSeen, ratio) - autoScroll.minRatioSeen) >= 0.14f
            val reachedEnd = movedEnough && autoScroll.lastRatio >= 0.72f && ratio >= 0.96f && elapsed >= 2500L
            val justLooped = movedEnough && autoScroll.maxRatioSeen >= 0.78f && ratio <= 0.22f && elapsed >= 2500L

            if (justLooped || (reachedEnd && (ratio >= 0.985f || autoScroll.endConfirmCount >= 1))) {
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
                triggerAutoScrollNext(now, "Video habis → Lanjut")
                scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
                return
            }

            autoScroll.lastTimerSec = curSec
            autoScroll.maxTimerSecSeen = maxOf(autoScroll.maxTimerSecSeen, curSec)
            scheduleNextAutoScrollPoll(AUTO_SCROLL_POLL_MS)
            return
        }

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
        waCallOverlayController?.hide()
        stopWhatsAppCallSession()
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

    private fun performClickOrTap(node: AccessibilityNodeInfo, forceTap: Boolean): Boolean {
        return if (forceTap) {
            tapNodeCenter(node)
        } else {
            performClickOnNode(node)
        }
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
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return dispatchSingleTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 80L)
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
