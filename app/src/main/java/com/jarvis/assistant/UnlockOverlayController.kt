package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class UnlockOverlayController(private val service: AccessibilityService) {

    private val windowManager =
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private data class DotEntry(
        val view: TextView,
        val lp: WindowManager.LayoutParams
    )

    private var isShowing = false
    private var swipeEnabled = true

    private var swipeLineView: SwipeLineView? = null
    private var swipeLineLp: WindowManager.LayoutParams? = null
    private var swipeStartDot: DotEntry? = null
    private var swipeEndDot: DotEntry? = null

    private val tapDots = ArrayList<DotEntry>()
    private var toolbarView: LinearLayout? = null
    private var toolbarLp: WindowManager.LayoutParams? = null
    private var btnPlayView: Button? = null

    private var dotSizePx = 0
    private var endDotSizePx = 0

    fun show() {
        if (isShowing) {
            Toast.makeText(service, "Target sudah tampil di layar!", Toast.LENGTH_SHORT).show()
            return
        }

        val (screenW, screenH) = getRealScreenSize()
        dotSizePx = dpToPx(52)
        endDotSizePx = dpToPx(42)

        val config = UnlockConfigManager.loadConfig(service)
        swipeEnabled = config.swipeEnabled

        val sx = if (config.swipeStartX > 0f) config.swipeStartX else screenW * 0.50f
        val sy = if (config.swipeStartY > 0f) config.swipeStartY else screenH * 0.72f
        val ex = if (config.swipeEndX > 0f) config.swipeEndX else screenW * 0.50f
        val ey = if (config.swipeEndY > 0f) config.swipeEndY else screenH * 0.30f

        isShowing = true

        // 1. Buat jalur geser (garis biru tembus sentuhan + titik awal & akhir)
        buildSwipeOverlay(sx, sy, ex, ey)
        setSwipeVisibility(swipeEnabled)

        // 2. Pulihkan titik ketuk yang sudah tersimpan
        tapDots.clear()
        for (pt in config.taps) {
            addTapDotAt(pt.x, pt.y)
        }

        // 3. Buat panel tombol vertikal di kiri layar
        buildToolbar(screenH)
        Toast.makeText(
            service,
            "Kunci lalu nyalakan layar untuk atur titik. Tekan OK untuk simpan & sembunyikan.",
            Toast.LENGTH_LONG
        ).show()
    }

    fun hide() {
        if (!isShowing) return
        isShowing = false

        safeRemoveView(toolbarView)
        toolbarView = null
        toolbarLp = null
        btnPlayView = null

        for (entry in tapDots) {
            safeRemoveView(entry.view)
        }
        tapDots.clear()

        safeRemoveView(swipeEndDot?.view)
        safeRemoveView(swipeStartDot?.view)
        safeRemoveView(swipeLineView)
        swipeEndDot = null
        swipeStartDot = null
        swipeLineView = null
        swipeLineLp = null
    }

    fun isOverlayShowing(): Boolean = isShowing

    fun setDotsPassThrough(passThrough: Boolean) {
        val alpha = if (passThrough) 0.22f else 1.0f
        val targets = ArrayList<Pair<View, WindowManager.LayoutParams>>()
        swipeStartDot?.let { targets.add(Pair(it.view, it.lp)) }
        swipeEndDot?.let { targets.add(Pair(it.view, it.lp)) }
        for (entry in tapDots) {
            targets.add(Pair(entry.view, entry.lp))
        }
        for ((view, lp) in targets) {
            if (passThrough) {
                lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            view.alpha = alpha
            safeUpdateLayout(view, lp)
        }
        swipeLineView?.alpha = if (passThrough) 0.15f else 1.0f
        btnPlayView?.isEnabled = !passThrough
    }

    private fun buildSwipeOverlay(sx: Float, sy: Float, ex: Float, ey: Float) {
        val lineView = SwipeLineView(service)
        val lineLp = baseOverlayParams(
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            extraFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        safeAddView(lineView, lineLp)
        swipeLineView = lineView
        swipeLineLp = lineLp

        val startView = createDotView(
            label = "1",
            fillHex = "#1E88E5",
            strokeHex = "#00B0FF",
            textHex = "#FF9800",
            sizePx = dotSizePx
        )
        val startLp = baseOverlayParams(dotSizePx, dotSizePx).apply {
            x = (sx - dotSizePx / 2f).toInt()
            y = (sy - dotSizePx / 2f).toInt()
        }
        attachDragListener(startView, startLp) { updateSwipeLine() }
        safeAddView(startView, startLp)
        swipeStartDot = DotEntry(startView, startLp)

        val endView = createDotView(
            label = "▲",
            fillHex = "#0288D1",
            strokeHex = "#80D8FF",
            textHex = "#FFFFFF",
            sizePx = endDotSizePx
        )
        val endLp = baseOverlayParams(endDotSizePx, endDotSizePx).apply {
            x = (ex - endDotSizePx / 2f).toInt()
            y = (ey - endDotSizePx / 2f).toInt()
        }
        attachDragListener(endView, endLp) { updateSwipeLine() }
        safeAddView(endView, endLp)
        swipeEndDot = DotEntry(endView, endLp)

        updateSwipeLine()
    }

    private fun setSwipeVisibility(visible: Boolean) {
        val vis = if (visible) View.VISIBLE else View.GONE
        swipeLineView?.visibility = vis
        swipeStartDot?.view?.visibility = vis
        swipeEndDot?.view?.visibility = vis
        updateTapDotLabels()
    }

    private fun updateSwipeLine() {
        val line = swipeLineView ?: return
        val s = swipeStartDot ?: return
        val e = swipeEndDot ?: return
        val (sx, sy) = getCenterCoords(s.view, s.lp, dotSizePx)
        val (ex, ey) = getCenterCoords(e.view, e.lp, endDotSizePx)
        line.setPoints(sx, sy, ex, ey)
    }

    private fun spawnNewTapDot() {
        val (screenW, screenH) = getRealScreenSize()
        val offsetIndex = tapDots.size % 4
        val cx = screenW * 0.50f + ((offsetIndex - 1.5f) * dpToPx(24))
        val cy = screenH * 0.62f + ((offsetIndex % 2) * dpToPx(28))
        addTapDotAt(cx, cy)
        bringToolbarToFront()
    }

    private fun addTapDotAt(cx: Float, cy: Float) {
        val number = if (swipeEnabled) tapDots.size + 2 else tapDots.size + 1
        val dotView = createDotView(
            label = number.toString(),
            fillHex = "#CC1565C0",
            strokeHex = "#00B0FF",
            textHex = "#FF9800",
            sizePx = dotSizePx
        )
        val lp = baseOverlayParams(dotSizePx, dotSizePx).apply {
            x = (cx - dotSizePx / 2f).toInt()
            y = (cy - dotSizePx / 2f).toInt()
        }
        attachDragListener(dotView, lp) {}
        safeAddView(dotView, lp)
        tapDots.add(DotEntry(dotView, lp))
    }

    private fun removeLastTapDot() {
        if (tapDots.isEmpty()) {
            Toast.makeText(service, "Tidak ada titik ketuk tersisa", Toast.LENGTH_SHORT).show()
            return
        }
        val last = tapDots.removeAt(tapDots.size - 1)
        safeRemoveView(last.view)
    }

    private fun updateTapDotLabels() {
        tapDots.forEachIndexed { idx, entry ->
            val num = if (swipeEnabled) idx + 2 else idx + 1
            entry.view.text = num.toString()
        }
    }

    private fun buildToolbar(screenH: Int) {
        val bar = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dpToPx(4), dpToPx(8), dpToPx(4), dpToPx(8))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(14).toFloat()
                setColor(Color.parseColor("#DD111827"))
                setStroke(dpToPx(1), Color.parseColor("#5500E5FF"))
            }
        }

        val btnPlay = makeBarButton("▶", "#448AFF") {
            saveCurrentState(autoEnable = false)
            val svc = service as? JarvisAccessibilityService
            if (svc != null) {
                svc.runAutoUnlockFromOverlay()
            }
        }
        btnPlayView = btnPlay
        bar.addView(btnPlay)

        bar.addView(makeBarButton("+", "#00E676") {
            spawnNewTapDot()
        })

        bar.addView(makeBarButton("↕", "#FFB300") {
            swipeEnabled = !swipeEnabled
            setSwipeVisibility(swipeEnabled)
            val status = if (swipeEnabled) "Geser awal AKTIF (1)" else "Geser awal NONAKTIF"
            Toast.makeText(service, status, Toast.LENGTH_SHORT).show()
        })

        bar.addView(makeBarButton("−", "#FF5252") {
            removeLastTapDot()
        })

        bar.addView(makeBarButton("OK", "#00E5FF", textSizeSp = 12f) {
            saveCurrentState(autoEnable = true)
            hide()
            Toast.makeText(
                service,
                "Titik tersimpan & tersembunyi! Bilang 'Jarvis buka kunci' untuk uji.",
                Toast.LENGTH_LONG
            ).show()
        })

        bar.addView(makeBarButton("✕", "#CFD8DC") {
            hide()
        })

        val dragHandle = TextView(service).apply {
            text = "✥"
            setTextColor(Color.parseColor("#B0BEC5"))
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dpToPx(40), dpToPx(34))
        }
        bar.addView(dragHandle)

        val lp = baseOverlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply {
            x = dpToPx(8)
            y = (screenH * 0.30f).toInt()
        }
        attachDragListener(dragHandle, lp, targetView = bar) {}
        safeAddView(bar, lp)
        toolbarView = bar
        toolbarLp = lp
    }

    private fun bringToolbarToFront() {
        val bar = toolbarView ?: return
        val lp = toolbarLp ?: return
        safeRemoveView(bar)
        safeAddView(bar, lp)
    }

    private fun saveCurrentState(autoEnable: Boolean) {
        val s = swipeStartDot
        val e = swipeEndDot
        val (sx, sy) = if (s != null) getCenterCoords(s.view, s.lp, dotSizePx) else Pair(0f, 0f)
        val (ex, ey) = if (e != null) getCenterCoords(e.view, e.lp, endDotSizePx) else Pair(0f, 0f)
        val taps = tapDots.map { entry ->
            val (tx, ty) = getCenterCoords(entry.view, entry.lp, dotSizePx)
            UnlockConfigManager.TapPoint(tx, ty)
        }
        UnlockConfigManager.savePoints(
            context = service,
            swipeEnabled = swipeEnabled,
            swipeStartX = sx,
            swipeStartY = sy,
            swipeEndX = ex,
            swipeEndY = ey,
            taps = taps,
            autoEnable = autoEnable
        )
    }

    private fun createDotView(
        label: String,
        fillHex: String,
        strokeHex: String,
        textHex: String,
        sizePx: Int
    ): TextView {
        return TextView(service).apply {
            text = label
            setTextColor(Color.parseColor(textHex))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = ViewGroup.LayoutParams(sizePx, sizePx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(fillHex))
                setStroke(dpToPx(3), Color.parseColor(strokeHex))
            }
        }
    }

    private fun makeBarButton(
        label: String,
        colorHex: String,
        textSizeSp: Float = 18f,
        onClick: () -> Unit
    ): Button {
        return Button(service).apply {
            text = label
            isAllCaps = false
            textSize = textSizeSp
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(colorHex))
            setPadding(0, 0, 0, 0)
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(dpToPx(40), dpToPx(38)).apply {
                topMargin = dpToPx(2)
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        touchView: View,
        lp: WindowManager.LayoutParams,
        targetView: View = touchView,
        onMoved: () -> Unit
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        touchView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (startX + (event.rawX - downRawX)).toInt()
                    lp.y = (startY + (event.rawY - downRawY)).toInt()
                    safeUpdateLayout(targetView, lp)
                    onMoved()
                    true
                }
                MotionEvent.ACTION_UP -> true
                else -> false
            }
        }
    }

    private fun baseOverlayParams(
        width: Int,
        height: Int,
        extraFlags: Int = 0
    ): WindowManager.LayoutParams {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
        }
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            extraFlags

        return WindowManager.LayoutParams(
            width,
            height,
            overlayType,
            baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun getCenterCoords(
        view: View,
        lp: WindowManager.LayoutParams,
        sizePx: Int
    ): Pair<Float, Float> {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val half = sizePx / 2f
        val invalidLoc = (loc[0] == 0 && loc[1] == 0) && (lp.x != 0 || lp.y != 0)
        val cx = if (invalidLoc) lp.x + half else loc[0] + half
        val cy = if (invalidLoc) lp.y + half else loc[1] + half
        return Pair(cx, cy)
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * service.resources.displayMetrics.density).toInt()
    }

    private fun safeAddView(view: View, lp: WindowManager.LayoutParams) {
        try {
            windowManager.addView(view, lp)
        } catch (_: Exception) {
        }
    }

    private fun safeUpdateLayout(view: View, lp: WindowManager.LayoutParams) {
        try {
            windowManager.updateViewLayout(view, lp)
        } catch (_: Exception) {
        }
    }

    private fun safeRemoveView(view: View?) {
        if (view == null) return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }

    private class SwipeLineView(context: Context) : View(context) {
        private var sx = 0f
        private var sy = 0f
        private var ex = 0f
        private var ey = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#880091EA")
            strokeWidth = 28f * context.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }

        fun setPoints(startX: Float, startY: Float, endX: Float, endY: Float) {
            sx = startX
            sy = startY
            ex = endX
            ey = endY
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (sx == 0f && sy == 0f && ex == 0f && ey == 0f) return
            val myLoc = IntArray(2)
            getLocationOnScreen(myLoc)
            canvas.drawLine(sx - myLoc[0], sy - myLoc[1], ex - myLoc[0], ey - myLoc[1], paint)
        }
    }
}
