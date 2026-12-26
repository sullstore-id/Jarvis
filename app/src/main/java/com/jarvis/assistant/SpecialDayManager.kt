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

    private const val BIRTHDAY_EVENT_ID = "user_birthday"
    private const val BIRTHDAY_REQUEST_CODE = 9102
    private const val DEFAULT_BDAY_HOUR = 7
    private const val DEFAULT_BDAY_MINUTE = 0

    private const val KEY_BDAY_ENABLED = "bday_enabled"
    private const val KEY_BDAY_MONTH = "bday_month"
    private const val KEY_BDAY_DAY = "bday_day"
    private const val KEY_BDAY_HOUR = "bday_hour"
    private const val KEY_BDAY_MINUTE = "bday_minute"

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

    private sealed class DateParseResult {
        data class Found(val month: Int, val day: Int) : DateParseResult()
        data class InvalidDay(val day: Int, val month: Int) : DateParseResult()
        object NotFound : DateParseResult()
    }

    private sealed class TimeParseResult {
        data class Found(val hour: Int, val minute: Int) : TimeParseResult()
        object Invalid : TimeParseResult()
        object NotFound : TimeParseResult()
    }

    private val MONTH_NAMES = arrayOf(
        "Januari", "Februari", "Maret", "April", "Mei", "Juni",
        "Juli", "Agustus", "September", "Oktober", "November", "Desember"
    )

    private val MONTH_MAP = mapOf(
        "januari" to 1, "january" to 1, "jan" to 1,
        "februari" to 2, "pebruari" to 2, "february" to 2, "feb" to 2,
        "maret" to 3, "march" to 3, "mar" to 3,
        "april" to 4, "apr" to 4,
        "mei" to 5, "may" to 5,
        "juni" to 6, "june" to 6, "jun" to 6,
        "juli" to 7, "july" to 7, "jul" to 7,
        "agustus" to 8, "august" to 8, "ags" to 8, "agu" to 8, "aug" to 8,
        "september" to 9, "sep" to 9, "sept" to 9,
        "oktober" to 10, "october" to 10, "okt" to 10, "oct" to 10,
        "november" to 11, "nopember" to 11, "nov" to 11,
        "desember" to 12, "december" to 12, "des" to 12, "dec" to 12
    )

    private val MONTH_PATTERN =
        "januari|january|februari|pebruari|february|maret|march|april|mei|may|juni|june|juli|july|agustus|august|september|oktober|october|november|nopember|desember|december|jan|feb|mar|apr|ags|agu|aug|sep|sept|okt|oct|nov|des|dec"

    private val DAY_MONTH_REGEX = Regex(
        """\b(\d{1,2})\s+(?:bulan\s+)?($MONTH_PATTERN)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MONTH_DAY_REGEX = Regex(
        """\b($MONTH_PATTERN)\s+(?:tanggal\s+|tgl\s+)?(\d{1,2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val DAY_NUMERIC_MONTH_REGEX = Regex(
        """\b(\d{1,2})\s+bulan\s+(\d{1,2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val NUMERIC_MONTH_DAY_REGEX = Regex(
        """\bbulan\s+(\d{1,2})\s+(?:tanggal\s+|tgl\s+)?(\d{1,2})\b""",
        RegexOption.IGNORE_CASE
    )
    private val DAY_SPOKEN_MONTH_REGEX = Regex(
        """\b(\d{1,2})\s+bulan\s+(satu|dua\s+belas|dua|tiga|empat|lima|enam|tujuh|delapan|sembilan|sepuluh|sebelas)\b""",
        RegexOption.IGNORE_CASE
    )
    private val NUMERIC_DATE_REGEX = Regex(
        """\b(\d{1,2})[/\-](\d{1,2})(?:[/\-]\d{2,4})?\b"""
    )
    private val MONTH_WORD_REGEX = Regex(
        """\b($MONTH_PATTERN)\b""",
        RegexOption.IGNORE_CASE
    )

    private val HALF_TIME_REGEX = Regex(
        """\b(?:jam|pukul)\s+setengah\s+(\d{1,2}|satu|dua\s+belas|dua|tiga|empat|lima|enam|tujuh|delapan|sembilan|sepuluh|sebelas)(?:\s+(pagi|siang|sore|malam|dini\s+hari))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val FULL_TIME_REGEX = Regex(
        """\b(?:jam|pukul)\s+(\d{1,2})(?:(?:\s*[:.]\s*|\s+lewat\s+|\s+(?!$MONTH_PATTERN\b))(\d{1,2})(?!\s+(?:$MONTH_PATTERN)\b))?(?:\s+menit)?(?:\s+(pagi|siang|sore|malam|dini\s+hari))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val SPOKEN_HOUR_REGEX = Regex(
        """\b(?:jam|pukul)\s+(satu|dua\s+belas|dua|tiga|empat|lima|enam|tujuh|delapan|sembilan|sepuluh|sebelas)(?:\s+(pagi|siang|sore|malam|dini\s+hari))?\b""",
        RegexOption.IGNORE_CASE
    )

    private val BIRTHDAY_WORD_REGEX = Regex(
        """\b(?:ulang\s*tahu?n(?:ku|mu|nya)?|ultah(?:ku|mu|nya)?|hari\s+lahir(?:ku|mu|nya)?|tanggal\s+lahir(?:ku|mu|nya)?|tgl\s+lahir(?:ku|mu|nya)?|birthday)\b""",
        RegexOption.IGNORE_CASE
    )
    private val EXCLUDED_CONTEXT_REGEX = Regex(
        """\b(cari|search|putar|play|lagu|musik|video|youtube|tiktok|tik\s+tok|spotify|kirim|chat|wa|whatsapp|telepon|telpon|vc|video\s+call|balas|terjemah|translate|kado|hadiah|toko|shopee|tokopedia|lazada)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SET_ACTION_REGEX = Regex(
        """\b(atur|aturnya|set|setel|setting|seting|simpan|simpen|ubah|ganti|update|daftar|daftarkan|catat|catet|catetin|masukkan|masukkin|tambah|tambahkan|pasang|bikin|buat|ingat|ingatkan|ingetin|jadwalkan|tandai)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DELETE_ACTION_REGEX = Regex(
        """\b(hapus|reset|matikan|nonaktifkan|batalkan|batal)\b""",
        RegexOption.IGNORE_CASE
    )
    private val QUERY_ACTION_REGEX = Regex(
        """\b(kapan|cek|lihat|baca|buka|info|status|berapa|jadwal|tanggal\s+berapa)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val WORD_UNITS = mapOf(
        "satu" to 1, "dua" to 2, "tiga" to 3, "empat" to 4, "lima" to 5,
        "enam" to 6, "tujuh" to 7, "delapan" to 8, "sembilan" to 9,
        "sepuluh" to 10, "sebelas" to 11
    )

    // Daftar event bawaan (statis). Jadwal ulang tahun tersimpan dinamis di SharedPreferences.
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
    )

    fun getAllEvents(context: Context): List<SpecialEvent> {
        val list = getEvents().toMutableList()
        getSavedBirthdayEvent(context)?.let { list.add(it) }
        return list
    }

    fun hasSavedBirthday(context: Context): Boolean {
        return getSavedBirthdayEvent(context) != null
    }

    private fun getSavedBirthdayEvent(context: Context): SpecialEvent? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_BDAY_ENABLED, false)) return null
        val month = prefs.getInt(KEY_BDAY_MONTH, -1)
        val day = prefs.getInt(KEY_BDAY_DAY, -1)
        if (month !in 1..12 || day !in 1..maxDaysInMonth(month)) return null
        val hour = prefs.getInt(KEY_BDAY_HOUR, DEFAULT_BDAY_HOUR).coerceIn(0, 23)
        val minute = prefs.getInt(KEY_BDAY_MINUTE, DEFAULT_BDAY_MINUTE).coerceIn(0, 59)
        return buildBirthdayEvent(month, day, hour, minute)
    }

    private fun buildBirthdayEvent(month: Int, day: Int, hour: Int, minute: Int): SpecialEvent {
        return SpecialEvent(
            id = BIRTHDAY_EVENT_ID,
            requestCode = BIRTHDAY_REQUEST_CODE,
            title = "Selamat Ulang Tahun!",
            year = null,
            month = month,
            day = day,
            hour = hour,
            minute = minute,
            jarvisSpeech = "Selamat ulang tahun, {honor}! Semoga panjang umur, sehat selalu, dan semua rencana {honor} berjalan lancar. Sistem J.A.R.V.I.S. siap mendukung.",
            fridaySpeech = "Selamat ulang tahun, {honor}! Semoga sehat selalu, makin bahagia, dan makin banyak hal baik tahun ini. F.R.I.D.A.Y. siap bantu setiap hari!",
            yearlyRepeat = true
        )
    }

    fun formatDateLabel(event: SpecialEvent): String {
        val monthName = MONTH_NAMES.getOrElse(event.month - 1) { "" }
        val yearText = if (event.year != null) " ${event.year}" else ""
        val timeText = String.format(Locale.ROOT, "%02d:%02d", event.hour, event.minute)
        return "${event.day} $monthName$yearText • $timeText"
    }

    private fun formatTimeSpeech(hour: Int, minute: Int): String {
        return if (minute == 0) {
            "jam $hour tepat"
        } else {
            "jam $hour lewat $minute menit"
        }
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
            lower.contains("simulasi hari spesial") ||
            lower.contains("tes ucapan ulang tahun") ||
            lower.contains("test ucapan ulang tahun") ||
            lower.contains("tes ucapan ultah") ||
            lower.contains("test ucapan ultah") ||
            lower.contains("simulasi ulang tahun")
    }

    fun isVoiceCommand(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (lower.isEmpty()) return false
        if (isPreviewCommand(lower)) return true
        if (!BIRTHDAY_WORD_REGEX.containsMatchIn(lower)) return false
        if (EXCLUDED_CONTEXT_REGEX.containsMatchIn(lower)) return false
        return true
    }

    /**
     * Memproses perintah suara untuk mengatur, mengubah jam, mengecek, atau menghapus
     * jadwal ulang tahun. Mengembalikan kalimat jawaban TTS jika cocok, atau null.
     */
    fun handleVoiceCommand(context: Context, rawText: String): String? {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (!BIRTHDAY_WORD_REGEX.containsMatchIn(lower)) return null
        if (EXCLUDED_CONTEXT_REGEX.containsMatchIn(lower)) return null

        val honor = AssistantPersona.getHonorific(context).lowercase(Locale("id", "ID"))
        val dateRes = parseDate(lower)
        val timeRes = parseTime(lower)
        val hasSetVerb = SET_ACTION_REGEX.containsMatchIn(lower)
        Log.d(TAG, "Input ulang tahun: '$lower' | date=$dateRes | time=$timeRes")

        // 1. Hapus / nonaktifkan jadwal ulang tahun
        if (DELETE_ACTION_REGEX.containsMatchIn(lower)) {
            if (!hasSavedBirthday(context)) {
                return "Belum ada jadwal ulang tahun yang tersimpan, $honor."
            }
            deleteBirthday(context)
            return "Jadwal ucapan ulang tahun sudah dihapus, $honor."
        }

        // 2. Validasi jika tanggal atau jam tidak masuk akal
        if (dateRes is DateParseResult.InvalidDay) {
            val monthName = MONTH_NAMES.getOrElse(dateRes.month - 1) { "" }
            return "Tanggal ${dateRes.day} tidak valid untuk bulan $monthName, $honor."
        }
        if (timeRes is TimeParseResult.Invalid) {
            return "Jam yang disebutkan tidak valid, $honor. Gunakan jam 0 sampai 23."
        }

        // 3. Cek jadwal ulang tahun (bukan sedang menyetel tanggal/jam baru)
        if (QUERY_ACTION_REGEX.containsMatchIn(lower) &&
            !hasSetVerb &&
            dateRes is DateParseResult.NotFound &&
            timeRes is TimeParseResult.NotFound
        ) {
            val saved = getSavedBirthdayEvent(context)
                ?: return "Tanggal ulang tahun belum diatur, $honor. Bilang misalnya, atur ulang tahun tanggal 10 mei."
            return formatSavedBirthdaySpeech(saved, honor)
        }

        // 4. Atur / ubah tanggal (dan jam jika ikut disebutkan)
        if (dateRes is DateParseResult.Found) {
            val existing = getSavedBirthdayEvent(context)
            val (hour, minute) = when (timeRes) {
                is TimeParseResult.Found -> timeRes.hour to timeRes.minute
                else -> if (existing != null) existing.hour to existing.minute else DEFAULT_BDAY_HOUR to DEFAULT_BDAY_MINUTE
            }
            saveBirthday(context, dateRes.month, dateRes.day, hour, minute)
            val event = buildBirthdayEvent(dateRes.month, dateRes.day, hour, minute)
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            scheduleEvent(context, am, event, System.currentTimeMillis())

            val monthName = MONTH_NAMES[dateRes.month - 1]
            val nextTrigger = computeNextTriggerMillis(event)
            val daysLeft = calendarDaysBetween(System.currentTimeMillis(), nextTrigger)
            val countdown = when (daysLeft) {
                0L -> "hari ini"
                1L -> "besok"
                else -> "$daysLeft hari lagi"
            }
            val exactNote = if (needsExactAlarmPermissionNote(am)) {
                " Aktifkan juga izin Alarm dan pengingat di info aplikasi agar berbunyi tepat waktu."
            } else {
                ""
            }
            return "Siap $honor, ucapan ulang tahun dijadwalkan setiap ${dateRes.day} $monthName pukul ${String.format(Locale.ROOT, "%02d.%02d", hour, minute)}. Berikutnya $countdown.$exactNote"
        }

        // 5. Ubah jam ucapan saja tanpa mengulang tanggal
        if (timeRes is TimeParseResult.Found) {
            val existing = getSavedBirthdayEvent(context)
                ?: return "Tanggal ulang tahun belum disimpan, $honor. Bilang dulu misalnya, atur ulang tahun tanggal 10 mei jam ${timeRes.hour}."
            saveBirthday(context, existing.month, existing.day, timeRes.hour, timeRes.minute)
            val updated = buildBirthdayEvent(existing.month, existing.day, timeRes.hour, timeRes.minute)
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            scheduleEvent(context, am, updated, System.currentTimeMillis())

            val monthName = MONTH_NAMES[updated.month - 1]
            val exactNote = if (needsExactAlarmPermissionNote(am)) {
                " Aktifkan juga izin Alarm dan pengingat agar berbunyi tepat waktu."
            } else {
                ""
            }
            return "Siap $honor, jam ucapan ulang tahun tanggal ${updated.day} $monthName diubah ke ${formatTimeSpeech(timeRes.hour, timeRes.minute)}.$exactNote"
        }

        // 6. Fallback aman supaya tidak jatuh ke openRequestedApp ("aplikasi tidak ditemukan")
        if (hasSetVerb) {
            return "Sebutkan tanggal dan bulannya ya $honor, misalnya: atur ulang tahun tanggal 10 mei jam 7 pagi."
        }
        val saved = getSavedBirthdayEvent(context)
        return if (saved != null) {
            formatSavedBirthdaySpeech(saved, honor)
        } else {
            "Untuk mengatur ulang tahun, bilang misalnya: atur ulang tahun tanggal 10 mei jam 7 pagi, $honor."
        }
    }

    private fun formatSavedBirthdaySpeech(saved: SpecialEvent, honor: String): String {
        val monthName = MONTH_NAMES[saved.month - 1]
        val nextTrigger = computeNextTriggerMillis(saved)
        val daysLeft = calendarDaysBetween(System.currentTimeMillis(), nextTrigger)
        val countdown = when (daysLeft) {
            0L -> "hari ini"
            1L -> "besok"
            else -> "$daysLeft hari lagi"
        }
        return "Jadwal ulang tahun tersimpan pada tanggal ${saved.day} $monthName, ${formatTimeSpeech(saved.hour, saved.minute)}. Pengingat berikutnya $countdown, $honor."
    }

    private fun saveBirthday(context: Context, month: Int, day: Int, hour: Int, minute: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BDAY_ENABLED, true)
            .putInt(KEY_BDAY_MONTH, month)
            .putInt(KEY_BDAY_DAY, day)
            .putInt(KEY_BDAY_HOUR, hour)
            .putInt(KEY_BDAY_MINUTE, minute)
            .remove("last_fired_$BIRTHDAY_EVENT_ID")
            .apply()
    }

    private fun deleteBirthday(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            context,
            BIRTHDAY_REQUEST_CODE,
            Intent(context, SpecialDayReceiver::class.java).apply {
                action = ACTION_ALARM_TRIGGER
                putExtra(EXTRA_EVENT_ID, BIRTHDAY_EVENT_ID)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_BDAY_ENABLED)
            .remove(KEY_BDAY_MONTH)
            .remove(KEY_BDAY_DAY)
            .remove(KEY_BDAY_HOUR)
            .remove(KEY_BDAY_MINUTE)
            .remove("last_fired_$BIRTHDAY_EVENT_ID")
            .apply()
    }

    private fun needsExactAlarmPermissionNote(am: AlarmManager): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()
    }

    private fun parseDate(lower: String): DateParseResult {
        DAY_MONTH_REGEX.find(lower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = MONTH_MAP[m.groupValues[2].lowercase(Locale.ROOT)]
            if (day != null && month != null) {
                return validateDate(month, day)
            }
        }

        MONTH_DAY_REGEX.find(lower)?.let { m ->
            val month = MONTH_MAP[m.groupValues[1].lowercase(Locale.ROOT)]
            val day = m.groupValues[2].toIntOrNull()
            if (day != null && month != null) {
                return validateDate(month, day)
            }
        }

        DAY_NUMERIC_MONTH_REGEX.find(lower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            if (day != null && month != null && month in 1..12) {
                return validateDate(month, day)
            }
        }

        NUMERIC_MONTH_DAY_REGEX.find(lower)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            if (day != null && month != null && month in 1..12) {
                return validateDate(month, day)
            }
        }

        DAY_SPOKEN_MONTH_REGEX.find(lower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = parseSpokenInt(m.groupValues[2])
            if (day != null && month != null && month in 1..12) {
                return validateDate(month, day)
            }
        }

        NUMERIC_DATE_REGEX.find(lower)?.let { m ->
            val day = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            if (day != null && month != null && month in 1..12) {
                return validateDate(month, day)
            }
        }

        // Fallback jika angka tanggal ditulis sebagai kata (sebelum atau sesudah nama bulan)
        MONTH_WORD_REGEX.find(lower)?.let { m ->
            val month = MONTH_MAP[m.groupValues[1].lowercase(Locale.ROOT)] ?: return@let

            val before = lower.substring(0, m.range.first)
                .replace(Regex("""\bbulan\s*$"""), "")
                .trim()
            if (before.isNotEmpty()) {
                val words = before.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
                for (len in minOf(3, words.size) downTo 1) {
                    val candidate = words.takeLast(len).joinToString(" ")
                    val day = parseSpokenInt(candidate)
                    if (day != null) {
                        return validateDate(month, day)
                    }
                }
            }

            val afterRaw = lower.substring(m.range.last + 1).trim()
            if (!afterRaw.startsWith("jam ") && !afterRaw.startsWith("pukul ")) {
                val after = afterRaw.replace(Regex("""^(?:tanggal|tgl)\s+"""), "").trim()
                if (after.isNotEmpty()) {
                    val words = after.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
                    for (len in minOf(3, words.size) downTo 1) {
                        val candidate = words.take(len).joinToString(" ")
                        val day = parseSpokenInt(candidate)
                        if (day != null) {
                            return validateDate(month, day)
                        }
                    }
                }
            }
        }

        return DateParseResult.NotFound
    }

    private fun validateDate(month: Int, day: Int): DateParseResult {
        return if (day in 1..maxDaysInMonth(month)) {
            DateParseResult.Found(month, day)
        } else {
            DateParseResult.InvalidDay(day, month)
        }
    }

    private fun maxDaysInMonth(month: Int): Int = when (month) {
        2 -> 29 // Mengizinkan 29 Februari untuk jadwal tahunan
        4, 6, 9, 11 -> 30
        else -> 31
    }

    private fun parseTime(lower: String): TimeParseResult {
        HALF_TIME_REGEX.find(lower)?.let { m ->
            val rawHour = parseSpokenInt(m.groupValues[1]) ?: return TimeParseResult.Invalid
            if (rawHour !in 1..12) return TimeParseResult.Invalid
            val period = m.groupValues[2].trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")
            val hour = if (period == "malam" && rawHour == 1) {
                0 // "setengah 1 malam" -> 00:30
            } else {
                (applyPeriod(rawHour, period) + 23) % 24
            }
            return TimeParseResult.Found(hour, 30)
        }

        FULL_TIME_REGEX.find(lower)?.let { m ->
            val rawHour = m.groupValues[1].toIntOrNull() ?: return TimeParseResult.Invalid
            val minute = if (m.groupValues[2].isNotEmpty()) {
                m.groupValues[2].toIntOrNull() ?: return TimeParseResult.Invalid
            } else {
                0
            }
            val period = m.groupValues[3]
            val hour = applyPeriod(rawHour, period)
            if (hour !in 0..23 || minute !in 0..59) return TimeParseResult.Invalid
            return TimeParseResult.Found(hour, minute)
        }

        SPOKEN_HOUR_REGEX.find(lower)?.let { m ->
            val rawHour = parseSpokenInt(m.groupValues[1]) ?: return TimeParseResult.Invalid
            val period = m.groupValues[2]
            val hour = applyPeriod(rawHour, period)
            if (hour !in 0..23) return TimeParseResult.Invalid
            return TimeParseResult.Found(hour, 0)
        }

        return TimeParseResult.NotFound
    }

    private fun applyPeriod(rawHour: Int, period: String): Int {
        val p = period.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")
        return when {
            p == "malam" && rawHour == 12 -> 0
            p == "malam" && rawHour in 1..11 -> rawHour + 12
            p == "sore" && rawHour in 1..11 -> rawHour + 12
            p == "siang" && rawHour in 1..10 -> rawHour + 12
            p == "dini hari" && rawHour == 12 -> 0
            p == "pagi" && rawHour == 12 -> 0
            else -> rawHour
        }
    }

    private fun parseSpokenInt(raw: String): Int? {
        val s = raw.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")
        s.toIntOrNull()?.let { return it }
        WORD_UNITS[s]?.let { return it }

        val parts = s.split(" ")
        if (parts.size == 2 && parts[1] == "belas") {
            val u = WORD_UNITS[parts[0]] ?: return null
            if (u in 2..9) return 10 + u
        }
        if (parts.size == 2 && parts[1] == "puluh") {
            val t = WORD_UNITS[parts[0]] ?: return null
            if (t in 2..5) return t * 10
        }
        if (parts.size == 3 && parts[1] == "puluh") {
            val t = WORD_UNITS[parts[0]] ?: return null
            val u = WORD_UNITS[parts[2]] ?: return null
            if (t in 2..5 && u in 1..9) return t * 10 + u
        }
        return null
    }

    private fun calendarDaysBetween(fromMillis: Long, toMillis: Long): Long {
        val fromCal = Calendar.getInstance().apply {
            timeInMillis = fromMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val toCal = Calendar.getInstance().apply {
            timeInMillis = toMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return ((toCal.timeInMillis - fromCal.timeInMillis) + 43_200_000L) / 86_400_000L
    }

    fun triggerPreviewNow(context: Context, preferBirthday: Boolean = false) {
        val event = if (preferBirthday) {
            getSavedBirthdayEvent(context) ?: buildBirthdayEvent(1, 1, DEFAULT_BDAY_HOUR, DEFAULT_BDAY_MINUTE)
        } else {
            getEvents().firstOrNull() ?: SpecialEvent(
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
        }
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
        for (event in getAllEvents(context)) {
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
        val event = getAllEvents(context).firstOrNull { it.id == eventId } ?: return null
        val cal = Calendar.getInstance()
        val todayStamp = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH) + 1}-${cal.get(Calendar.DAY_OF_MONTH)}"

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "last_fired_${event.id}"
        if (prefs.getString(key, null) == todayStamp) {
            return null
        }
        prefs.edit().putString(key, todayStamp).apply()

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
