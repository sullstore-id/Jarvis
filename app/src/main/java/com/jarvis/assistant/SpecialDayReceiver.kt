package com.jarvis.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat

class SpecialDayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                SpecialDayManager.scheduleAll(context)
            }
            SpecialDayManager.ACTION_ALARM_TRIGGER -> {
                val eventId = intent.getStringExtra(SpecialDayManager.EXTRA_EVENT_ID) ?: return
                val event = SpecialDayManager.consumeTriggeredEvent(context, eventId) ?: return

                try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                    @Suppress("DEPRECATION")
                    val wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                            PowerManager.ACQUIRE_CAUSES_WAKEUP or
                            PowerManager.ON_AFTER_RELEASE,
                        "JarvisAssistant:SpecialDayWake"
                    )
                    wl.acquire(6000L)
                } catch (e: Exception) {
                    Log.w("SpecialDayReceiver", "WakeLock dilewati: ${e.message}")
                }

                val serviceIntent = Intent(context, JarvisService::class.java).apply {
                    action = JarvisService.ACTION_SPECIAL_DAY_EVENT
                    putExtra(SpecialDayManager.EXTRA_EVENT_ID, event.id)
                    putExtra(SpecialDayManager.EXTRA_EVENT_TITLE, event.title)
                    putExtra(SpecialDayManager.EXTRA_EVENT_DATE_LABEL, SpecialDayManager.formatDateLabel(event))
                    putExtra(SpecialDayManager.EXTRA_EVENT_SPEECH, SpecialDayManager.pickSpeechForPersona(context, event))
                    putExtra(SpecialDayManager.EXTRA_IS_PREVIEW, false)
                }

                try {
                    ContextCompat.startForegroundService(context, serviceIntent)
                } catch (e: Exception) {
                    Log.w("SpecialDayReceiver", "FGS dibatasi, pakai notifikasi layar penuh: ${e.message}")
                    SpecialDayManager.postFallbackNotification(context, event)
                }
            }
        }
    }
}
