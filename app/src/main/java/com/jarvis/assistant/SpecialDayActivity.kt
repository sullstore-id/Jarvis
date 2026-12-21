package com.jarvis.assistant

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class SpecialDayActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private var autoCloseRunnable: Runnable? = null
    private var fallbackTts: TextToSpeech? = null
    private var rootLayout: FrameLayout? = null
    private var cardLayout: LinearLayout? = null
    private var badgeView: TextView? = null
    private var titleView: TextView? = null
    private var dateView: TextView? = null
    private var messageView: TextView? = null
    private var isDismissing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AssistantPersona.syncActiveTheme(this)
        applyLockScreenFlags()
        buildUi()
        bindIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent != null) {
            isDismissing = false
            rootLayout?.alpha = 1f
            bindIntent(intent)
        }
    }

    private fun applyLockScreenFlags() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    private fun buildUi() {
        val isFriday = AssistantPersona.isFriday(this)
        val primaryAccent = if (isFriday) Color.parseColor("#FF9100") else Color.parseColor("#00E5FF")
        val secondaryAccent = if (isFriday) Color.parseColor("#FFD740") else Color.parseColor("#7C4DFF")
        val backdropColor = if (isFriday) Color.parseColor("#E6100703") else Color.parseColor("#E6020814")
        val cardFill = if (isFriday) Color.parseColor("#B8211208") else Color.parseColor("#B8061428")

        val root = FrameLayout(this).apply {
            setBackgroundColor(backdropColor)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { dismissWithAnimation() }
        }

        val canvasView = CelebrationCanvasView(this, isFriday).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(canvasView)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24f), dp(28f), dp(24f), dp(24f))
            background = GradientDrawable().apply {
                setColor(cardFill)
                cornerRadius = dp(28f).toFloat()
                setStroke(dp(1.5f), Color.argb(170, Color.red(primaryAccent), Color.green(primaryAccent), Color.blue(primaryAccent)))
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                leftMargin = dp(24f)
                rightMargin = dp(24f)
            }
            setOnClickListener { /* Cegah klik kartu menutup layar */ }
        }

        val badge = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(primaryAccent)
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = GradientDrawable().apply {
                setColor(Color.argb(38, Color.red(primaryAccent), Color.green(primaryAccent), Color.blue(primaryAccent)))
                cornerRadius = dp(50f).toFloat()
                setStroke(dp(1f), Color.argb(110, Color.red(primaryAccent), Color.green(primaryAccent), Color.blue(primaryAccent)))
            }
        }

        val title = TextView(this).apply {
            textSize = 25f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(18f), 0, dp(6f))
            setShadowLayer(18f, 0f, 0f, primaryAccent)
        }

        val date = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            setTextColor(secondaryAccent)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16f))
        }

        val message = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.parseColor("#EAF6FF"))
            gravity = Gravity.CENTER
            setLineSpacing(dp(4f).toFloat(), 1.15f)
            setPadding(0, 0, 0, dp(22f))
        }

        val closeBtn = TextView(this).apply {
            text = "Tutup"
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(30f), dp(10f), dp(30f), dp(10f))
            background = GradientDrawable().apply {
                setColor(Color.argb(55, Color.red(primaryAccent), Color.green(primaryAccent), Color.blue(primaryAccent)))
                cornerRadius = dp(50f).toFloat()
                setStroke(dp(1f), primaryAccent)
            }
            setOnClickListener { dismissWithAnimation() }
        }

        card.addView(badge)
        card.addView(title)
        card.addView(date)
        card.addView(message)
        card.addView(closeBtn)
        root.addView(card)

        rootLayout = root
        cardLayout = card
        badgeView = badge
        titleView = title
        dateView = date
        messageView = message

        setContentView(root)
    }

    private fun bindIntent(intent: Intent) {
        val personaName = AssistantPersona.getDisplayName(this)
        val title = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_TITLE) ?: "Hari Spesial!"
        val dateLabel = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_DATE_LABEL) ?: ""
        val speech = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_SPEECH) ?: ""
        val autoSpeakFallback = intent.getBooleanExtra(SpecialDayManager.EXTRA_FALLBACK_SPEAK, false)

        badgeView?.text = "★ $personaName SPECIAL MOMENT ★"
        titleView?.text = title
        dateView?.text = dateLabel
        dateView?.visibility = if (dateLabel.isBlank()) View.GONE else View.VISIBLE
        messageView?.text = speech

        cardLayout?.apply {
            scaleX = 0.65f
            scaleY = 0.65f
            alpha = 0f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(700L)
                .setInterpolator(OvershootInterpolator(1.25f))
                .start()
        }

        val stayMs = maxOf(14_000L, (speech.length * 110L) + 5_000L)
        scheduleAutoClose(stayMs)

        if (autoSpeakFallback && speech.isNotBlank()) {
            speakWithFallbackTts(speech)
        }
    }

    private fun speakWithFallbackTts(text: String) {
        releaseFallbackTts()
        fallbackTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS && !isFinishing && !isDestroyed) {
                val res = fallbackTts?.setLanguage(Locale("id", "ID"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    fallbackTts?.language = Locale.getDefault()
                }
                fallbackTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        handler.post { scheduleAutoClose(2600L) }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handler.post { scheduleAutoClose(2600L) }
                    }
                })
                fallbackTts?.speak(
                    text,
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "SPECIAL_FALLBACK_${SystemClock.elapsedRealtime()}"
                )
            }
        }
    }

    private fun scheduleAutoClose(delayMs: Long) {
        autoCloseRunnable?.let { handler.removeCallbacks(it) }
        autoCloseRunnable = Runnable { dismissWithAnimation() }
        handler.postDelayed(autoCloseRunnable!!, delayMs)
    }

    private fun dismissWithAnimation() {
        if (isDismissing || isFinishing) return
        isDismissing = true
        autoCloseRunnable?.let { handler.removeCallbacks(it) }
        rootLayout?.animate()
            ?.alpha(0f)
            ?.setDuration(280L)
            ?.withEndAction { finish() }
            ?.start() ?: finish()
    }

    private fun releaseFallbackTts() {
        try {
            fallbackTts?.stop()
            fallbackTts?.shutdown()
        } catch (_: Exception) {
        }
        fallbackTts = null
    }

    override fun onDestroy() {
        autoCloseRunnable?.let { handler.removeCallbacks(it) }
        releaseFallbackTts()
        super.onDestroy()
    }

    private fun dp(value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        ).toInt()
    }

    private class CelebrationCanvasView(
        context: Context,
        private val isFriday: Boolean
    ) : View(context) {

        private class Spark(
            var x: Float,
            var y: Float,
            var vx: Float,
            var vy: Float,
            var life: Float,
            var maxLife: Float,
            var radius: Float,
            var color: Int
        )

        private class Confetti(
            var x: Float,
            var y: Float,
            var speedY: Float,
            var swayAmp: Float,
            var swayFreq: Float,
            var phase: Float,
            var width: Float,
            var height: Float,
            var angle: Float,
            var spin: Float,
            var color: Int
        )

        private class Star(
            var xRatio: Float,
            var yRatio: Float,
            var radius: Float,
            var phase: Float,
            var speed: Float
        )

        private val palette = if (isFriday) {
            intArrayOf(
                Color.parseColor("#FF9100"),
                Color.parseColor("#FFD740"),
                Color.parseColor("#FF5252"),
                Color.parseColor("#FFFFFF"),
                Color.parseColor("#FFAB40")
            )
        } else {
            intArrayOf(
                Color.parseColor("#00E5FF"),
                Color.parseColor("#2979FF"),
                Color.parseColor("#FFD54F"),
                Color.parseColor("#7C4DFF"),
                Color.parseColor("#E0F7FA")
            )
        }

        private val sparks = mutableListOf<Spark>()
        private val confetti = mutableListOf<Confetti>()
        private val stars = Array(42) {
            Star(
                xRatio = Random.nextFloat(),
                yRatio = Random.nextFloat(),
                radius = 1.5f + Random.nextFloat() * 3.2f,
                phase = Random.nextFloat() * 6.28f,
                speed = 1.2f + Random.nextFloat() * 2.5f
            )
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val arcRect = RectF()

        private var animator: ValueAnimator? = null
        private var lastFrameMs = 0L
        private var elapsedSec = 0f
        private var nextBurstSec = 0.25f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return

            val primary = palette[0]
            glowPaint.shader = RadialGradient(
                w * 0.5f,
                h * 0.5f,
                maxOf(w, h) * 0.52f,
                intArrayOf(
                    Color.argb(95, Color.red(primary), Color.green(primary), Color.blue(primary)),
                    Color.argb(28, Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1])),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )

            confetti.clear()
            for (i in 0 until 65) {
                confetti.add(
                    Confetti(
                        x = Random.nextFloat() * w,
                        y = Random.nextFloat() * h,
                        speedY = 75f + Random.nextFloat() * 140f,
                        swayAmp = 18f + Random.nextFloat() * 36f,
                        swayFreq = 1.2f + Random.nextFloat() * 2.2f,
                        phase = Random.nextFloat() * 6.28f,
                        width = 8f + Random.nextFloat() * 10f,
                        height = 14f + Random.nextFloat() * 12f,
                        angle = Random.nextFloat() * 360f,
                        spin = -180f + Random.nextFloat() * 360f,
                        color = palette[Random.nextInt(palette.size)]
                    )
                )
            }
            spawnBurst(w * 0.5f, h * 0.28f, 36)
        }

        private fun spawnBurst(cx: Float, cy: Float, count: Int) {
            val baseColor = palette[Random.nextInt(palette.size)]
            for (i in 0 until count) {
                val angle = (2.0 * Math.PI * i / count) + (Random.nextDouble() - 0.5) * 0.2
                val speed = 120f + Random.nextFloat() * 310f
                val life = 0.85f + Random.nextFloat() * 0.85f
                val col = if (i % 3 == 0) palette[Random.nextInt(palette.size)] else baseColor
                sparks.add(
                    Spark(
                        x = cx,
                        y = cy,
                        vx = (cos(angle) * speed).toFloat(),
                        vy = (sin(angle) * speed).toFloat(),
                        life = life,
                        maxLife = life,
                        radius = 3.2f + Random.nextFloat() * 3.8f,
                        color = col
                    )
                )
            }
        }

        private fun step(dt: Float) {
            if (width <= 0 || height <= 0) return
            elapsedSec += dt

            if (elapsedSec >= nextBurstSec) {
                val bx = width * (0.16f + Random.nextFloat() * 0.68f)
                val by = height * (0.12f + Random.nextFloat() * 0.36f)
                spawnBurst(bx, by, 30 + Random.nextInt(14))
                nextBurstSec = elapsedSec + 0.9f + Random.nextFloat() * 0.8f
            }

            val it = sparks.iterator()
            while (it.hasNext()) {
                val s = it.next()
                s.life -= dt
                if (s.life <= 0f) {
                    it.remove()
                    continue
                }
                s.x += s.vx * dt
                s.y += s.vy * dt
                s.vx *= (1f - 1.35f * dt).coerceAtLeast(0f)
                s.vy = s.vy * (1f - 1.1f * dt).coerceAtLeast(0f) + 210f * dt
            }

            for (c in confetti) {
                c.y += c.speedY * dt
                c.angle += c.spin * dt
                if (c.y > height + 30f) {
                    c.y = -30f
                    c.x = Random.nextFloat() * width
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return

            val cx = width * 0.5f
            val cy = height * 0.5f
            val minDim = minOf(width, height).toFloat()

            // 1. Ambient hologram glow
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glowPaint)

            // 2. Bintang berkilau
            for (st in stars) {
                val alpha = ((0.35f + 0.65f * (0.5f + 0.5f * sin(elapsedSec * st.speed + st.phase))) * 220f).toInt()
                fillPaint.color = Color.argb(alpha.coerceIn(0, 255), 255, 255, 255)
                canvas.drawCircle(st.xRatio * width, st.yRatio * height, st.radius, fillPaint)
            }

            // 3. Shockwave pulse rings
            for (k in 0 until 2) {
                val p = ((elapsedSec * 0.42f + k * 0.5f) % 1f)
                val r = minDim * (0.18f + p * 0.44f)
                val a = ((1f - p) * 115f).toInt().coerceIn(0, 255)
                val col = palette[0]
                ringPaint.color = Color.argb(a, Color.red(col), Color.green(col), Color.blue(col))
                ringPaint.strokeWidth = 3f + (1f - p) * 4f
                canvas.drawCircle(cx, cy, r, ringPaint)
            }

            // 4. Holographic spinning HUD arcs
            val outerR = minDim * 0.44f
            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            ringPaint.strokeWidth = 5f
            val primary = palette[0]
            val secondary = palette[2]
            ringPaint.color = Color.argb(120, Color.red(primary), Color.green(primary), Color.blue(primary))
            val rot1 = (elapsedSec * 28f) % 360f
            for (i in 0 until 4) {
                canvas.drawArc(arcRect, rot1 + i * 90f, 44f, false, ringPaint)
            }

            val innerR = minDim * 0.38f
            arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            ringPaint.strokeWidth = 3f
            ringPaint.color = Color.argb(105, Color.red(secondary), Color.green(secondary), Color.blue(secondary))
            val rot2 = -(elapsedSec * 40f) % 360f
            for (i in 0 until 3) {
                canvas.drawArc(arcRect, rot2 + i * 120f, 58f, false, ringPaint)
            }

            // 5. Konfeti jatuh
            for (c in confetti) {
                val drawX = c.x + sin(elapsedSec * c.swayFreq + c.phase) * c.swayAmp
                canvas.save()
                canvas.translate(drawX, c.y)
                canvas.rotate(c.angle)
                fillPaint.color = Color.argb(215, Color.red(c.color), Color.green(c.color), Color.blue(c.color))
                canvas.drawRect(-c.width * 0.5f, -c.height * 0.5f, c.width * 0.5f, c.height * 0.5f, fillPaint)
                canvas.restore()
            }

            // 6. Partikel kembang api
            for (s in sparks) {
                val frac = (s.life / s.maxLife).coerceIn(0f, 1f)
                val alpha = (frac * 255f).toInt().coerceIn(0, 255)
                fillPaint.color = Color.argb(alpha, Color.red(s.color), Color.green(s.color), Color.blue(s.color))
                canvas.drawCircle(s.x, s.y, s.radius * (0.4f + 0.6f * frac), fillPaint)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            lastFrameMs = SystemClock.elapsedRealtime()
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 16000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val now = SystemClock.elapsedRealtime()
                    val dt = ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.05f)
                    lastFrameMs = now
                    step(dt)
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
    }
}
