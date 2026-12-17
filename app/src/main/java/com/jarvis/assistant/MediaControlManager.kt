package com.jarvis.assistant

import java.util.Locale

object MediaControlManager {

    enum class ActionType {
        SCROLL_NEXT,
        SCROLL_PREV,
        DOUBLE_TAP_LIKE,
        TOGGLE_PLAY_PAUSE,
        OPEN_COMMENTS,
        AUTO_SCROLL_SMART,
        AUTO_SCROLL_TIMER,
        AUTO_SCROLL_OFF,
        NAV_BACK,
        NAV_RECENTS,
        NAV_NOTIFICATIONS
    }

    data class MediaCommand(
        val type: ActionType,
        val timerSeconds: Int = 0
    )

    fun parseCommand(rawText: String): MediaCommand? {
        var text = rawText.lowercase(Locale("id", "ID"))
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (text.isEmpty()) return null

        // Buang sapaan/awalan umum
        val leadWords = listOf("jarvis", "hey", "hai", "halo", "hallo", "tolong", "coba", "bisa")
        var stripped = true
        while (stripped) {
            stripped = false
            for (w in leadWords) {
                if (text.startsWith("$w ")) {
                    text = text.removePrefix("$w ").trim()
                    stripped = true
                    break
                }
            }
        }

        // Buang kata penutup ringan
        val tailWords = listOf(" dong", " ya", " yah", " aja", " saja", " sekarang", " tuan", " jarvis")
        stripped = true
        while (stripped) {
            stripped = false
            for (w in tailWords) {
                if (text.endsWith(w)) {
                    text = text.removeSuffix(w).trim()
                    stripped = true
                    break
                }
            }
        }

        if (text.isEmpty()) return null

        // 1. AUTO SCROLL OFF (cek duluan supaya tidak ketukar "matikan HP / senter")
        val hasScrollWord = text.contains("scroll") ||
            text.contains("skrol") ||
            text.contains("scrol") ||
            text.contains("sekrol") ||
            text.contains("geser otomatis") ||
            text.contains("lanjut otomatis")

        val isOffVerb = text.contains("matikan") ||
            text.contains("nonaktifkan") ||
            text.contains("hentikan") ||
            text.contains("berhenti") ||
            text.contains("stop") ||
            text.contains("tutup") ||
            text.contains("cukup") ||
            text.contains("batal") ||
            text.contains("off")

        if (hasScrollWord && isOffVerb) {
            return MediaCommand(ActionType.AUTO_SCROLL_OFF)
        }

        // 2. AUTO SCROLL ON (Mode Deteksi Habis vs Mode Timer N Detik)
        val hasAutoWord = text.contains("auto") ||
            text.contains("oto") ||
            text.contains("otomatis") ||
            text.contains("sendiri")

        if (hasScrollWord && hasAutoWord) {
            val sec = extractDurationSeconds(text)
            return if (sec != null) {
                MediaCommand(ActionType.AUTO_SCROLL_TIMER, timerSeconds = sec)
            } else {
                MediaCommand(ActionType.AUTO_SCROLL_SMART)
            }
        }

        // Pola timer tanpa kata "auto", mis. "scroll setiap 15 detik"
        if (hasScrollWord && (text.contains("setiap") || text.contains("tiap"))) {
            val sec = extractDurationSeconds(text)
            if (sec != null) {
                return MediaCommand(ActionType.AUTO_SCROLL_TIMER, timerSeconds = sec)
            }
        }

        // 3. NAVIGASI SISTEM
        if (text == "kembali" || text == "tombol kembali" || text == "pencet kembali" || text == "back") {
            return MediaCommand(ActionType.NAV_BACK)
        }

        if (text == "recent" || text == "recents" ||
            text == "buka recent" || text == "aplikasi terbaru" ||
            text == "riwayat aplikasi" || text == "buka riwayat" ||
            text == "daftar aplikasi"
        ) {
            return MediaCommand(ActionType.NAV_RECENTS)
        }

        if (text == "notifikasi" || text == "buka notifikasi" ||
            text == "tarik notifikasi" || text == "panel notifikasi" ||
            text == "lihat notifikasi" || text == "buka notif" || text == "notif"
        ) {
            return MediaCommand(ActionType.NAV_NOTIFICATIONS)
        }

        // 4. BUKA KOMENTAR
        if (text == "komentar" || text == "komen" ||
            text == "buka komentar" || text == "buka komen" ||
            text == "lihat komentar" || text == "lihat komen"
        ) {
            return MediaCommand(ActionType.OPEN_COMMENTS)
        }

        // 5. PLAY / PAUSE (cek sebelum "lanjut" supaya "lanjut video" / "lanjutkan" tidak dianggap scroll)
        val playPausePhrases = setOf(
            "jeda", "jeda video", "pause", "paus", "pos", "stop video",
            "berhenti video", "berhentikan video", "berhenti sebentar",
            "putar", "putar video", "play", "play video", "plei",
            "lanjut video", "lanjutkan video", "lanjutkan", "mulai video"
        )
        if (text in playPausePhrases) {
            return MediaCommand(ActionType.TOGGLE_PLAY_PAUSE)
        }

        // 6. LIKE (Double Tap)
        val likePhrases = setOf(
            "like", "laik", "layk", "kasih like", "pencet like", "tap like",
            "klik like", "suka", "kasih suka", "pencet suka", "love", "kasih love"
        )
        if (text in likePhrases) {
            return MediaCommand(ActionType.DOUBLE_TAP_LIKE)
        }

        // 7. SCROLL KE VIDEO SEBELUMNYA (Swipe Bawah)
        val prevPhrases = setOf(
            "balik", "sebelumnya", "video sebelumnya", "scroll atas", "skrol atas",
            "scrol atas", "sekrol atas", "scroll ke atas", "geser atas", "geser ke atas",
            "ke atas", "atas", "mundur", "previous", "prev"
        )
        if (text in prevPhrases) {
            return MediaCommand(ActionType.SCROLL_PREV)
        }

        // 8. SCROLL KE VIDEO BERIKUTNYA (Swipe Atas)
        val nextPhrases = setOf(
            "scroll", "skrol", "scrol", "sekrol", "lanjut", "next", "berikutnya",
            "video berikutnya", "video selanjutnya", "selanjutnya", "geser",
            "scroll bawah", "skrol bawah", "scrol bawah", "scroll ke bawah",
            "geser bawah", "geser ke bawah", "ke bawah", "bawah"
        )
        if (text in nextPhrases) {
            return MediaCommand(ActionType.SCROLL_NEXT)
        }

        return null
    }

