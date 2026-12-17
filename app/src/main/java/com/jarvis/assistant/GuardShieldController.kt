package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.roundToInt

object GuardShieldController {

    private const val TAG = "JarvisGuardShield"
    private const val POLL_INTERVAL_MS = 180L
    private const val HIDE_DEBOUNCE_COUNT = 2

    private val mainHandler = Handler(Looper.getMainLooper())

    private var shieldView: View? = null
    private var shieldWm: WindowManager? = null
    private var forcedShieldUntilMs = 0L
    private var autoHideRunnable: Runnable? = null

    private var editView: View? = null
    private var editWm: WindowManager? = null
    private var editParams: WindowManager.LayoutParams? = null
    private var editSavedCallback: (() -> Unit)? = null

    private var monitorRunnable: Runnable? = null
    private var isMonitoring = false
    private var consecutiveNotKeypad = 0

    private val STRONG_KEYPAD_IDS = listOf(
        "pinentry", "passwordentry", "lockpattern", "lock_pattern",
        "keyguard_pin", "keyguard_password", "keyguard_pattern",
        "keyguard_bouncer", "bouncer", "numeric_input", "numeric_keyboard",
        "numpad", "keypad", "digit_text", "patternview", "pattern_view",
        "pin_input", "passcode", "miui_keyguard"
    )

    private val STRONG_KEYPAD_PHRASES = listOf(
        "masukkan pin", "masukkan sandi", "masukkan kata sandi",
        "enter pin", "enter password", "gambar pola", "draw pattern",
        "pin anda", "sandi anda", "lupa sandi", "forgot password"
    )

    private val EMERGENCY_WORDS = listOf("panggilan darurat", "emergency call", "darurat", "emergency")
    private val KEYPAD_ACTION_WORDS = listOf("hapus", "delete", "backspace", "batal", "cancel", "kembali", "ok")

    // ==================== LIFECYCLE LAYAR & MONITORING ====================

    fun syncMonitoring(context: Context) {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        val shouldWatch = GuardModeManager.isEnabled(appCtx) &&
            GuardModeManager.isShieldEnabled(appCtx) &&
            pm.isInteractive &&
            km.isKeyguardLocked

        if (shouldWatch) {
            startMonitoring(appCtx)
        } else {
            stopMonitoring()
            if (!GuardModeManager.isEnabled(appCtx) || !GuardModeManager.isShieldEnabled(appCtx)) {
                if (SystemClock.elapsedRealtime() >= forcedShieldUntilMs) {
                    hideShieldImmediate()
                }
            }
        }
    }

    fun onScreenOn(context: Context) {
        syncMonitoring(context)
    }

    fun onScreenOff() {
        stopMonitoring()
        forcedShieldUntilMs = 0L
        hideShieldImmediate()
    }

    fun onUserPresent() {
        stopMonitoring()
        forcedShieldUntilMs = 0L
        hideShieldImmediate()
    }

    fun onServiceDestroyed() {
        stopMonitoring()
        forcedShieldUntilMs = 0L
        hideShieldImmediate()
        closeEditOverlay()
    }

    private fun startMonitoring(context: Context) {
        if (isMonitoring) return
        isMonitoring = true
        consecutiveNotKeypad = 0
        scheduleNextPoll(context.applicationContext, 120L)
    }

    private fun stopMonitoring() {
        isMonitoring = false
        consecutiveNotKeypad = 0
        monitorRunnable?.let { mainHandler.removeCallbacks(it) }
        monitorRunnable = null
    }

    private fun scheduleNextPoll(context: Context, delayMs: Long) {
        monitorRunnable?.let { mainHandler.removeCallbacks(it) }
        monitorRunnable = Runnable {
            monitorRunnable = null
            if (!isMonitoring) return@Runnable
            pollKeyguardState(context)
        }
        mainHandler.postDelayed(monitorRunnable!!, delayMs)
    }

