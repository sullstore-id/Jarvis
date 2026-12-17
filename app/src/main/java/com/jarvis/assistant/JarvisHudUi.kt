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
        val titleView: TextView,
        val subtitleView: TextView,
        val toggleView: NeonToggleView?,
        val actionBadge: TextView?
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
            setTextColor(COLOR_TEXT_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isFeatured) 15.5f else 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(dpF(context, 6f), 0f, 0f, Color.argb(95, 0, 210, 255))
        }
        val subtitleView = TextView(context).apply {
            text = subtitle
            setTextColor(if (isFeatured) Color.rgb(156, 222, 244) else COLOR_TEXT_DIM)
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
                setTextColor(COLOR_CYAN_BRIGHT)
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

        return HudCardRefs(card, titleView, subtitleView, toggleView, actionBadge)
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

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return

            bgPaint.shader = LinearGradient(
                0f, 0f, w * 0.4f, h.toFloat(),
                intArrayOf(
                    Color.rgb(2, 10, 20),
                    Color.rgb(4, 21, 38),
                    Color.rgb(2, 11, 22),
                    Color.rgb(1, 5, 11)
                ),
                floatArrayOf(0f, 0.25f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            glowTopPaint.shader = RadialGradient(
                w * 0.50f, h * 0.14f, w * 0.72f,
                Color.argb(90, 0, 178, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            glowBottomPaint.shader = RadialGradient(
                w * 0.90f, h * 0.96f, w * 0.62f,
                Color.argb(80, 0, 150, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            canvas.drawRect(0f, 0f, w, h, bgPaint)
            canvas.drawRect(0f, 0f, w, h, glowTopPaint)
            canvas.drawRect(0f, 0f, w, h, glowBottomPaint)

            // Garis diagonal cahaya seperti referensi HUD
            streakPaint.color = Color.argb(26, 0, 220, 255)
            streakPaint.strokeWidth = dpF(context, 1.5f)
            canvas.drawLine(w * 0.76f, 0f, w * 0.34f, h * 0.28f, streakPaint)
            canvas.drawLine(w * 0.08f, h * 0.05f, w * 0.32f, h * 0.18f, streakPaint)
            canvas.drawLine(w * 0.04f, h * 0.85f, w * 0.28f, h, streakPaint)

            streakPaint.color = Color.argb(46, 80, 232, 255)
            streakPaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawLine(w * 1.02f, h * 0.79f, w * 0.78f, h * 1.01f, streakPaint)

            streakPaint.color = Color.argb(18, 0, 210, 255)
            streakPaint.strokeWidth = dpF(context, 1f)
            canvas.drawLine(w * 1.0f, h * 0.22f, w * 0.78f, h * 0.36f, streakPaint)
            canvas.drawLine(0f, h * 0.43f, w * 0.14f, h * 0.36f, streakPaint)

            super.onDraw(canvas)
        }
    }

    // ==================== LENCANA KANAN ATAS ====================

    class TopBadgeView(context: Context, private val label: String) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(195, 5, 22, 36)
            style = Paint.Style.FILL
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(75, 0, 220, 255)
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 3f)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 70, 232, 255)
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.1f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(212, 248, 255)
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        private val path = Path()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = dp(context, 118)
            val h = dp(context, 30)
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val pad = dpF(context, 2f)
            val cut = dpF(context, 12f)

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
            color = Color.argb(235, 118, 244, 255)
        }
        private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
            color = Color.argb(72, 200, 248, 255)
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val decoLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(2, 6, 12)
        }
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.2f)
            color = Color.argb(180, 0, 224, 255)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(228, 248, 255)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.14f
        }
        private val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(112, 238, 255)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.13f
        }
        private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.05f
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(125, 160, 215, 235)
            textAlign = Paint.Align.RIGHT
        }

        fun updateState(online: Boolean, guardActive: Boolean, slideList: List<HeroSlideData>) {
            isSystemOnline = online
            isGuardActive = guardActive
            if (slideList.isNotEmpty()) {
                slides = slideList
                if (slideIndex >= slides.size) slideIndex = 0
            }
            if (online) startSpin() else stopSpin()
            invalidate()
        }

        fun getSlideIndex(): Int = slideIndex

        private fun startSpin() {
            if (spinAnimator?.isRunning == true) return
            spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 2600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    spinAngle = it.animatedValue as Float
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
            if (isSystemOnline) startSpin()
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

        override fun performClick(): Boolean {
            return super.performClick()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val inset = dpF(context, 6f)
            val radius = dpF(context, 28f)
            outerRect.set(inset, inset + dpF(context, 4f), w - inset, h - inset)
            innerRect.set(
                outerRect.left + dpF(context, 5f),
                outerRect.top + dpF(context, 5f),
                outerRect.right - dpF(context, 5f),
                outerRect.bottom - dpF(context, 5f)
            )

            // Halo luar cyan
            glowPaint.color = Color.argb(38, 0, 218, 255)
            glowPaint.strokeWidth = dpF(context, 9f)
            canvas.drawRoundRect(outerRect, radius, radius, glowPaint)

            glowPaint.color = Color.argb(95, 0, 224, 255)
            glowPaint.strokeWidth = dpF(context, 4f)
            canvas.drawRoundRect(outerRect, radius, radius, glowPaint)

            // Isi kartu kaca
            clipPath.reset()
            clipPath.addRoundRect(outerRect, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)

            bgPaint.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.argb(235, 6, 20, 34),
                    Color.argb(230, 12, 34, 56),
                    Color.argb(238, 4, 15, 28)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, bgPaint)

            // Cahaya radial atas & kanan
            sheenPaint.shader = RadialGradient(
                w * 0.78f, h * 0.42f, w * 0.45f,
                Color.argb(105, 0, 198, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, sheenPaint)

            sheenPaint.shader = RadialGradient(
                w * 0.50f, outerRect.top, w * 0.48f,
                Color.argb(72, 130, 240, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(outerRect, sheenPaint)

            // Ornamen cincin radar HUD kiri bawah
            val radarCx = outerRect.left + w * 0.16f
            val radarCy = outerRect.bottom - dpF(context, 14f)
            decoLinePaint.color = Color.argb(45, 0, 224, 255)
            decoLinePaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 48f), decoLinePaint)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 36f), decoLinePaint)
            canvas.drawCircle(radarCx, radarCy, dpF(context, 22f), decoLinePaint)
            decoLinePaint.color = Color.argb(85, 0, 232, 255)
            decoLinePaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawArc(
                radarCx - dpF(context, 42f), radarCy - dpF(context, 42f),
                radarCx + dpF(context, 42f), radarCy + dpF(context, 42f),
                200f, 55f, false, decoLinePaint
            )

            // Ornamen siluet visor HUD kanan (ringan tanpa bitmap)
            drawWireframeAccent(canvas, w * 0.77f, h * 0.56f, min(w * 0.19f, h * 0.40f))

            canvas.restore()

            // Bingkai ganda
            canvas.drawRoundRect(outerRect, radius, radius, borderPaint)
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
            glowPaint.color = Color.argb(72, 0, 224, 255)
            glowPaint.strokeWidth = dpF(context, 4f)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, glowPaint)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillFillPaint)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

            // Ikon gembok / perisai kiri di Mini Dynamic Bar
            val lockCx = pillRect.left + dpF(context, 18f)
            val lockCy = pillRect.centerY()
            iconPaint.style = Paint.Style.FILL
            iconPaint.color = if (isGuardActive) COLOR_CYAN_BRIGHT else Color.WHITE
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

            // Cincin arc berputar kanan di Mini Dynamic Bar
            val miniCx = pillRect.right - dpF(context, 19f)
            val miniCy = pillRect.centerY()
            val miniR = dpF(context, 9.5f)
            ringRect.set(miniCx - miniR, miniCy - miniR, miniCx + miniR, miniCy + miniR)
            decoLinePaint.color = Color.argb(65, 0, 210, 255)
            decoLinePaint.strokeWidth = dpF(context, 2.2f)
            canvas.drawCircle(miniCx, miniCy, miniR, decoLinePaint)
            decoLinePaint.color = if (isSystemOnline) COLOR_CYAN_BRIGHT else Color.rgb(92, 130, 152)
            decoLinePaint.strokeWidth = dpF(context, 2.6f)
            canvas.drawArc(ringRect, spinAngle - 90f, 235f, false, decoLinePaint)
            dotPaint.color = if (isSystemOnline) COLOR_CYAN_BRIGHT else Color.rgb(100, 130, 148)
            canvas.drawCircle(miniCx, miniCy, dpF(context, 2.4f), dotPaint)

            // Konten teks slide aktif
            val cur = slides.getOrElse(slideIndex) { slides[0] }
            val textX = outerRect.left + dpF(context, 24f)

            val mainSize = (w * 0.088f).coerceIn(dpF(context, 22f), dpF(context, 33f))
            titlePaint.textSize = if (slideIndex == 0) mainSize else mainSize * 0.78f
            titlePaint.setShadowLayer(dpF(context, 10f), 0f, 0f, Color.argb(120, 0, 215, 255))
            val titleY = outerRect.top + h * 0.45f
            canvas.drawText(cur.title, textX, titleY, titlePaint)

            // Watermark tepat di bawah J.A.R.V.I.S.
            watermarkPaint.textSize = if (slideIndex == 0) {
                (w * 0.036f).coerceIn(dpF(context, 11f), dpF(context, 14f))
            } else {
                dpF(context, 11.5f)
            }
            val subY = titleY + dpF(context, 22f)
            canvas.drawText(cur.subtitle, textX, subY, watermarkPaint)

            // Garis pemisah tipis + indikator status live
            val lineY = subY + dpF(context, 12f)
            decoLinePaint.color = Color.argb(90, 0, 224, 255)
            decoLinePaint.strokeWidth = dpF(context, 1f)
            canvas.drawLine(textX, lineY, textX + w * 0.44f, lineY, decoLinePaint)

            val badgeY = lineY + dpF(context, 20f)
            val statusColor = when {
                isGuardActive && isSystemOnline -> COLOR_CYAN_BRIGHT
                isSystemOnline -> Color.rgb(66, 255, 198)
                else -> Color.rgb(160, 185, 205)
            }
            dotPaint.color = statusColor
            canvas.drawCircle(textX + dpF(context, 4f), badgeY - dpF(context, 4f), dpF(context, 3.6f), dotPaint)

            statusPaint.color = statusColor
            statusPaint.textSize = dpF(context, 10.5f)
            canvas.drawText(cur.statusLine, textX + dpF(context, 13f), badgeY, statusPaint)

            // Petunjuk kecil kanan bawah
            hintPaint.textSize = dpF(context, 9.5f)
            canvas.drawText("Tap bar atas: tes • Tap kartu: info", outerRect.right - dpF(context, 18f), outerRect.bottom - dpF(context, 13f), hintPaint)
        }

        private fun drawWireframeAccent(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            decoLinePaint.color = Color.argb(58, 0, 226, 255)
            decoLinePaint.strokeWidth = dpF(context, 1.3f)

            // Segienam HUD bergaya helm/core futuristik
            visorPath.reset()
            for (i in 0 until 6) {
                val angle = Math.toRadians((i * 60 - 90).toDouble())
                val px = cx + (cos(angle) * r).toFloat()
                val py = cy + (sin(angle) * r * 1.15f).toFloat()
                if (i == 0) visorPath.moveTo(px, py) else visorPath.lineTo(px, py)
            }
            visorPath.close()
            canvas.drawPath(visorPath, decoLinePaint)

            decoLinePaint.color = Color.argb(38, 0, 210, 255)
            decoLinePaint.strokeWidth = dpF(context, 1f)
            canvas.drawCircle(cx, cy, r * 0.72f, decoLinePaint)

            // Sorot mata HUD kiri-kanan samar
            decoLinePaint.color = Color.argb(125, 110, 244, 255)
            decoLinePaint.strokeWidth = dpF(context, 3f)
            canvas.drawLine(cx - r * 0.44f, cy - r * 0.08f, cx - r * 0.12f, cy, decoLinePaint)
            canvas.drawLine(cx + r * 0.44f, cy - r * 0.08f, cx + r * 0.12f, cy, decoLinePaint)

            // Cincin arc putus-putus luar
            decoLinePaint.color = Color.argb(72, 0, 224, 255)
            decoLinePaint.strokeWidth = dpF(context, 1.6f)
            val arcR = r * 1.24f
            canvas.drawArc(cx - arcR, cy - arcR, cx + arcR, cy + arcR, -50f, 100f, false, decoLinePaint)
            canvas.drawArc(cx - arcR, cy - arcR, cx + arcR, cy + arcR, 140f, 75f, false, decoLinePaint)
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

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                resolveSize(dp(context, count * 18), widthMeasureSpec),
                resolveSize(dp(context, 14), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val spacing = dpF(context, 16f)
            val startX = width / 2f - ((count - 1) * spacing) / 2f
            val cy = height / 2f
            for (i in 0 until count) {
                val isSel = (i == selected)
                paint.color = if (isSel) COLOR_CYAN_BRIGHT else Color.argb(95, 130, 175, 200)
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

            // Outer cyan glow (multi-pass tanpa blur lambat)
            glowPaint.color = Color.argb(if (isFeatured) 42 else 28, 0, 218, 255)
            glowPaint.strokeWidth = dpF(context, if (isFeatured) 6.5f else 4.5f)
            canvas.drawPath(path, glowPaint)

            // Isi kaca gelap
            fillPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    Color.argb(232, 6, 21, 36),
                    Color.argb(226, 9, 28, 48),
                    Color.argb(236, 4, 15, 27)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)

            // Bingkai utama
            borderPaint.color = if (isFeatured) Color.argb(230, 88, 236, 255) else Color.argb(175, 42, 198, 238)
            borderPaint.strokeWidth = dpF(context, if (isFeatured) 1.5f else 1.15f)
            canvas.drawPath(path, borderPaint)

            // Aksen garis terang di sisi atas & bawah
            accentPaint.color = Color.argb(if (isFeatured) 220 else 145, 130, 244, 255)
            accentPaint.strokeWidth = dpF(context, 2f)
            canvas.drawLine(left + cut + dpF(context, 6f), top, left + w * 0.34f, top, accentPaint)
            canvas.drawLine(right - w * 0.24f, bottom, right - cut - dpF(context, 8f), bottom, accentPaint)

            // Garis miring kecil khas HUD (/////) di kanan bawah
            accentPaint.color = Color.argb(if (isFeatured) 120 else 80, 0, 224, 255)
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
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 0, 148, 210)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1f)
            color = Color.argb(215, 92, 238, 255)
        }

        override fun draw(canvas: Canvas) {
            val pad = dpF(context, 1f)
            rect.set(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.bottom - pad)
            val r = rect.height() / 2f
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
            color = Color.rgb(185, 245, 255)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(160, 242, 255)
            style = Paint.Style.FILL
        }
        private val triPath = Path()

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - dpF(context, 2f)
            if (r <= 0f) return

            bgPaint.shader = RadialGradient(
                cx, cy, r,
                Color.argb(if (isFeatured) 150 else 105, 0, 185, 255),
                Color.argb(210, 6, 28, 48),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, bgPaint)

            ringPaint.color = Color.argb(if (isFeatured) 220 else 145, 76, 232, 255)
            ringPaint.strokeWidth = dpF(context, if (isFeatured) 1.8f else 1.3f)
            canvas.drawCircle(cx, cy, r, ringPaint)

            ringPaint.color = Color.argb(95, 190, 248, 255)
            ringPaint.strokeWidth = dpF(context, 0.9f)
            canvas.drawCircle(cx, cy, r * 0.80f, ringPaint)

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

    // ==================== SAKLAR NEON CYAN ====================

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
            val w = width.toFloat()
            val h = height.toFloat()
            val inset = dpF(context, 2.5f)
            trackRect.set(inset, inset, w - inset, h - inset)
            val rad = trackRect.height() / 2f

            // Glow luar saat aktif
            if (progress > 0.05f) {
                haloPaint.color = Color.argb((75 * progress).roundToInt(), 0, 226, 255)
                haloPaint.style = Paint.Style.STROKE
                haloPaint.strokeWidth = dpF(context, 4.5f)
                canvas.drawRoundRect(trackRect, rad, rad, haloPaint)
            }

            // Warna track
            if (progress > 0.02f) {
                trackPaint.shader = LinearGradient(
                    trackRect.left, trackRect.centerY(),
                    trackRect.right, trackRect.centerY(),
                    Color.rgb(0, (105 + 45 * progress).roundToInt(), (165 + 75 * progress).roundToInt()),
                    Color.rgb((10 * progress).roundToInt(), (160 + 68 * progress).roundToInt(), 255),
                    Shader.TileMode.CLAMP
                )
            } else {
                trackPaint.shader = null
                trackPaint.color = Color.argb(230, 18, 34, 48)
            }
            canvas.drawRoundRect(trackRect, rad, rad, trackPaint)

            borderPaint.color = Color.argb(
                (110 + 115 * progress).roundToInt(),
                (70 + 60 * progress).roundToInt(),
                (140 + 100 * progress).roundToInt(),
                255
            )
            borderPaint.strokeWidth = dpF(context, 1.1f)
            canvas.drawRoundRect(trackRect, rad, rad, borderPaint)

            // Knob bulat bercahaya putih-cyan
            val minCx = trackRect.left + rad
            val maxCx = trackRect.right - rad
            val cx = minCx + (maxCx - minCx) * progress
            val cy = trackRect.centerY()
            val thumbR = rad - dpF(context, 2.8f)

            thumbPaint.shader = RadialGradient(
                cx, cy, thumbR * 1.45f,
                intArrayOf(
                    Color.WHITE,
                    if (progress > 0.35f) Color.rgb(180, 248, 255) else Color.rgb(165, 192, 210),
                    if (progress > 0.35f) Color.argb(120, 0, 224, 255) else Color.TRANSPARENT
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
            color = Color.argb(145, 76, 224, 255)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(205, 198, 236, 250)
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, resources.displayMetrics)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            letterSpacing = 0.14f
        }
        private val pathLeft = Path()
        private val pathRight = Path()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                MeasureSpec.getSize(widthMeasureSpec),
                resolveSize(dp(context, 38), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f) return

            val midY = h * 0.34f
            val lowY = h * 0.80f
            val textW = textPaint.measureText(text)
            val halfSpan = (textW / 2f + dpF(context, 18f)).coerceAtMost(w * 0.40f)
            val drop = dpF(context, 10f)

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

            // Garis dasar di bawah tulisan watermark
            linePaint.color = Color.argb(85, 76, 224, 255)
            canvas.drawLine(w / 2f - halfSpan, lowY, w / 2f + halfSpan, lowY, linePaint)
            linePaint.color = Color.argb(145, 76, 224, 255)

            canvas.drawText(text, w / 2f, h * 0.62f, textPaint)
        }
    }
}
