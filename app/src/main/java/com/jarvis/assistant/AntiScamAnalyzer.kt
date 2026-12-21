package com.jarvis.assistant

import android.content.ClipboardManager
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import java.net.IDN
import java.net.URI
import java.util.ArrayDeque
import java.util.Locale

object AntiScamAnalyzer {

    private val ID_LOCALE = Locale("id", "ID")
    private const val MAX_URLS_TO_CHECK = 10
    private const val MAX_SCORE = 100

    private val EXCLUDE_REGEX = Regex("""\b(terjemah|translate|arti kata|perangkat keluarga|family finder)\b""")
    private val ACTION_VERB_REGEX = Regex("""\b(cek|analisis|analisa|scan|pindai|periksa|deteksi|buka|amankah|aman|bahaya)\b""")
    private val SCAM_CONTEXT_REGEX = Regex(
        """\b(anti[\s-]?scam|scam|penipuan|penipu|phishing|palsu|link|tautan|url|apk|clipboard|salinan|tempelan)\b"""
    )
    private val OPEN_MENU_REGEX = Regex("""\b(buka|menu|tampilkan|halaman|setting|atur)\b""")
    private val SCREEN_CONTEXT_REGEX = Regex("""\b(layar ini|halaman ini|pesan ini|chat ini|di layar|notif ini)\b""")

    private val URL_REGEX = Regex(
        """(?:https?://[^\s<>"'\]\)]+)|(?:(?<![@\w.-])(?:[a-zA-Z0-9-]+\.)+(?:[a-zA-Z]{2,15})(?::\d{1,5})?(?:/[^\s<>"'\]\)]*)?)"""
    )

    private val APK_REGEX = Regex("""\.(apk|xapk|apks)(?:$|[?#/\s"'.,;:)])""", RegexOption.IGNORE_CASE)
    private val RISKY_EXEC_REGEX = Regex("""\.(exe|bat|scr|vbs|cmd|msi)(?:$|[?#/\s"'.,;:)])""", RegexOption.IGNORE_CASE)
    private val LURE_FILE_REGEX = Regex(
        """(undangan|tilang|tagihan|bukti[\s._-]?transfer|resi|paket|katalog|daftar[\s._-]?harga|slip[\s._-]?gaji|foto[\s._-]?paket)[^\s]{0,30}\.(apk|xapk|apks|zip|rar|exe|scr)""",
        RegexOption.IGNORE_CASE
    )

    private val SENSITIVE_DATA_REGEX = Regex(
        """\b(otp|kode\s+verifikasi|kode\s+masuk|kode\s+rahasia|kode\s+keamanan|pin|m-?pin|cvv|cvc|password|kata\s+sandi|passcode|seed\s+phrase|frasa\s+pemulihan)\b"""
    )
    private val REQUEST_VERB_REGEX = Regex(
        """\b(kirim|kirimkan|berikan|sebut|sebutkan|masukkan|input|isi|share|bagikan|foto|screenshot|ss|balas|infokan|serahkan|ketik)\b"""
    )

