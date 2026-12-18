package com.jarvis.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object JarvisHudUi {

    // Ubah baris ini kalau mau ganti jadi "PROJECT BY SULL"
    const val CREATOR_WATERMARK = "PROJECT BY SULTHAN"
    const val BRAND_TITLE = "J.A.R.V.I.S."

    val COLOR_CYAN = Color.rgb(0, 224, 255)
    val COLOR_CYAN_BRIGHT = Color.rgb(112, 244, 255)
    val COLOR_TEXT_WHITE = Color.rgb(242, 250, 255)
    val COLOR_TEXT_DIM = Color.rgb(138, 182, 206)

    enum class HudIcon {
        ARC,
        PERSONA,
        SHIELD,
        VOICE,
        UNLOCK,
        PHONE,
        PERMISSIONS
    }

    data class HeroSlideData(
        val title: String,
        val subtitle: String,
        val statusLine: String
    )

    data class HudCardRefs(
        val root: LinearLayout,
        val iconView: HudIconView,
        val titleView: TextView,
        val subtitleView: TextView,
        val toggleView: NeonToggleView?,
        val actionBadge: TextView?,
        val isFeatured: Boolean
    )

    fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    fun dpF(context: Context, value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }

    fun createHudCard(
        context: Context,
        icon: HudIcon,
        title: String,
        subtitle: String,
        isFeatured: Boolean = false,
        withToggle: Boolean = false,
        badgeLabel: String? = null
    ): HudCardRefs {
        val p = AssistantPersona.activePalette

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = ChamferCardDrawable(context, isFeatured)
            minimumHeight = dp(context, if (isFeatured) 92 else 70)
            val padH = dp(context, 14)
            val padV = dp(context, if (isFeatured) 14 else 11)
            setPadding(padH, padV, padH, padV)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, if (isFeatured) 14 else 10)
            }
        }

        val iconSize = dp(context, if (isFeatured) 54 else 44)
        val iconView = HudIconView(context, icon, isFeatured).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = dp(context, 13)
            }
        }
        card.addView(iconView)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = dp(context, 10)
            }
        }

        val titleView = TextView(context).apply {
            text = title
            setTextColor(p.textWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isFeatured) 15.5f else 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(dpF(context, 6f), 0f, 0f, Color.argb(95, p.accentR, p.accentG, p.accentB))
        }
        val subtitleView = TextView(context).apply {
            text = subtitle
            setTextColor(if (isFeatured) p.textFeaturedSub else p.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isFeatured) 11.8f else 11.2f)
            setLineSpacing(dpF(context, 1.5f), 1f)
            setPadding(0, dp(context, 2), 0, 0)
        }
        textCol.addView(titleView)
        textCol.addView(subtitleView)
        card.addView(textCol)

        var toggleView: NeonToggleView? = null
        var actionBadge: TextView? = null

        if (withToggle) {
            toggleView = NeonToggleView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(context, 56), dp(context, 30))
            }
            card.addView(toggleView)
        } else {
            actionBadge = TextView(context).apply {
                text = badgeLabel ?: "ATUR ›"
                setTextColor(p.accentBright)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                val pv = dp(context, 6)
                val ph = dp(context, 10)
                setPadding(ph, pv, ph, pv)
                background = PillBadgeDrawable(context)
            }
            card.addView(actionBadge)
        }

        return HudCardRefs(card, iconView, titleView, subtitleView, toggleView, actionBadge, isFeatured)
    }

    fun applyCardTheme(context: Context, refs: HudCardRefs) {
        val p = AssistantPersona.activePalette
        refs.titleView.setTextColor(p.textWhite)
        refs.titleView.setShadowLayer(
            dpF(context, 6f),
            0f,
            0f,
            Color.argb(95, p.accentR, p.accentG, p.accentB)
        )
        refs.subtitleView.setTextColor(if (refs.isFeatured) p.textFeaturedSub else p.textDim)
        refs.iconView.invalidate()
        refs.toggleView?.invalidate()
        refs.actionBadge?.setTextColor(p.accentBright)
        refs.actionBadge?.background?.invalidateSelf()
        refs.actionBadge?.invalidate()
        refs.root.background?.invalidateSelf()
        refs.root.invalidate()
    }

    // ==================== BACKGROUND HUD ====================

    class HudBackgroundView(context: Context) : FrameLayout(context) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowTopPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowBottomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        init {
            setWillNotDraw(false)
        }

        private fun rebuildShaders(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            val p = AssistantPersona.activePalette

            bgPaint.shader = LinearGradient(
                0f, 0f, w * 0.4f, h.toFloat(),
                p.bgStops,
                floatArrayOf(0f, 0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            glowTopPaint.shader = RadialGradient(
                w * 0.50f, h * 0.14f, w * 0.72f,
                p.glowTop,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            glowBottomPaint.shader = RadialGradient(
                w * 0.90f, h * 0.96f, w * 0.62f,
                p.glowBottom,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }

        fun refreshTheme() {
            rebuildShaders(width, height)
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuildShaders(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val p = AssistantPersona.activePalette
            canvas.drawRect(0f, 0f, w, h, bgPaint)
            canvas.drawRect(0f, 0f, w, h, glowTopPaint)
            canvas.drawRect(0f, 0f, w, h, glowBottomPaint)

            streakPaint.color = p.streakSoft
            streakPaint.strokeWidth = dpF(context, 1.5f)
            canvas.drawLine(w * 0.76f, 0f, w * 0.34f, h * 0.28f, streakPaint)
            canvas.drawLine(w * 0.08f, h * 0.05f, w * 0.32f, h * 0.18f, streakPaint)
            canvas.drawLine(w * 0.04f, h * 0.85f, w * 0.28f, h, streakPaint)

            streakPaint.color = p.streakBright
            streakPaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawLine(w * 1.02f, h * 0.79f, w * 0.78f, h * 1.01f, streakPaint)

            if (AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY) {
                streakPaint.color = Color.argb(38, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                streakPaint.color = Color.argb(18, p.accentR, p.accentG, p.accentB)
            }
            streakPaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawLine(w * 1.0f, h * 0.22f, w * 0.78f, h * 0.36f, streakPaint)
            canvas.drawLine(0f, h * 0.43f, w * 0.14f, h * 0.36f, streakPaint)

            super.onDraw(canvas)
        }
    }

    // ==================== LENCANA KANAN ATAS ====================

    class TopBadgeView(context: Context, private var label: String) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 3f)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.1f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.10f
        }
        private val path = Path()

        fun setLabel(newLabel: String) {
            label = newLabel
            invalidate()
        }

        fun refreshTheme() {
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = dp(context, 122)
            val h = dp(context, 30)
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val w = width.toFloat()
            val h = height.toFloat()
            val pad = dpF(context, 2f)
            val cut = dpF(context, 12f)

            fillPaint.color = p.badgeFill
            glowPaint.color = Color.argb(75, p.accentR, p.accentG, p.accentB)
            borderPaint.color = Color.argb(215, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright))
            textPaint.color = p.badgeText

            path.reset()
            path.moveTo(pad + cut, pad)
            path.lineTo(w - pad, pad)
            path.lineTo(w - pad, h - pad)
            path.lineTo(pad, h - pad)
            path.lineTo(pad, pad + cut)
            path.close()

            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, glowPaint)
            canvas.drawPath(path, borderPaint)

            val fm = textPaint.fontMetrics
            val textY = h / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, w / 2f + dpF(context, 3f), textY, textPaint)
        }
    }

    // ==================== HERO BANNER + MINI DYNAMIC BAR ====================

    class HeroBannerView(context: Context) : View(context) {

        private var isSystemOnline = false
        private var isGuardActive = false
        private var slideIndex = 0
        private var slides: List<HeroSlideData> = listOf(
            HeroSlideData(BRAND_TITLE, CREATOR_WATERMARK, "SYSTEM OFFLINE")
        )

        private var spinAngle = 0f
        private var fridayOuterAngle = 0f
        private var fridayTickAngle = 0f
        private var fridayTealAngle = 0f
        private var fridayPulsePhase = 0f
        private var lastFrameMs = 0L
        private var spinAnimator: ValueAnimator? = null

        var onSlideChanged: ((Int) -> Unit)? = null
        var onMiniBarClicked: (() -> Unit)? = null

        private val outerRect = RectF()
        private val innerRect = RectF()
        private val pillRect = RectF()
        private val ringRect = RectF()
        private val clipPath = Path()
        private val visorPath = Path()

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.8f)
        }
        private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val decoLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(4, 4, 6)
        }
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.2f)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.13f
        }
        private val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.13f
        }
        private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.05f
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.RIGHT
        }

        private fun shouldAnimate(): Boolean {
            return isSystemOnline || AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY
        }

        fun updateState(online: Boolean, guardActive: Boolean, slideList: List<HeroSlideData>) {
            isSystemOnline = online
            isGuardActive = guardActive
            if (slideList.isNotEmpty()) {
                slides = slideList
                if (slideIndex >= slides.size) slideIndex = 0
            }
            if (shouldAnimate() && windowVisibility == View.VISIBLE) {
                startSpin()
            } else {
                stopSpin()
            }
            invalidate()
        }

        fun getSlideIndex(): Int = slideIndex

        private fun startSpin() {
            if (spinAnimator?.isRunning == true) return
            lastFrameMs = SystemClock.uptimeMillis()
            spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 2600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val now = SystemClock.uptimeMillis()
                    val dt = (now - lastFrameMs).coerceIn(0L, 100L)
                    lastFrameMs = now

                    spinAngle = it.animatedValue as Float
                    // Putaran kontinu tanpa loncat saat repeat
                    val speedBoost = if (isSystemOnline) 1.35f else 0.85f
                    fridayOuterAngle = (fridayOuterAngle + dt * 0.024f * speedBoost) % 360f
                    fridayTickAngle = (fridayTickAngle - dt * 0.016f * speedBoost + 360f) % 360f
                    fridayTealAngle = (fridayTealAngle + dt * 0.038f * speedBoost) % 360f
                    fridayPulsePhase = (fridayPulsePhase + dt * 0.0042f) % (Math.PI.toFloat() * 2f)
                    invalidate()
                }
                start()
            }
        }

        private fun stopSpin() {
            spinAnimator?.cancel()
            spinAnimator = null
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (shouldAnimate()) startSpin()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == View.VISIBLE) {
                if (shouldAnimate()) startSpin()
            } else {
                stopSpin()
            }
        }

        override fun onDetachedFromWindow() {
            stopSpin()
            super.onDetachedFromWindow()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val desiredH = dp(context, 212)
            setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> return true
                MotionEvent.ACTION_UP -> {
                    val pad = dpF(context, 8f)
                    if (event.x in (pillRect.left - pad)..(pillRect.right + pad) &&
                        event.y in (pillRect.top - pad)..(pillRect.bottom + pad)
                    ) {
                        onMiniBarClicked?.invoke()
                    } else if (slides.size > 1) {
                        slideIndex = (slideIndex + 1) % slides.size
                        onSlideChanged?.invoke(slideIndex)
                        invalidate()
                    }
                    performClick()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean = super.performClick()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val p = AssistantPersona.activePalette
            val isFriday = AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY

            val inset = dpF(context, 6f)
            val radius = dpF(context, 28f)
            outerRect.set(inset, inset + dpF(context, 4f), w - inset, h - inset)
            innerRect.set(
                outerRect.left + dpF(context, 5f),
                outerRect.top + dpF(context, 5f),
                outerRect.right - dpF(context, 5f),
                outerRect.bottom - dpF(context, 5f)
            )

            // Halo luar
            glowPaint.color = Color.argb(40, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 9f)
            canvas.drawRoundRect(outerRect, radius, radius, glowPaint)

            glowPaint.color = Color.argb(98, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 4f)
            canvas.drawRoundRect(outerRect, radius, radius, glowPaint)

            // Isi kartu kaca
            clipPath.reset()
            clipPath.addRoundRect(outerRect, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)

            bgPaint.shader = LinearGradient(
                0f, 0f, w, h,
                p.heroFillStops,
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, bgPaint)

            sheenPaint.shader = RadialGradient(
                w * 0.78f, h * 0.48f, w * 0.45f,
                Color.argb(100, p.accentR, p.accentG, p.accentB),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, sheenPaint)

            sheenPaint.shader = RadialGradient(
                w * 0.50f, outerRect.top, w * 0.46f,
                Color.argb(66, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, sheenPaint)

            // Ornamen kiri bawah
            val radarCx = outerRect.left + w * 0.16f
            val radarCy = outerRect.bottom - dpF(context, 14f)
            decoLinePaint.color = Color.argb(42, p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 48f), decoLinePaint)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 36f), decoLinePaint)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 22f), decoLinePaint)
            decoLinePaint.color = if (isFriday) {
                Color.argb(120, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(85, p.accentR, p.accentG, p.accentB)
            }
            decoLinePaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawArc(
                radarCx - dpF(context, 42f), radarCy - dpF(context, 42f),
                radarCx + dpF(context, 42f), radarCy + dpF(context, 42f),
                200f, 55f, false, decoLinePaint
            )

            // Ornamen kanan sesuai persona aktif
            if (isFriday) {
                // Sedikit lebih kecil & naik agar tidak bertabrakan dengan teks hint bawah
                drawFridayRingAccent(canvas, w * 0.78f, h * 0.49f, min(w * 0.17f, h * 0.295f))
            } else {
                drawJarvisWireframeAccent(canvas, w * 0.77f, h * 0.56f, min(w * 0.19f, h * 0.40f))
            }

            canvas.restore()

            // Bingkai ganda
            borderPaint.color = Color.argb(235, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright))
            canvas.drawRoundRect(outerRect, radius, radius, borderPaint)

            innerBorderPaint.color = if (isFriday) {
                Color.argb(85, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(72, 200, 248, 255)
            }
            canvas.drawRoundRect(innerRect, radius - dpF(context, 4f), radius - dpF(context, 4f), innerBorderPaint)

            // Mini Dynamic Bar di tengah atas
            val pillW = min(w * 0.52f, dpF(context, 198f))
            val pillH = dpF(context, 32f)
            pillRect.set(
                w / 2f - pillW / 2f,
                outerRect.top - dpF(context, 2f),
                w / 2f + pillW / 2f,
                outerRect.top - dpF(context, 2f) + pillH
            )
            glowPaint.color = Color.argb(72, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, 4f)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, glowPaint)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillFillPaint)
            pillBorderPaint.color = Color.argb(190, p.accentR, p.accentG, p.accentB)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

            // Ikon gembok kiri
            val lockCx = pillRect.left + dpF(context, 18f)
            val lockCy = pillRect.centerY()
            iconPaint.style = Paint.Style.FILL
            iconPaint.color = if (isGuardActive) p.accentBright else Color.WHITE
            val lockR = dpF(context, 5f)
            canvas.drawRoundRect(
                lockCx - lockR, lockCy - dpF(context, 1f),
                lockCx + lockR, lockCy + dpF(context, 6f),
                dpF(context, 2f), dpF(context, 2f), iconPaint
            )
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = dpF(context, 1.6f)
            canvas.drawArc(
                lockCx - dpF(context, 3.2f), lockCy - dpF(context, 6.2f),
                lockCx + dpF(context, 3.2f), lockCy + dpF(context, 1f),
                180f, 180f, false, iconPaint
            )

            // Cincin arc berputar kanan di Mini Dynamic Bar (hanya menyala/berputar saat online)
            val miniCx = pillRect.right - dpF(context, 19f)
            val miniCy = pillRect.centerY()
            val miniR = dpF(context, 9.5f)
            ringRect.set(miniCx - miniR, miniCy - miniR, miniCx + miniR, miniCy + miniR)
            decoLinePaint.color = if (isFriday) {
                Color.argb(145, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(65, p.accentR, p.accentG, p.accentB)
            }
            decoLinePaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawCircle(miniCx, miniCy, miniR, decoLinePaint)
            decoLinePaint.color = if (isSystemOnline) p.accentBright else Color.rgb(122, 128, 134)
            decoLinePaint.strokeWidth = dpF(context, 2.6f)
            val miniArcStart = if (isSystemOnline) spinAngle - 90f else -90f
            canvas.drawArc(ringRect, miniArcStart, 235f, false, decoLinePaint)
            dotPaint.color = if (isSystemOnline) p.accentBright else Color.rgb(122, 128, 134)
            canvas.drawCircle(miniCx, miniCy, dpF(context, 2.4f), dotPaint)

            // Konten teks slide aktif
            val cur = slides.getOrElse(slideIndex) { slides[0] }
            val textX = outerRect.left + dpF(context, 22f)

            val mainSize = (w * 0.084f).coerceIn(dpF(context, 21f), dpF(context, 31f))
            titlePaint.color = p.textWhite
            titlePaint.textSize = if (slideIndex == 0) mainSize else mainSize * 0.78f
            titlePaint.setShadowLayer(dpF(context, 10f), 0f, 0f, Color.argb(145, p.accentR, p.accentG, p.accentB))
            val titleY = outerRect.top + h * 0.45f
            canvas.drawText(cur.title, textX, titleY, titlePaint)

            watermarkPaint.color = p.accentBright
            watermarkPaint.textSize = if (slideIndex == 0) {
                (w * 0.035f).coerceIn(dpF(context, 11f), dpF(context, 13.5f))
            } else {
                dpF(context, 11f)
            }
            val subY = titleY + dpF(context, 22f)
            canvas.drawText(cur.subtitle, textX, subY, watermarkPaint)

            val lineY = subY + dpF(context, 12f)
            decoLinePaint.color = if (isFriday) {
                Color.argb(135, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(90, p.accentR, p.accentG, p.accentB)
            }
            decoLinePaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawLine(textX, lineY, textX + w * 0.44f, lineY, decoLinePaint)

            val badgeY = lineY + dpF(context, 20f)
            val statusColor = when {
                isGuardActive && isSystemOnline -> p.accentBright
                isSystemOnline -> p.onlineColor
                else -> p.textDim
            }
            dotPaint.color = statusColor
            canvas.drawCircle(textX + dpF(context, 4f), badgeY - dpF(context, 4f), dpF(context, 3.6f), dotPaint)

            statusPaint.color = statusColor
            statusPaint.textSize = dpF(context, 10.5f)
            canvas.drawText(cur.statusLine, textX + dpF(context, 13f), badgeY, statusPaint)

            hintPaint.color = p.hintText
            hintPaint.textSize = dpF(context, 9.5f)
            canvas.drawText(
                "Tap bar atas: tes • Tap kartu: info",
                outerRect.right - dpF(context, 18f),
                outerRect.bottom - dpF(context, 12f),
                hintPaint
            )
        }

        private fun drawJarvisWireframeAccent(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            val p = AssistantPersona.activePalette
            decoLinePaint.color = Color.argb(58, p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 1.3f)

            visorPath.reset()
            for (i in 0 until 6) {
                val angle = Math.toRadians((i * 60 - 90).toDouble())
                val px = cx + (cos(angle) * r).toFloat()
                val py = cy + (sin(angle) * r * 1.15f).toFloat()
                if (i == 0) visorPath.moveTo(px, py) else visorPath.lineTo(px, py)
            }
            visorPath.close()
            canvas.drawPath(visorPath, decoLinePaint)

            decoLinePaint.color = Color.argb(38, p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 1f)
            canvas.drawCircle(cx, cy, r * 0.72f, decoLinePaint)

            decoLinePaint.color = Color.argb(125, 110, 244, 255)
            decoLinePaint.strokeWidth = dpF(context, 3f)
            canvas.drawLine(cx - r * 0.44f, cy - r * 0.08f, cx - r * 0.12f, cy, decoLinePaint)
            canvas.drawLine(cx + r * 0.44f, cy - r * 0.08f, cx + r * 0.12f, cy, decoLinePaint)

            decoLinePaint.color = Color.argb(72, p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 1.6f)
            val arcR = r * 1.24f
            canvas.drawArc(cx - arcR, cy - arcR, cx + arcR, cy + arcR, -50f, 100f, false, decoLinePaint)
            canvas.drawArc(cx - arcR, cy - arcR, cx + arcR, cy + arcR, 140f, 75f, false, decoLinePaint)
        }

        // Cincin dial F.R.I.D.A.Y. berputar mulus (multi-layer + denyut inti)
        private fun drawFridayRingAccent(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            val p = AssistantPersona.activePalette
            val pulse = 0.5f + 0.5f * sin(fridayPulsePhase.toDouble()).toFloat()
            val onlineBoost = if (isSystemOnline) 1f else 0.78f

            decoLinePaint.strokeCap = Paint.Cap.BUTT

            // Cincin luar oranye terpotong (berputar pelan)
            val rOuter = r * 1.18f
            decoLinePaint.color = Color.argb((185 * onlineBoost).roundToInt(), p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 2.6f)
            canvas.drawCircle(cx, cy, rOuter, decoLinePaint)

            // Segmen blok oranye tebal berputar searah jarum jam
            val rSeg = r * 1.02f
            decoLinePaint.color = Color.argb(((135 + 45 * pulse) * onlineBoost).roundToInt(), p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 7f)
            canvas.drawArc(
                cx - rSeg, cy - rSeg, cx + rSeg, cy + rSeg,
                145f + fridayOuterAngle, 68f, false, decoLinePaint
            )
            canvas.drawArc(
                cx - rSeg, cy - rSeg, cx + rSeg, cy + rSeg,
                -28f + fridayOuterAngle, 128f, false, decoLinePaint
            )

            // 24 garis tick radial berputar berlawanan arah
            decoLinePaint.color = Color.argb(
                ((140 + 55 * pulse) * onlineBoost).roundToInt(),
                Color.red(p.accentBright),
                Color.green(p.accentBright),
                Color.blue(p.accentBright)
            )
            decoLinePaint.strokeWidth = dpF(context, 1.35f)
            val tickIn = r * 0.80f
            val tickOut = r * 0.94f
            for (i in 0 until 24) {
                val rad = Math.toRadians(i * 15.0 + fridayTickAngle)
                canvas.drawLine(
                    cx + (cos(rad) * tickIn).toFloat(),
                    cy + (sin(rad) * tickIn).toFloat(),
                    cx + (cos(rad) * tickOut).toFloat(),
                    cy + (sin(rad) * tickOut).toFloat(),
                    decoLinePaint
                )
            }

            // Busur aksen teal berputar lebih cepat
            val rTeal = r * 0.72f
            decoLinePaint.color = Color.argb(((185 + 50 * pulse) * onlineBoost).roundToInt(), p.secondaryR, p.secondaryG, p.secondaryB)
            decoLinePaint.strokeWidth = dpF(context, 3f)
            canvas.drawArc(
                cx - rTeal, cy - rTeal, cx + rTeal, cy + rTeal,
                -125f + fridayTealAngle, 92f, false, decoLinePaint
            )
            canvas.drawArc(
                cx - rTeal, cy - rTeal, cx + rTeal, cy + rTeal,
                152f + fridayTealAngle, 28f, false, decoLinePaint
            )

            // Cincin inti dalam oranye + denyut halus
            decoLinePaint.color = Color.argb(((195 + 55 * pulse) * onlineBoost).roundToInt(), p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawCircle(cx, cy, r * 0.56f, decoLinePaint)

            decoLinePaint.color = Color.argb(((70 + 70 * pulse) * onlineBoost).roundToInt(), p.accentR, p.accentG, p.accentB)
            decoLinePaint.strokeWidth = dpF(context, 1.2f)
            canvas.drawCircle(cx, cy, r * (0.31f + 0.05f * pulse), decoLinePaint)

            dotPaint.color = Color.argb(
                ((80 + 100 * pulse) * onlineBoost).roundToInt(),
                Color.red(p.accentBright),
                Color.green(p.accentBright),
                Color.blue(p.accentBright)
            )
            canvas.drawCircle(cx, cy, dpF(context, 3.2f + 1.4f * pulse), dotPaint)

            decoLinePaint.strokeCap = Paint.Cap.ROUND
        }
    }

    // ==================== INDIKATOR TITIK SLIDE ====================

    class DotsIndicatorView(context: Context, private val count: Int = 4) : View(context) {
        private var selected = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun setSelected(index: Int) {
            selected = index.coerceIn(0, count - 1)
            invalidate()
        }

        fun refreshTheme() {
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                resolveSize(dp(context, count * 18), widthMeasureSpec),
                resolveSize(dp(context, 14), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val spacing = dpF(context, 16f)
            val startX = width / 2f - ((count - 1) * spacing) / 2f
            val cy = height / 2f
            for (i in 0 until count) {
                val isSel = (i == selected)
                paint.color = if (isSel) {
                    p.accentBright
                } else {
                    Color.argb(95, Color.red(p.textDim), Color.green(p.textDim), Color.blue(p.textDim))
                }
                canvas.drawCircle(startX + i * spacing, cy, dpF(context, if (isSel) 4f else 2.8f), paint)
            }
        }
    }

    // ==================== BINGKAI KARTU SUDUT MIRING ====================

    class ChamferCardDrawable(
        private val context: Context,
        private val isFeatured: Boolean
    ) : Drawable() {

        private val path = Path()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return

            val p = AssistantPersona.activePalette
            val isFriday = AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY

            val pad = dpF(context, 2.5f)
            val cut = dpF(context, if (isFeatured) 15f else 12f)
            val left = b.left + pad
            val top = b.top + pad
            val right = b.right - pad
            val bottom = b.bottom - pad

            path.reset()
            path.moveTo(left + cut, top)
            path.lineTo(right - cut, top)
            path.lineTo(right, top + cut)
            path.lineTo(right, bottom - cut)
            path.lineTo(right - cut, bottom)
            path.lineTo(left + cut, bottom)
            path.lineTo(left, bottom - cut)
            path.lineTo(left, top + cut)
            path.close()

            glowPaint.color = Color.argb(if (isFeatured) 42 else 28, p.accentR, p.accentG, p.accentB)
            glowPaint.strokeWidth = dpF(context, if (isFeatured) 6.5f else 4.5f)
            canvas.drawPath(path, glowPaint)

            fillPaint.shader = LinearGradient(
                left, top, right, bottom,
                p.cardFillStops,
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)

            borderPaint.color = if (isFeatured) {
                Color.argb(232, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright))
            } else {
                Color.argb(180, p.accentR, p.accentG, p.accentB)
            }
            borderPaint.strokeWidth = dpF(context, if (isFeatured) 1.5f else 1.15f)
            canvas.drawPath(path, borderPaint)

            accentPaint.color = Color.argb(
                if (isFeatured) 225 else 150,
                Color.red(p.accentBright),
                Color.green(p.accentBright),
                Color.blue(p.accentBright)
            )
            accentPaint.strokeWidth = dpF(context, 2f)
            canvas.drawLine(left + cut + dpF(context, 6f), top, left + w * 0.34f, top, accentPaint)

            if (isFriday) {
                accentPaint.color = Color.argb(if (isFeatured) 190 else 135, p.secondaryR, p.secondaryG, p.secondaryB)
            }
            canvas.drawLine(right - w * 0.24f, bottom, right - cut - dpF(context, 8f), bottom, accentPaint)

            accentPaint.color = Color.argb(if (isFeatured) 130 else 86, p.accentR, p.accentG, p.accentB)
            accentPaint.strokeWidth = dpF(context, 1.4f)
            val tickStartX = right - cut - dpF(context, 42f)
            val tickY1 = bottom - dpF(context, 4f)
            val tickY2 = bottom - dpF(context, 10f)
            for (i in 0 until 5) {
                val tx = tickStartX + i * dpF(context, 6.5f)
                canvas.drawLine(tx, tickY1, tx + dpF(context, 3.8f), tickY2, accentPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            borderPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            borderPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    class PillBadgeDrawable(private val context: Context) : Drawable() {
        private val rect = RectF()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
        }

        override fun draw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val pad = dpF(context, 1f)
            rect.set(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.bottom - pad)
            val r = rect.height() / 2f
            fillPaint.color = Color.argb(
                170,
                (p.accentR * 0.72f).roundToInt(),
                (p.accentG * 0.72f).roundToInt(),
                (p.accentB * 0.72f).roundToInt()
            )
            borderPaint.color = Color.argb(220, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright))
            canvas.drawRoundRect(rect, r, r, fillPaint)
            canvas.drawRoundRect(rect, r, r, borderPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // ==================== IKON LINGKARAN NEON ====================

    class HudIconView(
        context: Context,
        private val icon: HudIcon,
        private val isFeatured: Boolean
    ) : View(context) {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val triPath = Path()

        override fun onDraw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val isFriday = AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - dpF(context, 2f)
            if (r <= 0f) return

            val innerBg = if (isFriday) Color.argb(215, 42, 16, 6) else Color.argb(210, 6, 28, 48)
            bgPaint.shader = RadialGradient(
                cx, cy, r,
                Color.argb(if (isFeatured) 150 else 108, p.accentR, p.accentG, p.accentB),
                innerBg,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, bgPaint)

            ringPaint.color = Color.argb(
                if (isFeatured) 225 else 155,
                Color.red(p.accentBright),
                Color.green(p.accentBright),
                Color.blue(p.accentBright)
            )
            ringPaint.strokeWidth = dpF(context, if (isFeatured) 1.8f else 1.3f)
            canvas.drawCircle(cx, cy, r, ringPaint)

            ringPaint.color = if (isFriday) {
                Color.argb(135, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(95, 190, 248, 255)
            }
            ringPaint.strokeWidth = dpF(context, 1.0f)
            canvas.drawCircle(cx, cy, r * 0.80f, ringPaint)

            glyphPaint.color = if (isFriday) Color.rgb(255, 224, 192) else Color.rgb(185, 245, 255)
            glyphFill.color = if (isFriday) Color.rgb(255, 192, 128) else Color.rgb(160, 242, 255)
            glyphPaint.strokeWidth = dpF(context, if (isFeatured) 2.2f else 1.8f)

            when (icon) {
                HudIcon.ARC -> {
                    val s = r * 0.48f
                    triPath.reset()
                    triPath.moveTo(cx - s, cy - s * 0.55f)
                    triPath.lineTo(cx + s, cy - s * 0.55f)
                    triPath.lineTo(cx, cy + s * 0.85f)
                    triPath.close()
                    canvas.drawPath(triPath, glyphPaint)

                    val si = s * 0.42f
                    triPath.reset()
                    triPath.moveTo(cx - si, cy - si * 0.4f)
                    triPath.lineTo(cx + si, cy - si * 0.4f)
                    triPath.lineTo(cx, cy + si * 0.72f)
                    triPath.close()
                    canvas.drawPath(triPath, glyphFill)
                }
                HudIcon.PERSONA -> {
                    val ro = r * 0.52f
                    val ri = r * 0.30f
                    glyphPaint.color = Color.rgb(255, 146, 56)
                    canvas.drawArc(cx - ro, cy - ro, cx + ro, cy + ro, -140f, 120f, false, glyphPaint)
                    canvas.drawArc(cx - ro, cy - ro, cx + ro, cy + ro, 35f, 130f, false, glyphPaint)
                    glyphPaint.color = Color.rgb(66, 178, 160)
                    canvas.drawArc(cx - ro * 0.76f, cy - ro * 0.76f, cx + ro * 0.76f, cy + ro * 0.76f, -110f, 80f, false, glyphPaint)
                    glyphFill.color = if (isFriday) Color.rgb(255, 240, 224) else p.accentBright
                    canvas.drawCircle(cx, cy, ri * 0.45f, glyphFill)
                }
                HudIcon.SHIELD -> {
                    val s = r * 0.44f
                    triPath.reset()
                    triPath.moveTo(cx, cy - s)
                    triPath.lineTo(cx + s * 0.86f, cy - s * 0.55f)
                    triPath.lineTo(cx + s * 0.72f, cy + s * 0.25f)
                    triPath.lineTo(cx, cy + s)
                    triPath.lineTo(cx - s * 0.72f, cy + s * 0.25f)
                    triPath.lineTo(cx - s * 0.86f, cy - s * 0.55f)
                    triPath.close()
                    canvas.drawPath(triPath, glyphPaint)
                    canvas.drawCircle(cx, cy, s * 0.22f, glyphFill)
                }
                HudIcon.VOICE -> {
                    val heights = floatArrayOf(0.22f, 0.48f, 0.34f, 0.54f, 0.24f)
                    val gap = r * 0.20f
                    val startX = cx - gap * 2f
                    for (i in heights.indices) {
                        val bx = startX + i * gap
                        val bh = r * heights[i]
                        canvas.drawLine(bx, cy - bh, bx, cy + bh, glyphPaint)
                    }
                }
                HudIcon.UNLOCK -> {
                    val bw = r * 0.42f
                    val bh = r * 0.34f
                    canvas.drawRoundRect(
                        cx - bw, cy - r * 0.04f, cx + bw, cy + bh + r * 0.14f,
                        dpF(context, 3f), dpF(context, 3f), glyphPaint
                    )
                    canvas.drawArc(
                        cx - bw * 0.62f, cy - r * 0.54f, cx + bw * 0.62f, cy + r * 0.10f,
                        180f, 180f, false, glyphPaint
                    )
                    canvas.drawCircle(cx, cy + r * 0.22f, dpF(context, 2f), glyphFill)
                }
                HudIcon.PHONE -> {
                    val s = r * 0.40f
                    canvas.drawArc(cx - s, cy - s, cx + s, cy + s, 125f, 115f, false, glyphPaint)
                    canvas.drawCircle(cx - s * 0.42f, cy - s * 0.58f, dpF(context, 2.5f), glyphFill)
                    canvas.drawCircle(cx - s * 0.42f, cy + s * 0.60f, dpF(context, 2.5f), glyphFill)
                    canvas.drawArc(cx - s * 0.1f, cy - s * 0.5f, cx + s * 0.9f, cy + s * 0.5f, -45f, 90f, false, glyphPaint)
                }
                HudIcon.PERMISSIONS -> {
                    val s = r * 0.42f
                    val ys = floatArrayOf(-s * 0.58f, 0f, s * 0.58f)
                    val knobXs = floatArrayOf(-s * 0.35f, s * 0.30f, -s * 0.12f)
                    for (i in ys.indices) {
                        canvas.drawLine(cx - s, cy + ys[i], cx + s, cy + ys[i], glyphPaint)
                        canvas.drawCircle(cx + knobXs[i], cy + ys[i], dpF(context, 2.6f), glyphFill)
                    }
                }
            }
        }
    }

    // ==================== SAKLAR NEON ====================

    class NeonToggleView(context: Context) : View(context) {
        private var checked = false
        private var progress = 0f
        private var animator: ValueAnimator? = null
        var onUserToggle: ((Boolean) -> Unit)? = null

        private val trackRect = RectF()
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val target = !checked
                setChecked(target, animate = true)
                onUserToggle?.invoke(target)
            }
        }

        fun isChecked(): Boolean = checked

        fun setChecked(isOn: Boolean, animate: Boolean = true) {
            if (checked == isOn && animator == null) {
                progress = if (isOn) 1f else 0f
                invalidate()
                return
            }
            checked = isOn
            animator?.cancel()
            if (!animate) {
                progress = if (isOn) 1f else 0f
                invalidate()
                return
            }
            animator = ValueAnimator.ofFloat(progress, if (isOn) 1f else 0f).apply {
                duration = 180L
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                resolveSize(dp(context, 56), widthMeasureSpec),
                resolveSize(dp(context, 30), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val w = width.toFloat()
            val h = height.toFloat()
            val inset = dpF(context, 2.5f)
            trackRect.set(inset, inset, w - inset, h - inset)
            val rad = trackRect.height() / 2f

            if (progress > 0.05f) {
                haloPaint.color = Color.argb((78 * progress).roundToInt(), p.accentR, p.accentG, p.accentB)
                haloPaint.style = Paint.Style.STROKE
                haloPaint.strokeWidth = dpF(context, 4.5f)
                canvas.drawRoundRect(trackRect, rad, rad, haloPaint)
            }

            if (progress > 0.02f) {
                val gain = 0.68f + 0.32f * progress
                val startColor = Color.rgb(
                    (Color.red(p.toggleOnStart) * gain).roundToInt().coerceIn(0, 255),
                    (Color.green(p.toggleOnStart) * gain).roundToInt().coerceIn(0, 255),
                    (Color.blue(p.toggleOnStart) * gain).roundToInt().coerceIn(0, 255)
                )
                val endColor = Color.rgb(
                    (Color.red(p.toggleOnEnd) * gain).roundToInt().coerceIn(0, 255),
                    (Color.green(p.toggleOnEnd) * gain).roundToInt().coerceIn(0, 255),
                    (Color.blue(p.toggleOnEnd) * gain).roundToInt().coerceIn(0, 255)
                )
                trackPaint.shader = LinearGradient(
                    trackRect.left, trackRect.centerY(),
                    trackRect.right, trackRect.centerY(),
                    startColor, endColor,
                    Shader.TileMode.CLAMP
                )
            } else {
                trackPaint.shader = null
                trackPaint.color = p.toggleOffTrack
            }
            canvas.drawRoundRect(trackRect, rad, rad, trackPaint)

            borderPaint.color = Color.argb(
                (110 + 115 * progress).roundToInt(),
                (Color.red(p.textDim) * (1 - progress) + Color.red(p.accentBright) * progress).roundToInt().coerceIn(0, 255),
                (Color.green(p.textDim) * (1 - progress) + Color.green(p.accentBright) * progress).roundToInt().coerceIn(0, 255),
                (Color.blue(p.textDim) * (1 - progress) + Color.blue(p.accentBright) * progress).roundToInt().coerceIn(0, 255)
            )
            borderPaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawRoundRect(trackRect, rad, rad, borderPaint)

            val minCx = trackRect.left + rad
            val maxCx = trackRect.right - rad
            val cx = minCx + (maxCx - minCx) * progress
            val cy = trackRect.centerY()
            val thumbR = rad - dpF(context, 2.8f)

            thumbPaint.shader = RadialGradient(
                cx, cy, thumbR * 1.45f,
                intArrayOf(
                    Color.WHITE,
                    if (progress > 0.35f) p.toggleThumbMid else Color.rgb(182, 186, 192),
                    if (progress > 0.35f) Color.argb(128, p.accentR, p.accentG, p.accentB) else Color.TRANSPARENT
                ),
                floatArrayOf(0.45f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, thumbR * 1.28f, thumbPaint)
        }
    }

    // ==================== FOOTER WATERMARK ====================

    class FooterWatermarkView(context: Context, private val text: String) : View(context) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.2f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            letterSpacing = 0.14f
        }
        private val pathLeft = Path()
        private val pathRight = Path()

        fun refreshTheme() {
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                resolveSize(dp(context, 38), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val p = AssistantPersona.activePalette
            val isFriday = AssistantPersona.activeMode == AssistantPersona.Mode.FRIDAY
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f) return

            val midY = h * 0.34f
            val lowY = h * 0.80f
            val textW = textPaint.measureText(text)
            val halfSpan = (textW / 2f + dpF(context, 18f)).coerceAtMost(w * 0.40f)
            val drop = dpF(context, 10f)

            linePaint.color = Color.argb(150, Color.red(p.accentBright), Color.green(p.accentBright), Color.blue(p.accentBright))
            pathLeft.reset()
            pathLeft.moveTo(0f, midY)
            pathLeft.lineTo(w / 2f - halfSpan - drop, midY)
            pathLeft.lineTo(w / 2f - halfSpan, lowY)
            canvas.drawPath(pathLeft, linePaint)

            pathRight.reset()
            pathRight.moveTo(w, midY)
            pathRight.lineTo(w / 2f + halfSpan + drop, midY)
            pathRight.lineTo(w / 2f + halfSpan, lowY)
            canvas.drawPath(pathRight, linePaint)

            linePaint.color = if (isFriday) {
                Color.argb(145, p.secondaryR, p.secondaryG, p.secondaryB)
            } else {
                Color.argb(85, p.accentR, p.accentG, p.accentB)
            }
            canvas.drawLine(w / 2f - halfSpan, lowY, w / 2f + halfSpan, lowY, linePaint)

            textPaint.color = Color.argb(215, Color.red(p.textWhite), Color.green(p.textWhite), Color.blue(p.textWhite))
            canvas.drawText(text, w / 2f, h * 0.62f, textPaint)
        }
    }
}
