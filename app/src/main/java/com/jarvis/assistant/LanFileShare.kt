package com.jarvis.assistant

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

object LanFileShare {

    private const val TAG = "LanFileShare"
    private const val PROTOCOL_VERSION = 1
    private const val DISCOVERY_PORT = 47821
    private const val TRANSFER_PORT = 47822
    private const val MAX_HEADER_BYTES = 4096
    private const val MAX_FILE_BYTES = 500L * 1024L * 1024L // 500 MB
    private const val BUFFER_SIZE = 64 * 1024

    private const val PREFS_NAME = "jarvis_lan_share_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_PAIR_CODE = "pair_code"
    private const val KEY_LAST_PEER_IP = "last_peer_ip"
    private const val KEY_LAST_PEER_NAME = "last_peer_name"
    private const val KEY_RECEIVED_INDEX = "received_index"
    private const val DEFAULT_PAIR_CODE = "4821"

    private const val CHANNEL_ID = "jarvis_file_share_channel"
    private const val NOTIF_BASE_ID = 4200

    private val FILE_SHARE_OPEN_REGEX = Regex(
        """\b(berbagi|bagikan|bagi|kirim|transfer|oper|share)\s+(sebuah\s+)?file\b"""
    )
    private val FILE_INCOMING_REGEX = Regex(
        """\b(buka|cek|lihat|tampilkan|download|unduh|simpan)\s+file(\s+(masuk|kiriman|terbaru|tadi))?\b"""
    )
    private val FILE_SEND_NOW_REGEX = Regex(
        """^(gas\s+|tolong\s+|mulai\s+)?(kirim|transfer)(\s+(file|filenya|sekarang|langsung|aja|saja|ke\s+(friday|jarvis)))*$"""
    )
    private val BLOCKED_SEND_WORDS_REGEX = Regex(
        """\b(pesan|chat|wa|whatsapp|lokasi|shareloc|maps|telepon|telpon|vc|video call|screenshot)\b"""
    )
    private val WAKE_STRIP_REGEX = Regex(
        """\b(halo|hallo|hai|hei|hey|jarvis|jarfiz|jarpis|friday|fridey|fraiday)\b"""
    )
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val UNSAFE_FILE_CHARS_REGEX = Regex("""[<>:"/\\|?*\u0000-\u001F]""")
    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()
    private val serverRunning = AtomicBoolean(false)
    private val isTransferring = AtomicBoolean(false)

    private var discoverySocket: DatagramSocket? = null
    private var tcpServerSocket: ServerSocket? = null
    private var discoveryThread: Thread? = null
    private var tcpThread: Thread? = null

    @Volatile
    var isShareScreenOpen: Boolean = false

    @Volatile
    private var selectedUri: Uri? = null

    @Volatile
    private var selectedName: String = ""

    @Volatile
    private var selectedSize: Long = -1L

    @Volatile
    private var selectedMime: String = "application/octet-stream"

    @Volatile
    private var incomingCallback: ((ReceivedFile) -> Unit)? = null

    @Volatile
    private var uiListener: UiListener? = null

    data class PeerInfo(
        val ip: String,
        val name: String,
        val port: Int
    )

    data class SelectedFileInfo(
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val mimeType: String
    )

    data class ReceivedFile(
        val id: String,
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val senderName: String,
        val localPath: String,
        val receivedAtMs: Long,
        val savedUri: String? = null
    )

    interface UiListener {
        fun onTransferProgress(percent: Int, statusText: String)
        fun onTransferFinished(success: Boolean, message: String)
        fun onIncomingUpdated()
    }

    fun setIncomingCallback(callback: ((ReceivedFile) -> Unit)?) {
        incomingCallback = callback
    }

    fun setUiListener(listener: UiListener?) {
        uiListener = listener
    }

