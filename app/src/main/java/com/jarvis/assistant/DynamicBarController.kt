package com.jarvis.assistant

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object DynamicBarController {

    private const val TAG = "DynamicBarController"
    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_ENABLED = "dynamic_bar_enabled"

    const val STATE_IDLE = 0
    const val STATE_LISTENING = 1
    const val STATE_SPEAKING = 2

    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("StaticFieldLeak")
    private var barView: DynamicBarView? = null
    private var attachedWindowManager: WindowManager? = null
    private var pendingHideRunnable: Runnable? = null

    @Volatile
    private var targetAudioLevel = 0f

    @Volatile
    private var currentState = STATE_IDLE

    @Volatile
    private var currentSubtitle = "Mendengarkan..."

    @Volatile
    private var isPreviewMode = false

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            hideImmediate()
        }
    }

    fun preview(context: Context) {
        val appCtx = context.applicationContext
        AssistantPersona.syncActiveTheme(appCtx)
        mainHandler.post {
            cancelPendingHide()
            isPreviewMode = true
            currentState = STATE_LISTENING
            currentSubtitle = "Mendengarkan..."
            targetAudioLevel = 0.58f
            showInternal(appCtx)
            scheduleHide(3200L)
        }
    }

    fun show(context: Context, subtitle: String, state: Int = STATE_LISTENING) {
        val appCtx = context.applicationContext
        if (!isEnabled(appCtx)) return
        AssistantPersona.syncActiveTheme(appCtx)
        mainHandler.post {
            cancelPendingHide()
            isPreviewMode = false
            currentState = state
            currentSubtitle = subtitle.ifBlank { "Mendengarkan..." }
            showInternal(appCtx)
        }
    }

    fun updateSubtitle(subtitle: String) {
        val clean = subtitle.trim()
        if (clean.isEmpty()) return
        currentSubtitle = clean
        mainHandler.post {
            barView?.invalidate()
        }
    }

    fun updateAudioLevel(level: Float) {
        if (isPreviewMode) return
        targetAudioLevel = level.coerceIn(0f, 1f)
    }

    fun hideWithDelay(delayMs: Long) {
        mainHandler.post {
            scheduleHide(delayMs.coerceAtLeast(0L))
        }
    }

    fun hide() {
        mainHandler.post {
            cancelPendingHide()
            val v = barView ?: return@post
            v.animate().cancel()
            v.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction {
                    detachView()
                }
                .start()
        }
    }

    fun hideImmediate() {
        mainHandler.post {
            cancelPendingHide()
            isPreviewMode = false
            currentState = STATE_IDLE
            targetAudioLevel = 0f
            detachView()
        }
    }

    private fun cancelPendingHide() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
    }

    private fun scheduleHide(delayMs: Long) {
        cancelPendingHide()
        val runnable = Runnable {
            pendingHideRunnable = null
            isPreviewMode = false
            currentState = STATE_IDLE
            targetAudioLevel = 0f
            hide()
        }
        pendingHideRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun showInternal(appCtx: Context) {
        val existing = barView
        if (existing != null) {
            existing.animate().cancel()
            existing.alpha = 1f
            existing.startAnim()
            existing.invalidate()
            return
        }

        val accessSvc = JarvisAccessibilityService.instance
        val canUseAccessOverlay =
            accessSvc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
        val canUseAppOverlay = Settings.canDrawOverlays(appCtx)

        if (!canUseAccessOverlay && !canUseAppOverlay) {
            Log.w(TAG, "Tidak ada izin Overlay maupun Aksesibilitas untuk Dynamic Bar.")
            return
        }

        val view = DynamicBarView(appCtx)
        var attached = false

        if (canUseAccessOverlay && accessSvc != null) {
            try {
                val wm = accessSvc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val params = buildLayoutParams(appCtx, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                wm.addView(view, params)
                attachedWindowManager = wm
                barView = view
                attached = true
            } catch (e: Exception) {
                Log.w(TAG, "Gagal attach via Aksesibilitas, mencoba fallback Overlay: ${e.message}")
            }
        }

        if (!attached && canUseAppOverlay) {
            try {
                val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val params = buildLayoutParams(appCtx, type)
                wm.addView(view, params)
                attachedWindowManager = wm
                barView = view
                attached = true
            } catch (e: Exception) {
                Log.e(TAG, "Gagal attach Dynamic Bar: ${e.message}")
            }
        }

        if (attached) {
            view.alpha = 0f
            view.startAnim()
            view.animate().alpha(1f).setDuration(200L).start()
        }
    }

    private fun detachView() {
        val v = barView
        val wm = attachedWindowManager
        barView = null
        attachedWindowManager = null
        if (v != null) {
            v.animate().cancel()
            v.stopAnim()
            if (wm != null) {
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

    private fun buildLayoutParams(context: Context, type: Int): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            dp(context, 78),
            type,
            flags,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.y = getStatusBarHeight(context) + dp(context, 2)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    private fun getStatusBarHeight(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(context, 28)
    }

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    private fun dpF(context: Context, value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }

    private fun spF(context: Context, value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            context.resources.displayMetrics
        )
    }

    // ==================== CUSTOM VIEW DYNAMIC BAR ====================

    private class DynamicBarView(context: Context) : View(context) {

        private var spinAngle = 0f
        private var wavePhase = 0f
        private var displayAudioLevel = 0f
        private var animator: ValueAnimator? = null

        private var lastW = 0
        private var lastH = 0
        private var lastMode: AssistantPersona.Mode? = null

        private val panelPath = Path()
        private val helmPath = Path()
        private val eyePath = Path()
        private val tempRect = RectF()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val circleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.14f
            textSize = spF(context, 12.2f)
        }
        private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = spF(context, 10.6f)
        }

        private var panelShader: Shader? = null
        private var leftCircleShader: Shader? = null
        private var rightCircleShader: Shader? = null

        fun startAnim() {
            if (animator?.isRunning == true) return
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2800L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    spinAngle = (spinAngle + 2.4f) % 360f
                    wavePhase = (wavePhase + 0.22f) % (Math.PI.toFloat() * 200f)

                    val goal = when {
                        isPreviewMode -> 0.48f + 0.24f * sin(wavePhase * 0.7f)
                        currentState == STATE_SPEAKING -> 0.56f + 0.26f * abs(sin(wavePhase * 0.85f))
                        else -> targetAudioLevel
                    }
                    displayAudioLevel += (goal - displayAudioLevel) * 0.24f
                    invalidate()
                }
                start()
            }
        }

        fun stopAnim() {
            animator?.cancel()
            animator = null
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            startAnim()
        }

        override fun onDetachedFromWindow() {
            stopAnim()
            super.onDetachedFromWindow()
        }

        private fun rebuildShadersIfNeeded(
            w: Int,
            h: Int,
            leftCx: Float,
            rightCx: Float,
            cy: Float,
            ringR: Float,
            mode: AssistantPersona.Mode
        ) {
            if (w == lastW && h == lastH && mode == lastMode && panelShader != null) return
            lastW = w
            lastH = h
            lastMode = mode

            val p = AssistantPersona.activePalette
            val isFriday = mode == AssistantPersona.Mode.FRIDAY

            panelShader = if (isFriday) {
                LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(
                        Color.argb(242, 20, 8, 3),
                        Color.argb(238, 36, 14, 5),
                        Color.argb(244, 14, 5, 2)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(
                        Color.argb(242, 4, 16, 28),
                        Color.argb(238, 8, 28, 46),
                        Color.argb(244, 3, 12, 22)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }

            val circleInner = if (isFriday) {
                Color.argb(248, 38, 14, 5)
            } else {
                Color.argb(248, 6, 28, 48)
            }
            val circleOuter = if (isFriday) {
                Color.argb(252, 12, 5, 2)
            } else {
                Color.argb(252, 2, 10, 20)
            }

            leftCircleShader = RadialGradient(
                leftCx, cy, ringR,
                intArrayOf(
                    Color.argb(95, p.accentR, p.accentG, p.accentB),
                    circleInner,
                    circleOuter
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )

            rightCircleShader = RadialGradient(
                rightCx, cy, ringR,
                intArrayOf(
                    Color.argb(120, p.accentR, p.accentG, p.accentB),
                    circleInner,
                    circleOuter
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val mode = AssistantPersona.activeMode
            val isFriday = mode == AssistantPersona.Mode.FRIDAY
            val p = AssistantPersona.activePalette
            val brR = Color.red(p.accentBright)
            val brG = Color.green(p.accentBright)
            val brB = Color.blue(p.accentBright)

            val padH = dpF(context, 12f)
            val cy = h / 2f
            val ringR = min(h * 0.40f, dpF(context, 28f))
            val leftCx = padH + ringR + dpF(context, 4f)
            val rightCx = w - padH - ringR - dpF(context, 4f)

            rebuildShadersIfNeeded(width, height, leftCx, rightCx, cy, ringR, mode)

            // 1. Panel jembatan tengah (di belakang dua lingkaran kiri & kanan)
            val panelLeft = leftCx + ringR * 0.35f
            val panelRight = rightCx - ringR * 0.35f
            val panelHalfH = ringR * 0.78f
            val panelTop = cy - panelHalfH
            val panelBottom = cy + panelHalfH
            val cut = dpF(context, 7f)

            panelPath.reset()
            panelPath.moveTo(panelLeft, panelTop)
            panelPath.lineTo(panelRight - cut, panelTop)
            panelPath.lineTo(panelRight, panelTop + cut)
            panelPath.lineTo(panelRight, panelBottom - cut)
            panelPath.lineTo(panelRight - cut, panelBottom)
            panelPath.lineTo(panelLeft + cut, panelBottom)
            panelPath.lineTo(panelLeft, panelBottom - cut)
            panelPath.close()

            // Glow luar panel tengah
            glowPaint.color = Color.argb(46, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 8f)
            canvas.drawPath(panelPath, glowPaint)

            glowPaint.color = Color.argb(105, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 3.2f)
            canvas.drawPath(panelPath, glowPaint)

            // Isi panel tengah
            fillPaint.shader = panelShader
            canvas.drawPath(panelPath, fillPaint)

            // Bingkai utama panel tengah
            strokePaint.color = Color.argb(235, brR, brG, brB)
            strokePaint.strokeWidth = dpF(context, 1.5f)
            canvas.drawPath(panelPath, strokePaint)

            // Aksen garis dalam halus (teal di Mode F.R.I.D.A.Y.)
            val inset = dpF(context, 3.5f)
            strokePaint.color = if (isFriday) {
                Color.argb(145, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(72, brR, brG, brB)
            }
            strokePaint.strokeWidth = dpF(context, 1f)
            canvas.drawLine(panelLeft + dpF(context, 24f), panelTop + inset, panelRight - dpF(context, 24f), panelTop + inset, strokePaint)
            canvas.drawLine(panelLeft + dpF(context, 24f), panelBottom - inset, panelRight - dpF(context, 24f), panelBottom - inset, strokePaint)

            // Ornamen garis miring (/////) kanan atas & kiri bawah
            strokePaint.color = Color.argb(185, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 1.4f)
            val topTickStart = panelRight - dpF(context, 52f)
            for (i in 0 until 5) {
                val tx = topTickStart + i * dpF(context, 5.2f)
                canvas.drawLine(tx, panelTop - dpF(context, 0.5f), tx + dpF(context, 3f), panelTop - dpF(context, 5f), strokePaint)
            }
            val botTickStart = leftCx + ringR + dpF(context, 10f)
            for (i in 0 until 5) {
                val tx = botTickStart + i * dpF(context, 5.2f)
                canvas.drawLine(tx, panelBottom + dpF(context, 5f), tx + dpF(context, 3f), panelBottom + dpF(context, 0.5f), strokePaint)
            }

            // 2. Area tengah: judul, subteks, dan equalizer titik
            val contentLeft = leftCx + ringR + dpF(context, 12f)
            val contentRight = rightCx - ringR - dpF(context, 10f)
            val contentW = (contentRight - contentLeft).coerceAtLeast(dpF(context, 60f))

            val eqCount = 14
            val eqWidth = min(dpF(context, 78f), contentW * 0.40f)
            val eqRight = contentRight
            val eqLeft = eqRight - eqWidth
            val textMaxW = (eqLeft - contentLeft - dpF(context, 8f)).coerceAtLeast(dpF(context, 40f))

            val brandText = if (isFriday) "F.R.I.D.A.Y." else "J.A.R.V.I.S."
            titlePaint.color = p.textWhite
            titlePaint.setShadowLayer(dpF(context, 7f), 0f, 0f, Color.argb(155, p.accentR, p.accentG, p.accentB))
            canvas.drawText(brandText, contentLeft, cy - dpF(context, 2.5f), titlePaint)

            subPaint.color = if (isFriday) p.textFeaturedSub else p.textDim
            val ellipsized = TextUtils.ellipsize(
                currentSubtitle,
                subPaint,
                textMaxW,
                TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(ellipsized, contentLeft, cy + dpF(context, 13.5f), subPaint)

            // Equalizer titik/bar
            val step = eqWidth / (eqCount - 1).coerceAtLeast(1)
            val barHalfW = dpF(context, 1.35f)
            val maxBarHalfH = panelHalfH * 0.46f
            val minBarHalfH = dpF(context, 1.4f)

            for (i in 0 until eqCount) {
                val x = eqLeft + i * step
                val centerWeight = 1f - abs((i - (eqCount - 1) / 2f) / (eqCount / 2f)) * 0.55f
                val wave = 0.5f + 0.5f * sin(wavePhase + i * 0.62f)
                val amp = ((0.18f + displayAudioLevel * 0.95f) * wave * centerWeight).coerceIn(0f, 1f)
                val barHalfH = minBarHalfH + (maxBarHalfH - minBarHalfH) * amp

                dotPaint.color = if (isFriday && (i == 4 || i == 9)) {
                    Color.argb(230, p.secondaryR, p.secondaryG, p.secondaryB)
                } else {
                    Color.argb((125 + 130 * amp).roundToInt(), brR, brG, brB)
                }
                tempRect.set(x - barHalfW, cy - barHalfH, x + barHalfW, cy + barHalfH)
                canvas.drawRoundRect(tempRect, barHalfW, barHalfW, dotPaint)
            }

            // 3. Lingkaran kiri: Helm J.A.R.V.I.S. / Cincin Dial F.R.I.D.A.Y.
            drawCircleBase(canvas, leftCx, cy, ringR, leftCircleShader, p)
            if (isFriday) {
                drawFridayDial(canvas, leftCx, cy, ringR * 0.80f, p)
            } else {
                drawJarvisHelmet(canvas, leftCx, cy, ringR * 0.62f, p)
            }

            // 4. Lingkaran kanan: Cincin Radar / Arc Reactor
            drawCircleBase(canvas, rightCx, cy, ringR, rightCircleShader, p)
            drawRightReactorRing(canvas, rightCx, cy, ringR * 0.78f, p, isFriday)
        }

        private fun drawCircleBase(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            shader: Shader?,
            p: AssistantPersona.ThemePalette
        ) {
            val brR = Color.red(p.accentBright)
            val brG = Color.green(p.accentBright)
            val brB = Color.blue(p.accentBright)

            glowPaint.color = Color.argb(58, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 7f)
            canvas.drawCircle(cx, cy, r, glowPaint)

            glowPaint.color = Color.argb(120, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 3f)
            canvas.drawCircle(cx, cy, r, glowPaint)

            circleFillPaint.shader = shader
            canvas.drawCircle(cx, cy, r, circleFillPaint)

            strokePaint.color = Color.argb(240, brR, brG, brB)
            strokePaint.strokeWidth = dpF(context, 1.8f)
            canvas.drawCircle(cx, cy, r, strokePaint)

            // Segmen busur tipis di sisi luar
            strokePaint.strokeCap = Paint.Cap.BUTT
            strokePaint.color = Color.argb(130, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 1.6f)
            val segR = r * 0.89f
            tempRect.set(cx - segR, cy - segR, cx + segR, cy + segR)
            canvas.drawArc(tempRect, spinAngle, 72f, false, strokePaint)
            canvas.drawArc(tempRect, spinAngle + 180f, 72f, false, strokePaint)
            strokePaint.strokeCap = Paint.Cap.ROUND
        }

        private fun drawJarvisHelmet(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            p: AssistantPersona.ThemePalette
        ) {
            val brR = Color.red(p.accentBright)
            val brG = Color.green(p.accentBright)
            val brB = Color.blue(p.accentBright)

            // Siluet helm luar
            helmPath.reset()
            helmPath.moveTo(cx - r * 0.54f, cy - r * 0.72f)
            helmPath.lineTo(cx, cy - r * 0.90f)
            helmPath.lineTo(cx + r * 0.54f, cy - r * 0.72f)
            helmPath.lineTo(cx + r * 0.66f, cy - r * 0.14f)
            helmPath.lineTo(cx + r * 0.56f, cy + r * 0.42f)
            helmPath.lineTo(cx + r * 0.28f, cy + r * 0.88f)
            helmPath.lineTo(cx - r * 0.28f, cy + r * 0.88f)
            helmPath.lineTo(cx - r * 0.56f, cy + r * 0.42f)
            helmPath.lineTo(cx - r * 0.66f, cy - r * 0.14f)
            helmPath.close()

            strokePaint.color = Color.argb(235, brR, brG, brB)
            strokePaint.strokeWidth = dpF(context, 1.45f)
            canvas.drawPath(helmPath, strokePaint)

            // Garis pelindung dahi & pipi
            strokePaint.color = Color.argb(175, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 1.15f)
            canvas.drawLine(cx - r * 0.24f, cy - r * 0.82f, cx - r * 0.18f, cy - r * 0.36f, strokePaint)
            canvas.drawLine(cx + r * 0.24f, cy - r * 0.82f, cx + r * 0.18f, cy - r * 0.36f, strokePaint)
            canvas.drawLine(cx - r * 0.18f, cy - r * 0.36f, cx + r * 0.18f, cy - r * 0.36f, strokePaint)

            canvas.drawLine(cx - r * 0.54f, cy + r * 0.16f, cx - r * 0.28f, cy + r * 0.44f, strokePaint)
            canvas.drawLine(cx + r * 0.54f, cy + r * 0.16f, cx + r * 0.28f, cy + r * 0.44f, strokePaint)
            canvas.drawLine(cx - r * 0.26f, cy + r * 0.58f, cx + r * 0.26f, cy + r * 0.58f, strokePaint)

            // Mata menyala
            dotPaint.color = p.accentBright
            eyePath.reset()
            eyePath.moveTo(cx - r * 0.48f, cy - r * 0.10f)
            eyePath.lineTo(cx - r * 0.12f, cy - r * 0.02f)
            eyePath.lineTo(cx - r * 0.16f, cy + r * 0.08f)
            eyePath.lineTo(cx - r * 0.46f, cy + r * 0.02f)
            eyePath.close()
            canvas.drawPath(eyePath, dotPaint)

            eyePath.reset()
            eyePath.moveTo(cx + r * 0.48f, cy - r * 0.10f)
            eyePath.lineTo(cx + r * 0.12f, cy - r * 0.02f)
            eyePath.lineTo(cx + r * 0.16f, cy + r * 0.08f)
            eyePath.lineTo(cx + r * 0.46f, cy + r * 0.02f)
            eyePath.close()
            canvas.drawPath(eyePath, dotPaint)
        }

        // Cincin dial khas F.R.I.D.A.Y. (oranye neon + blok segmen + tick radial + busur teal)
        private fun drawFridayDial(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            p: AssistantPersona.ThemePalette
        ) {
            val brR = Color.red(p.accentBright)
            val brG = Color.green(p.accentBright)
            val brB = Color.blue(p.accentBright)

            strokePaint.strokeCap = Paint.Cap.BUTT

            // Cincin luar oranye tipis
            strokePaint.color = Color.argb(215, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 1.4f)
            canvas.drawCircle(cx, cy, r * 0.96f, strokePaint)

            // Segmen balok tebal oranye miring khas dial F.R.I.D.A.Y.
            val rSeg = r * 0.80f
            strokePaint.color = Color.argb(195, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 3.6f)
            tempRect.set(cx - rSeg, cy - rSeg, cx + rSeg, cy + rSeg)
            canvas.drawArc(tempRect, 145f + spinAngle * 0.25f, 70f, false, strokePaint)
            canvas.drawArc(tempRect, -30f + spinAngle * 0.25f, 128f, false, strokePaint)

            // Garis tick radial di sekeliling dial
            strokePaint.color = Color.argb(210, brR, brG, brB)
            strokePaint.strokeWidth = dpF(context, 1.15f)
            val tickIn = r * 0.56f
            val tickOut = r * 0.69f
            for (i in 0 until 16) {
                val rad = Math.toRadians(i * 22.5 - spinAngle * 0.20)
                canvas.drawLine(
                    cx + (cos(rad) * tickIn).toFloat(),
                    cy + (sin(rad) * tickIn).toFloat(),
                    cx + (cos(rad) * tickOut).toFloat(),
                    cy + (sin(rad) * tickOut).toFloat(),
                    strokePaint
                )
            }

            // Busur aksen teal kalem di cincin dalam
            val rTeal = r * 0.49f
            strokePaint.color = Color.argb(225, p.secondaryR, p.secondaryG, p.secondaryB)
            strokePaint.strokeWidth = dpF(context, 2.1f)
            tempRect.set(cx - rTeal, cy - rTeal, cx + rTeal, cy + rTeal)
            canvas.drawArc(tempRect, -125f, 92f, false, strokePaint)
            canvas.drawArc(tempRect, 152f, 28f, false, strokePaint)

            // Cincin inti oranye dalam
            strokePaint.color = Color.argb(240, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 1.4f)
            canvas.drawCircle(cx, cy, r * 0.36f, strokePaint)

            // Titik inti bercahaya ikut level suara
            val coreR = r * (0.14f + displayAudioLevel * 0.08f)
            dotPaint.color = Color.argb(250, brR, brG, brB)
            canvas.drawCircle(cx, cy, coreR, dotPaint)

            strokePaint.strokeCap = Paint.Cap.ROUND
        }

        private fun drawRightReactorRing(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            r: Float,
            p: AssistantPersona.ThemePalette,
            isFriday: Boolean
        ) {
            val brR = Color.red(p.accentBright)
            val brG = Color.green(p.accentBright)
            val brB = Color.blue(p.accentBright)

            strokePaint.strokeCap = Paint.Cap.BUTT

            // Cincin luar putus-putus berputar
            val r1 = r * 0.96f
            strokePaint.color = Color.argb(170, p.accentR, p.accentG, p.accentB)
            strokePaint.strokeWidth = dpF(context, 2f)
            tempRect.set(cx - r1, cy - r1, cx + r1, cy + r1)
            canvas.drawArc(tempRect, -spinAngle, 110f, false, strokePaint)
            canvas.drawArc(tempRect, -spinAngle + 150f, 80f, false, strokePaint)
            canvas.drawArc(tempRect, -spinAngle + 260f, 70f, false, strokePaint)

            // Cincin tengah (teal halus di Mode F.R.I.D.A.Y.)
            val r2 = r * 0.70f
            strokePaint.color = if (isFriday) {
                Color.argb(200, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(200, brR, brG, brB)
            }
            strokePaint.strokeWidth = dpF(context, 1.8f)
            tempRect.set(cx - r2, cy - r2, cx + r2, cy + r2)
            canvas.drawArc(tempRect, spinAngle * 1.4f, 220f, false, strokePaint)

            // Cincin tipis dalam
            strokePaint.color = Color.argb(190, brR, brG, brB)
            strokePaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawCircle(cx, cy, r * 0.46f, strokePaint)

            // Inti energi berdenyut sesuai audio
            val pulseR = r * (0.20f + displayAudioLevel * 0.14f)
            dotPaint.color = Color.argb(95, p.accentR, p.accentG, p.accentB)
            canvas.drawCircle(cx, cy, pulseR * 1.55f, dotPaint)

            dotPaint.color = p.textWhite
            canvas.drawCircle(cx, cy, pulseR, dotPaint)

            strokePaint.strokeCap = Paint.Cap.ROUND
        }
    }
}