    private val ACCOUNT_THREAT_REGEX = Regex(
        """\b(akun|rekening|kartu|nomor|whatsapp|wa|e-?wallet|dompet)\b.{0,40}\b(diblokir|blokir|ditutup|dibekukan|beku|dinonaktifkan|nonaktif|disuspend|suspend|ditangguhkan|diretas|disadap|kena\s+masalah)\b"""
    )
    private val AUTHORITY_PRESSURE_REGEX = Regex(
        """\b(surat\s+tilang|tilang\s+elektronik|e-?tilang|denda|pihak\s+berwajib|kepolisian|somasi|hukum|pengadilan|pajak\s+tertunggak)\b"""
    )
    private val URGENCY_REGEX = Regex(
        """\b(segera|sekarang\s+juga|cepat|dalam\s+\d+\s*(jam|menit)|kesempatan\s+terakhir|hari\s+ini\s+terakhir|batas\s+waktu|maksimal\s+hari\s+ini|jika\s+tidak\s+segera|otomatis\s+hangus|hangus\s+dalam)\b"""
    )
    private val PRIZE_LURE_REGEX = Regex(
        """\b(selamat\b.{0,35}\b(menang|terpilih|mendapatkan|hadiah|pemenang)|hadiah\s+uang|saldo\s+gratis|dana\s+kaget|undian\s+berhadiah|jackpot|voucher\s+gratis|uang\s+tunai\s+rp|transfer\s+biaya\s+admin|biaya\s+pencairan|pajak\s+hadiah)\b"""
    )
    private val JOB_SCAM_REGEX = Regex(
        """\b(kerja\s+(paruh\s+waktu|sampingan|online|dari\s+rumah)|tugas\s+harian|like\s*(?:&|dan)\s*(?:subscribe|follow)|penghasilan\s+harian|gaji\s+harian|komisi\s+besar|pinjaman\s+(?:cepat|tanpa\s+agunan|langsung\s+cair|bunga\s+0))\b"""
    )
    private val MOVE_CHANNEL_REGEX = Regex(
        """\b(hubungi\s+(?:wa|whatsapp|telegram|admin)|chat\s+admin|nomor\s+resmi\s+baru|transfer\s+ke\s+rekening\s+pribadi|rekening\s+penampung|deposit\s+(?:dulu|awal))\b"""
    )
    private val FAKE_OFFICIAL_DOMAIN_REGEX = Regex(
        """(^|[.-])(go-id|co-id|sch-id|ac-id|bank-?resmi|info-?resmi|cs-?resmi|bantuan-?resmi|verifikasi-?akun|ubah-?tarif|cek-?resi|cek-?paket|e-?tilang)([.-]|$)"""
    )
    private val LURE_URL_WORD_REGEX = Regex(
        """\b(login|signin|verifikasi|verify|secure|security|unlock|suspend|blocked|claim|klaim|hadiah|reward|bonus|gratis|free|refund|update|tarif|undangan|tilang|resi|kurir|paket|account|auth|bantuan|reset|confirm)\b"""
    )
    private val LEET_TARGET_WORDS = listOf(
        "bank", "login", "verify", "verifikasi", "secure", "account", "akun",
        "wallet", "dompet", "resmi", "official", "admin", "bantuan", "layanan",
        "tarif", "hadiah", "refund", "payment", "saldo", "mail"
    )
    private val MESSENGER_LINK_REGEX = Regex("""^(?:wa\.me|api\.whatsapp\.com|t\.me|telegram\.me)$""")

    private val SHORTENER_HOSTS = setOf(
        "bit.ly", "tinyurl.com", "s.id", "t.co", "cutt.ly", "rb.gy",
        "shorturl.at", "tiny.cc", "is.gd", "rebrand.ly", "ow.ly", "goo.gl",
        "lnkd.in", "shrtco.de", "s.shopee.co.id", "vt.tiktok.com", "linktr.ee"
    )

    private val SUSPICIOUS_TLDS = setOf(
        "xyz", "top", "click", "icu", "vip", "buzz", "site", "online",
        "shop", "link", "live", "info", "pw", "tk", "ml", "ga", "cf", "gq",
        "zip", "mov", "cyou", "cfd", "sbs", "rest", "mom", "monster", "quest",
        "beauty", "hair", "skin", "work", "support", "help", "lol", "cc", "ru"
    )

    private val COMMON_WEB_TLDS = setOf(
        "com", "net", "org", "id", "co", "go", "ac", "sch", "my", "me", "io",
        "app", "dev", "ly", "tv", "gg", "to", "ws", "biz", "us", "uk", "sg",
        "edu", "gov", "cloud", "page", "blog", "store", "tech", "ai"
    )

    private val IGNORED_FILE_TLDS = setOf(
        "apk", "xapk", "apks", "jpg", "jpeg", "png", "gif", "webp", "svg",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "zip", "rar",
        "7z", "mp3", "mp4", "mkv", "wav", "txt", "csv", "json", "xml",
        "kt", "java", "py", "js", "html", "css", "exe", "bat", "scr", "msi"
    )

