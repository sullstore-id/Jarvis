package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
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

    private var activeSearch: PendingSearch? = null
    private var searchPollRunnable: Runnable? = null

    companion object {
        private const val TAG = "JarvisAccess"
        private const val STAGE_FIND_OR_TYPE = 0
        private const val STAGE_SUBMIT = 1
        private const val SEARCH_TIMEOUT_MS = 13500L

        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun goHome(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_HOME)
        }

        fun lockScreenNow(): Boolean {
            val svc = instance ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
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
        stopAutoSearchSession()
        overlayController?.hide()
        DynamicBarController.onAccessibilityServiceStopping()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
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
            // 1. Jika kotak ketik (EditText) pencarian sudah terbuka, langsung ketik!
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

            // 2. Belum ada kolom ketik -> cari ikon kaca pembesar / tab Cari / bar pencarian palsu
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
            // 1. Cek tombol submit "Cari" / "Search" eksplisit di baris atas (misalnya di TikTok)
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

            // 2. Kalau tidak ada tombol teks, kirim aksi Enter/Search keyboard (Android 11+)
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

            // Hindari salah mengetik di kotak komentar, pesan, atau chat di bagian bawah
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

            // Hindari mengeklik titik yang sama berulang kali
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
