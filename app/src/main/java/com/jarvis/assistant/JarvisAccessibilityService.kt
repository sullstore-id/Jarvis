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

    private fun performPinUnlockSequence(pin: String) {
        if (pin.isEmpty()) return
        val handler = Handler(Looper.getMainLooper())

        // Langkah 1: Pastikan papan angka sandi muncul (sapu layar ke atas jika belum tampil)
        handler.postDelayed({
            if (findDigitBounds("1") == null && findDigitBounds("5") == null) {
                performSwipeUpGesture()
            }
        }, 550L)

        // Langkah 2: Ketuk setiap angka sandi 4 digit
        handler.postDelayed({
            pin.forEachIndexed { index, digitChar ->
                handler.postDelayed({
                    tapDigitButton(digitChar.toString())
                }, index * 280L)
            }

            // Langkah 3: Ketuk tombol OK/Enter jika layar kunci membutuhkannya
            handler.postDelayed({
                tapConfirmButton()
            }, (pin.length * 280L) + 300L)
        }, 1350L)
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
            // Cadangan jika sistem HP menyembunyikan teks/ID tombol sandi di layar kunci
            val fallback = getFallbackKeypadCoordinates(digit)
            if (fallback != null) {
                tapScreenCoordinates(fallback.first, fallback.second)
            }
        }
    }

    private fun getFallbackKeypadCoordinates(digit: String): Pair<Float, Float>? {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()

        val colLeft = w * 0.22f
        val colCenter = w * 0.50f
        val colRight = w * 0.78f

        val row1 = h * 0.55f
        val row2 = h * 0.65f
        val row3 = h * 0.75f
        val row4 = h * 0.85f

        return when (digit) {
            "1" -> Pair(colLeft, row1)
            "2" -> Pair(colCenter, row1)
            "3" -> Pair(colRight, row1)
            "4" -> Pair(colLeft, row2)
            "5" -> Pair(colCenter, row2)
            "6" -> Pair(colRight, row2)
            "7" -> Pair(colLeft, row3)
            "8" -> Pair(colCenter, row3)
            "9" -> Pair(colRight, row3)
            "0" -> Pair(colCenter, row4)
            else -> null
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
            "btn_$digit",
            "pad_$digit"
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