    // ==================== PENGATURAN & PREFS ====================

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getDeviceId(context: Context): String {
        val p = prefs(context)
        val existing = p.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString().take(12)
        p.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun getPairCode(context: Context): String {
        return prefs(context).getString(KEY_PAIR_CODE, DEFAULT_PAIR_CODE)?.trim()
            ?.ifEmpty { DEFAULT_PAIR_CODE } ?: DEFAULT_PAIR_CODE
    }

    fun setPairCode(context: Context, code: String) {
        val clean = code.trim().take(24).ifEmpty { DEFAULT_PAIR_CODE }
        prefs(context).edit().putString(KEY_PAIR_CODE, clean).apply()
    }

    fun saveLastPeer(context: Context, ip: String, name: String) {
        prefs(context).edit()
            .putString(KEY_LAST_PEER_IP, ip.trim())
            .putString(KEY_LAST_PEER_NAME, name.trim())
            .apply()
    }

    fun getLastPeer(context: Context): PeerInfo? {
        val p = prefs(context)
        val ip = p.getString(KEY_LAST_PEER_IP, "")?.trim().orEmpty()
        if (ip.isEmpty() || !isValidIpv4(ip)) return null
        val defaultName = if (AssistantPersona.isFriday(context)) "J.A.R.V.I.S." else "F.R.I.D.A.Y."
        val name = p.getString(KEY_LAST_PEER_NAME, defaultName)?.ifBlank { defaultName } ?: defaultName
        return PeerInfo(ip = ip, name = name, port = TRANSFER_PORT)
    }

    fun isValidIpv4(ip: String): Boolean {
        if (!IPV4_REGEX.matches(ip.trim())) return false
        return ip.trim().split(".").all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
        }
    }

    // ==================== DETEKSI PERINTAH SUARA ====================

    fun isFileShareCommand(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (lower.isEmpty()) return false
        if (FILE_SHARE_OPEN_REGEX.containsMatchIn(lower)) return true
        if (FILE_INCOMING_REGEX.containsMatchIn(lower)) return true
        if (isShareScreenOpen && hasSelectedFile() && isSendNowPhrase(lower)) return true
        return false
    }

    fun isSendNowPhrase(rawLower: String): Boolean {
        if (BLOCKED_SEND_WORDS_REGEX.containsMatchIn(rawLower)) return false
        val stripped = rawLower
            .replace(WAKE_STRIP_REGEX, " ")
            .replace(Regex("""[.,!?;:]+"""), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return stripped.isNotEmpty() && FILE_SEND_NOW_REGEX.matches(stripped)
    }

    fun isIncomingListPhrase(rawLower: String): Boolean {
        return FILE_INCOMING_REGEX.containsMatchIn(rawLower)
    }

    // ==================== FILE TERPILIH ====================

    fun setSelectedFile(context: Context, uri: Uri): SelectedFileInfo {
        val resolver = context.contentResolver
        var displayName = "file_kirim.bin"
        var sizeBytes = -1L

        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx) ?: displayName
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal baca metadata file: ${e.message}")
        }

        val mime = resolver.getType(uri) ?: guessMimeType(displayName)
        val safeName = sanitizeFileName(displayName)
        selectedUri = uri
        selectedName = safeName
        selectedSize = sizeBytes
        selectedMime = mime

