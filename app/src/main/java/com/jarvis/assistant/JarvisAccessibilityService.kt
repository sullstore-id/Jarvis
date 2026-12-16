package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "JarvisAccessService"
        var instance: JarvisAccessibilityService? = null

        fun enterPinOnLockscreen(pin: String) {
            instance?.performPinUnlockSequence(pin)
        }

        fun lockScreenNow(): Boolean {
            val service = instance ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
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

    private fun performPinUnlockSequence(pin: String) {
        if (pin.isEmpty()) return
        val handler = Handler(Looper.getMainLooper())

        // Langkah 1: Jika papan PIN belum terlihat, sapu layar dari bawah ke atas dulu
        handler.postDelayed({
            if (findDigitBounds("1") == null && findDigitBounds("5") == null) {
                performSwipeUpGesture()
            }
        }, 450L)

        // Langkah 2: Ketuk setiap angka PIN menggunakan simulasi sentuhan koordinat layar
        handler.postDelayed({
            pin.forEachIndexed { index, digitChar ->
                handler.postDelayed({
                    tapDigitButton(digitChar.toString())
                }, index * 260L)
            }

            // Langkah 3: Ketuk tombol OK / Enter jika HP memerlukan konfirmasi
            handler.postDelayed({
                tapConfirmButton()
            }, (pin.length * 260L) + 300L)
        }, 1250L)
    }

    private fun performSwipeUpGesture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels / 2f
        val startY = metrics.heightPixels * 0.82f
        val endY = metrics.heightPixels * 0.25f

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 220L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun tapDigitButton(digit: String) {
        val bounds = findDigitBounds(digit)
        if (bounds != null) {
            tapScreenCoordinates(bounds.centerX().toFloat(), bounds.centerY().toFloat())
        } else {
            Log.w(TAG, "Tombol angka $digit tidak ditemukan di layar")
        }
    }

    private fun tapConfirmButton() {
        val roots = getAllWindowRoots()
        val confirmIds = listOf("key_enter", "ok", "confirm", "enter", "done")
        val confirmLabels = listOf("ok", "enter", "selesai", "done")

        for (root in roots) {
            val matched = findNodeRecursive(root) { node ->
                val viewId = node.viewIdResourceName?.lowercase() ?: ""
                val text = node.text?.toString()?.trim()?.lowercase() ?: ""
                val desc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""

                confirmIds.any { viewId.endsWith(":id/$it") || viewId.endsWith("/$it") } ||
                    text in confirmLabels ||
                    desc in confirmLabels
            }
            if (matched != null) {
                val rect = Rect()
                matched.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    tapScreenCoordinates(rect.centerX().toFloat(), rect.centerY().toFloat())
                    return
                }
            }
        }
    }

    private fun findDigitBounds(digit: String): Rect? {
        val roots = getAllWindowRoots()
        val possibleIds = listOf(
            "key$digit",
            "key_$digit",
            "digit_$digit",
            "digit$digit",
            "num$digit",
            "num_$digit",
            "button$digit",
            "btn_$digit"
        )

        for (root in roots) {
            val matched = findNodeRecursive(root) { node ->
                val viewId = node.viewIdResourceName?.lowercase() ?: ""
                val text = node.text?.toString()?.trim() ?: ""
                val desc = node.contentDescription?.toString()?.trim() ?: ""

                val idMatch = possibleIds.any { viewId.endsWith(":id/$it") || viewId.endsWith("/$it") }
                val textMatch = text == digit
                val descMatch = desc == digit || desc.startsWith("$digit,") || desc.startsWith("$digit ")

                (idMatch || textMatch || descMatch) && node.isVisibleToUser
            }

            if (matched != null) {
                val rect = Rect()
                matched.getBoundsInScreen(rect)
                if (!rect.isEmpty && rect.width() > 10 && rect.height() > 10) {
                    return rect
                }
            }
        }
        return null
    }

    private fun getAllWindowRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { window ->
                window.root?.let { list.add(it) }
            }
        } catch (_: Exception) {
        }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val found = findNodeRecursive(node.getChild(i), predicate)
            if (found != null) return found
        }
        return null
    }

    private fun tapScreenCoordinates(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }
}
