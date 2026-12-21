package com.jarvis.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object LaptopBridge {

    private const val PREFS_NAME = "jarvis_laptop_bridge"
    private const val KEY_IP = "laptop_ip"
    private const val KEY_MAC = "laptop_mac"
    private const val KEY_PORT = "laptop_port"
    private const val KEY_DISCOVERY_PORT = "discovery_port"
    private const val KEY_PIN = "laptop_pin"
    private const val KEY_HOSTNAME = "laptop_hostname"

    private const val DEFAULT_PORT = 8765
    private const val DEFAULT_DISCOVERY_PORT = 8766
    private const val DISCOVERY_MAGIC = "JARVIS_DESKTOP_DISCOVER"

    private val ID_LOCALE = Locale("id", "ID")
    private val mainHandler = Handler(Looper.getMainLooper())

    private val EXCLUDE_REGEX = Regex("""\b(terjemah|translate|arti kata)\b""")
    private val LAPTOP_WORD_REGEX = Regex("""\b(laptop|komputer|notebook|pc|windows)\b""")
    private val OPEN_MENU_REGEX = Regex("""\b(menu|panel|setting|pengaturan|pairing|sambungan|koneksi)\b""")
    private val WAKE_VERB_REGEX = Regex("""\b(hidupkan|hidupin|nyalakan|nyalain|bangunkan|bangunin|wake|on)\b""")
    private val AUDIO_WORD_REGEX = Regex("""\b(volume|suara|mute|bisukan|senter)\b""")
    private val RING_REGEX = Regex(
        """\b(?:bunyikan|ping)\s+(?:laptop|komputer|notebook|pc)\b|\b(?:cari|dimana|di\s+mana)\s+(?:laptop|komputer|notebook|pc)(?:\s+(?:gw|gua|aku|saya|ku))?\s*$"""
    )
    private val PULL_FILE_REGEX = Regex("""\b(ambil|download|unduh|terima)\b.*\b(file|berkas|dokumen)\b""")
    private val PULL_CLIP_REGEX = Regex("""\b(ambil|baca|tarik|salin)\b.*\b(salinan|clipboard|tempelan)\b""")
    private val SEND_URL_REGEX = Regex("""\b(kirim|buka|lempar)\b.*\b(link|tautan|url)\b""")
    private val SEND_CLIP_REGEX = Regex("""\b(kirim|lempar|sinkron(?:kan)?)\b.*\b(salinan|clipboard|tempelan|teks)\b""")
    private val STATUS_REGEX = Regex("""\b(status|baterai|batre|batrai|ram|cek|info|kondisi)\b""")
    private val URL_EXTRACT_REGEX = Regex("""https?://[^\s<>"'\)]+""", RegexOption.IGNORE_CASE)
    private val LEADING_WAKE_REGEX = Regex(
        """^\s*(?:(?:halo|hallo|hai|hey|hei|oke|ok|ya)[,.:;\s]+)?(?:bangun[,.:;\s]+)?(?:jarvis|friday)[,.:;\-\s]*""",
        RegexOption.IGNORE_CASE
    )

    data class LaptopConfig(
        val ip: String,
        val mac: String,
        val port: Int = DEFAULT_PORT,
        val discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
        val pin: String,
        val hostname: String = ""
    ) {
        val isHttpReady: Boolean get() = ip.isNotBlank() && pin.length == 6
        val isWolReady: Boolean get() = mac.replace(Regex("[:\\-\\s]"), "").length == 12
    }

    data class DiscoveredLaptop(
        val hostname: String,
        val ip: String,
        val port: Int,
        val mac: String
    )

    data class QueuedFile(
        val id: String,
        val name: String,
        val size: Long,
        val addedAt: String
    )

    enum class CommandKind {
        OPEN_MENU,
        WAKE_WOL,
        STATUS,
        RING,
        SEND_CLIPBOARD,
        PULL_CLIPBOARD,
        SEND_URL,
        PULL_LATEST_FILE,
        REMOTE_COMMAND
    }

    fun loadConfig(context: Context): LaptopConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return LaptopConfig(
            ip = p.getString(KEY_IP, "").orEmpty().trim(),
            mac = p.getString(KEY_MAC, "").orEmpty().trim().uppercase(Locale.ROOT),
            port = p.getInt(KEY_PORT, DEFAULT_PORT),
            discoveryPort = p.getInt(KEY_DISCOVERY_PORT, DEFAULT_DISCOVERY_PORT),
            pin = p.getString(KEY_PIN, "").orEmpty().trim(),
            hostname = p.getString(KEY_HOSTNAME, "").orEmpty().trim()
        )
    }

    fun saveConfig(context: Context, cfg: LaptopConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_IP, cfg.ip.trim())
            .putString(KEY_MAC, cfg.mac.trim().uppercase(Locale.ROOT))
            .putInt(KEY_PORT, if (cfg.port in 1..65535) cfg.port else DEFAULT_PORT)
            .putInt(KEY_DISCOVERY_PORT, if (cfg.discoveryPort in 1..65535) cfg.discoveryPort else DEFAULT_DISCOVERY_PORT)
            .putString(KEY_PIN, cfg.pin.trim())
            .putString(KEY_HOSTNAME, cfg.hostname.trim())
            .apply()
    }

    // ==================== PARSER PERINTAH SUARA ====================

    fun parseCommandKind(rawLower: String): CommandKind? {
        val lower = rawLower.lowercase(ID_LOCALE).trim()
        if (lower.isEmpty() || EXCLUDE_REGEX.containsMatchIn(lower)) return null
        if (!LAPTOP_WORD_REGEX.containsMatchIn(lower)) return null

        if (OPEN_MENU_REGEX.containsMatchIn(lower) && !lower.contains("di laptop") && !lower.contains("di pc")) {
            return CommandKind.OPEN_MENU
        }
        if (RING_REGEX.containsMatchIn(lower)) {
            return CommandKind.RING
        }
        if (PULL_FILE_REGEX.containsMatchIn(lower)) {
            return CommandKind.PULL_LATEST_FILE
        }
        if (PULL_CLIP_REGEX.containsMatchIn(lower)) {
            return CommandKind.PULL_CLIPBOARD
        }
        if (SEND_URL_REGEX.containsMatchIn(lower)) {
            return CommandKind.SEND_URL
        }
        if (SEND_CLIP_REGEX.containsMatchIn(lower)) {
            return CommandKind.SEND_CLIPBOARD
        }
        if (WAKE_VERB_REGEX.containsMatchIn(lower) && !AUDIO_WORD_REGEX.containsMatchIn(lower)) {
            return CommandKind.WAKE_WOL
        }
        if (STATUS_REGEX.containsMatchIn(lower) && !lower.startsWith("buka ")) {
            return CommandKind.STATUS
        }
        return CommandKind.REMOTE_COMMAND
    }

    fun isLaptopCommand(rawLower: String): Boolean = parseCommandKind(rawLower) != null

    fun extractRemoteCommand(rawText: String): String {
        var cmd = rawText.trim().replace(LEADING_WAKE_REGEX, "").trim()
        val lower = cmd.lowercase(ID_LOCALE)
        cmd = cmd
            .replace(Regex("""\b(?:di|ke|dari|lewat|pada)\s+(?:laptop|komputer|notebook|pc|windows)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (lower.contains("volume") || lower.contains("suara") || lower.contains("mute") || lower.contains("bisukan")) {
            cmd = cmd
                .replace(Regex("""\b(?:laptop|komputer|notebook|pc)\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
        return cmd.ifEmpty { rawText.trim() }
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: (String) -> Unit,
        onOpenMenu: (focusAction: String?) -> Unit
    ): Boolean {
        val kind = parseCommandKind(rawText) ?: return false
        val appCtx = context.applicationContext
        val cfg = loadConfig(appCtx)

        when (kind) {
            CommandKind.OPEN_MENU -> {
                onOpenMenu(null)
                return true
            }
            CommandKind.WAKE_WOL -> {
                if (!cfg.isWolReady) {
                    onSpeak("Alamat MAC laptop belum diisi. Membuka pengaturan laptop.")
                    onOpenMenu(null)
                    return true
                }
                sendWakeOnLan(appCtx, cfg.mac, cfg.ip) { ok, msg ->
                    onSpeak(msg)
                }
                return true
            }
            CommandKind.STATUS -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur. Buka menu laptop dulu.")
                    return true
                }
                fetchStatus(cfg) { ok, summary ->
                    onSpeak(summary)
                }
                return true
            }
            CommandKind.RING -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur.")
                    return true
                }
                ringLaptop(cfg) { _, msg -> onSpeak(msg) }
                return true
            }
            CommandKind.SEND_CLIPBOARD -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur.")
                    return true
                }
                val clip = AntiScamAnalyzer.readClipboardText(appCtx)
                if (clip == null) {
                    onOpenMenu("send_clipboard")
                    return true
                }
                sendClipboard(cfg, clip) { _, msg -> onSpeak(msg) }
                return true
            }
            CommandKind.SEND_URL -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur.")
                    return true
                }
                val inlineUrl = URL_EXTRACT_REGEX.find(rawText)?.value
                if (inlineUrl != null) {
                    openUrlOnLaptop(cfg, inlineUrl) { _, msg -> onSpeak(msg) }
                    return true
                }
                val clip = AntiScamAnalyzer.readClipboardText(appCtx)
                val clipUrl = clip?.let { URL_EXTRACT_REGEX.find(it)?.value }
                if (clipUrl != null) {
                    openUrlOnLaptop(cfg, clipUrl) { _, msg -> onSpeak(msg) }
                    return true
                }
                onOpenMenu("send_url")
                return true
            }
            CommandKind.PULL_CLIPBOARD -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur.")
                    return true
                }
                fetchClipboard(cfg) { ok, content ->
                    if (ok && content.isNotEmpty()) {
                        try {
                            val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Dari Laptop", content))
                            val preview = if (content.length > 70) content.take(70) + "..." else content
                            onSpeak("Salinan dari laptop sudah masuk ke clipboard HP: $preview")
                        } catch (_: Exception) {
                            onSpeak("Isi clipboard laptop: $content")
                        }
                    } else {
                        onSpeak(content.ifEmpty { "Clipboard laptop kosong." })
                    }
                }
                return true
            }
            CommandKind.PULL_LATEST_FILE -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur.")
                    return true
                }
                listOutgoingFiles(cfg) { ok, files, err ->
                    if (!ok) {
                        onSpeak(err)
                    } else if (files.isEmpty()) {
                        onSpeak("Belum ada file yang disiapkan di laptop.")
                    } else {
                        val latest = files[0]
                        downloadFileToDownloads(appCtx, cfg, latest) { _, msg -> onSpeak(msg) }
                    }
                }
                return true
            }
            CommandKind.REMOTE_COMMAND -> {
                if (!cfg.isHttpReady) {
                    onSpeak("IP dan PIN laptop belum diatur. Buka menu laptop dulu.")
                    return true
                }
                val cleanCmd = extractRemoteCommand(rawText)
                sendCommand(cfg, cleanCmd) { _, reply -> onSpeak(reply) }
                return true
            }
        }
    }

    // ==================== WAKE-ON-LAN (Wi-Fi / WoWLAN) ====================

    fun sendWakeOnLan(
        context: Context,
        macRaw: String,
        targetIp: String,
        onDone: (Boolean, String) -> Unit
    ) {
        val hex = macRaw.replace(Regex("[:\\-\\s]"), "").uppercase(Locale.ROOT)
        if (!Regex("^[0-9A-F]{12}$").matches(hex)) {
            postResult(onDone, false, "Format alamat MAC tidak valid. Contoh: AA:BB:CC:DD:EE:FF.")
            return
        }
        val macBytes = ByteArray(6) { idx ->
            hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
        val packetBytes = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packetBytes[i] = 0xFF.toByte()
        for (i in 1..16) System.arraycopy(macBytes, 0, packetBytes, i * 6, 6)

        val targets = linkedSetOf("255.255.255.255")
        val ipParts = targetIp.trim().split(".")
        if (ipParts.size == 4 && ipParts.all { it.toIntOrNull() in 0..255 }) {
            targets.add("${ipParts[0]}.${ipParts[1]}.${ipParts[2]}.255")
            targets.add(targetIp.trim())
        }
        getLocalBroadcastAddresses().forEach { targets.add(it) }

        Thread {
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    repeat(3) {
                        for (host in targets) {
                            val addr = InetAddress.getByName(host)
                            for (port in intArrayOf(9, 7)) {
                                socket.send(DatagramPacket(packetBytes, packetBytes.size, addr, port))
                            }
                        }
                        Thread.sleep(120L)
                    }
                }
                postResult(
                    onDone,
                    true,
                    "Sinyal bangun sudah dikirim ke laptop. Jika laptop mendukung WoWLAN dan dalam mode sleep, layar akan menyala sebentar lagi."
                )
            } catch (e: Exception) {
                postResult(onDone, false, "Gagal mengirim sinyal bangun: ${e.message}")
            }
        }.start()
    }

    // ==================== AUTO-DISCOVERY UDP ====================

    fun discoverOnWifi(
        discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
        onDone: (List<DiscoveredLaptop>) -> Unit
    ) {
        Thread {
            val found = LinkedHashMap<String, DiscoveredLaptop>()
            val probe = DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
            val targets = linkedSetOf("255.255.255.255")
            getLocalBroadcastAddresses().forEach { targets.add(it) }

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 1200
                }
                for (host in targets) {
                    try {
                        val addr = InetAddress.getByName(host)
                        socket.send(DatagramPacket(probe, probe.size, addr, discoveryPort))
                    } catch (_: Exception) {
                    }
                }
                val buf = ByteArray(1024)
                val deadline = System.currentTimeMillis() + 2200L
                while (System.currentTimeMillis() < deadline && found.size < 5) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                        val raw = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val json = JSONObject(raw)
                        if (json.optString("app") == "JarvisDesktop") {
                            val ip = json.optString("ip").ifBlank { pkt.address.hostAddress.orEmpty() }
                            if (ip.isNotBlank()) {
                                found[ip] = DiscoveredLaptop(
                                    hostname = json.optString("hostname", "Laptop"),
                                    ip = ip,
                                    port = json.optInt("port", DEFAULT_PORT),
                                    mac = json.optString("mac", "")
                                )
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
            val list = found.values.toList()
            mainHandler.post { onDone(list) }
        }.start()
    }

    private fun getLocalBroadcastAddresses(): List<String> {
        val out = mutableListOf<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    val bcast = ia.broadcast
                    if (addr is Inet4Address && bcast is Inet4Address) {
                        bcast.hostAddress?.let { out.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    // ==================== HTTP API CLIENT ====================

    fun testConnection(cfg: LaptopConfig, onDone: (Boolean, String) -> Unit) {
        fetchStatus(cfg, onDone)
    }

    fun fetchStatus(cfg: LaptopConfig, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = httpJsonRequest(cfg, "GET", "/api/status", null)
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            val j = res.json ?: JSONObject()
            val host = j.optString("hostname", "Laptop")
            val bat = if (j.isNull("battery_percent")) null else j.optInt("battery_percent")
            val charging = j.optBoolean("charging", false)
            val ram = if (j.isNull("ram_percent")) null else j.optInt("ram_percent")
            val parts = mutableListOf("Terhubung ke $host.")
            if (bat != null) {
                parts.add(if (charging) "Baterai $bat persen dan sedang diisi daya." else "Baterai $bat persen.")
            }
            if (ram != null) {
                parts.add("Pemakaian RAM $ram persen.")
            }
            postResult(onDone, true, parts.joinToString(" "))
        }.start()
    }

    fun sendCommand(cfg: LaptopConfig, commandText: String, onDone: (Boolean, String) -> Unit) {
        Thread {
            val body = JSONObject().put("text", commandText)
            val res = httpJsonRequest(cfg, "POST", "/api/command", body)
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            val reply = res.json?.optString("reply").orEmpty().ifBlank { "Perintah dikirim ke laptop." }
            postResult(onDone, true, reply)
        }.start()
    }

    fun sendClipboard(cfg: LaptopConfig, content: String, onDone: (Boolean, String) -> Unit) {
        Thread {
            val body = JSONObject().put("text", content)
            val res = httpJsonRequest(cfg, "POST", "/api/clipboard", body)
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            postResult(onDone, true, "Salinan berhasil dikirim ke clipboard laptop.")
        }.start()
    }

    fun fetchClipboard(cfg: LaptopConfig, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = httpJsonRequest(cfg, "GET", "/api/clipboard", null)
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            val clip = res.json?.optString("text").orEmpty()
            postResult(onDone, true, clip)
        }.start()
    }

    fun openUrlOnLaptop(cfg: LaptopConfig, urlStr: String, onDone: (Boolean, String) -> Unit) {
        Thread {
            val body = JSONObject().put("url", urlStr)
            val res = httpJsonRequest(cfg, "POST", "/api/open_url", body)
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            postResult(onDone, true, "Link berhasil dibuka di browser laptop.")
        }.start()
    }

    fun ringLaptop(cfg: LaptopConfig, onDone: (Boolean, String) -> Unit) {
        Thread {
            val res = httpJsonRequest(cfg, "POST", "/api/ring", JSONObject())
            if (!res.ok) {
                postResult(onDone, false, res.error)
                return@Thread
            }
            postResult(onDone, true, "Laptop sedang dibunyikan.")
        }.start()
    }

    fun uploadFile(
        context: Context,
        cfg: LaptopConfig,
        uri: Uri,
        onDone: (Boolean, String) -> Unit
    ) {
        Thread {
            val fileName = resolveDisplayName(context, uri)
            val encodedName = URLEncoder.encode(fileName, "UTF-8")
            var conn: HttpURLConnection? = null
            try {
                val url = URL("http://${cfg.ip}:${cfg.port}/api/upload")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 5000
                    readTimeout = 30000
                    setChunkedStreamingMode(65536)
                    setRequestProperty("X-Jarvis-Pin", cfg.pin)
                    setRequestProperty("X-Filename", encodedName)
                    setRequestProperty("Content-Type", "application/octet-stream")
                }
                val input = context.contentResolver.openInputStream(uri)
                    ?: run {
                        postResult(onDone, false, "File tidak bisa dibaca dari HP.")
                        return@Thread
                    }
                input.use { stream ->
                    conn.outputStream.use { out ->
                        val buffer = ByteArray(16384)
                        while (true) {
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                }
                val code = conn.responseCode
                val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code in 200..299) {
                    val savedName = try {
                        JSONObject(respText).optString("filename", fileName)
                    } catch (_: Exception) {
                        fileName
                    }
                    postResult(onDone, true, "File $savedName terkirim ke Downloads/JarvisReceived di laptop.")
                } else {
                    postResult(onDone, false, parseErrorMessage(code, respText))
                }
            } catch (_: Exception) {
                postResult(onDone, false, "Gagal mengirim file. Pastikan laptop menyala dan satu Wi-Fi.")
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    fun listOutgoingFiles(
        cfg: LaptopConfig,
        onDone: (Boolean, List<QueuedFile>, String) -> Unit
    ) {
        Thread {
            val res = httpJsonRequest(cfg, "GET", "/api/outgoing", null)
            if (!res.ok) {
                mainHandler.post { onDone(false, emptyList(), res.error) }
                return@Thread
            }
            val arr = res.json?.optJSONArray("files") ?: JSONArray()
            val list = mutableListOf<QueuedFile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    QueuedFile(
                        id = obj.optString("id"),
                        name = obj.optString("name", "file"),
                        size = obj.optLong("size", 0L),
                        addedAt = obj.optString("added_at", "")
                    )
                )
            }
            mainHandler.post { onDone(true, list, "") }
        }.start()
    }

    fun downloadFileToDownloads(
        context: Context,
        cfg: LaptopConfig,
        item: QueuedFile,
        onDone: (Boolean, String) -> Unit
    ) {
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("http://${cfg.ip}:${cfg.port}/api/outgoing/${item.id}")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 30000
                    setRequestProperty("X-Jarvis-Pin", cfg.pin)
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val errText = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    postResult(onDone, false, parseErrorMessage(code, errText))
                    return@Thread
                }

                val safeName = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file_laptop" }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/JarvisLaptop")
                    }
                    val destUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: run {
                            postResult(onDone, false, "Gagal membuat file tujuan di Downloads.")
                            return@Thread
                        }
                    BufferedInputStream(conn.inputStream).use { input ->
                        resolver.openOutputStream(destUri)?.use { out ->
                            input.copyTo(out, 16384)
                        } ?: run {
                            postResult(onDone, false, "Gagal menulis file di HP.")
                            return@Thread
                        }
                    }
                    postResult(onDone, true, "File $safeName disimpan di Downloads/JarvisLaptop.")
                } else {
                    val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "JarvisLaptop")
                    dir.mkdirs()
                    val dest = File(dir, safeName)
                    BufferedInputStream(conn.inputStream).use { input ->
                        FileOutputStream(dest).use { out ->
                            input.copyTo(out, 16384)
                        }
                    }
                    postResult(onDone, true, "File $safeName disimpan di folder JarvisLaptop.")
                }
            } catch (_: Exception) {
                postResult(onDone, false, "Gagal mengunduh file dari laptop.")
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    private data class HttpResp(val ok: Boolean, val json: JSONObject?, val error: String)

    private fun httpJsonRequest(
        cfg: LaptopConfig,
        method: String,
        path: String,
        body: JSONObject?
    ): HttpResp {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://${cfg.ip}:${cfg.port}$path")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 4500
                readTimeout = 13000
                setRequestProperty("X-Jarvis-Pin", cfg.pin)
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (body != null) {
                val rawBytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(rawBytes) }
            }
            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code in 200..299) {
                HttpResp(true, if (raw.isNotBlank()) JSONObject(raw) else JSONObject(), "")
            } else {
                HttpResp(false, null, parseErrorMessage(code, raw))
            }
        } catch (_: Exception) {
            HttpResp(false, null, "Tidak bisa terhubung ke laptop. Pastikan JarvisDesktop aktif dan satu Wi-Fi.")
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseErrorMessage(code: Int, rawBody: String): String {
        if (code == 401) return "PIN laptop salah. Cek menu Info Sambungan HP di laptop."
        return try {
            JSONObject(rawBody).optString("error").ifBlank { "Error server laptop ($code)." }
        } catch (_: Exception) {
            "Error server laptop ($code)."
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "file_dari_hp"
    }

    private fun postResult(cb: (Boolean, String) -> Unit, ok: Boolean, msg: String) {
        mainHandler.post { cb(ok, msg) }
    }
}