    enum class RiskLevel(val label: String, val colorHex: String) {
        AMAN("AMAN", "#16A34A"),
        WASPADA("WASPADA", "#D97706"),
        BAHAYA("BAHAYA", "#DC2626")
    }

    enum class CommandType {
        OPEN_MENU,
        CHECK_CLIPBOARD,
        CHECK_SCREEN
    }

    data class Finding(
        val key: String,
        val label: String,
        val points: Int,
        val detail: String
    )

    data class AnalysisResult(
        val score: Int,
        val level: RiskLevel,
        val findings: List<Finding>,
        val urlsFound: List<String>,
        val summarySpeech: String,
        val summaryText: String
    )

    // ==================== PARSER PERINTAH SUARA ====================

    fun parseCommandType(rawLower: String): CommandType? {
        val lower = rawLower.lowercase(ID_LOCALE).trim()
        if (lower.isEmpty() || EXCLUDE_REGEX.containsMatchIn(lower)) return null

        val hasAction = ACTION_VERB_REGEX.containsMatchIn(lower)
        val hasScamCtx = SCAM_CONTEXT_REGEX.containsMatchIn(lower)
        val hasScreenCtx = SCREEN_CONTEXT_REGEX.containsMatchIn(lower)

        if (!hasScamCtx && !(hasAction && hasScreenCtx)) return null
        if (!hasAction && !hasScreenCtx) return null

        if (OPEN_MENU_REGEX.containsMatchIn(lower) && Regex("""\b(anti[\s-]?scam|scam|cek\s+link)\b""").containsMatchIn(lower)) {
            return CommandType.OPEN_MENU
        }
        if (hasScreenCtx) {
            return CommandType.CHECK_SCREEN
        }
        return CommandType.CHECK_CLIPBOARD
    }

