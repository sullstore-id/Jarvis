package com.jarvis.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class WaCallOverlayController(private val service: JarvisAccessibilityService) {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var voiceTarget: View? = null
    private var videoTarget: View? = null
    private var confirmTarget: View? = null
    private var controlPanel: View? = null

    private var isShowing = false

    fun isOverlayShowing(): Boolean = isShowing

    fun show() {
        if (isShowing) return
        DynamicBarController.hideImmediate()

        val (screenW, screenH) = getScreenSize()
        val cfg = WaCallConfigManager.loadConfig(service)
        val targetSize = dp(52)
        val half = targetSize / 2

        val defaultVoiceX = if (cfg.hasVoicePoint()) cfg.voiceX else screenW * 0.86f
        val defaultVoiceY = if (cfg.hasVoicePoint()) cfg.voiceY else screenH * 0.08f
        val defaultVideoX = if (cfg.hasVideoPoint()) cfg.videoX else screenW * 0.74f
        val defaultVideoY = if (cfg.hasVideoPoint()) cfg.videoY else screenH * 0.08f
        val defaultConfirmX = if (cfg.hasConfirmPoint()) cfg.confirmX else screenW * 0.68f
        val defaultConfirmY = if (cfg.hasConfirmPoint()) cfg.confirmY else screenH * 0.56f

        try {
            val vTarget = createTargetView(
                label = "TEL",
                strokeColor = Color.parseColor("#00E5FF"),
                fillColor = Color.parseColor("#3000E5FF"),
                sizePx = targetSize,
                screenW = screenW,
                screenH = screenH
            ) { cx, cy ->
                WaCallConfigManager.saveVoicePoint(service, cx, cy)
            }
            val vParams = createOverlayParams(
                width = targetSize,
                height = targetSize,
                x = (defaultVoiceX - half).toInt().coerceIn(-half, screenW - half),
                y = (defaultVoiceY - half).toInt().coerceIn(-half, screenH - half)
            )
            wm.addView(vTarget, vParams)
            voiceTarget = vTarget

            val vcTarget = createTargetView(
                label = "VC",
                strokeColor = Color.parseColor("#E040FB"),
                fillColor = Color.parseColor("#30E040FB"),
                sizePx = targetSize,
                screenW = screenW,
                screenH = screenH
            ) { cx, cy ->
                WaCallConfigManager.saveVideoPoint(service, cx, cy)
            }
            val vcParams = createOverlayParams(
                width = targetSize,
                height = targetSize,
                x = (defaultVideoX - half).toInt().coerceIn(-half, screenW - half),
                y = (defaultVideoY - half).toInt().coerceIn(-half, screenH - half)
            )
            wm.addView(vcTarget, vcParams)
            videoTarget = vcTarget

            if (cfg.confirmEnabled) {
                val okTarget = createTargetView(
                    label = "OK",
                    strokeColor = Color.parseColor("#FFD740"),
                    fillColor = Color.parseColor("#30FFD740"),
                    sizePx = targetSize,
                    screenW = screenW,
                    screenH = screenH
                ) { cx, cy ->
                    WaCallConfigManager.saveConfirmPoint(service, cx, cy)
                }
                val okParams = createOverlayParams(
                    width = targetSize,
                    height = targetSize,
                    x = (defaultConfirmX - half).toInt().coerceIn(-half, screenW - half),
                    y = (defaultConfirmY - half).toInt().coerceIn(-half, screenH - half)
                )
                wm.addView(okTarget, okParams)
                confirmTarget = okTarget
            }

            // Simpan nilai default jika titik belum pernah digeser
            if (!cfg.hasVoicePoint()) {
                WaCallConfigManager.saveVoicePoint(service, defaultVoiceX, defaultVoiceY)
            }
            if (!cfg.hasVideoPoint()) {
                WaCallConfigManager.saveVideoPoint(service, defaultVideoX, defaultVideoY)
            }

            val panel = createControlPanel(screenW)
            val panelWidth = (screenW - dp(24)).coerceAtMost(dp(360))
            val pParams = WindowManager.LayoutParams(
                panelWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(96)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            wm.addView(panel, pParams)
            controlPanel = panel
            isShowing = true
        } catch (e: Exception) {
            hide()
            Toast.makeText(service, "Gagal menampilkan target: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun hide() {
        mainHandler.removeCallbacksAndMessages(null)
        safeRemove(voiceTarget)
        safeRemove(videoTarget)
        safeRemove(confirmTarget)
        safeRemove(controlPanel)
        voiceTarget = null
        videoTarget = null
        confirmTarget = null
        controlPanel = null
        isShowing = false
    }

    private fun safeRemove(view: View?) {
        if (view == null) return
        try {
            wm.removeView(view)
        } catch (_: Exception) {
        }
    }

    private fun createOverlayParams(
        width: Int,
        height: Int,
        x: Int,
        y: Int
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createTargetView(
        label: String,
        strokeColor: Int,
        fillColor: Int,
        sizePx: Int,
        screenW: Int,
        screenH: Int,
        onSaved: (Float, Float) -> Unit
    ): View {
        val half = sizePx / 2
        val container = FrameLayout(service).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fillColor)
                setStroke(dp(3), strokeColor)
            }
        }

        // Dot kecil tepat di tengah untuk presisi maksimal
        val centerDot = View(service).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(strokeColor)
            }
        }
        container.addView(
            centerDot,
            FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER)
        )

        val tvLabel = TextView(service).apply {
            text = label
            textSize = 9f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(2f, 0f, 1f, Color.BLACK)
        }
        container.addView(
            tvLabel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(4)
            }
        )

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0

        container.setOnTouchListener { v, event ->
            val lp = v.layoutParams as WindowManager.LayoutParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (startX + (event.rawX - downRawX)).toInt().coerceIn(-half, screenW - half)
                    lp.y = (startY + (event.rawY - downRawY)).toInt().coerceIn(-half, screenH - half)
                    try {
                        wm.updateViewLayout(v, lp)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    val cx = (loc[0] + v.width / 2f).coerceIn(1f, (screenW - 1).toFloat())
                    val cy = (loc[1] + v.height / 2f).coerceIn(1f, (screenH - 1).toFloat())
                    onSaved(cx, cy)
                    true
                }
                else -> false
            }
        }
        return container
    }

    private fun createControlPanel(screenW: Int): View {
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E60A0E17"))
                setStroke(dp(1), Color.parseColor("#00E5FF"))
            }
        }

        val tvHint = TextView(service).apply {
            text = "Geser dot tengah ke ikon WA • Tersimpan otomatis"
            textSize = 11f
            setTextColor(Color.parseColor("#B8F9FF"))
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(tvHint)

        val btnRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val btnTestVoice = makePanelButton("Tes TEL", "#1E2738", "#00E5FF") {
            testSavedTap(isVideo = false)
        }
        val btnTestVideo = makePanelButton("Tes VC", "#1E2738", "#E040FB") {
            testSavedTap(isVideo = true)
        }
        val btnSaveClose = makePanelButton("Simpan", "#00E5FF", "#0A0E17") {
            WaCallConfigManager.saveEnabled(service, true)
            Toast.makeText(service, "Titik telepon WA tersimpan!", Toast.LENGTH_SHORT).show()
            hide()
        }

        btnRow.addView(btnTestVoice, makeRowLp(marginEndDp = 6))
        btnRow.addView(btnTestVideo, makeRowLp(marginEndDp = 6))
        btnRow.addView(btnSaveClose, makeRowLp(marginEndDp = 0))
        root.addView(btnRow)
        return root
    }

    private fun testSavedTap(isVideo: Boolean) {
        val cfg = WaCallConfigManager.loadConfig(service)
        val tx = if (isVideo) cfg.videoX else cfg.voiceX
        val ty = if (isVideo) cfg.videoY else cfg.voiceY
        if (tx <= 0f || ty <= 0f) {
            Toast.makeText(service, "Geser target dulu!", Toast.LENGTH_SHORT).show()
            return
        }

        setAllVisibility(View.GONE)
        DynamicBarController.hideImmediate()

        mainHandler.postDelayed({
            service.dispatchSingleTap(tx, ty, cfg.tapDurationMs)
        }, 260L)

        mainHandler.postDelayed({
            if (isShowing) {
                setAllVisibility(View.VISIBLE)
            }
        }, 1400L)
    }

    private fun setAllVisibility(visibility: Int) {
        voiceTarget?.visibility = visibility
        videoTarget?.visibility = visibility
        confirmTarget?.visibility = visibility
        controlPanel?.visibility = visibility
    }

    private fun makePanelButton(
        textLabel: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit
    ): Button {
        return Button(service).apply {
            text = textLabel
            isAllCaps = false
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            setPadding(dp(4), 0, dp(4), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeRowLp(marginEndDp: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            if (marginEndDp > 0) marginEnd = dp(marginEndDp)
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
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

    private fun dp(value: Int): Int {
        return (value * service.resources.displayMetrics.density).toInt()
    }
}
