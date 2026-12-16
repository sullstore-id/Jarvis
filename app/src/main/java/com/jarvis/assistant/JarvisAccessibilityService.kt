package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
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
            instance?.performPinInput(pin)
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

    private fun performPinInput(pin: String) {
        if (pin.isEmpty()) return
        val handler = Handler(Looper.getMainLooper())

        // Beri jeda 800ms agar papan tombol PIN muncul di layar kunci terlebih dahulu
        handler.postDelayed({
            pin.forEachIndexed { index, digitChar ->
                handler.postDelayed({
                    clickDigitNode(digitChar.toString())
                }, index * 220L)
            }

            // Tekan tombol OK / Enter setelah semua digit diketik (jika HP membutuhkan tombol OK)
            handler.postDelayed({
                clickConfirmNode()
            }, (pin.length * 220L) + 250L)
        }, 800L)
    }

    private fun clickDigitNode(digit: String) {
        val root = rootInActiveWindow ?: return
        val nodes = root.findAccessibilityNodeInfosByText(digit)
        for (node in nodes) {
            val textMatch = node.text?.toString()?.trim() == digit
            val descMatch = node.contentDescription?.toString()?.trim() == digit
            if (textMatch || descMatch) {
                if (performClickRecursive(node)) return
            }
        }
    }

    private fun clickConfirmNode() {
        val root = rootInActiveWindow ?: return
        val confirmLabels = listOf("OK", "Enter", "Selesai", "Done")
        for (label in confirmLabels) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            for (node in nodes) {
                if (performClickRecursive(node)) return
            }
        }
    }

    private fun performClickRecursive(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }
}