    private fun pollKeyguardState(context: Context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

        if (!GuardModeManager.isEnabled(context) ||
            !GuardModeManager.isShieldEnabled(context) ||
            !pm.isInteractive ||
            !km.isKeyguardLocked
        ) {
            stopMonitoring()
            if (SystemClock.elapsedRealtime() >= forcedShieldUntilMs) {
                hideShieldImmediate()
            }
            return
        }

        if (editView != null) {
            hideShieldImmediate()
            scheduleNextPoll(context, POLL_INTERVAL_MS * 2)
            return
        }

        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            scheduleNextPoll(context, 400L)
            return
        }

        val keypadVisible = isKeypadScreenVisible(svc)
        if (keypadVisible) {
            consecutiveNotKeypad = 0
            if (shieldView == null) {
                showShieldInternal(context, autoHideAfterMs = 0L)
            }
        } else {
            if (SystemClock.elapsedRealtime() >= forcedShieldUntilMs) {
                consecutiveNotKeypad++
                if (consecutiveNotKeypad >= HIDE_DEBOUNCE_COUNT && shieldView != null) {
                    hideShieldImmediate()
                }
            }
        }

        scheduleNextPoll(context, POLL_INTERVAL_MS)
    }

    // ==================== PERISAI (NON-TOUCHABLE) ====================

    fun showShield(context: Context, autoHideAfterMs: Long = 15000L) {
        val appCtx = context.applicationContext
        mainHandler.post {
            if (editView != null) return@post
            if (autoHideAfterMs > 0L) {
                forcedShieldUntilMs = SystemClock.elapsedRealtime() + autoHideAfterMs
            }
            showShieldInternal(appCtx, autoHideAfterMs)
        }
    }

    private fun showShieldInternal(context: Context, autoHideAfterMs: Long) {
        hideShieldImmediate()
        val target = resolveOverlayWindowManager(context) ?: run {
            Log.w(TAG, "Tidak bisa menampilkan perisai: Aksesibilitas / overlay belum aktif")
            return
        }

        val (wm, windowType) = target
        val (screenW, screenH) = getRealScreenSize(context)
        val rect = GuardModeManager.getShieldRect(context)
        val opacityPct = GuardModeManager.getShieldOpacity(context)
        val cornerDp = GuardModeManager.getShieldCornerDp(context)

        val widthPx = (rect.wPct * screenW).roundToInt().coerceIn((screenW * 0.20f).roundToInt(), screenW)
        val heightPx = (rect.hPct * screenH).roundToInt().coerceIn((screenH * 0.12f).roundToInt(), screenH)
        val xPx = (rect.xPct * screenW).roundToInt().coerceIn(0, (screenW - widthPx).coerceAtLeast(0))
        val yPx = (rect.yPct * screenH).roundToInt().coerceIn(0, (screenH - heightPx).coerceAtLeast(0))

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPx
            y = yPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val view = ShieldCanvasView(context, opacityPct, cornerDp.toFloat())
        try {
            wm.addView(view, params)
            shieldView = view
            shieldWm = wm
            Log.d(TAG, "Perisai aktif di ($xPx,$yPx ${widthPx}x$heightPx) opacity=$opacityPct%")
        } catch (e: Exception) {
            Log.e(TAG, "Gagal memasang perisai sandi: ${e.message}")
            shieldView = null
            shieldWm = null
        }

        autoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        autoHideRunnable = null
        if (autoHideAfterMs > 0L) {
            autoHideRunnable = Runnable {
                autoHideRunnable = null
                forcedShieldUntilMs = 0L
                val svc = JarvisAccessibilityService.instance
                if (!isMonitoring || svc == null || !isKeypadScreenVisible(svc)) {
                    hideShieldImmediate()
                }
            }
            mainHandler.postDelayed(autoHideRunnable!!, autoHideAfterMs)
        }
    }

    fun hideShieldImmediate() {
        mainHandler.post {
            autoHideRunnable?.let { mainHandler.removeCallbacks(it) }
            autoHideRunnable = null
            val v = shieldView
            val wm = shieldWm
            shieldView = null
            shieldWm = null
            if (v != null && wm != null) {
                try {
                    wm.removeViewImmediate(v)
                } catch (_: Exception) {
                    try {
                        wm.removeView(v)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    // ==================== KOTAK EDITOR MENGAMBANG (GESER + RESIZE) ====================

    @SuppressLint("ClickableViewAccessibility")
    fun openEditOverlay(context: Context, onSaved: (() -> Unit)? = null) {
        val appCtx = context.applicationContext
        mainHandler.post {
            closeEditOverlay()
            hideShieldImmediate()

            val target = resolveOverlayWindowManager(appCtx)
            if (target == null) {
                Toast.makeText(
                    appCtx,
                    "Aktifkan Aksesibilitas Jarvis dulu untuk menggeser kotak perisai.",
                    Toast.LENGTH_LONG
                ).show()
                return@post
            }

            val (wm, windowType) = target
            val (screenW, screenH) = getRealScreenSize(appCtx)
            val savedRect = GuardModeManager.getShieldRect(appCtx)
            val cornerPx = dpToPx(appCtx, GuardModeManager.getShieldCornerDp(appCtx).toFloat())

            val initW = (savedRect.wPct * screenW).roundToInt().coerceIn((screenW * 0.22f).roundToInt(), screenW)
            val initH = (savedRect.hPct * screenH).roundToInt().coerceIn((screenH * 0.12f).roundToInt(), screenH)
            val initX = (savedRect.xPct * screenW).roundToInt().coerceIn(0, (screenW - initW).coerceAtLeast(0))
            val initY = (savedRect.yPct * screenH).roundToInt().coerceIn(0, (screenH - initH).coerceAtLeast(0))

            val minW = (screenW * 0.22f).roundToInt()
            val minH = (screenH * 0.12f).roundToInt()

            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            val params = WindowManager.LayoutParams(
                initW,
                initH,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = initX
                y = initY
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val container = FrameLayout(appCtx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = cornerPx
                    setColor(Color.argb(190, 8, 24, 38))
                    setStroke(dpToPx(appCtx, 2.5f).roundToInt(), Color.rgb(0, 229, 255))
                }
            }

            val centerPanel = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val pad = dpToPx(appCtx, 10f).roundToInt()
                setPadding(pad, pad, pad, pad)
            }

            val infoText = TextView(appCtx).apply {
                text = "AREA BLUR MODE WASPADA\nGeser kotak • Tarik titik ↘ untuk ukuran"
                setTextColor(Color.rgb(210, 248, 255))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            centerPanel.addView(infoText)

            val btnRow = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(appCtx, 10f).roundToInt()
                }
                layoutParams = lp
            }

            val saveBtn = createPillButton(appCtx, "Simpan ✓", Color.rgb(0, 195, 225), Color.rgb(4, 18, 28))
            val cancelBtn = createPillButton(appCtx, "Batal", Color.argb(220, 42, 60, 78), Color.WHITE).apply {
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dpToPx(appCtx, 8f).roundToInt()
                }
                layoutParams = lp
            }

            btnRow.addView(saveBtn)
            btnRow.addView(cancelBtn)
            centerPanel.addView(btnRow)

            container.addView(
                centerPanel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            )

            // Pegangan resize bulat di sudut kanan bawah
            val handleSize = dpToPx(appCtx, 40f).roundToInt()
            val resizeHandle = TextView(appCtx).apply {
                text = "↘"
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(4, 18, 28))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(0, 229, 255))
                    setStroke(dpToPx(appCtx, 2f).roundToInt(), Color.WHITE)
                }
            }
            val handleLp = FrameLayout.LayoutParams(handleSize, handleSize, Gravity.BOTTOM or Gravity.END).apply {
                val m = dpToPx(appCtx, 8f).roundToInt()
                setMargins(m, m, m, m)
            }
            container.addView(resizeHandle, handleLp)

            // Drag badan kotak
            var dragStartRawX = 0f
            var dragStartRawY = 0f
            var dragStartX = 0
            var dragStartY = 0
            container.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartRawX = event.rawX
                        dragStartRawY = event.rawY
                        dragStartX = params.x
                        dragStartY = params.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - dragStartRawX).roundToInt()
                        val dy = (event.rawY - dragStartRawY).roundToInt()
                        params.x = (dragStartX + dx).coerceIn(0, (screenW - params.width).coerceAtLeast(0))
                        params.y = (dragStartY + dy).coerceIn(0, (screenH - params.height).coerceAtLeast(0))
                        safeUpdateLayout(wm, container, params)
                        true
                    }
                    else -> true
                }
            }

            // Tarik handle kanan bawah untuk ubah ukuran
            var resizeStartRawX = 0f
            var resizeStartRawY = 0f
            var resizeStartW = 0
            var resizeStartH = 0
            resizeHandle.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        resizeStartRawX = event.rawX
                        resizeStartRawY = event.rawY
                        resizeStartW = params.width
                        resizeStartH = params.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dw = (event.rawX - resizeStartRawX).roundToInt()
                        val dh = (event.rawY - resizeStartRawY).roundToInt()
                        val maxW = (screenW - params.x).coerceAtLeast(minW)
                        val maxH = (screenH - params.y).coerceAtLeast(minH)
                        params.width = (resizeStartW + dw).coerceIn(minW, maxW)
                        params.height = (resizeStartH + dh).coerceIn(minH, maxH)
                        safeUpdateLayout(wm, container, params)
                        true
                    }
                    else -> true
                }
            }

            saveBtn.setOnClickListener {
                val rect = GuardModeManager.ShieldRect(
                    xPct = params.x.toFloat() / screenW.toFloat(),
                    yPct = params.y.toFloat() / screenH.toFloat(),
                    wPct = params.width.toFloat() / screenW.toFloat(),
                    hPct = params.height.toFloat() / screenH.toFloat()
                )
                GuardModeManager.saveShieldRect(appCtx, rect)
                val cb = editSavedCallback
                closeEditOverlay()
                cb?.invoke()
                Toast.makeText(appCtx, "Area blur Mode Waspada berhasil disimpan!", Toast.LENGTH_SHORT).show()
            }

            cancelBtn.setOnClickListener {
                closeEditOverlay()
            }

            try {
                wm.addView(container, params)
                editView = container
                editWm = wm
                editParams = params
                editSavedCallback = onSaved
            } catch (e: Exception) {
                Log.e(TAG, "Gagal membuka editor kotak mengambang: ${e.message}")
                Toast.makeText(appCtx, "Gagal membuka kotak mengambang: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun closeEditOverlay() {
        mainHandler.post {
            val v = editView
            val wm = editWm
            editView = null
            editWm = null
            editParams = null
            editSavedCallback = null
            if (v != null && wm != null) {
                try {
                    wm.removeViewImmediate(v)
                } catch (_: Exception) {
                    try {
                        wm.removeView(v)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    // ==================== DETEKSI LAYAR SANDI / KEYPAD ====================

    private fun isKeypadScreenVisible(svc: AccessibilityService): Boolean {
        val roots = ArrayList<AccessibilityNodeInfo>(4)
        svc.rootInActiveWindow?.let { roots.add(it) }

        try {
            svc.windows?.forEach { win ->
                val r = win.root ?: return@forEach
                val pkg = r.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
                if (pkg.isEmpty() || pkg.contains("systemui") || pkg.contains("keyguard") ||
                    pkg.contains("lockscreen") || pkg.contains("miui")
                ) {
                    if (roots.none { it == r }) roots.add(r)
                }
            }
        } catch (_: Exception) {
        }

        for (root in roots) {
            if (inspectRootForKeypad(root)) return true
        }
        return false
    }

    private fun inspectRootForKeypad(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        var digitCount = 0
        var hasEmergency = false
        var hasKeypadAction = false

        while (queue.isNotEmpty() && scanned < 180) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 18) continue

            if (node.isVisibleToUser) {
                val resId = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
                if (resId.isNotEmpty() && STRONG_KEYPAD_IDS.any { resId.contains(it) }) {
                    return true
                }

                if (node.isPassword && (node.isEditable ||
                        node.className?.toString()?.contains("EditText") == true)
                ) {
                    return true
                }

                val txt = node.text?.toString()?.lowercase(Locale("id", "ID"))?.trim() ?: ""
                val desc = node.contentDescription?.toString()?.lowercase(Locale("id", "ID"))?.trim() ?: ""

                if ((txt.length == 1 && txt[0] in '0'..'9') || (desc.length == 1 && desc[0] in '0'..'9')) {
                    digitCount++
                    if (digitCount >= 6) return true
                }

                if (txt.isNotEmpty() && STRONG_KEYPAD_PHRASES.any { txt.contains(it) }) return true
                if (desc.isNotEmpty() && STRONG_KEYPAD_PHRASES.any { desc.contains(it) }) return true

                if (!hasEmergency && (EMERGENCY_WORDS.any { txt.contains(it) || desc.contains(it) })) {
                    hasEmergency = true
                }
                if (!hasKeypadAction && (KEYPAD_ACTION_WORDS.any { txt == it || desc == it })) {
                    hasKeypadAction = true
                }
                if (hasEmergency && hasKeypadAction) return true
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return false
    }

    // ==================== HELPER ====================

    private fun resolveOverlayWindowManager(context: Context): Pair<WindowManager, Int>? {
        val svc = JarvisAccessibilityService.instance
        if (svc != null) {
            val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            return Pair(wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        if (Settings.canDrawOverlays(context)) {
            val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            return Pair(wm, type)
        }
        return null
    }

    private fun createPillButton(context: Context, label: String, bgColor: Int, textColor: Int): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            val padH = dpToPx(context, 14f).roundToInt()
            val padV = dpToPx(context, 7f).roundToInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(context, 18f)
                setColor(bgColor)
            }
        }
    }

    private fun safeUpdateLayout(wm: WindowManager, view: View, params: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {
        }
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

    private fun dpToPx(context: Context, dp: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        )
    }

    // Visual perisai sudut bulat bergaya frosted-blur HUD Jarvis
    private class ShieldCanvasView(
        context: Context,
        private val opacityPct: Int,
        private val cornerDp: Float
    ) : View(context) {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 0, 229, 255)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(190, 0, 229, 255)
            strokeWidth = dpToPx(context, 2f)
        }
        private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(55, 255, 255, 255)
            strokeWidth = dpToPx(context, 1f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 160, 240, 255)
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 180, 225, 240)
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        private val clipPath = Path()
        private val outerRect = RectF()
        private val innerRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return

            val radius = dpToPx(context, cornerDp)
            val strokeInset = borderPaint.strokeWidth / 2f
            outerRect.set(strokeInset, strokeInset, width - strokeInset, height - strokeInset)
            innerRect.set(
                dpToPx(context, 5f),
                dpToPx(context, 5f),
                width - dpToPx(context, 5f),
                height - dpToPx(context, 5f)
            )

            val alpha = ((opacityPct.coerceIn(55, 100) / 100f) * 255f).roundToInt().coerceIn(140, 255)
            bgPaint.color = Color.argb(alpha, 8, 18, 28)

            clipPath.reset()
            clipPath.addRoundRect(outerRect, radius, radius, Path.Direction.CW)

            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            sheenPaint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(
                    Color.argb(42, 0, 229, 255),
                    Color.argb(8, 255, 255, 255),
                    Color.argb(26, 0, 160, 215)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sheenPaint)

            val step = dpToPx(context, 18f)
            val dotR = dpToPx(context, 1.1f)
            var y = step
            while (y < height) {
                var x = step
                while (x < width) {
                    canvas.drawCircle(x, y, dotR, dotPaint)
                    x += step
                }
                y += step
            }
            canvas.restore()

            canvas.drawRoundRect(outerRect, radius, radius, borderPaint)
            canvas.drawRoundRect(
                innerRect,
                (radius - dpToPx(context, 4f)).coerceAtLeast(2f),
                (radius - dpToPx(context, 4f)).coerceAtLeast(2f),
                innerBorderPaint
            )

            val cx = width / 2f
            val cy = height / 2f
            canvas.drawText("GUARD SHIELD ACTIVE", cx, cy - dpToPx(context, 3f), textPaint)
            canvas.drawText("Area sandi dilindungi", cx, cy + dpToPx(context, 14f), subTextPaint)
        }
    }
}