    fun isAntiScamCommand(rawLower: String): Boolean = parseCommandType(rawLower) != null

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        screenTextProvider: (() -> String?)? = null,
        onSpeak: (String) -> Unit,
        onShowBanner: ((title: String, message: String) -> Unit)? = null,
        onOpenMenu: () -> Unit
    ): Boolean {
        val cmdType = parseCommandType(rawText) ?: return false
        val appCtx = context.applicationContext

        when (cmdType) {
            CommandType.OPEN_MENU -> {
                onOpenMenu()
                return true
            }
            CommandType.CHECK_SCREEN -> {
                val screenText = screenTextProvider?.invoke()?.trim().orEmpty()
                if (screenText.isEmpty()) {
                    onSpeak("Teks di layar belum bisa dibaca. Pastikan aksesibilitas aktif atau tempel pesannya di menu Anti-Scam.")
                    return true
                }
                val result = analyze(screenText)
                onShowBanner?.invoke("Anti-Scam: ${result.level.label} (${result.score}/100)", result.summarySpeech)
                onSpeak("Hasil analisis layar. ${result.summarySpeech}")
                return true
            }
            CommandType.CHECK_CLIPBOARD -> {
                val clipResult = analyzeClipboard(appCtx)
                if (clipResult != null) {
                    onShowBanner?.invoke("Anti-Scam: ${clipResult.level.label} (${clipResult.score}/100)", clipResult.summarySpeech)
                    onSpeak("Hasil cek salinan. ${clipResult.summarySpeech}")
                    return true
                }
                val fallbackScreen = screenTextProvider?.invoke()?.trim().orEmpty()
                if (fallbackScreen.isNotEmpty()) {
                    val result = analyze(fallbackScreen)
                    onShowBanner?.invoke("Anti-Scam: ${result.level.label} (${result.score}/100)", result.summarySpeech)
                    onSpeak("Clipboard tidak terbaca dari latar belakang, jadi saya cek layar yang aktif. ${result.summarySpeech}")
                    return true
                }
                onSpeak("Belum ada teks yang disalin atau terbaca. Salin dulu link atau pesan yang mau dicek, lalu buka menu Anti-Scam.")
                return true
            }
        }
    }

    // ==================== BACA CLIPBOARD & LAYAR ====================

    fun readClipboardText(context: Context): String? {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            if (!cm.hasPrimaryClip()) return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun analyzeClipboard(context: Context): AnalysisResult? {
        val text = readClipboardText(context) ?: return null
        return analyze(text)
    }

    /**
     * Mengambil teks yang terlihat dari root AccessibilityService (aman: melewati kolom sandi).
     */
    fun extractVisibleText(root: AccessibilityNodeInfo?, maxNodes: Int = 250, maxChars: Int = 6000): String {
        if (root == null) return ""
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val parts = mutableListOf<String>()
        var totalChars = 0
        var visited = 0
        var lastLine = ""

        queue.addLast(root)
        while (queue.isNotEmpty() && visited < maxNodes && totalChars < maxChars) {
            val node = queue.removeFirst()
            visited++
            if (node.isPassword) continue

            val text = node.text?.toString()?.trim().orEmpty()
            if (text.length >= 2 && text != lastLine) {
                parts.add(text)
                totalChars += text.length + 1
                lastLine = text
            }

            val count = node.childCount
            for (i in 0 until count) {
                node.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return parts.joinToString("\n")
    }

    // ==================== MESIN ANALISIS OFFLINE ====================

    fun analyze(rawInput: String): AnalysisResult {
        val text = rawInput.trim()
        if (text.isEmpty()) {
            return AnalysisResult(
                score = 0,
                level = RiskLevel.AMAN,
                findings = emptyList(),
                urlsFound = emptyList(),
                summarySpeech = "Tidak ada teks untuk dianalisis.",
                summaryText = "Masukkan atau tempel teks / tautan terlebih dahulu."
            )
        }

        val lower = text.lowercase(ID_LOCALE)
        val findingsMap = LinkedHashMap<String, Finding>()

        fun addFinding(key: String, label: String, points: Int, detail: String) {
            val existing = findingsMap[key]
            if (existing == null || points > existing.points) {
                findingsMap[key] = Finding(key = key, label = label, points = points, detail = detail)
            }
        }

        // 1. Cek file berbahaya (.apk dan eksekutabel)
        if (APK_REGEX.containsMatchIn(lower)) {
            addFinding(
                "file_apk",
                "File aplikasi (.apk)",
                55,
                "Terdapat penyebutan file instalasi APK. Jangan pasang APK dari pesan atau pengirim tidak dikenal."
            )
        } else if (RISKY_EXEC_REGEX.containsMatchIn(lower)) {
            addFinding(
                "file_exec",
                "File eksekutabel berisiko",
                45,
                "Ada ekstensi file berbahaya (.exe/.bat/.scr) yang rawan membawa program jahat."
            )
        }
        if (LURE_FILE_REGEX.containsMatchIn(lower)) {
            addFinding(
                "lure_filename",
                "Modus nama file jebakan",
                25,
                "File menyamar sebagai undangan, tilang, resi paket, tagihan, atau bukti transfer."
            )
        }

        // 2. Cek permintaan data rahasia (OTP / PIN / CVV / sandi)
        val hasSensitive = SENSITIVE_DATA_REGEX.containsMatchIn(lower)
        val hasRequestVerb = REQUEST_VERB_REGEX.containsMatchIn(lower)
        if (hasSensitive && hasRequestVerb) {
            addFinding(
                "ask_sensitive",
                "Meminta data rahasia (OTP/PIN/sandi)",
                45,
                "Ada ajakan mengirim, menyebut, atau mengisi OTP, PIN, CVV, atau kata sandi."
            )
        } else if (hasSensitive) {
            addFinding(
                "mention_sensitive",
                "Menyinggung data sensitif",
                20,
                "Pesan menyebut OTP, PIN, CVV, atau sandi. Jangan pernah bagikan kode rahasia ke siapa pun."
            )
        }

        // 3. Cek tekanan psikologis / ancaman akun / urgensi
        val hasThreat = ACCOUNT_THREAT_REGEX.containsMatchIn(lower)
        if (hasThreat) {
            addFinding(
                "account_threat",
                "Ancaman blokir atau peretasan akun",
                20,
                "Menggunakan ancaman akun/rekening akan diblokir atau dibekukan agar panik."
            )
        }
        if (AUTHORITY_PRESSURE_REGEX.containsMatchIn(lower)) {
            addFinding(
                "authority_pressure",
                "Menyinggung denda / tilang / hukum",
                20,
                "Modus penekanan dengan istilah denda, tilang, atau pihak berwajib."
            )
        }
        val hasUrgency = URGENCY_REGEX.containsMatchIn(lower)
        if (hasUrgency) {
            addFinding(
                "urgency",
                "Bahasa mendesak / batas waktu singkat",
                15,
                "Mendorong kamu bertindak terburu-buru tanpa sempat mengecek kebenarannya."
            )
        }

        // 4. Cek iming-iming hadiah, kerja online komisi, dan ajakan pindah chat/transfer
        val hasPrize = PRIZE_LURE_REGEX.containsMatchIn(lower)
        if (hasPrize) {
            addFinding(
                "prize_lure",
                "Iming-iming hadiah atau biaya admin",
                25,
                "Menjanjikan hadiah, saldo gratis, atau meminta biaya admin pencairan."
            )
        }
        val hasJobLure = JOB_SCAM_REGEX.containsMatchIn(lower)
        if (hasJobLure) {
            addFinding(
                "job_scam",
                "Tawaran kerja komisi / pinjaman terlalu mudah",
                25,
                "Pola penipuan tugas harian, like/subscribe berbayar, atau pinjaman instan."
            )
        }
        if (MOVE_CHANNEL_REGEX.containsMatchIn(lower)) {
            addFinding(
                "move_channel",
                "Ajakan pindah chat / rekening pribadi",
                15,
                "Mengarahkan transaksi ke chat pribadi, deposit awal, atau rekening non-resmi."
            )
        }

        // 5. Analisis semua URL yang ditemukan
        val urls = extractCandidateUrls(text)
        var hasMessengerLink = false
        for (rawUrl in urls) {
            val isExplicitHttp = rawUrl.startsWith("http://", ignoreCase = true) ||
                rawUrl.startsWith("https://", ignoreCase = true)
            val normalizedUrl = if (isExplicitHttp) rawUrl else "https://$rawUrl"

            if (rawUrl.startsWith("http://", ignoreCase = true)) {
                addFinding(
                    "http_plain",
                    "Tautan tanpa enkripsi (http://)",
                    10,
                    "Tautan tidak memakai HTTPS sehingga data yang dikirim lebih mudah disadap."
                )
            }

            if (hasUserInfoAtTrick(normalizedUrl)) {
                addFinding(
                    "at_trick",
                    "Trik simbol '@' penyamar domain",
                    40,
                    "Domain asli disembunyikan di belakang simbol '@' pada tautan: $rawUrl"
                )
            }

            val parsed = try {
                URI(normalizedUrl)
            } catch (_: Exception) {
                null
            }
            val rawHost = parsed?.host?.lowercase(Locale.ROOT).orEmpty().trimEnd('.')
            val pathAndQuery = (parsed?.path.orEmpty() + " " + parsed?.query.orEmpty()).lowercase(Locale.ROOT)
            if (rawHost.isEmpty()) continue

            if (isIpv4(rawHost)) {
                addFinding(
                    "ip_host",
                    "Tautan memakai alamat IP langsung",
                    35,
                    "Layanan resmi jarang memakai alamat angka seperti $rawHost untuk halaman login."
                )
            }

            val asciiHost = try {
                IDN.toASCII(rawHost).lowercase(Locale.ROOT)
            } catch (_: Exception) {
                rawHost
            }
            if (rawHost.any { it.code > 127 } || asciiHost.contains("xn--")) {
                addFinding(
                    "punycode",
                    "Huruf tiruan / Punycode di domain",
                    35,
                    "Domain mengandung karakter asing mirip huruf biasa untuk menyamarkan alamat asli ($rawHost)."
                )
            }

            val hostNoWww = rawHost.removePrefix("www.")
            if (MESSENGER_LINK_REGEX.matches(hostNoWww)) {
                hasMessengerLink = true
            }
            if (hostNoWww in SHORTENER_HOSTS) {
                addFinding(
                    "shortlink",
                    "Tautan pemendek (shortlink)",
                    15,
                    "Tujuan asli disembunyikan di balik pemendek link ($hostNoWww). Hati-hati sebelum membuka."
                )
            }

            val labels = hostNoWww.split(".").filter { it.isNotEmpty() }
            val tld = labels.lastOrNull().orEmpty()
            val isSuspiciousTld = tld in SUSPICIOUS_TLDS
            if (isSuspiciousTld) {
                addFinding(
                    "suspicious_tld",
                    "Akhiran domain berisiko (.$tld)",
                    25,
                    "Domain $hostNoWww memakai ekstensi .$tld yang sering dipakai situs phishing murah."
                )
            }

            if (FAKE_OFFICIAL_DOMAIN_REGEX.containsMatchIn(hostNoWww)) {
                addFinding(
                    "fake_official",
                    "Pola nama domain menyerupai resmi",
                    25,
                    "Nama domain ($hostNoWww) meniru kata layanan resmi seperti go-id, resmi, tarif, atau resi."
                )
            }

            val hyphenCount = hostNoWww.count { it == '-' }
            if (labels.size >= 4 || (hostNoWww.length >= 42 && hyphenCount >= 3)) {
                addFinding(
                    "subdomain_spam",
                    "Subdomain terlalu panjang / bertumpuk",
                    15,
                    "Struktur alamat ($hostNoWww) tidak lazim dan sering dipakai menyembunyikan domain utama."
                )
            }

            if (looksLikeLeetspeakDomain(hostNoWww)) {
                addFinding(
                    "leetspeak",
                    "Angka pengganti huruf di domain (typosquatting)",
                    20,
                    "Domain ($hostNoWww) memakai angka seperti 0/1/3/4/5 untuk meniru kata umum."
                )
            }

            val hasLureUrlWord = LURE_URL_WORD_REGEX.containsMatchIn(hostNoWww) ||
                LURE_URL_WORD_REGEX.containsMatchIn(pathAndQuery)
            if (hasLureUrlWord && (isSuspiciousTld || isIpv4(rawHost) || hyphenCount >= 2 || hostNoWww in SHORTENER_HOSTS)) {
                addFinding(
                    "url_lure_combo",
                    "Kata umpan login/hadiah di domain mencurigakan",
                    20,
                    "Tautan ($hostNoWww) menggabungkan kata sensitif dengan domain yang kurang meyakinkan."
                )
            } else if (hasLureUrlWord && rawUrl.startsWith("http://", ignoreCase = true)) {
                addFinding(
                    "url_lure_http",
                    "Halaman login/verifikasi tanpa HTTPS",
                    15,
                    "Alamat $hostNoWww memuat kata login/verifikasi tanpa enkripsi."
                )
            }
        }

        // 6. Bonus kombinasi berbahaya
        if (urls.isNotEmpty() && (hasThreat || hasUrgency || hasSensitive || hasPrize || hasJobLure)) {
            addFinding(
                "combo_url_pressure",
                "Kombinasi tautan + tekanan / iming-iming",
                15,
                "Tautan dikirim bersamaan dengan desakan waktu, ancaman, hadiah, atau permintaan data."
            )
        }
        if (hasMessengerLink && (hasPrize || hasJobLure || hasThreat)) {
            addFinding(
                "combo_messenger",
                "Tautan chat langsung dengan umpan",
                15,
                "Mengarahkan langsung ke chat WhatsApp/Telegram untuk tawaran hadiah, komisi, atau ancaman akun."
            )
        }

        val findings = findingsMap.values.sortedByDescending { it.points }
        val score = findings.sumOf { it.points }.coerceIn(0, MAX_SCORE)
        val level = when {
            score >= 55 -> RiskLevel.BAHAYA
            score >= 25 -> RiskLevel.WASPADA
            else -> RiskLevel.AMAN
        }

        val topReasons = findings.take(3).joinToString(", ") { it.label }
        val summarySpeech = when (level) {
            RiskLevel.BAHAYA ->
                "Risiko tinggi penipuan, skor $score dari 100. Terdeteksi: $topReasons. Jangan dibuka, jangan kirim OTP atau uang, dan cek dulu ke sumber resmi atau orang tepercaya."
            RiskLevel.WASPADA ->
                "Status waspada, skor $score dari 100. Terdeteksi: $topReasons. Jangan klik tautan atau beri data pribadi sebelum memastikan kebenarannya."
            RiskLevel.AMAN ->
                if (findings.isEmpty()) {
                    "Tidak ditemukan pola penipuan umum, skor 0 dari 100. Tetap hati-hati jika pengirimnya tidak dikenal."
                } else {
                    "Risiko rendah, skor $score dari 100. Catatan ringan: $topReasons. Tetap pastikan identitas pengirim sebelum percaya penuh."
                }
        }

        val summaryText = buildString {
            appendLine("Status: ${level.label} (Skor Risiko: $score/100)")
            if (urls.isNotEmpty()) {
                appendLine("Tautan terdeteksi: ${urls.joinToString(", ")}")
            }
            if (findings.isEmpty()) {
                append("• Tidak ditemukan indikator penipuan umum (analisis offline).")
            } else {
                appendLine("Temuan:")
                for (f in findings) {
                    appendLine("• [+${f.points}] ${f.label}: ${f.detail}")
                }
            }
        }.trim()

        return AnalysisResult(
            score = score,
            level = level,
            findings = findings,
            urlsFound = urls,
            summarySpeech = summarySpeech,
            summaryText = summaryText
        )
    }

    private fun extractCandidateUrls(text: String): List<String> {
        val result = LinkedHashSet<String>()
        for (match in URL_REGEX.findAll(text)) {
            if (result.size >= MAX_URLS_TO_CHECK) break
            val cleaned = match.value.trimEnd('.', ',', ';', ':', ')', ']', '}', '!', '?', '"', '\'', '>')
            if (cleaned.length < 4) continue

            val hasScheme = cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("https://", ignoreCase = true)
            if (!hasScheme) {
                val hostPart = cleaned.substringBefore('/').substringBefore('?').substringBefore(':')
                val tld = hostPart.substringAfterLast('.').lowercase(Locale.ROOT)
                if (tld in IGNORED_FILE_TLDS) continue
                val hasPath = cleaned.contains('/')
                if (tld !in SUSPICIOUS_TLDS && tld !in COMMON_WEB_TLDS && !hasPath) continue
            }
            result.add(cleaned)
        }
        return result.toList()
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size != 4) return false
        return parts.all { part ->
            val num = part.toIntOrNull()
            num != null && num in 0..255
        }
    }

    private fun hasUserInfoAtTrick(normalizedUrl: String): Boolean {
        val parsed = try {
            URI(normalizedUrl)
        } catch (_: Exception) {
            null
        }
        if (parsed?.rawUserInfo != null) return true
        val afterScheme = normalizedUrl.substringAfter("://", "")
        val authority = afterScheme.substringBefore('/').substringBefore('?')
        return authority.contains('@')
    }

    private fun looksLikeLeetspeakDomain(host: String): Boolean {
        val labels = host.split('.').dropLast(1) // periksa selain TLD
        if (labels.isEmpty()) return false
        for (label in labels) {
            if (!label.any { it.isDigit() } || !label.any { it.isLetter() }) continue
            val normalized = label
                .replace('0', 'o')
                .replace('1', 'i')
                .replace('3', 'e')
                .replace('4', 'a')
                .replace('5', 's')
                .replace('7', 't')
            if (normalized == label) continue
            if (LEET_TARGET_WORDS.any { normalized.contains(it) && !label.contains(it) }) {
                return true
            }
        }
        return false
    }
}
