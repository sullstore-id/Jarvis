package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

object GitHubAutoPasteManager {

    private const val TAG = "GitHubAutoPaste"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val runSeq = AtomicLong(0L)

    @Volatile
    private var serviceRef: WeakReference<AccessibilityService>? = null

    private var appContextRef: Context? = null
    private var windowManager: WindowManager? = null

    private var panelView: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var titleText: TextView? = null
    private var statusText: TextView? = null
    private var speedBtn: TextView? = null

    private var pinViews = mutableListOf<Pair<View, WindowManager.LayoutParams>>()
    private var pinData = mutableListOf<Triple<String, View, WindowManager.LayoutParams>>()
    private var pinToolbarView: LinearLayout? = null

    private var editorOverlayView: View? = null

    private var currentFileName: String = "GitHub"
    private var activeSpeakCallback: ((String) -> Unit)? = null

    fun attachService(service: AccessibilityService) {
        serviceRef = WeakReference(service)
        appContextRef = service.applicationContext
    }

    fun detachService(service: AccessibilityService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
        }
    }

    fun isServiceReady(): Boolean = serviceRef?.get() != null

    fun startAutoPasteSession(
        context: Context,
        fileName: String,
        speedMode: GitHubCodeHelper.SpeedMode,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        activeSpeakCallback = onSpeak
        currentFileName = fileName

        showControlPanel(appCtx, fileName)

        val seq = runSeq.incrementAndGet()
        if (!isServiceReady()) {
            setStatus("Aksesibilitas belum aktif! Nyalakan di Pengaturan.")
            mainHandler.post {
                onSpeak?.invoke("Membuka $fileName di GitHub. Aktifkan dulu layanan aksesibilitas Jarvis supaya bisa auto-paste, tuan.")
            }
            return
        }

        val loadMs = GitHubCodeHelper.getEffectivePageLoadMs(appCtx)
        setStatus("Tunggu load (${loadMs / 1000.0}d) • ${speedMode.label}")
        mainHandler.post {
            onSpeak?.invoke("Membuka $fileName mode ${speedMode.label}. Menunggu halaman siap, tuan.")
        }

        mainHandler.postDelayed({
            if (seq != runSeq.get()) return@postDelayed
            runAutoPasteSequence(appCtx, seq)
        }, loadMs)
    }

    private fun runAutoPasteSequence(appCtx: Context, seq: Long) {
        val service = serviceRef?.get()
        if (service == null) {
            setStatus("Aksesibilitas terputus!")
            return
        }
        val stepMs = GitHubCodeHelper.getEffectiveStepDelayMs(appCtx)
        val editorPt = getScreenPoint(appCtx, GitHubCodeHelper.POINT_EDITOR, 0.50f, 0.45f)

        // Step 1: Tap area editor biar fokus masuk
        setStatus("1/4 Fokus editor...")
        tapAtScreen(service, editorPt.first, editorPt.second) {
            if (seq != runSeq.get()) return@tapAtScreen

            mainHandler.postDelayed({
                if (seq != runSeq.get()) return@postDelayed

                // Step 2: Long-press editor supaya menu 'Pilih semua / Tempel' muncul
                setStatus("2/4 Buka menu teks...")
                longPressAtScreen(service, editorPt.first, editorPt.second) {
                    if (seq != runSeq.get()) return@longPressAtScreen

                    mainHandler.postDelayed({
                        if (seq != runSeq.get()) return@postDelayed

                        // Step 3: Pilih semua
                        setStatus("3/4 Pilih semua...")
                        performSelectAll(appCtx, service) { selOk ->
                            if (seq != runSeq.get()) return@performSelectAll

                            val useDel = GitHubCodeHelper.isUseDeletePin(appCtx) &&
                                GitHubCodeHelper.getPoint(appCtx, GitHubCodeHelper.POINT_DELETE) != null

                            mainHandler.postDelayed({
                                if (seq != runSeq.get()) return@postDelayed

                                if (useDel) {
                                    // Step 3b (opsional): Hapus via pin Backspace keyboard (clipboard tetap aman!)
                                    setStatus("3b Hapus lewat pin ⌫...")
                                    performDeleteWithPin(appCtx, service) {
                                        mainHandler.postDelayed({
                                            if (seq != runSeq.get()) return@postDelayed
                                            longPressAtScreen(service, editorPt.first, editorPt.second) {
                                                mainHandler.postDelayed({
                                                    if (seq != runSeq.get()) return@postDelayed
                                                    finishPasteStep(appCtx, service, seq, selOk)
                                                }, stepMs + 220L)
                                            }
                                        }, stepMs)
                                    }
                                } else {
                                    finishPasteStep(appCtx, service, seq, selOk)
                                }
                            }, stepMs)
                        }
                    }, stepMs + 250L)
                }
            }, stepMs)
        }
    }

    private fun finishPasteStep(
        appCtx: Context,
        service: AccessibilityService,
        seq: Long,
        selectWasOk: Boolean
    ) {
        if (seq != runSeq.get()) return
        setStatus("4/4 Paste kode...")
        performPaste(appCtx, service) { pasteOk ->
            if (seq != runSeq.get()) return@performPaste
            when {
                selectWasOk && pasteOk -> {
                    setStatus("Selesai! Cek kode & tekan Commit.")
                    mainHandler.post {
                        activeSpeakCallback?.invoke("Selesai di-paste, tuan. Silakan cek lalu tekan Commit sendiri.")
                    }
                }
                pasteOk -> {
                    setStatus("Paste jalan (cek apakah semua terganti).")
                    mainHandler.post {
                        activeSpeakCallback?.invoke("Kode sudah di-paste, tuan. Cek dulu sebelum tekan Commit.")
                    }
                }
                else -> {
                    setStatus("Miss di Paste — tap Paste / atur 🎯 Pin.")
                    mainHandler.post {
                        activeSpeakCallback?.invoke("Tombol paste belum ketemu, tuan. Bisa tap manual di panel atau geser pin.")
                    }
                }
            }
        }
    }

    private fun performSelectAll(
        appCtx: Context,
        service: AccessibilityService,
        onDone: (Boolean) -> Unit
    ) {
        val keywords = parseKeywords(GitHubCodeHelper.getSelectAllKeywordsRaw(appCtx))
        val root = service.rootInActiveWindow
        val matchNode = if (root != null) findNodeByKeywords(root, keywords) else null

        if (matchNode != null) {
            clickNodeViaBoundsOrAction(service, matchNode, onDone)
            return
        }

        // Fallback 1: Pin 2 (Pilih) yang sudah diatur user
        val savedPin = GitHubCodeHelper.getPoint(appCtx, GitHubCodeHelper.POINT_SELECT)
        if (savedPin != null) {
            val (sw, sh) = getRealScreenSize(appCtx)
            tapAtScreen(service, savedPin.first * sw, savedPin.second * sh, onDone)
            return
        }

        // Fallback 2: ACTION_SET_SELECTION jika editor mengekspos teks langsung
        val editable = if (root != null) findFocusedOrEditableNode(root) else null
        val len = editable?.text?.length ?: 0
        if (editable != null && len > 0) {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
            }
            onDone(editable.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args))
            return
        }

        onDone(false)
    }

    private fun performDeleteWithPin(
        appCtx: Context,
        service: AccessibilityService,
        onDone: (Boolean) -> Unit
    ) {
        val savedPin = GitHubCodeHelper.getPoint(appCtx, GitHubCodeHelper.POINT_DELETE)
        if (savedPin != null) {
            val (sw, sh) = getRealScreenSize(appCtx)
            tapAtScreen(service, savedPin.first * sw, savedPin.second * sh, onDone)
            return
        }

        // Fallback aman (tanpa ACTION_CUT agar clipboard tidak ketimpa kode lama!)
        val root = service.rootInActiveWindow
        val editable = if (root != null) findFocusedOrEditableNode(root) else null
        if (editable != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            val ok = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            onDone(ok)
            return
        }

        onDone(false)
    }

    private fun performPaste(
        appCtx: Context,
        service: AccessibilityService,
        onDone: (Boolean) -> Unit
    ) {
        val keywords = parseKeywords(GitHubCodeHelper.getPasteKeywordsRaw(appCtx))
        val root = service.rootInActiveWindow
        val matchNode = if (root != null) findNodeByKeywords(root, keywords) else null

        if (matchNode != null) {
            clickNodeViaBoundsOrAction(service, matchNode, onDone)
            return
        }

        // Fallback 1: Pin 3 (Tempel) yang sudah diatur user
        val savedPin = GitHubCodeHelper.getPoint(appCtx, GitHubCodeHelper.POINT_PASTE)
        if (savedPin != null) {
            val (sw, sh) = getRealScreenSize(appCtx)
            tapAtScreen(service, savedPin.first * sw, savedPin.second * sh, onDone)
            return
        }

        // Fallback 2: ACTION_PASTE langsung ke node editor yang fokus
        val editable = if (root != null) findFocusedOrEditableNode(root) else null
        if (editable != null) {
            onDone(editable.performAction(AccessibilityNodeInfo.ACTION_PASTE))
            return
        }

        onDone(false)
    }

    private fun parseKeywords(raw: String): List<String> {
        return raw.split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
    }

    private fun findNodeByKeywords(
        root: AccessibilityNodeInfo,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        if (keywords.isEmpty()) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            val text = node.text?.toString()?.lowercase()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
            if (text.isNotEmpty() || desc.isNotEmpty()) {
                val matched = keywords.any { kw ->
                    text == kw || desc == kw ||
                        (text.length <= 24 && text.contains(kw)) ||
                        (desc.length <= 24 && desc.contains(kw))
                }
                if (matched) return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFocusedOrEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallbackEditable: AccessibilityNodeInfo? = null
        var visited = 0

        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable) {
                if (node.isFocused) return node
                if (fallbackEditable == null) fallbackEditable = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallbackEditable
    }

    private fun clickNodeViaBoundsOrAction(
        service: AccessibilityService,
        node: AccessibilityNodeInfo,
        onDone: (Boolean) -> Unit
    ) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            rect.width() > 0 && rect.height() > 0 &&
            rect.centerX() >= 0 && rect.centerY() >= 0
        ) {
            tapAtScreen(service, rect.centerX().toFloat(), rect.centerY().toFloat()) { ok ->
                if (ok) {
                    onDone(true)
                } else {
                    onDone(tryClickNodeChain(node))
                }
            }
            return
        }
        onDone(tryClickNodeChain(node))
    }

    private fun tryClickNodeChain(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun tapAtScreen(
        service: AccessibilityService,
        x: Float,
        y: Float,
        onDone: (Boolean) -> Unit
    ) {
        dispatchPointGesture(service, x, y, durationMs = 80L, onDone = onDone)
    }

    private fun longPressAtScreen(
        service: AccessibilityService,
        x: Float,
        y: Float,
        onDone: (Boolean) -> Unit
    ) {
        dispatchPointGesture(service, x, y, durationMs = 650L, onDone = onDone)
    }

    private fun dispatchPointGesture(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long,
        onDone: (Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onDone(false)
            return
        }
        val path = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        // Tembus sentuhan panel supaya klik benar-benar masuk ke Chrome di bawahnya
        setPanelTouchPassThrough(true)
        var finished = false
        fun complete(ok: Boolean) {
            if (finished) return
            finished = true
            setPanelTouchPassThrough(false)
            onDone(ok)
        }

        mainHandler.postDelayed({ complete(true) }, durationMs + 350L)

        try {
            val started = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        complete(false)
                    }
                },
                mainHandler
            )
            if (!started) complete(false)
        } catch (e: Exception) {
            Log.e(TAG, "Gesture gagal: ${e.message}")
            complete(false)
        }
    }

    private fun setPanelTouchPassThrough(passThrough: Boolean) {
        val view = panelView ?: return
        val lp = panelParams ?: return
        val wm = windowManager ?: return
        if (passThrough) {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            view.alpha = 0.25f
        } else {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            view.alpha = 1f
        }
        safeUpdateView(wm, view, lp)
    }

    private fun getScreenPoint(
        context: Context,
        key: String,
        defaultXRatio: Float,
        defaultYRatio: Float
    ): Pair<Float, Float> {
        val (sw, sh) = getRealScreenSize(context)
        val saved = GitHubCodeHelper.getPoint(context, key)
        val rx = saved?.first ?: defaultXRatio
        val ry = saved?.second ?: defaultYRatio
        return Pair(rx * sw, ry * sh)
    }

    @Suppress("DEPRECATION")
    private fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return Pair(
                context.resources.displayMetrics.widthPixels,
                context.resources.displayMetrics.heightPixels
            )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
        }
    }

    private fun canOverlay(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private fun roundedBg(fillHex: String, strokeHex: String, radiusDp: Float, ctx: Context): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(dp(ctx, 1), Color.parseColor(strokeHex))
            cornerRadius = dp(ctx, radiusDp.toInt()).toFloat()
        }
    }

    private fun setStatus(text: String) {
        mainHandler.post { statusText?.text = text }
    }

    fun showControlPanel(context: Context, fileName: String = "GitHub") {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        currentFileName = fileName

        if (!canOverlay(appCtx)) {
            Log.w(TAG, "Izin overlay belum aktif")
            return
        }

        mainHandler.post {
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            windowManager = wm

            if (panelView != null) {
                titleText?.text = "GH • $currentFileName"
                speedBtn?.text = GitHubCodeHelper.getSpeedMode(appCtx).label
                return@post
            }

            val (sw, sh) = getRealScreenSize(appCtx)
            val panelWidth = (sw * 0.90f).toInt().coerceAtMost(dp(appCtx, 360))

            val root = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg("#E8061424", "#00E5FF", 14f, appCtx)
                setPadding(dp(appCtx, 10), dp(appCtx, 8), dp(appCtx, 10), dp(appCtx, 8))
            }

            val params = WindowManager.LayoutParams(
                panelWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = ((sw - panelWidth) / 2).coerceAtLeast(0)
                y = (sh * 0.72f).toInt()
            }

            // Header yang bisa digeser-geser + tombol tutup
            val header = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(appCtx).apply {
                text = "GH • $currentFileName"
                setTextColor(Color.parseColor("#00E5FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            titleText = title

            val closeBtn = TextView(appCtx).apply {
                text = " ✕ "
                setTextColor(Color.parseColor("#FF6B6B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(appCtx, 8), dp(appCtx, 2), dp(appCtx, 4), dp(appCtx, 2))
                setOnClickListener { hideControlPanel() }
            }

            header.addView(title)
            header.addView(closeBtn)

            var dragStartX = 0
            var dragStartY = 0
            var rawStartX = 0f
            var rawStartY = 0f
            title.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = params.x
                        dragStartY = params.y
                        rawStartX = event.rawX
                        rawStartY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = (dragStartX + (event.rawX - rawStartX).toInt())
                            .coerceIn(0, (sw - root.width).coerceAtLeast(0))
                        params.y = (dragStartY + (event.rawY - rawStartY).toInt())
                            .coerceIn(0, (sh - root.height).coerceAtLeast(0))
                        safeUpdateView(wm, root, params)
                        true
                    }
                    else -> false
                }
            }

            val status = TextView(appCtx).apply {
                text = if (isServiceReady()) "Siap • Commit tetap manual." else "Aktifkan Aksesibilitas Jarvis."
                setTextColor(Color.parseColor("#D8F3FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 2
                setPadding(0, dp(appCtx, 3), 0, dp(appCtx, 6))
            }
            statusText = status

            // Baris 1: AUTO | Pilih | Hapus | Paste
            val row1 = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row1.addView(makeChipButton(appCtx, "⚡ AUTO", "#006980", "#00E5FF") {
                val seq = runSeq.incrementAndGet()
                if (!isServiceReady()) {
                    setStatus("Aktifkan Aksesibilitas Jarvis dulu!")
                } else {
                    runAutoPasteSequence(appCtx, seq)
                }
            })
            row1.addView(makeChipButton(appCtx, "Pilih", "#102840", "#38BDF8") {
                val service = serviceRef?.get()
                if (service == null) {
                    setStatus("Aksesibilitas belum aktif.")
                } else {
                    setStatus("Menjalankan Pilih semua...")
                    performSelectAll(appCtx, service) { ok ->
                        setStatus(if (ok) "Pilih semua berhasil." else "Miss — geser Pin 2 / cek label.")
                    }
                }
            })
            row1.addView(makeChipButton(appCtx, "Hapus", "#3B1722", "#FF6B81") {
                val service = serviceRef?.get()
                if (service == null) {
                    setStatus("Aksesibilitas belum aktif.")
                } else {
                    setStatus("Menghapus teks...")
                    performDeleteWithPin(appCtx, service) { ok ->
                        setStatus(
                            if (ok) "Teks dihapus (clipboard aman)."
                            else "Atur Pin 4 (⌫) di 🎯 Pin dulu."
                        )
                    }
                }
            })
            row1.addView(makeChipButton(appCtx, "Paste", "#0C3B2E", "#34D399") {
                val service = serviceRef?.get()
                if (service == null) {
                    setStatus("Aksesibilitas belum aktif.")
                } else {
                    setStatus("Menjalankan Paste...")
                    performPaste(appCtx, service) { ok ->
                        setStatus(if (ok) "Paste selesai — silakan Commit!" else "Miss — geser Pin 3 / cek label.")
                    }
                }
            })

            // Baris 2: Speed | 🎯 Pin | ⚙ Edit
            val row2 = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(appCtx, 5), 0, 0)
            }
            val spBtn = makeChipButton(
                appCtx,
                GitHubCodeHelper.getSpeedMode(appCtx).label,
                "#152338",
                "#7DD3FC"
            ) {
                val next = GitHubCodeHelper.cycleSpeedMode(appCtx)
                speedBtn?.text = next.label
                setStatus("Kecepatan: ${next.label} (${next.pageLoadMs}ms / ${next.stepDelayMs}ms)")
            }
            speedBtn = spBtn
            row2.addView(spBtn)
            row2.addView(makeChipButton(appCtx, "🎯 Pin", "#2E2410", "#FBBF24") {
                showPinCalibrationOverlay(appCtx)
            })
            row2.addView(makeChipButton(appCtx, "⚙ Edit", "#1C1B3A", "#A78BFA") {
                openEditorOverlay(appCtx)
            })

            root.addView(header)
            root.addView(status)
            root.addView(row1)
            root.addView(row2)

            try {
                wm.addView(root, params)
                panelView = root
                panelParams = params
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menampilkan panel overlay: ${e.message}")
            }
        }
    }

    private fun makeChipButton(
        context: Context,
        label: String,
        bgHex: String,
        borderHex: String,
        onClick: () -> Unit
    ): TextView {
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(context, 2), 0, dp(context, 2), 0)
        }
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedBg(bgHex, borderHex, 8f, context)
            setPadding(dp(context, 4), dp(context, 7), dp(context, 4), dp(context, 7))
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    fun hideControlPanel() {
        runSeq.incrementAndGet()
        mainHandler.post {
            hidePinCalibrationOverlay()
            hideEditorOverlay()
            val wm = windowManager
            val view = panelView
            if (wm != null && view != null) {
                try {
                    wm.removeView(view)
                } catch (_: Exception) {
                }
            }
            panelView = null
            panelParams = null
            titleText = null
            statusText = null
            speedBtn = null
        }
    }

    private fun showPinCalibrationOverlay(appCtx: Context) {
        if (!canOverlay(appCtx)) return
        hidePinCalibrationOverlay()
        val wm = windowManager ?: return
        val (sw, sh) = getRealScreenSize(appCtx)
        val pinSize = dp(appCtx, 46)

        val defs = listOf(
            Triple(GitHubCodeHelper.POINT_EDITOR, "1\nEd", Pair(0.50f, 0.45f)),
            Triple(GitHubCodeHelper.POINT_SELECT, "2\nPil", Pair(0.32f, 0.30f)),
            Triple(GitHubCodeHelper.POINT_PASTE, "3\nPas", Pair(0.68f, 0.30f)),
            Triple(GitHubCodeHelper.POINT_DELETE, "4\n⌫", Pair(0.90f, 0.80f))
        )
        val colors = mapOf(
            GitHubCodeHelper.POINT_EDITOR to "#00B8D4",
            GitHubCodeHelper.POINT_SELECT to "#D97706",
            GitHubCodeHelper.POINT_PASTE to "#059669",
            GitHubCodeHelper.POINT_DELETE to "#DC2626"
        )

        for ((key, textLabel, defRatio) in defs) {
            val saved = GitHubCodeHelper.getPoint(appCtx, key) ?: defRatio
            val targetCenterX = saved.first * sw
            val targetCenterY = saved.second * sh

            val pin = TextView(appCtx).apply {
                text = textLabel
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(colors[key] ?: "#00B8D4"))
                    alpha = 215
                    setStroke(dp(appCtx, 2), Color.WHITE)
                }
            }

            val lp = WindowManager.LayoutParams(
                pinSize,
                pinSize,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (targetCenterX - pinSize / 2f).toInt().coerceIn(0, (sw - pinSize).coerceAtLeast(0))
                y = (targetCenterY - pinSize / 2f).toInt().coerceIn(0, (sh - pinSize).coerceAtLeast(0))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            pin.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = (startX + (event.rawX - touchX).toInt())
                            .coerceIn(0, (sw - pinSize).coerceAtLeast(0))
                        lp.y = (startY + (event.rawY - touchY).toInt())
                            .coerceIn(0, (sh - pinSize).coerceAtLeast(0))
                        safeUpdateView(wm, pin, lp)
                        true
                    }
                    else -> false
                }
            }

            try {
                wm.addView(pin, lp)
                pinViews.add(Pair(pin, lp))
                pinData.add(Triple(key, pin, lp))
                // Koreksi offset inset status bar supaya titik jatuh persis di tengah pin
                pin.post {
                    val loc = IntArray(2)
                    pin.getLocationOnScreen(loc)
                    val dx = (targetCenterX - (loc[0] + pin.width / 2f)).toInt()
                    val dy = (targetCenterY - (loc[1] + pin.height / 2f)).toInt()
                    if (dx != 0 || dy != 0) {
                        lp.x = (lp.x + dx).coerceIn(0, (sw - pinSize).coerceAtLeast(0))
                        lp.y = (lp.y + dy).coerceIn(0, (sh - pinSize).coerceAtLeast(0))
                        safeUpdateView(wm, pin, lp)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menambah pin $key: ${e.message}")
            }
        }

        // Bar Simpan / Reset / Batal di bagian atas layar
        val toolbar = LinearLayout(appCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg("#EE0A1628", "#FBBF24", 10f, appCtx)
            setPadding(dp(appCtx, 8), dp(appCtx, 6), dp(appCtx, 8), dp(appCtx, 6))
        }
        toolbar.addView(makeChipButton(appCtx, "Simpan Pin", "#065F46", "#34D399") {
            for ((key, v, _) in pinData) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val cx = (loc[0] + v.width / 2f).coerceIn(0f, sw.toFloat())
                val cy = (loc[1] + v.height / 2f).coerceIn(0f, sh.toFloat())
                GitHubCodeHelper.setPoint(appCtx, key, cx / sw.toFloat(), cy / sh.toFloat())
            }
            hidePinCalibrationOverlay()
            setStatus("4 titik pin tersimpan!")
        })
        toolbar.addView(makeChipButton(appCtx, "Reset", "#451A03", "#F59E0B") {
            GitHubCodeHelper.clearAllPoints(appCtx)
            hidePinCalibrationOverlay()
            setStatus("Pin direset ke default.")
        })
        toolbar.addView(makeChipButton(appCtx, "Tutup", "#3F1D2E", "#FB7185") {
            hidePinCalibrationOverlay()
        })

        val tbWidth = (sw * 0.88f).toInt().coerceAtMost(dp(appCtx, 330))
        val tbLp = WindowManager.LayoutParams(
            tbWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(appCtx, 36)
        }
        try {
            wm.addView(toolbar, tbLp)
            pinToolbarView = toolbar
        } catch (_: Exception) {
        }
        setStatus("Geser Pin 1-4 ke target → Simpan Pin.")
    }

    private fun hidePinCalibrationOverlay() {
        val wm = windowManager ?: return
        for ((v, _) in pinViews) {
            try {
                wm.removeView(v)
            } catch (_: Exception) {
            }
        }
        pinViews.clear()
        pinData.clear()
        pinToolbarView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        pinToolbarView = null
    }

    fun openEditorOverlay(appCtx: Context) {
        if (!canOverlay(appCtx)) return
        mainHandler.post {
            hideEditorOverlay()
            val wm = (appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: return@post
            windowManager = wm
            val (sw, sh) = getRealScreenSize(appCtx)

            val scroll = ScrollView(appCtx).apply {
                background = roundedBg("#F5051020", "#A78BFA", 14f, appCtx)
                setPadding(dp(appCtx, 14), dp(appCtx, 12), dp(appCtx, 14), dp(appCtx, 12))
            }

            val box = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun label(text: String) = TextView(appCtx).apply {
                this.text = text
                setTextColor(Color.parseColor("#7DD3FC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(0, dp(appCtx, 8), 0, dp(appCtx, 2))
            }

            fun input(initial: String, hint: String, type: Int = InputType.TYPE_CLASS_TEXT) =
                EditText(appCtx).apply {
                    setText(initial)
                    this.hint = hint
                    inputType = type
                    setTextColor(Color.WHITE)
                    setHintTextColor(Color.parseColor("#64748B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    background = roundedBg("#0F223A", "#38BDF8", 8f, appCtx)
                    setPadding(dp(appCtx, 10), dp(appCtx, 7), dp(appCtx, 10), dp(appCtx, 7))
                }

            val curOwner = GitHubCodeHelper.getOwner(appCtx)
            val curRepo = GitHubCodeHelper.getRepo(appCtx)
            val curFullRepo = if (curOwner.isNotEmpty() && curRepo.isNotEmpty()) "$curOwner/$curRepo" else ""

            box.addView(TextView(appCtx).apply {
                text = "Edit Pengaturan & Tombol GitHub"
                setTextColor(Color.parseColor("#00E5FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })

            box.addView(label("Repo GitHub (username/nama-repo):"))
            val repoIn = input(curFullRepo, "contoh: sulthan/jarvis-assistant")
            box.addView(repoIn)

            box.addView(label("Branch:"))
            val branchIn = input(GitHubCodeHelper.getBranch(appCtx), "main")
            box.addView(branchIn)

            box.addView(label("Token GitHub (kosongkan jika repo Public):"))
            val tokenIn = input(
                GitHubCodeHelper.getToken(appCtx),
                "github_pat_...",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )
            box.addView(tokenIn)

            box.addView(label("Delay Load Halaman (ms):"))
            val loadIn = input(
                GitHubCodeHelper.getEffectivePageLoadMs(appCtx).toString(),
                "4500",
                InputType.TYPE_CLASS_NUMBER
            )
            box.addView(loadIn)

            box.addView(label("Delay Antar Langkah (ms):"))
            val stepIn = input(
                GitHubCodeHelper.getEffectiveStepDelayMs(appCtx).toString(),
                "900",
                InputType.TYPE_CLASS_NUMBER
            )
            box.addView(stepIn)

            box.addView(label("Kata Kunci Tombol 'Pilih Semua' (pisah koma):"))
            val selectKwIn = input(
                GitHubCodeHelper.getSelectAllKeywordsRaw(appCtx),
                GitHubCodeHelper.DEFAULT_SELECT_KW
            )
            box.addView(selectKwIn)

            box.addView(label("Kata Kunci Tombol 'Tempel' (pisah koma):"))
            val pasteKwIn = input(
                GitHubCodeHelper.getPasteKeywordsRaw(appCtx),
                GitHubCodeHelper.DEFAULT_PASTE_KW
            )
            box.addView(pasteKwIn)

            val useDelCheck = CheckBox(appCtx).apply {
                text = "Pakai Pin 4 (⌫ Backspace) sebelum Paste"
                isChecked = GitHubCodeHelper.isUseDeletePin(appCtx)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(0, dp(appCtx, 8), 0, dp(appCtx, 8))
            }
            box.addView(useDelCheck)

            val btnRow = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(appCtx, 6), 0, 0)
            }
            btnRow.addView(makeChipButton(appCtx, "Simpan", "#065F46", "#34D399") {
                val repoParts = repoIn.text.toString().trim().split("/")
                if (repoParts.size == 2 && repoParts[0].isNotBlank() && repoParts[1].isNotBlank()) {
                    GitHubCodeHelper.configureRepo(
                        appCtx,
                        repoParts[0].trim(),
                        repoParts[1].trim(),
                        branchIn.text.toString().trim(),
                        tokenIn.text.toString().trim()
                    )
                }
                val newLoad = loadIn.text.toString().toLongOrNull()
                    ?: GitHubCodeHelper.getEffectivePageLoadMs(appCtx)
                val newStep = stepIn.text.toString().toLongOrNull()
                    ?: GitHubCodeHelper.getEffectiveStepDelayMs(appCtx)
                GitHubCodeHelper.setCustomDelays(appCtx, newLoad, newStep)
                GitHubCodeHelper.setButtonKeywords(
                    appCtx,
                    selectKwIn.text.toString(),
                    pasteKwIn.text.toString()
                )
                GitHubCodeHelper.setUseDeletePin(appCtx, useDelCheck.isChecked)

                hideEditorOverlay()
                setStatus("Pengaturan tersimpan (${newLoad}ms / ${newStep}ms).")
            })
            btnRow.addView(makeChipButton(appCtx, "Batal", "#3F1D2E", "#FB7185") {
                hideEditorOverlay()
            })
            box.addView(btnRow)
            scroll.addView(box)

            val cardW = (sw * 0.90f).toInt().coerceAtMost(dp(appCtx, 360))
            val cardH = (sh * 0.72f).toInt()
            val lp = WindowManager.LayoutParams(
                cardW,
                cardH,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

            try {
                wm.addView(scroll, lp)
                editorOverlayView = scroll
            } catch (e: Exception) {
                Log.e(TAG, "Gagal membuka editor overlay: ${e.message}")
            }
        }
    }

    private fun hideEditorOverlay() {
        val wm = windowManager ?: return
        editorOverlayView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        editorOverlayView = null
    }

    private fun safeUpdateView(wm: WindowManager, view: View, params: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
    }
}
