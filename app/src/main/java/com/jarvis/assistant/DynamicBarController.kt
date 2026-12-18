package com.jarvis.assistant

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object DynamicBarController {

    const val STATE_IDLE = 0
    const val STATE_LISTENING = 1
    const val STATE_SPEAKING = 2

    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_ENABLED = "dynamic_bar_enabled"

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var liveAudioLevel = 0f

    @Volatile
    private var previewWaveActive = false

    val currentAudioLevel: Float
        get() {
            if (previewWaveActive) {
                val t = SystemClock.uptimeMillis() / 1000.0
                val p = 0.55 + 0.45 * sin(t * 7.8) * sin(t * 3.1 + 0.7)
                return p.toFloat().coerceIn(0.18f, 0.96f)
            }
            return liveAudioLevel
        }

    private var containerView: FrameLayout? = null
    private var barView: DynamicBarView? = null
    private var attachedWm: WindowManager? = null
    private var attachedViaAccessibility = false
    private var isDismissing = false

    private var hideRunnable: Runnable? = null
    private var previewStep1: Runnable? = null
    private var previewStep2: Runnable? = null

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

    fun updateAudioLevel(level: Float) {
        liveAudioLevel = level.coerceIn(0f, 1f)
    }

    fun show(
        context: Context,
        subtitle: String,
        state: Int,
        forceIgnoreToggle: Boolean = false
    ) {
        if (!forceIgnoreToggle && !isEnabled(context)) return
        val appCtx = context.applicationContext
        AssistantPersona.syncActiveTheme(appCtx)
        mainHandler.post {
            if (!forceIgnoreToggle) {
                cancelPreviewRunnables()
            }
            cancelHideRunnable()
            showInternal(appCtx, subtitle, state)
        }
    }

    fun updateSubtitle(subtitle: String) {
        mainHandler.post {
            val view = barView ?: return@post
            if (isDismissing) return@post
            view.setSubtitleText(subtitle)
        }
    }

    fun updateState(state: Int) {
        mainHandler.post {
            val view = barView ?: return@post
            if (isDismissing) return@post
            view.setBarState(state)
        }
    }

    fun hideWithDelay(delayMs: Long) {
        mainHandler.post {
            cancelHideRunnable()
            hideRunnable = Runnable {
                hideRunnable = null
                hideInternal()
            }
            mainHandler.postDelayed(hideRunnable!!, delayMs)
        }
    }

    fun hide() {
        mainHandler.post {
            cancelPreviewRunnables()
            cancelHideRunnable()
            hideInternal()
        }
    }

    fun hideImmediate() {
        mainHandler.post {
            cancelPreviewRunnables()
            cancelHideRunnable()
            removeOverlayImmediate()
        }
    }

    fun onAccessibilityServiceStopping() {
        mainHandler.post {
            if (attachedViaAccessibility) {
                cancelPreviewRunnables()
                cancelHideRunnable()
                removeOverlayImmediate()
            }
        }
    }

    fun preview(context: Context) {
        val appCtx = context.applicationContext
        AssistantPersona.syncActiveTheme(appCtx)
        mainHandler.post {
            cancelPreviewRunnables()
            cancelHideRunnable()
            previewWaveActive = false
            showInternal(appCtx, "Siap tuan.", STATE_SPEAKING)

            previewStep1 = Runnable {
                previewWaveActive = true
                barView?.setBarState(STATE_LISTENING)
                barView?.setSubtitleText("Mendengarkan...")
            }
            previewStep2 = Runnable {
                previewWaveActive = false
                hideInternal()
            }
            mainHandler.postDelayed(previewStep1!!, 2200L)
            mainHandler.postDelayed(previewStep2!!, 5400L)
        }
    }

    private fun showInternal(appCtx: Context, subtitle: String, state: Int) {
        val existingBar = barView
        val existingContainer = containerView
        if (existingBar != null && existingContainer != null) {
            existingBar.refreshTheme()
            existingBar.setBarState(state)
            existingBar.setSubtitleText(subtitle)
            existingBar.setAnimating(true)
            if (isDismissing) {
                isDismissing = false
                existingBar.animate().cancel()
                existingBar.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(OvershootInterpolator(0.8f))
                    .start()
            }
            return
        }

        val accessSvc = JarvisAccessibilityService.instance
        val useAccess = accessSvc != null
        if (!useAccess && !Settings.canDrawOverlays(appCtx)) {
            return
        }

        val overlayCtx: Context = if (useAccess) accessSvc!! else appCtx
        val wm = overlayCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = overlayCtx.resources.displayMetrics.density
        val screenW = getScreenWidthPx(wm)

        val barW = min(screenW - (6f * density).toInt(), (392f * density).toInt())
        val barH = (86f * density).toInt()
        val padBuffer = (12f * density).toInt()

        val container = FrameLayout(overlayCtx).apply {
            clipChildren = false
            clipToPadding = false
        }

        val bar = DynamicBarView(overlayCtx).apply {
            setBarState(state)
            setSubtitleText(subtitle)
            scaleX = 0.24f
            scaleY = 0.34f
            alpha = 0f
            translationY = -(36f * density)
            pivotX = barW / 2f
            pivotY = barH * 0.32f
        }

        val childLp = FrameLayout.LayoutParams(barW, barH, Gravity.CENTER)
        container.addView(bar, childLp)

        val overlayType = when {
            useAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1 ->
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ->
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val statusBarH = getStatusBarHeightPx(overlayCtx)
        val lp = WindowManager.LayoutParams(
            barW + padBuffer,
            barH + padBuffer,
            overlayType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = max((10f * density).toInt(), statusBarH - (4f * density).toInt())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            wm.addView(container, lp)
            attachedWm = wm
            attachedViaAccessibility = useAccess
            containerView = container
            barView = bar
            isDismissing = false

            bar.setAnimating(true)
            bar.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .translationY(0f)
                .setDuration(380L)
                .setInterpolator(OvershootInterpolator(0.8f))
                .start()
        } catch (_: Exception) {
            removeOverlayImmediate()
        }
    }

    private fun hideInternal() {
        val bar = barView ?: return
        if (isDismissing) return
        isDismissing = true
        val density = bar.resources.displayMetrics.density

        bar.animate().cancel()
        bar.animate()
            .scaleX(0.22f)
            .scaleY(0.30f)
            .alpha(0f)
            .translationY(-(34f * density))
            .setDuration(260L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                if (isDismissing) {
                    removeOverlayImmediate()
                }
            }
            .start()
    }

    private fun removeOverlayImmediate() {
        isDismissing = false
        previewWaveActive = false
        barView?.animate()?.cancel()
        barView?.setAnimating(false)
        val container = containerView
        val wm = attachedWm
        if (container != null && wm != null) {
            try {
                wm.removeView(container)
            } catch (_: Exception) {
            }
        }
        containerView = null
        barView = null
        attachedWm = null
        attachedViaAccessibility = false
    }

    private fun cancelHideRunnable() {
        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        hideRunnable = null
    }

    private fun cancelPreviewRunnables() {
        previewStep1?.let { mainHandler.removeCallbacks(it) }
        previewStep2?.let { mainHandler.removeCallbacks(it) }
        previewStep1 = null
        previewStep2 = null
        previewWaveActive = false
    }

    private fun getScreenWidthPx(wm: WindowManager): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds.width()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels
        }
    }

    private fun getStatusBarHeightPx(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }
}
