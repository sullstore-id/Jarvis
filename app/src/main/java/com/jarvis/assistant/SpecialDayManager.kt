package com.jarvis.assistant

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Calendar
import java.util.Locale

object SpecialDayManager {

    private const val TAG = "SpecialDayManager"
    private const val PREFS_NAME = "jarvis_special_days"
    private const val CHANNEL_ID = "jarvis_special_day_channel"
    private const val FALLBACK_NOTIF_ID = 9191

    const val ACTION_ALARM_TRIGGER = "com.jarvis.assistant.ACTION_SPECIAL_DAY_ALARM"
    const val EXTRA_EVENT_ID = "extra_event_id"
    const val EXTRA_EVENT_TITLE = "extra_event_title"
    const val EXTRA_EVENT_DATE_LABEL = "extra_event_date_label"
    const val EXTRA_EVENT_SPEECH = "extra_event_speech"
    const val EXTRA_FALLBACK_SPEAK = "extra_fallback_speak"
    const val EXTRA_IS_PREVIEW = "extra_is_preview"

    data class SpecialEvent(
        val id: String,
        val requestCode: Int,
        val title: String,
        val year: Int? = null, // null = berulang tiap tahun (jika yearlyRepeat = true)
        val month: Int,        // 1..12
        val day: Int,          // 1..31
        val hour: Int,         // 0..23
        val minute: Int,       // 0..59
        val jarvisSpeech: String,
        val fridaySpeech: String,
        val yearlyRepeat: Boolean = true
    )

    // Ubah atau tambahkan tanggal, jam, dan kalimat ucapan sesuai keinginan di sini.
    // Placeholder "{honor}" otomatis mengikuti panggilan aktif (mis. "tuan").
    fun getEvents(): List<SpecialEvent> = listOf(
        SpecialEvent(
            id = "new_year_2027",
            requestCode = 9101,
            title = "Selamat Tahun Baru 2027!",
            year = 2027,
            month = 1,
            day = 1,
            hour = 0,
            minute = 0,
            jarvisSpeech = "Selamat Tahun Baru 2027, {honor}! Semoga tahun ini membawa energi baru dan semua target {honor} tercapai dengan lancar. Sistem J.A.R.V.I.S. siap mendukung.",
            fridaySpeech = "Happy New Year 2027, {honor}! Semoga tahun ini penuh kabar baik, kesehatan, dan pencapaian seru. F.R.I.D.A.Y. siap bantu setiap hari!",
            yearlyRepeat = false
        )
        /*
        // Contoh event tahunan (hapus tanda komentar untuk mengaktifkan):
        ,SpecialEvent(
            id = "hari_spesial",
            requestCode = 9102,
            title = "Selamat Hari Spesial!",
            year = null,
            month = 8,
            day = 17,
            hour = 7,
            minute = 0,
            jarvisSpeech = "Selamat pagi, {honor}. Hari ini adalah tanggal spesial yang sudah dijadwalkan!",
            fridaySpeech = "Pagi, {honor}! Waktunya merayakan hari spesial yang sudah ditunggu!",
            yearlyRepeat = true
        )
        */
    )

    private val MONTH_NAMES = arrayOf(
        "Januari", "Februari", "Maret", "April", "Mei", "Juni",
        "Juli", "Agustus", "September", "Oktober", "November", "Desember"
    )

    fun formatDateLabel(event: SpecialEvent): String {
        val monthName = MONTH_NAMES.getOrElse(event.month - 1) { "" }
        val yearText = if (event.year != null) " ${event.year}" else ""
        val timeText = String.format(Locale.ROOT, "%02d:%02d", event.hour, event.minute)
        return "${event.day} $monthName$yearText • $timeText"
    }

    fun pickSpeechForPersona(context: Context, event: SpecialEvent): String {
        val honor = AssistantPersona.getHonorific(context).lowercase(Locale("id", "ID"))
        val raw = if (AssistantPersona.isFriday(context)) event.fridaySpeech else event.jarvisSpeech
        return raw.replace("{honor}", honor)
    }

    fun isPreviewCommand(lower: String): Boolean {
        return lower.contains("tes ucapan spesial") ||
            lower.contains("test ucapan spesial") ||
            lower.contains("tes animasi spesial") ||
            lower.contains("test animasi spesial") ||
            lower.contains("tes perayaan") ||
            lower.contains("simulasi hari spesial")
    }

    fun triggerPreviewNow(context: Context) {
        val event = getEvents().firstOrNull() ?: SpecialEvent(
            id = "preview_event",
            requestCode = 9199,
            title = "Simulasi Hari Spesial!",
            month = 1,
            day = 1,
            hour = 0,
            minute = 0,
            jarvisSpeech = "Halo {honor}, ini uji coba ucapan otomatis dan animasi spesial J.A.R.V.I.S. Semua efek berjalan normal.",
            fridaySpeech = "Hai {honor}, ini simulasi ucapan otomatis dan animasi spesial F.R.I.D.A.Y. Siap merayakan hari spesial!"
        )
        val intent = Intent(context, JarvisService::class.java).apply {
            action = JarvisService.ACTION_SPECIAL_DAY_EVENT
            putExtra(EXTRA_EVENT_ID, event.id)
            putExtra(EXTRA_EVENT_TITLE, event.title)
            putExtra(EXTRA_EVENT_DATE_LABEL, formatDateLabel(event))
            putExtra(EXTRA_EVENT_SPEECH, pickSpeechForPersona(context, event))
            putExtra(EXTRA_IS_PREVIEW, true)
        }
        try {
            context.startService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal memicu simulasi hari spesial: ${e.message}")
        }
    }