    private fun extractDurationSeconds(text: String): Int? {
        // Cek format angka: "15 detik", "1 menit", "20 dtk"
        val secRegex = Regex("""(\d{1,3})\s*(detik|dtk|sec|s)\b""")
        secRegex.find(text)?.let { m ->
            val v = m.groupValues[1].toIntOrNull()
            if (v != null && v > 0) return v.coerceIn(5, 180)
        }

        val minRegex = Regex("""(\d{1,2})\s*(menit|mnt)\b""")
        minRegex.find(text)?.let { m ->
            val v = m.groupValues[1].toIntOrNull()
            if (v != null && v > 0) return (v * 60).coerceIn(5, 180)
        }

        // Cek format teks angka Indonesia yang sering dihasilkan STT
        val spokenMap = listOf(
            "empat puluh lima detik" to 45,
            "tiga puluh detik" to 30,
            "dua puluh lima detik" to 25,
            "dua puluh detik" to 20,
            "lima belas detik" to 15,
            "dua belas detik" to 12,
            "sepuluh detik" to 10,
            "delapan detik" to 8,
            "tujuh detik" to 7,
            "enam detik" to 6,
            "lima detik" to 5,
            "setengah menit" to 30,
            "satu menit" to 60,
            "dua menit" to 120,
            "tiga menit" to 180
        )
        for ((phrase, sec) in spokenMap) {
            if (text.contains(phrase)) return sec
        }

        return null
    }
}
