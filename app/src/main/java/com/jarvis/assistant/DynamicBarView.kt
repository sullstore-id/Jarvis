package com.jarvis.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class DynamicBarView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    private val numBars = 19
    private val barLevels = FloatArray(numBars)
    private val barEnvelope = FloatArray(numBars) { idx ->
        val norm = (idx - (numBars - 1) / 2f) / ((numBars - 1) / 2f)
        exp(-(norm * norm) / 0.28f)
    }

    @Volatile
    private var barState = DynamicBarController.STATE_SPEAKING

    @Volatile
    private var subtitleText = "Siap tuan."

    @Volatile
    private var animActive = false

    private var phaseTime = 0f
    private var rotOuter = 0f
    private var rotInner = 0f
    private var smoothAudio = 0f
    private var lastFrameMs = 0L

    // Dimensi terhitung saat onSizeChanged
    private var glowPadX = 12f * density
    private var glowPadY = 12f * density
    private var pillLeft = 0f
    private var pillTop = 0f
    private var pillRight = 0f
    private var pillBottom = 0f
    private var pillW = 0f
    private var pillH = 0f
    private var pillRadius = 0f
    private var leftCx = 0f
    private var rightCx = 0f
    private var cy = 0f
    private var outerR = 0f
    private var divX = 0f
    private var textStartX = 0f
    private var textMaxW = 0f
    private var waveStartX = 0f
    private var waveEndX = 0f

    // Reusable objects (tanpa alokasi berat per frame)
    private val pillRect = RectF()
    private val arcRect = RectF()
    private val tempPath = Path()
    private val helmetOuterPath = Path()
    private val helmetPlatePath = Path()
    private val eyeLeftPath = Path()
    private val eyeRightPath = Path()
    private val hudTrimPath = Path()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.parseColor("#00DCFF")
    }
    private val flarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#CCF6FF")
    }
    private val hudLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        color = Color.parseColor("#8800D8FF")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val barCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#B8F9FF")
    }
    private val hatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.SQUARE
        color = Color.parseColor("#9900B8FF")
    }
    private val helmetFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#081728")
    }
    private val helmetStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
        color = Color.parseColor("#00D4FF")
        strokeJoin = Paint.Join.ROUND
    }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#D8FCFF")
    }
    private val eyeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#8800D8FF")
    }
    private val titleGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6600E5FF")
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            letterSpacing = 0.14f
        }
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            letterSpacing = 0.14f
        }
    }
    private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AEEAFF")
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }

    private var cachedSubtitleRaw = ""
    private var cachedSubtitleEllipsized = "Siap tuan."

    private var leftAuraShader: Shader? = null
    private var rightAuraShader: Shader? = null
    private var rightCoreShader: Shader? = null

    fun setBarState(state: Int) {
        barState = state
        if (animActive) postInvalidateOnAnimation()
    }

    fun setSubtitleText(text: String) {
        val cleaned = text.replace("\n", " ").trim().ifEmpty { "Siap tuan." }
        subtitleText = cleaned
        updateEllipsizedSubtitle()
        if (animActive) postInvalidateOnAnimation()
    }

    fun setAnimating(active: Boolean) {
        animActive = active
        lastFrameMs = SystemClock.uptimeMillis()
        if (active) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        animActive = false
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        glowPadX = 12f * density
        glowPadY = 12f * density
        pillLeft = glowPadX
        pillTop = glowPadY
        pillRight = w - glowPadX
        pillBottom = h - glowPadY
        pillW = max(1f, pillRight - pillLeft)
        pillH = max(1f, pillBottom - pillTop)
        pillRadius = pillH / 2f
        pillRect.set(pillLeft, pillTop, pillRight, pillBottom)

        leftCx = pillLeft + pillRadius
        rightCx = pillRight - pillRadius
        cy = (pillTop + pillBottom) / 2f
        outerR = pillH * 0.45f

        divX = leftCx + outerR + 6f * density
        val innerStart = divX + 8f * density
        val innerEnd = rightCx - outerR - 8f * density
        val innerW = max(40f * density, innerEnd - innerStart)

        textStartX = innerStart
        textMaxW = innerW * 0.50f
        waveStartX = innerStart + textMaxW + 4f * density
        waveEndX = innerEnd

        val titleSize = (pillH * 0.21f).coerceIn(11f * scaledDensity, 14f * scaledDensity)
        titlePaint.textSize = titleSize
        titleGlowPaint.textSize = titleSize
        subtitlePaint.textSize = (pillH * 0.165f).coerceIn(9.2f * scaledDensity, 11.2f * scaledDensity)

        fillPaint.shader = LinearGradient(
            0f, pillTop, 0f, pillBottom,
            intArrayOf(
                Color.parseColor("#EE04101F"),
                Color.parseColor("#F5071628"),
                Color.parseColor("#F0020812")
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )

        sheenPaint.shader = LinearGradient(
            0f, pillTop, 0f, pillTop + pillH * 0.46f,
            Color.parseColor("#2B7CE8FF"),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )

        leftAuraShader = RadialGradient(
            leftCx, cy, outerR * 0.96f,
            intArrayOf(Color.parseColor("#5500D0FF"), Color.parseColor("#0000D0FF")),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        rightAuraShader = RadialGradient(
            rightCx, cy, outerR * 0.96f,
            intArrayOf(Color.parseColor("#4A00D8FF"), Color.parseColor("#0000D8FF")),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        rightCoreShader = RadialGradient(
            rightCx, cy, outerR * 0.55f,
            intArrayOf(
                Color.parseColor("#EECCFAFF"),
                Color.parseColor("#9900E0FF"),
                Color.parseColor("#000077FF")
            ),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )

        buildHelmetPaths()
        buildHudTrimPath()
        cachedSubtitleRaw = ""
        updateEllipsizedSubtitle()
    }

    private fun buildHelmetPaths() {
        val u = outerR * 0.78f
        // Kontur kepala helm futuristik
        helmetOuterPath.reset()
        helmetOuterPath.moveTo(leftCx, cy - 0.90f * u)
        helmetOuterPath.lineTo(leftCx + 0.46f * u, cy - 0.70f * u)
        helmetOuterPath.lineTo(leftCx + 0.62f * u, cy - 0.16f * u)
        helmetOuterPath.lineTo(leftCx + 0.55f * u, cy + 0.34f * u)
        helmetOuterPath.lineTo(leftCx + 0.34f * u, cy + 0.74f * u)
        helmetOuterPath.lineTo(leftCx + 0.16f * u, cy + 0.86f * u)
        helmetOuterPath.lineTo(leftCx - 0.16f * u, cy + 0.86f * u)
        helmetOuterPath.lineTo(leftCx - 0.34f * u, cy + 0.74f * u)
        helmetOuterPath.lineTo(leftCx - 0.55f * u, cy + 0.34f * u)
        helmetOuterPath.lineTo(leftCx - 0.62f * u, cy - 0.16f * u)
        helmetOuterPath.lineTo(leftCx - 0.46f * u, cy - 0.70f * u)
        helmetOuterPath.close()

        // Garis pelat wajah dalam
        helmetPlatePath.reset()
        helmetPlatePath.moveTo(leftCx - 0.24f * u, cy - 0.74f * u)
        helmetPlatePath.lineTo(leftCx - 0.14f * u, cy - 0.22f * u)
        helmetPlatePath.lineTo(leftCx + 0.14f * u, cy - 0.22f * u)
        helmetPlatePath.lineTo(leftCx + 0.24f * u, cy - 0.74f * u)
        helmetPlatePath.moveTo(leftCx - 0.44f * u, cy + 0.14f * u)
        helmetPlatePath.lineTo(leftCx - 0.22f * u, cy + 0.32f * u)
        helmetPlatePath.lineTo(leftCx - 0.18f * u, cy + 0.62f * u)
        helmetPlatePath.lineTo(leftCx + 0.18f * u, cy + 0.62f * u)
        helmetPlatePath.lineTo(leftCx + 0.22f * u, cy + 0.32f * u)
        helmetPlatePath.lineTo(leftCx + 0.44f * u, cy + 0.14f * u)
        helmetPlatePath.moveTo(leftCx - 0.16f * u, cy + 0.56f * u)
        helmetPlatePath.lineTo(leftCx + 0.16f * u, cy + 0.56f * u)

        // Mata kiri & kanan menyala
        eyeLeftPath.reset()
        eyeLeftPath.moveTo(leftCx - 0.40f * u, cy - 0.10f * u)
        eyeLeftPath.lineTo(leftCx - 0.12f * u, cy - 0.04f * u)
        eyeLeftPath.lineTo(leftCx - 0.15f * u, cy + 0.07f * u)
        eyeLeftPath.lineTo(leftCx - 0.37f * u, cy + 0.03f * u)
        eyeLeftPath.close()

        eyeRightPath.reset()
        eyeRightPath.moveTo(leftCx + 0.40f * u, cy - 0.10f * u)
        eyeRightPath.lineTo(leftCx + 0.12f * u, cy - 0.04f * u)
        eyeRightPath.lineTo(leftCx + 0.15f * u, cy + 0.07f * u)
        eyeRightPath.lineTo(leftCx + 0.37f * u, cy + 0.03f * u)
        eyeRightPath.close()
    }

    private fun buildHudTrimPath() {
        val insetY = 5.5f * density
        val bevel = 7f * density
        val xL = divX + 2f * density
        val xR = rightCx - outerR - 4f * density
        val midL = (xL + xR) * 0.42f
        val midR = (xL + xR) * 0.72f

        hudTrimPath.reset()
        // Garis aksen atas
        hudTrimPath.moveTo(xL, pillTop + insetY + bevel * 0.45f)
        hudTrimPath.lineTo(midL, pillTop + insetY + bevel * 0.45f)
        hudTrimPath.lineTo(midL + bevel, pillTop + insetY)
        hudTrimPath.lineTo(xR, pillTop + insetY)
        // Garis aksen bawah
        hudTrimPath.moveTo(xL, pillBottom - insetY)
        hudTrimPath.lineTo(midR - bevel, pillBottom - insetY)
        hudTrimPath.lineTo(midR, pillBottom - insetY - bevel * 0.45f)
        hudTrimPath.lineTo(xR, pillBottom - insetY - bevel * 0.45f)
    }

    private fun updateEllipsizedSubtitle() {
        val raw = subtitleText
        if (textMaxW <= 0f) {
            cachedSubtitleEllipsized = raw
            return
        }
        if (raw == cachedSubtitleRaw) return
        cachedSubtitleRaw = raw
        cachedSubtitleEllipsized = TextUtils.ellipsize(
            raw,
            subtitlePaint,
            textMaxW,
            TextUtils.TruncateAt.END
        ).toString()
    }

    private fun stepSimulation(dt: Float) {
        phaseTime += dt
        val speedBoost = when (barState) {
            DynamicBarController.STATE_SPEAKING -> 1.55f
            DynamicBarController.STATE_LISTENING -> 1.15f + smoothAudio * 0.9f
            else -> 0.8f
        }
        rotOuter = (rotOuter + 38f * speedBoost * dt) % 360f
        rotInner = (rotInner - 62f * speedBoost * dt) % 360f

        val targetAudio = when (barState) {
            DynamicBarController.STATE_SPEAKING -> {
                val syll1 = 0.50f + 0.50f * sin(phaseTime * 9.5f)
                val syll2 = 0.50f + 0.50f * sin(phaseTime * 15.2f + 1.1f)
                val env = (0.38f + 0.62f * syll1 * (0.45f + 0.55f * syll2))
                env.coerceIn(0.22f, 0.96f)
            }
            DynamicBarController.STATE_LISTENING -> {
                val live = DynamicBarController.currentAudioLevel.coerceIn(0f, 1f)
                val ambient = 0.10f + 0.06f * sin(phaseTime * 3.8f)
                max(live, ambient)
            }
            else -> {
                0.20f + 0.10f * sin(phaseTime * 2.8f)
            }
        }

        val smoothing = if (targetAudio > smoothAudio) 16f else 7.5f
        smoothAudio += (targetAudio - smoothAudio) * min(1f, dt * smoothing)

        for (i in 0 until numBars) {
            val env = barEnvelope[i]
            val wave1 = 0.5f + 0.5f * sin(phaseTime * 11.5f + i * 0.72f)
            val wave2 = 0.5f + 0.5f * sin(phaseTime * 6.4f - i * 0.45f)
            val harmonic = 0.35f + 0.65f * (wave1 * 0.65f + wave2 * 0.35f)
            val rawLevel = env * (0.14f + smoothAudio * 0.95f * harmonic)
            val target = rawLevel.coerceIn(0.08f, 1.0f)
            val lerpRate = if (target > barLevels[i]) 18f else 9f
            barLevels[i] += (target - barLevels[i]) * min(1f, dt * lerpRate)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pillW <= 1f || pillH <= 1f) return

        val nowMs = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0.016f else ((nowMs - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = nowMs
        stepSimulation(dt)
        updateEllipsizedSubtitle()

        // 1. Pendaran neon cyan berlapis di luar kapsul
        glowPaint.strokeWidth = 16f * density
        glowPaint.color = Color.parseColor("#1800A8FF")
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, glowPaint)

        glowPaint.strokeWidth = 10f * density
        glowPaint.color = Color.parseColor("#2A00C8FF")
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, glowPaint)

        glowPaint.strokeWidth = 5.5f * density
        glowPaint.color = Color.parseColor("#4400E5FF")
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, glowPaint)

        // 2. Badan kapsul kaca gelap + kilap atas
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, fillPaint)
        tempPath.reset()
        tempPath.addRoundRect(pillRect, pillRadius, pillRadius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(tempPath)
        canvas.drawRect(pillLeft, pillTop, pillRight, pillTop + pillH * 0.46f, sheenPaint)

        // Aura lembut di balik lingkaran kiri & kanan
        leftAuraShader?.let {
            fillPaint.shader.let { _ -> }
            val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = leftAuraShader }
            canvas.drawCircle(leftCx, cy, outerR * 0.96f, auraPaint)
        }
        rightAuraShader?.let {
            val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = rightAuraShader }
            canvas.drawCircle(rightCx, cy, outerR * 0.96f, auraPaint)
        }

        // Garis aksen geometris HUD di dalam kapsul
        canvas.drawPath(hudTrimPath, hudLinePaint)

        // Aksen garis miring kecil (top-right & bottom-left)
        val hatchStep = 4.2f * density
        val hxR = rightCx - outerR - 14f * density
        for (i in 0 until 5) {
            val x = hxR - i * hatchStep
            canvas.drawLine(x, pillTop + 5.2f * density, x - 2.6f * density, pillTop + 9.2f * density, hatchPaint)
        }
        val hxL = leftCx + outerR + 30f * density
        for (i in 0 until 5) {
            val x = hxL + i * hatchStep
            canvas.drawLine(x, pillBottom - 9.2f * density, x - 2.6f * density, pillBottom - 5.2f * density, hatchPaint)
        }
        canvas.restore()

        // 3. Garis tepi cyan utama + kilatan putih-biru tajam di bahu kapsul
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, borderPaint)
        flarePaint.strokeWidth = 2.1f * density
        canvas.drawLine(
            pillLeft + pillRadius * 1.15f, pillTop,
            pillLeft + pillRadius * 2.25f, pillTop,
            flarePaint
        )
        canvas.drawLine(
            pillRight - pillRadius * 2.15f, pillTop,
            pillRight - pillRadius * 1.05f, pillTop,
            flarePaint
        )
        canvas.drawLine(
            pillLeft + pillRadius * 1.35f, pillBottom,
            pillLeft + pillRadius * 2.35f, pillBottom,
            flarePaint
        )
        canvas.drawLine(
            pillRight - pillRadius * 2.3f, pillBottom,
            pillRight - pillRadius * 1.2f, pillBottom,
            flarePaint
        )

        // 4. Lingkaran kiri & siluet helm futuristik
        drawLeftHelmetHub(canvas)

        // 5. Pembatas vertikal tipis
        canvas.drawLine(
            divX, pillTop + pillH * 0.25f,
            divX, pillBottom - pillH * 0.25f,
            hudLinePaint.apply { strokeWidth = 1.35f * density }
        )

        // 6. Teks J.A.R.V.I.S. & status dinamis
        val titleY = cy - pillH * 0.05f
        val subY = cy + pillH * 0.22f
        canvas.drawText("J.A.R.V.I.S.", textStartX, titleY, titleGlowPaint)
        canvas.drawText("J.A.R.V.I.S.", textStartX, titleY, titlePaint)
        canvas.drawText(cachedSubtitleEllipsized, textStartX, subY, subtitlePaint)

        // 7. Equalizer gelombang suara cyan (reaktif ke suara!)
        drawEqualizerBars(canvas)

        // 8. Lingkaran kanan: Arc Core Radar (tanpa ikon telepon!)
        drawRightCoreHub(canvas)

        if (animActive) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawLeftHelmetHub(canvas: Canvas) {
        // Cincin luar tetap
        ringPaint.strokeWidth = 2.0f * density
        ringPaint.color = Color.parseColor("#00DCFF")
        canvas.drawCircle(leftCx, cy, outerR, ringPaint)

        // Segmen cincin berputar
        val rMid = outerR * 0.87f
        arcRect.set(leftCx - rMid, cy - rMid, leftCx + rMid, cy + rMid)
        canvas.save()
        canvas.rotate(rotOuter, leftCx, cy)
        ringPaint.strokeWidth = 1.5f * density
        ringPaint.color = Color.parseColor("#9900E5FF")
        canvas.drawArc(arcRect, 0f, 82f, false, ringPaint)
        canvas.drawArc(arcRect, 130f, 65f, false, ringPaint)
        canvas.drawArc(arcRect, 240f, 75f, false, ringPaint)
        canvas.restore()

        val rIn = outerR * 0.77f
        arcRect.set(leftCx - rIn, cy - rIn, leftCx + rIn, cy + rIn)
        canvas.save()
        canvas.rotate(rotInner, leftCx, cy)
        ringPaint.strokeWidth = 1.0f * density
        ringPaint.color = Color.parseColor("#6680F0FF")
        canvas.drawArc(arcRect, 18f, 95f, false, ringPaint)
        canvas.drawArc(arcRect, 180f, 110f, false, ringPaint)
        canvas.restore()

        // Helm berlapis baja futuristik
        canvas.drawPath(helmetOuterPath, helmetFillPaint)
        canvas.drawPath(helmetOuterPath, helmetStrokePaint)
        canvas.drawPath(helmetPlatePath, helmetStrokePaint)

        // Mata menyala ikut berdenyut sesuai suara
        val eyeAlpha = (160 + (smoothAudio * 95f).toInt()).coerceIn(150, 255)
        eyeGlowPaint.alpha = (eyeAlpha * 0.55f).toInt()
        canvas.drawPath(eyeLeftPath, eyeGlowPaint)
        canvas.drawPath(eyeRightPath, eyeGlowPaint)
        eyePaint.alpha = eyeAlpha
        canvas.drawPath(eyeLeftPath, eyePaint)
        canvas.drawPath(eyeRightPath, eyePaint)
    }

    private fun drawEqualizerBars(canvas: Canvas) {
        val availW = max(24f * density, waveEndX - waveStartX)
        val slotW = availW / numBars
        val barW = max(1.9f * density, slotW * 0.48f)
        val maxHalfH = pillH * 0.30f

        for (i in 0 until numBars) {
            val lvl = barLevels[i]
            val halfH = max(1.4f * density, lvl * maxHalfH)
            val cxBar = waveStartX + slotW * (i + 0.5f)
            val left = cxBar - barW / 2f
            val right = cxBar + barW / 2f
            val top = cy - halfH
            val bottom = cy + halfH

            val centerProximity = barEnvelope[i]
            val alpha = (95 + (160 * max(centerProximity, lvl))).toInt().coerceIn(80, 255)
            barPaint.color = Color.argb(
                alpha,
                (0 + (lvl * 60)).toInt().coerceIn(0, 255),
                (175 + (lvl * 75)).toInt().coerceIn(0, 255),
                255
            )
            canvas.drawRoundRect(left, top, right, bottom, barW / 2f, barW / 2f, barPaint)

            if (lvl > 0.35f) {
                val coreHalfH = halfH * 0.56f
                val coreW = barW * 0.48f
                barCorePaint.alpha = (110 + (lvl * 145)).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(
                    cxBar - coreW / 2f, cy - coreHalfH,
                    cxBar + coreW / 2f, cy + coreHalfH,
                    coreW / 2f, coreW / 2f,
                    barCorePaint
                )
            }
        }
    }

    private fun drawRightCoreHub(canvas: Canvas) {
        // Cincin luar simetris seperti sisi kiri
        ringPaint.strokeWidth = 2.0f * density
        ringPaint.color = Color.parseColor("#00DCFF")
        canvas.drawCircle(rightCx, cy, outerR, ringPaint)

        // 12 garis tick radar tipis di sekeliling ring
        ringPaint.strokeWidth = 1.1f * density
        val tickR1 = outerR * 0.88f
        val tickR2 = outerR * 0.96f
        for (i in 0 until 12) {
            val angleRad = (i * 30.0 + rotOuter * 0.25) * PI / 180.0
            val c = cos(angleRad).toFloat()
            val s = sin(angleRad).toFloat()
            ringPaint.color = if (i % 3 == 0) Color.parseColor("#CC7DF9FF") else Color.parseColor("#5500C8FF")
            canvas.drawLine(
                rightCx + c * tickR1, cy + s * tickR1,
                rightCx + c * tickR2, cy + s * tickR2,
                ringPaint
            )
        }

        // Cincin segmen luar berputar (tanpa warna hijau telepon)
        val rArc1 = outerR * 0.76f
        arcRect.set(rightCx - rArc1, cy - rArc1, rightCx + rArc1, cy + rArc1)
        canvas.save()
        canvas.rotate(rotOuter, rightCx, cy)
        ringPaint.strokeWidth = 2.6f * density
        ringPaint.color = Color.parseColor("#00E5FF")
        canvas.drawArc(arcRect, -20f, 70f, false, ringPaint)
        ringPaint.color = Color.parseColor("#8800A8FF")
        canvas.drawArc(arcRect, 100f, 55f, false, ringPaint)
        ringPaint.color = Color.parseColor("#CC80F5FF")
        canvas.drawArc(arcRect, 205f, 80f, false, ringPaint)
        canvas.restore()

        // Cincin dalam berputar berlawanan arah
        val rArc2 = outerR * 0.56f
        arcRect.set(rightCx - rArc2, cy - rArc2, rightCx + rArc2, cy + rArc2)
        canvas.save()
        canvas.rotate(rotInner * 1.2f, rightCx, cy)
        ringPaint.strokeWidth = 1.6f * density
        ringPaint.color = Color.parseColor("#D8C8FAFF")
        canvas.drawArc(arcRect, 0f, 110f, false, ringPaint)
        canvas.drawArc(arcRect, 175f, 115f, false, ringPaint)
        canvas.restore()

        // Inti energi Arc Core yang membesar-kecil halus mengikuti suara
        val pulseR = outerR * (0.30f + smoothAudio * 0.14f)
        rightCoreShader?.let {
            val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = it }
            canvas.drawCircle(rightCx, cy, outerR * 0.55f, corePaint)
        }
        ringPaint.strokeWidth = 1.3f * density
        ringPaint.color = Color.parseColor("#E0FCFF")
        canvas.drawCircle(rightCx, cy, pulseR, ringPaint)

        fillPaint.shader?.let { saved ->
            fillPaint.shader = null
            fillPaint.color = Color.parseColor("#E6FCFF")
            canvas.drawCircle(rightCx, cy, pulseR * 0.36f, fillPaint)
            fillPaint.shader = saved
        }
    }
}
