package com.jarvis.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val prefs = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
            val isJarvisEnabled = prefs.getBoolean("jarvis_enabled", true)
            if (isJarvisEnabled) {
                val serviceIntent = Intent(context, JarvisService::class.java)
                ContextCompat.startForegroundService(context, serviceIntent)
            }
        }
    }
}