        return SelectedFileInfo(uri, safeName, sizeBytes, mime)
    }

    fun getSelectedFile(): SelectedFileInfo? {
        val uri = selectedUri ?: return null
        return SelectedFileInfo(uri, selectedName, selectedSize, selectedMime)
    }

    fun hasSelectedFile(): Boolean = selectedUri != null

    fun clearSelectedFile() {
        selectedUri = null
        selectedName = ""
        selectedSize = -1L
        selectedMime = "application/octet-stream"
    }

    // ==================== SERVER PENERIMA (JALAN DI SERVICE) ====================

    fun startServer(context: Context) {
        if (!serverRunning.compareAndSet(false, true)) return
        val appCtx = context.applicationContext

        discoveryThread = Thread {
            runDiscoveryResponder(appCtx)
        }.apply {
            name = "JarvisLanDiscovery"
            isDaemon = true
            start()
        }

        tcpThread = Thread {
            runTcpReceiver(appCtx)
        }.apply {
            name = "JarvisLanReceiver"
            isDaemon = true
            start()
        }
    }

    fun stopServer() {
        serverRunning.set(false)
        try {
            discoverySocket?.close()
        } catch (_: Exception) {
        }
        discoverySocket = null

        try {
            tcpServerSocket?.close()
        } catch (_: Exception) {
        }
        tcpServerSocket = null
        discoveryThread = null
        tcpThread = null
    }

    private fun runDiscoveryResponder(context: Context) {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(DISCOVERY_PORT))
            }
            discoverySocket = socket
            val buf = ByteArray(1024)

            while (serverRunning.get()) {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                val parts = msg.split("|")
                if (parts.size < 4 || parts[0] != "JARVIS_FIND") continue

                val incomingCode = parts[1]
                val senderId = parts[2]
                if (senderId == getDeviceId(context)) continue
                if (!secureEquals(incomingCode, getPairCode(context))) continue

                val myName = AssistantPersona.getDisplayName(context)
                val reply = "JARVIS_HERE|${getDeviceId(context)}|$myName|$TRANSFER_PORT"
                val replyBytes = reply.toByteArray(Charsets.UTF_8)
                val replyPacket = DatagramPacket(
                    replyBytes,
                    replyBytes.size,
                    packet.address,
                    packet.port
                )
                socket.send(replyPacket)
            }
        } catch (e: Exception) {
            if (serverRunning.get()) {
                Log.w(TAG, "Discovery responder berhenti: ${e.message}")
            }
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun runTcpReceiver(context: Context) {
        var server: ServerSocket? = null
        try {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(TRANSFER_PORT))
            }
            tcpServerSocket = server

            while (serverRunning.get()) {
                val client = server.accept()
                Thread {
                    handleIncomingClient(context, client)
                }.apply {
                    name = "JarvisLanClient"
                    isDaemon = true
                    start()
                }
            }
        } catch (e: Exception) {
            if (serverRunning.get()) {
                Log.w(TAG, "TCP receiver berhenti: ${e.message}")
            }
        } finally {
            try {
                server?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleIncomingClient(context: Context, socket: Socket) {
        var targetFile: File? = null
        try {
            socket.soTimeout = 30000
            val din = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val dout = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

            val version = din.readInt()
            if (version != PROTOCOL_VERSION) {
                writeString(dout, "ERR:Versi protokol tidak cocok")
                dout.flush()
                return
            }

            val incomingCode = readString(din)
            if (!secureEquals(incomingCode, getPairCode(context))) {
                writeString(dout, "ERR:Kode pairing tidak cocok")
                dout.flush()
                return
            }

            val senderName = readString(din).ifBlank { "Perangkat" }.take(32)
            val rawName = readString(din)
            val mimeType = readString(din).ifBlank { guessMimeType(rawName) }.take(120)
            val fileSize = din.readLong()

            if (fileSize <= 0L || fileSize > MAX_FILE_BYTES) {
                writeString(dout, "ERR:Ukuran file tidak valid atau terlalu besar")
                dout.flush()
                return
            }

            val safeName = sanitizeFileName(rawName)
            val incomingDir = File(context.cacheDir, "jarvis_incoming").apply { mkdirs() }
            val fileId = UUID.randomUUID().toString().take(8)
            targetFile = File(incomingDir, "${System.currentTimeMillis()}_${fileId}_$safeName")

            var remaining = fileSize
            val buf = ByteArray(BUFFER_SIZE)
            FileOutputStream(targetFile).use { fos ->
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = din.read(buf, 0, toRead)
                    if (read == -1) {
                        throw IOException("Koneksi terputus sebelum file selesai")
                    }
                    fos.write(buf, 0, read)
                    remaining -= read
                }
                fos.flush()
            }

            socket.inetAddress?.hostAddress?.let { ip ->
                if (isValidIpv4(ip)) saveLastPeer(context, ip, senderName)
            }

            val received = ReceivedFile(
                id = fileId,
                displayName = safeName,
                mimeType = mimeType,
                sizeBytes = fileSize,
                senderName = senderName,
                localPath = targetFile.absolutePath,
                receivedAtMs = System.currentTimeMillis(),
                savedUri = null
            )
            addReceivedFile(context, received)

            writeString(dout, "OK")
            dout.flush()

            postIncomingNotification(context, received)
            tryOpenShareScreenIfAllowed(context)

            mainHandler.post {
                uiListener?.onIncomingUpdated()
                incomingCallback?.invoke(received)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menerima file: ${e.message}")
            targetFile?.delete()
            try {
                val dout = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                writeString(dout, "ERR:${e.message ?: "Transfer gagal"}")
                dout.flush()
            } catch (_: Exception) {
            }
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    // ==================== CARI PERANGKAT & KIRIM FILE ====================

    fun discoverPeer(context: Context, onResult: (PeerInfo?) -> Unit) {
        val appCtx = context.applicationContext
        Thread {
            var found: PeerInfo? = null
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 1600
                }
                val payload = "JARVIS_FIND|${getPairCode(appCtx)}|${getDeviceId(appCtx)}|${AssistantPersona.getDisplayName(appCtx)}"
                val bytes = payload.toByteArray(Charsets.UTF_8)

                for (addr in getBroadcastAddresses()) {
                    try {
                        socket.send(DatagramPacket(bytes, bytes.size, addr, DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }

                val recvBuf = ByteArray(1024)
                val endAt = System.currentTimeMillis() + 1800L
                while (System.currentTimeMillis() < endAt) {
                    val replyPacket = DatagramPacket(recvBuf, recvBuf.size)
                    try {
                        socket.receive(replyPacket)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val text = String(replyPacket.data, 0, replyPacket.length, Charsets.UTF_8).trim()
                    val parts = text.split("|")
                    if (parts.size >= 4 && parts[0] == "JARVIS_HERE") {
                        val peerId = parts[1]
                        if (peerId == getDeviceId(appCtx)) continue
                        val peerIp = replyPacket.address?.hostAddress ?: continue
                        val peerName = parts[2].ifBlank { "Perangkat" }
                        val peerPort = parts[3].toIntOrNull() ?: TRANSFER_PORT
                        found = PeerInfo(peerIp, peerName, peerPort)
                        saveLastPeer(appCtx, peerIp, peerName)
                        break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gagal cari perangkat LAN: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }

            mainHandler.post { onResult(found) }
        }.start()
    }

    fun triggerVoiceSend(context: Context, onSpokenResult: (String) -> Unit) {
        val selected = getSelectedFile()
        if (selected == null) {
            onSpokenResult("Pilih file dulu di layar sebelum mengirim.")
            return
        }
        val appCtx = context.applicationContext
        val cachedPeer = getLastPeer(appCtx)

        discoverPeer(appCtx) { discovered ->
            val target = discovered ?: cachedPeer
            if (target == null) {
                onSpokenResult("Perangkat penerima belum ditemukan di Wi-Fi atau hotspot yang sama. Coba isi IP manual atau tekan Cari Otomatis.")
                return@discoverPeer
            }
            sendSelectedFile(
                context = appCtx,
                peerIp = target.ip,
                peerName = target.name,
                onDone = { _, msg -> onSpokenResult(msg) }
            )
        }
    }

    fun sendSelectedFile(
        context: Context,
        peerIp: String,
        peerName: String = "Perangkat",
        onDone: ((Boolean, String) -> Unit)? = null
    ) {
        val fileInfo = getSelectedFile()
        if (fileInfo == null) {
            val msg = "Belum ada file yang dipilih."
            notifyFinished(false, msg, onDone)
            return
        }
        val cleanIp = peerIp.trim()
        if (!isValidIpv4(cleanIp)) {
            val msg = "Alamat IP tujuan tidak valid."
            notifyFinished(false, msg, onDone)
            return
        }
        if (!isTransferring.compareAndSet(false, true)) {
            val msg = "Pengiriman lain masih berjalan."
            notifyFinished(false, msg, onDone)
            return
        }

        val appCtx = context.applicationContext
        Thread {
            var tempCopy: File? = null
            var socket: Socket? = null
            try {
                notifyProgress(0, "Menyiapkan ${fileInfo.name}...")

                val inputStreamAndSize = openStreamWithKnownSize(appCtx, fileInfo) { tmp ->
                    tempCopy = tmp
                }
                val stream = inputStreamAndSize.first
                val totalBytes = inputStreamAndSize.second

                if (totalBytes <= 0L || totalBytes > MAX_FILE_BYTES) {
                    stream.close()
                    throw IOException("Ukuran file kosong atau melebihi batas 500 MB")
                }

                socket = Socket()
                socket.connect(InetSocketAddress(cleanIp, TRANSFER_PORT), 6000)
                socket.soTimeout = 30000

                val dout = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                val din = DataInputStream(BufferedInputStream(socket.getInputStream()))

                dout.writeInt(PROTOCOL_VERSION)
                writeString(dout, getPairCode(appCtx))
                writeString(dout, AssistantPersona.getDisplayName(appCtx))
                writeString(dout, fileInfo.name)
                writeString(dout, fileInfo.mimeType)
                dout.writeLong(totalBytes)
                dout.flush()

                var sent = 0L
                var lastPct = -1
                val buf = ByteArray(BUFFER_SIZE)
                stream.use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        dout.write(buf, 0, read)
                        sent += read
                        val pct = ((sent * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            notifyProgress(
                                pct,
                                "Mengirim ${fileInfo.name} ($pct% • ${formatBytes(sent)} / ${formatBytes(totalBytes)})"
                            )
                        }
                    }
                }
                dout.flush()

                val response = readString(din)
                if (response == "OK") {
                    saveLastPeer(appCtx, cleanIp, peerName)
                    val okMsg = "File ${fileInfo.name} berhasil dikirim ke $peerName."
                    notifyProgress(100, okMsg)
                    notifyFinished(true, okMsg, onDone)
                } else {
                    val reason = response.removePrefix("ERR:").ifBlank { "Ditolak penerima" }
                    notifyFinished(false, "Gagal mengirim: $reason", onDone)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error kirim file: ${e.message}")
                notifyFinished(false, "Gagal mengirim file: ${e.message ?: "Periksa koneksi Wi-Fi"}", onDone)
            } finally {
                isTransferring.set(false)
                tempCopy?.delete()
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }.start()
    }

    private fun openStreamWithKnownSize(
        context: Context,
        info: SelectedFileInfo,
        onTempCreated: (File) -> Unit
    ): Pair<java.io.InputStream, Long> {
        val resolver = context.contentResolver
        if (info.sizeBytes > 0L) {
            val stream = resolver.openInputStream(info.uri)
                ?: throw IOException("Tidak bisa membaca file yang dipilih")
            return stream to info.sizeBytes
        }

        val afdLen = try {
            resolver.openAssetFileDescriptor(info.uri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) {
            -1L
        }
        if (afdLen > 0L) {
            val stream = resolver.openInputStream(info.uri)
                ?: throw IOException("Tidak bisa membaca file yang dipilih")
            return stream to afdLen
        }

        // Cadangan jika provider tidak mengirim ukuran file: salin ke cache agar panjang byte pasti
        val tmp = File(context.cacheDir, "jarvis_send_tmp_${System.currentTimeMillis()}.bin")
        onTempCreated(tmp)
        var total = 0L
        resolver.openInputStream(info.uri)?.use { input ->
            FileOutputStream(tmp).use { output ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > MAX_FILE_BYTES) {
                        throw IOException("Ukuran file melebihi batas 500 MB")
                    }
                    output.write(buf, 0, n)
                }
            }
        } ?: throw IOException("Tidak bisa membaca file yang dipilih")

        return FileInputStream(tmp) to total
    }

    // ==================== SIMPAN (DOWNLOAD) & DAFTAR FILE MASUK ====================

    fun getReceivedFiles(context: Context): List<ReceivedFile> {
        synchronized(stateLock) {
            val raw = prefs(context).getString(KEY_RECEIVED_INDEX, "[]") ?: "[]"
            val list = mutableListOf<ReceivedFile>()
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val path = obj.optString("localPath", "")
                    val saved = obj.optString("savedUri", "").ifBlank { null }
                    if (!File(path).exists() && saved == null) continue
                    list.add(
                        ReceivedFile(
                            id = obj.optString("id"),
                            displayName = obj.optString("displayName"),
                            mimeType = obj.optString("mimeType", "application/octet-stream"),
                            sizeBytes = obj.optLong("sizeBytes", 0L),
                            senderName = obj.optString("senderName", "Perangkat"),
                            localPath = path,
                            receivedAtMs = obj.optLong("receivedAtMs", 0L),
                            savedUri = saved
                        )
                    )
                }
            } catch (_: Exception) {
            }
            return list
        }
    }

    private fun saveReceivedList(context: Context, list: List<ReceivedFile>) {
        val arr = JSONArray()
        for (item in list.take(30)) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("displayName", item.displayName)
                    put("mimeType", item.mimeType)
                    put("sizeBytes", item.sizeBytes)
                    put("senderName", item.senderName)
                    put("localPath", item.localPath)
                    put("receivedAtMs", item.receivedAtMs)
                    put("savedUri", item.savedUri ?: "")
                }
            )
        }
        prefs(context).edit().putString(KEY_RECEIVED_INDEX, arr.toString()).apply()
    }

    private fun addReceivedFile(context: Context, file: ReceivedFile) {
        synchronized(stateLock) {
            val current = getReceivedFiles(context).toMutableList()
            current.add(0, file)
            saveReceivedList(context, current)
        }
    }

    fun removeReceivedFile(context: Context, fileId: String) {
        synchronized(stateLock) {
            val current = getReceivedFiles(context).toMutableList()
            val target = current.find { it.id == fileId }
            if (target != null) {
                try {
                    File(target.localPath).delete()
                } catch (_: Exception) {
                }
                current.remove(target)
                saveReceivedList(context, current)
            }
        }
        mainHandler.post { uiListener?.onIncomingUpdated() }
    }

    fun saveToDownloads(
        context: Context,
        file: ReceivedFile,
        onDone: (Boolean, String) -> Unit
    ) {
        val appCtx = context.applicationContext
        Thread {
            try {
                val src = File(file.localPath)
                if (!src.exists()) {
                    mainHandler.post { onDone(false, "File sementara sudah tidak tersedia.") }
                    return@Thread
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = appCtx.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, file.displayName)
                        put(MediaStore.Downloads.MIME_TYPE, file.mimeType)
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            "${Environment.DIRECTORY_DOWNLOADS}/JarvisShare"
                        )
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val destUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IOException("Gagal membuat file tujuan di Downloads")

                    try {
                        resolver.openOutputStream(destUri)?.use { out ->
                            FileInputStream(src).use { input ->
                                input.copyTo(out, BUFFER_SIZE)
                            }
                        } ?: throw IOException("Gagal membuka jalur tulis Downloads")

                        val doneValues = ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING, 0)
                        }
                        resolver.update(destUri, doneValues, null, null)
                    } catch (copyErr: Exception) {
                        resolver.delete(destUri, null, null)
                        throw copyErr
                    }

                    markFileSaved(appCtx, file.id, destUri.toString())
                    mainHandler.post {
                        uiListener?.onIncomingUpdated()
                        onDone(true, "Disimpan ke Downloads/JarvisShare/${file.displayName}")
                    }
                } else {
                    val baseDir = File(
                        appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                        "JarvisShare"
                    ).apply { mkdirs() }
                    val dest = File(baseDir, file.displayName)
                    FileInputStream(src).use { input ->
                        FileOutputStream(dest).use { out ->
                            input.copyTo(out, BUFFER_SIZE)
                        }
                    }
                    markFileSaved(appCtx, file.id, dest.absolutePath)
                    mainHandler.post {
                        uiListener?.onIncomingUpdated()
                        onDone(true, "Disimpan di ${dest.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menyimpan file: ${e.message}")
                mainHandler.post { onDone(false, "Gagal menyimpan: ${e.message}") }
            }
        }.start()
    }

    private fun markFileSaved(context: Context, fileId: String, savedUriStr: String) {
        synchronized(stateLock) {
            val updated = getReceivedFiles(context).map { item ->
                if (item.id == fileId) item.copy(savedUri = savedUriStr) else item
            }
            saveReceivedList(context, updated)
        }
    }

    fun openSavedFile(context: Context, file: ReceivedFile): Boolean {
        val uriStr = file.savedUri ?: return false
        if (!uriStr.startsWith("content://")) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriStr), file.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // ==================== NOTIFIKASI & UTILITAS ====================

    private fun postIncomingNotification(context: Context, file: ReceivedFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Berbagi File LAN",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifikasi saat ada file masuk dari Jarvis atau Friday"
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(context, FileShareActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_BASE_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("File masuk dari ${file.senderName}")
            .setContentText("${file.displayName} (${formatBytes(file.sizeBytes)}) • Ketuk untuk download")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        try {
            nm.notify(NOTIF_BASE_ID + (file.id.hashCode() and 0xFF), notif)
        } catch (_: Exception) {
        }
    }

    private fun tryOpenShareScreenIfAllowed(context: Context) {
        try {
            val intent = Intent(context, FileShareActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            // Pada beberapa versi Android, pembukaan dari background ditahan — notifikasi tetap tersedia.
        }
    }

    fun getLocalIpAddress(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "-"
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (!ip.isNullOrBlank()) return ip
                    }
                }
            }
            "-"
        } catch (_: Exception) {
            "-"
        }
    }

    private fun getBroadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (nif in interfaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ia in nif.interfaceAddresses) {
                        val bc = ia.broadcast
                        if (bc is Inet4Address && list.none { it.hostAddress == bc.hostAddress }) {
                            list.add(bc)
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        try {
            val global = InetAddress.getByName("255.255.255.255")
            if (list.none { it.hostAddress == global.hostAddress }) {
                list.add(global)
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Ukuran belum diketahui"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace("..", "_")
            .replace(UNSAFE_FILE_CHARS_REGEX, "_")
            .trim()
            .trim('.')
        if (base.isEmpty()) return "file_masuk.bin"
        if (base.length <= 100) return base
        val dotIdx = base.lastIndexOf('.')
        return if (dotIdx > 0 && base.length - dotIdx <= 12) {
            val ext = base.substring(dotIdx)
            base.substring(0, 100 - ext.length) + ext
        } else {
            base.take(100)
        }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun secureEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8)
        )
    }

    private fun writeString(dout: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        dout.writeInt(bytes.size)
        dout.write(bytes)
    }

    private fun readString(din: DataInputStream): String {
        val len = din.readInt()
        if (len < 0 || len > MAX_HEADER_BYTES) {
            throw IOException("Header transfer tidak valid")
        }
        if (len == 0) return ""
        val buf = ByteArray(len)
        din.readFully(buf)
        return String(buf, Charsets.UTF_8)
    }

    private fun notifyProgress(percent: Int, text: String) {
        mainHandler.post { uiListener?.onTransferProgress(percent, text) }
    }

    private fun notifyFinished(
        success: Boolean,
        message: String,
        onDone: ((Boolean, String) -> Unit)?
    ) {
        mainHandler.post {
            uiListener?.onTransferFinished(success, message)
            onDone?.invoke(success, message)
        }
    }
}
