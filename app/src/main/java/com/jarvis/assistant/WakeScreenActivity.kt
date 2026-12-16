package com.jarvis.assistant

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity

class WakeScreenActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        val shouldUnlock = intent.getBooleanExtra("UNLOCK_DEVICE", false)
        if (shouldUnlock) {
            dismissKeyguardAndUnlock()
        } else {
            Handler(Looper.getMainLooper()).postDelayed({
                if (!isFinishing) finish()
            }, 250L)
        }
    }

    private fun dismissKeyguardAndUnlock() {
        val savedPin = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getString("lock_pin", "") ?: ""

        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        }

        if (savedPin.isNotEmpty()) {
            JarvisAccessibilityService.enterPinOnLockscreen(savedPin)
        }

        // Segera tutup activity transparan agar layar kunci & papan sandi 4 angka tampil penuh
        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing) finish()
        }, 300L)
    }
}
