package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

class JarvisAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayController: UnlockOverlayController? = null

    @Volatile
    private var isUnlockRunning = false

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun goHome(): Boolean {
            val svc = instance ?: return false
            return svc.performGlobalAction(GLOBAL_ACTION_HOME)
        }

        fun lockScreenNow(): Boolean {
            val svc = instance ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
        }

        fun showUnlockOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                if (svc.overlayController == null) {
                    svc.overlayController = UnlockOverlayController(svc)
                }
                svc.overlayController?.show()
            }
        }

        fun hideUnlockOverlay() {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.overlayController?.hide()
            }
        }

        fun runAutoUnlock(
            includeWakeDelay: Boolean,
            onFinished: ((Boolean, String) -> Unit)? = null
        ): Boolean {
            val svc = instance ?: run {
                onFinished?.invoke(false, "Aksesibilitas Jarvis belum aktif")
                return false
            }
            return svc.executeAutoUnlock(includeWakeDelay, fromOverlay = false, onFinished = onFinished)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlayController = UnlockOverlayController(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        overlayController?.hide()
        DynamicBarController.onAccessibilityServiceStopping()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        overlayController?.hide()
        DynamicBarController.onAccessibilityServiceStopping()
        mainHandler.removeCallbacksAndMessages(null)
        instance = null
        super.onDestroy()
    }

    fun runAutoUnlockFromOverlay() {
        executeAutoUnlock(includeWakeDelay = false, fromOverlay = true, onFinished = null)
    }

    private fun executeAutoUnlock(
        includeWakeDelay: Boolean,
        fromOverlay: Boolean,
        onFinished: ((Boolean, String) -> Unit)?
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            val msg = "Gagal: Butuh Android 7.0 ke atas"
            UnlockConfigManager.saveLastResult(this, msg)
            onFinished?.invoke(false, msg)
            return false
        }

        if (isUnlockRunning) {
            return false
        }

        val config = UnlockConfigManager.loadConfig(this)
        if (!UnlockConfigManager.hasValidSequence(config)) {
            val msg = "Gagal: Belum ada titik tersimpan"
            UnlockConfigManager.saveLastResult(this, msg)
            onFinished?.invoke(false, msg)
            return false
        }

        isUnlockRunning = true
        if (fromOverlay) {
            mainHandler.post { overlayController?.setDotsPassThrough(true) }
        }

        val finishAll: (Boolean, String) -> Unit = { ok, msg ->
            isUnlockRunning = false
            UnlockConfigManager.saveLastResult(this, msg)
            if (fromOverlay) {
                mainHandler.post { overlayController?.setDotsPassThrough(false) }
            }
            onFinished?.invoke(ok, msg)
        }

        val initialDelay = if (includeWakeDelay) config.wakeDelayMs else 350L
        mainHandler.postDelayed({
            if (config.swipeEnabled && config.swipeStartY > 0f && config.swipeEndY > 0f) {
                dispatchSwipeStep(config) { swipeOk, swipeMsg ->
                    if (!swipeOk) {
                        finishAll(false, swipeMsg)
                        return@dispatchSwipeStep
                    }
                    if (config.taps.isEmpty()) {
                        finishAll(true, "SUKSES: Geser selesai")
                    } else {
                        mainHandler.postDelayed({
                            dispatchTapSequence(config, 0, finishAll)
                        }, config.afterSwipeDelayMs)
                    }
                }
            } else {
                dispatchTapSequence(config, 0, finishAll)
            }
        }, initialDelay)

        return true
    }

    private fun dispatchSwipeStep(
        config: UnlockConfigManager.UnlockConfig,
        onDone: (Boolean, String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onDone(false, "Butuh Android 7+")
            return
        }

        val (w, h) = getRealScreenSize()
        val sx = config.swipeStartX.coerceIn(1f, (w - 1).toFloat())
        val sy = config.swipeStartY.coerceIn(1f, (h - 1).toFloat())
        val ex = config.swipeEndX.coerceIn(1f, (w - 1).toFloat())
        val ey = config.swipeEndY.coerceIn(1f, (h - 1).toFloat())

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            config.swipeDurationMs.coerceIn(80L, 3000L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                mainHandler.post { onDone(true, "OK") }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post { onDone(false, "GAGAL: Geser dibatalkan sistem") }
            }
        }, mainHandler)

        if (!dispatched) {
            onDone(false, "GAGAL: Sistem menolak perintah geser")
        }
    }

    private fun dispatchTapSequence(
        config: UnlockConfigManager.UnlockConfig,
        index: Int,
        finishAll: (Boolean, String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            finishAll(false, "Butuh Android 7+")
            return
        }

        if (index >= config.taps.size) {
            val swipeText = if (config.swipeEnabled) "Geser + " else ""
            finishAll(true, "SUKSES: $swipeText${config.taps.size} ketuk selesai")
            return
        }

        val (w, h) = getRealScreenSize()
        val pt = config.taps[index]
        val tx = pt.x.coerceIn(1f, (w - 1).toFloat())
        val ty = pt.y.coerceIn(1f, (h - 1).toFloat())
        val stepNum = if (config.swipeEnabled) index + 2 else index + 1

        val path = Path().apply {
            moveTo(tx, ty)
        }
        val stroke = GestureDescription.StrokeDescription(
            path,
            0L,
            config.tapDurationMs.coerceIn(40L, 600L)
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (index + 1 >= config.taps.size) {
                    val swipeText = if (config.swipeEnabled) "Geser + " else ""
                    mainHandler.post {
                        finishAll(true, "SUKSES: $swipeText${config.taps.size} ketuk selesai")
                    }
                } else {
                    mainHandler.postDelayed({
                        dispatchTapSequence(config, index + 1, finishAll)
                    }, config.tapGapMs)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                mainHandler.post {
                    finishAll(false, "GAGAL di titik $stepNum (dibatalkan layar kunci)")
                }
            }
        }, mainHandler)

        if (!dispatched) {
            finishAll(false, "GAGAL: Sistem menolak ketuk titik $stepNum")
        }
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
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
}
