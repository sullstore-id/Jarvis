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
            // Tahan 1.8 detik agar transisi window tidak memotong suara "Siap tuan"
            Handler(Looper.getMainLooper()).postDelayed({
                if (!isFinishing) finish()
            }, 1800L)
        }
    }

    private fun dismissKeyguardAndUnlock() {
        val savedPin = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            .getString("lock_pin", "") ?: ""

        if (savedPin.isNotEmpty()) {
            JarvisAccessibilityService.enterPinOnLockscreen(savedPin)
        }

        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            keyguardManager.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        finish()
                    }

                    override fun onDismissCancelled() {
                        finish()
                    }

                    override fun onDismissError() {
                        finish()
                    }
                }
            )
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        }

        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing) finish()
        }, 3200L)
    }
}