    fun scheduleAll(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = System.currentTimeMillis()
        for (event in getEvents()) {
            scheduleEvent(context, am, event, now)
        }
    }

    private fun scheduleEvent(context: Context, am: AlarmManager, event: SpecialEvent, nowMillis: Long) {
        val triggerAt = computeNextTriggerMillis(event, nowMillis)
        if (triggerAt <= 0L) {
            Log.d(TAG, "Event '${event.id}' sudah lewat, dilewati.")
            return
        }

        val pi = PendingIntent.getBroadcast(
            context,
            event.requestCode,
            Intent(context, SpecialDayReceiver::class.java).apply {
                action = ACTION_ALARM_TRIGGER
                putExtra(EXTRA_EVENT_ID, event.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (am.canScheduleExactAlarms()) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    } else {
                        // Tetap aman tanpa crash jika izin Alarms & Reminders belum diaktifkan
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
                else -> {
                    am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
            Log.d(TAG, "Jadwal '${event.id}' disetel untuk ${formatDateLabel(event)}")
        } catch (e: SecurityException) {
            Log.w(TAG, "Izin alarm akurat ditolak untuk '${event.id}': ${e.message}")
            am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun computeNextTriggerMillis(event: SpecialEvent, nowMillis: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.DAY_OF_MONTH, 1) // Cegah loncatan bulan (mis. tgl 31 ke Februari)
            if (event.year != null) {
                set(Calendar.YEAR, event.year)
            }
            set(Calendar.MONTH, (event.month - 1).coerceIn(0, 11))
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, event.day.coerceIn(1, maxDay))
            set(Calendar.HOUR_OF_DAY, event.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, event.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (cal.timeInMillis <= nowMillis) {
            if (event.year != null || !event.yearlyRepeat) return -1L
            val nextYear = cal.get(Calendar.YEAR) + 1
            cal.set(Calendar.DAY_OF_MONTH, 1)
            cal.set(Calendar.YEAR, nextYear)
            val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
            cal.set(Calendar.DAY_OF_MONTH, event.day.coerceIn(1, maxDay))
        }
        return cal.timeInMillis
    }

    fun consumeTriggeredEvent(context: Context, eventId: String): SpecialEvent? {
        val event = getEvents().firstOrNull { it.id == eventId } ?: return null
        val cal = Calendar.getInstance()
        val todayStamp = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH) + 1}-${cal.get(Calendar.DAY_OF_MONTH)}"

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "last_fired_${event.id}"
        if (prefs.getString(key, null) == todayStamp) {
            return null
        }
        prefs.edit().putString(key, todayStamp).apply()

        // Jadwalkan ulang otomatis jika berulang tahunan
        if (event.yearlyRepeat && event.year == null) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            scheduleEvent(context, am, event, System.currentTimeMillis() + 61_000L)
        }
        return event
    }

    fun launchCelebrationUI(
        context: Context,
        title: String,
        dateLabel: String,
        speech: String,
        autoSpeakFallback: Boolean
    ) {
        try {
            val uiIntent = Intent(context, SpecialDayActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(EXTRA_EVENT_TITLE, title)
                putExtra(EXTRA_EVENT_DATE_LABEL, dateLabel)
                putExtra(EXTRA_EVENT_SPEECH, speech)
                putExtra(EXTRA_FALLBACK_SPEAK, autoSpeakFallback)
            }
            context.startActivity(uiIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka SpecialDayActivity: ${e.message}")
        }
    }

    fun postFallbackNotification(context: Context, event: SpecialEvent) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Ucapan Hari Spesial",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifikasi layar penuh untuk ucapan otomatis hari spesial"
                    enableVibration(true)
                }
                nm.createNotificationChannel(channel)
            }

            val speech = pickSpeechForPersona(context, event)
            val fullScreenIntent = Intent(context, SpecialDayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_EVENT_TITLE, event.title)
                putExtra(EXTRA_EVENT_DATE_LABEL, formatDateLabel(event))
                putExtra(EXTRA_EVENT_SPEECH, speech)
                putExtra(EXTRA_FALLBACK_SPEAK, true)
            }
            val pi = PendingIntent.getActivity(
                context,
                FALLBACK_NOTIF_ID,
                fullScreenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(event.title)
                .setContentText(speech)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()

            nm.notify(FALLBACK_NOTIF_ID, notif)
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengirim notifikasi cadangan: ${e.message}")
        }
    }
}
