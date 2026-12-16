package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "JarvisAccessService"
        var instance: JarvisAccessibilityService? = null

        fun unlockWithSavedPoints() {
            instance?.performFastPointUnlock()
        }

        fun lockScreenNow(): Boolean {
            val service = instance ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
        }

        fun goHome(): Boolean {
            val service = instance ?: return false
            return service.performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "Jarvis Accessibility Service terhubung")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun performFastPointUnlock() {
        val prefs = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("pin_points_set", false)) {
            Log.w(TAG, "Titik sandi belum diatur oleh user")
            return
        }

        val points = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until 4) {
            val x = prefs.getFloat("pin_x_$i", -1f)
            val y = prefs.getFloat("pin_y_$i", -1f)
            if (x > 0f && y > 0f) {
                points.add(Pair(x, y))
            }
        }
        if (points.size != 4) return

        val handler = Handler(Looper.getMainLooper())

        // Tunggu 700ms sampai papan sandi selesai bergeser naik, lalu ketuk 4 titik dalam 0.15 detik
        handler.postDelayed({
            points.forEachIndexed { index, (x, y) ->
                handler.postDelayed({
                    fastTap(x, y)
                }, index * 45L)
            }
        }, 700L)
    }

    private fun fastTap(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 15L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }
}
