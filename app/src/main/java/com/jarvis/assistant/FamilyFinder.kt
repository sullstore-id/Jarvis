package com.jarvis.assistant

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object FamilyFinder {
    private const val TAG = "FamilyFinder"
    private const val PREFS_NAME = "family_finder_prefs"
    private const val KEY_PAIR_CODE = "pair_code"
    private const val KEY_DEVICES_JSON = "devices_json"
    private const val KEY_RELAY_URL = "relay_url"
    private const val KEY_RELAY_TOKEN = "relay_token"

    const val UDP_PORT = 47831
    private const val UDP_ACK_WAIT_MS = 2500L
    private const val UDP_SOCKET_TIMEOUT_MS = 350

    private const val RELAY_ACK_WAIT_MS = 10_000L
    private const val RELAY_DISCOVER_WAIT_MS = 7_500L
    private const val RELAY_POLL_ACK_INTERVAL_MS = 500L
    private const val HTTP_CONNECT_TIMEOUT_MS = 5000
    private const val HTTP_READ_TIMEOUT_MS = 6000
    private const val MAX_TIME_SKEW_SEC = 90L

    private val executor = Executors.newCachedThreadPool()
    private val devicesLock = Any()
    private val ID_LOCALE = Locale("id", "ID")

    private val FIND_VERB_REGEX = Regex("""\b(cari|dimana|di mana|mana|panggil|bunyikan|hilang|ping|deringkan)\b""")
    private val STOP_VERB_REGEX = Regex("""\b(stop|berhenti|matikan|diam|ketemu|cukup|udah|sudah)\b""")
    private val SETUP_REGEX = Regex("""\b(buka|atur|setting|seting|menu|pengaturan|kelola)\b""")
    private val FAMILY_CONTEXT_REGEX = Regex("""\b(perangkat keluarga|device keluarga|hp keluarga|pencari keluarga|family finder)\b""")
    private val DISCOVER_VERB_REGEX = Regex("""\b(cek|scan|pindai|daftar|list|status|mana|siapa|lihat)\b""")
    private val EXCLUDE_REGEX = Regex("""\b(terjemah|translate|arti kata)\b""")
    private val NON_ID_CHAR_REGEX = Regex("""[^a-z0-9_]""")

    data class FamilyDevice(
        val id: String,
        val name: String,
        val aliases: List<String>,
        val lastIp: String = ""
    )

    data class DiscoveredNode(
        val id: String,
        val name: String,
        val ip: String,
        val source: String = "Wi-Fi Rumah"
    )

    enum class Action { PING, STOP, DISCOVER, OPEN_SETUP }

    data class VoiceRequest(
        val action: Action,
        val device: FamilyDevice? = null
    )

    fun normalizeId(raw: String): String {
        return raw.trim()
            .lowercase(Locale.ROOT)
            .replace(Regex("""\s+"""), "_")
            .replace(NON_ID_CHAR_REGEX, "_")
            .replace(Regex("""_+"""), "_")
            .trim('_')
    }

    fun normalizeRelayUrl(raw: String): String = raw.trim().trimEnd('/')

    fun isValidRelayUrl(raw: String): Boolean {
        val clean = normalizeRelayUrl(raw)
        if (clean.isEmpty()) return false
        if (!clean.startsWith("https://", ignoreCase = true)) return false
        return try {
            val host = URL(clean).host
            !host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(String.format(Locale.ROOT, "%02x", b))
            }
        }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8)
        )
    }

    fun makeChannelId(pairCode: String, deviceId: String): String {
        return sha256Hex("CHANNEL|${pairCode.trim()}|${normalizeId(deviceId)}").take(24)
    }

    fun makeToken(
        pairCode: String,
        action: String,
        targetId: String,
        nonce: String,
        timestampSec: Long
    ): String {
        return sha256Hex("${pairCode.trim()}|$action|$targetId|$nonce|$timestampSec")
    }

    fun getPairCode(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PAIR_CODE, "")
            .orEmpty()
            .trim()
    }

    fun setPairCode(context: Context, code: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PAIR_CODE, code.trim())
            .apply()
    }

    fun getRelayUrl(context: Context): String {
        return normalizeRelayUrl(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_RELAY_URL, "")
                .orEmpty()
        )
    }

    fun setRelayUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RELAY_URL, normalizeRelayUrl(url))
            .apply()
    }

    fun getRelayToken(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RELAY_TOKEN, "")
            .orEmpty()
            .trim()
    }

    fun setRelayToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RELAY_TOKEN, token.trim())
            .apply()
    }

    fun loadDevices(context: Context): List<FamilyDevice> = synchronized(devicesLock) {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEVICES_JSON, "[]")
            .orEmpty()
        val list = mutableListOf<FamilyDevice>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = normalizeId(obj.optString("id"))
                val name = obj.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                val aliasesArr = obj.optJSONArray("aliases") ?: JSONArray()
                val aliases = mutableListOf<String>()
                for (j in 0 until aliasesArr.length()) {
                    val a = aliasesArr.optString(j).trim().lowercase(ID_LOCALE)
                    if (a.isNotEmpty() && a !in aliases) aliases.add(a)
                }
                val lastIp = obj.optString("lastIp").trim()
                list.add(FamilyDevice(id = id, name = name, aliases = aliases, lastIp = lastIp))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membaca daftar perangkat keluarga: ${e.message}")
        }
        return list
    }

    private fun saveDevicesLocked(context: Context, devices: List<FamilyDevice>) {
        val arr = JSONArray()
        for (d in devices) {
            val aliasesArr = JSONArray()
            d.aliases.forEach { aliasesArr.put(it) }
            arr.put(
                JSONObject().apply {
                    put("id", normalizeId(d.id))
                    put("name", d.name.trim())
                    put("aliases", aliasesArr)
                    put("lastIp", d.lastIp.trim())
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEVICES_JSON, arr.toString())
            .apply()
    }

    fun upsertDevice(context: Context, device: FamilyDevice) = synchronized(devicesLock) {
        val cleanId = normalizeId(device.id)
        if (cleanId.isEmpty() || device.name.isBlank()) return
        val current = loadDevices(context).toMutableList()
        val idx = current.indexOfFirst { it.id == cleanId }
        val cleanAliases = device.aliases
            .map { it.trim().lowercase(ID_LOCALE) }
            .filter { it.isNotEmpty() }
            .distinct()
        val keptIp = if (device.lastIp.isNotBlank()) device.lastIp.trim()
        else if (idx >= 0) current[idx].lastIp else ""
        val updated = FamilyDevice(
            id = cleanId,
            name = device.name.trim(),
            aliases = cleanAliases,
            lastIp = keptIp
        )
        if (idx >= 0) current[idx] = updated else current.add(updated)
        saveDevicesLocked(context, current)
    }

    fun deleteDevice(context: Context, deviceId: String) = synchronized(devicesLock) {
        val cleanId = normalizeId(deviceId)
        val filtered = loadDevices(context).filterNot { it.id == cleanId }
        saveDevicesLocked(context, filtered)
    }

    private fun updateLastIp(context: Context, deviceId: String, ip: String) {
        if (ip.isBlank()) return
        synchronized(devicesLock) {
            val cleanId = normalizeId(deviceId)
            val list = loadDevices(context).map { d ->
                if (d.id == cleanId) d.copy(lastIp = ip) else d
            }
            saveDevicesLocked(context, list)
        }
    }

    fun isOpenSetupCommand(lowerText: String): Boolean {
        return SETUP_REGEX.containsMatchIn(lowerText) && FAMILY_CONTEXT_REGEX.containsMatchIn(lowerText)
    }

    fun parseVoiceRequest(context: Context, rawLower: String): VoiceRequest? {
        val lower = rawLower.lowercase(ID_LOCALE).trim()
        if (lower.isEmpty() || EXCLUDE_REGEX.containsMatchIn(lower)) return null

        if (isOpenSetupCommand(lower)) {
            return VoiceRequest(Action.OPEN_SETUP)
        }
        if (FAMILY_CONTEXT_REGEX.containsMatchIn(lower) && DISCOVER_VERB_REGEX.containsMatchIn(lower)) {
            return VoiceRequest(Action.DISCOVER)
        }

        val hasStop = STOP_VERB_REGEX.containsMatchIn(lower)
        val hasFind = FIND_VERB_REGEX.containsMatchIn(lower)
        if (!hasStop && !hasFind) return null

        val matchedDevice = matchDeviceByText(context, lower) ?: return null
        val action = if (hasStop) Action.STOP else Action.PING
        return VoiceRequest(action = action, device = matchedDevice)
    }

    fun isFamilyFinderCommand(context: Context, rawLower: String): Boolean {
        return parseVoiceRequest(context, rawLower) != null
    }

    private fun matchDeviceByText(context: Context, lowerText: String): FamilyDevice? {
        val devices = loadDevices(context)
        if (devices.isEmpty()) return null

        val pairs = mutableListOf<Pair<String, FamilyDevice>>()
        for (d in devices) {
            val nameLower = d.name.lowercase(ID_LOCALE).trim()
            if (nameLower.length >= 2) pairs.add(nameLower to d)
            val idSpaced = d.id.replace('_', ' ').trim()
            if (idSpaced.length >= 2) pairs.add(idSpaced to d)
            for (alias in d.aliases) {
                val a = alias.lowercase(ID_LOCALE).trim()
                if (a.length >= 2) pairs.add(a to d)
            }
        }
        pairs.sortByDescending { it.first.length }

        for ((keyword, device) in pairs) {
            val pattern = Regex("""(?<![a-z0-9])${Regex.escape(keyword)}(?![a-z0-9])""")
            if (pattern.containsMatchIn(lowerText)) {
                return device
            }
        }
        return null
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: (String) -> Unit,
        onOpenSetup: () -> Unit
    ): Boolean {
        val req = parseVoiceRequest(context, rawText) ?: return false
        val appCtx = context.applicationContext

        when (req.action) {
            Action.OPEN_SETUP -> {
                onOpenSetup()
                return true
            }
            Action.DISCOVER -> {
                val pairCode = getPairCode(appCtx)
                if (pairCode.length < 4) {
                    onSpeak("Kode pairing keluarga belum diatur. Buka menu perangkat keluarga dulu.")
                    return true
                }
                scanOnlineDevices(appCtx, timeoutMs = 2000L) { found ->
                    if (found.isEmpty()) {
                        val hint = if (isValidRelayUrl(getRelayUrl(appCtx))) {
                            "Belum ada perangkat keluarga yang merespons lewat Wi-Fi maupun internet."
                        } else {
                            "Belum ada perangkat keluarga yang merespons di Wi-Fi rumah."
                        }
                        onSpeak(hint)
                    } else {
                        val names = found.joinToString(", ") { "${it.name} via ${it.source}" }
                        onSpeak("Terdeteksi ${found.size} perangkat aktif: $names.")
                    }
                }
                return true
            }
            Action.PING -> {
                val dev = req.device ?: return false
                sendCommandAsync(appCtx, dev, "PING") { ok, detail ->
                    if (ok) {
                        val via = if (detail.contains("Internet")) " lewat internet" else ""
                        onSpeak("${dev.name} sedang dibunyikan$via.")
                    } else {
                        val msg = if (isValidRelayUrl(getRelayUrl(appCtx))) {
                            "${dev.name} belum merespons lewat Wi-Fi maupun internet. Pastikan HP menyala, tersambung jaringan, dan layanan pencari aktif."
                        } else {
                            "${dev.name} belum merespons. Pastikan terhubung ke Wi-Fi rumah dan layanan pencari aktif."
                        }
                        onSpeak(msg)
                    }
                }
                return true
            }
            Action.STOP -> {
                val dev = req.device ?: return false
                sendCommandAsync(appCtx, dev, "STOP") { ok, detail ->
                    if (ok) {
                        val via = if (detail.contains("Internet")) " lewat internet" else ""
                        onSpeak("Alarm ${dev.name} dihentikan$via.")
                    } else {
                        onSpeak("${dev.name} tidak merespons perintah stop.")
                    }
                }
                return true
            }
        }
    }

    fun sendCommandAsync(
        context: Context,
        device: FamilyDevice,
        action: String,
        onDone: (success: Boolean, detail: String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val pairCode = getPairCode(appCtx)
        if (pairCode.length < 4) {
            onDone(false, "Kode pairing keluarga belum diatur (minimal 4 karakter).")
            return
        }

        executor.execute {
            val nonce = UUID.randomUUID().toString()
            val tsSec = System.currentTimeMillis() / 1000L
            val token = makeToken(pairCode, action, device.id, nonce, tsSec)
            val payloadJson = JSONObject().apply {
                put("type", "FAMILY_FINDER")
                put("action", action)
                put("targetId", device.id)
                put("nonce", nonce)
                put("ts", tsSec)
                put("token", token)
            }.toString()

            // Prioritas 1: Wi-Fi Lokal (UDP 47831)
            val (udpOk, udpDetail) = sendCommandViaUdp(appCtx, device, pairCode, nonce, payloadJson)
            if (udpOk) {
                onDone(true, udpDetail)
                return@execute
            }

            // Prioritas 2: Jalur Internet (HTTPS Relay) memakai nonce & ts yang sama agar idempoten
            val relayUrl = getRelayUrl(appCtx)
            if (isValidRelayUrl(relayUrl)) {
                val relayToken = getRelayToken(appCtx)
                val (relayOk, relayDetail) = sendCommandViaRelay(
                    relayUrl = relayUrl,
                    authToken = relayToken,
                    pairCode = pairCode,
                    deviceId = device.id,
                    nonce = nonce,
                    payloadJson = payloadJson,
                    waitMs = RELAY_ACK_WAIT_MS
                )
                onDone(relayOk, relayDetail)
                return@execute
            }

            onDone(false, udpDetail)
        }
    }

    private fun sendCommandViaUdp(
        appCtx: Context,
        device: FamilyDevice,
        pairCode: String,
        nonce: String,
        payloadJson: String
    ): Pair<Boolean, String> {
        val payload = payloadJson.toByteArray(Charsets.UTF_8)
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = UDP_SOCKET_TIMEOUT_MS
            }
            val targets = buildTargetAddresses(device.lastIp)
            for (ip in targets) {
                try {
                    val addr = InetAddress.getByName(ip)
                    socket.send(DatagramPacket(payload, payload.size, addr, UDP_PORT))
                } catch (e: Exception) {
                    Log.w(TAG, "Gagal kirim UDP ke $ip: ${e.message}")
                }
            }

            val deadline = System.currentTimeMillis() + UDP_ACK_WAIT_MS
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val jsonStr = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    if (verifyAckJson(jsonStr, pairCode, device.id, nonce) != null) {
                        val senderIp = pkt.address?.hostAddress.orEmpty()
                        updateLastIp(appCtx, device.id, senderIp)
                        return true to "Wi-Fi Rumah ($senderIp)"
                    }
                } catch (_: java.net.SocketTimeoutException) {
                } catch (e: Exception) {
                    Log.w(TAG, "Paket balasan UDP tidak valid: ${e.message}")
                }
            }
            false to "Tidak ada balasan UDP dari ${device.name}"
        } catch (e: Exception) {
            Log.e(TAG, "Error socket UDP: ${e.message}")
            false to "Error Wi-Fi: ${e.message}"
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun sendCommandViaRelay(
        relayUrl: String,
        authToken: String,
        pairCode: String,
        deviceId: String,
        nonce: String,
        payloadJson: String,
        waitMs: Long
    ): Pair<Boolean, String> {
        val channelId = makeChannelId(pairCode, deviceId)
        val encodedNonce = URLEncoder.encode(nonce, "UTF-8")
        return try {
            val postCode = httpPostJson("$relayUrl/api/cmd/$channelId", payloadJson, authToken)
            if (postCode !in 200..299) {
                return false to "Server relay menolak permintaan (HTTP $postCode)"
            }

            val deadline = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < deadline) {
                val ackBody = httpGetJson("$relayUrl/api/ack/$channelId/$encodedNonce", authToken)
                if (ackBody != null && verifyAckJson(ackBody, pairCode, deviceId, nonce) != null) {
                    return true to "Internet Relay"
                }
                Thread.sleep(RELAY_POLL_ACK_INTERVAL_MS)
            }
            false to "Tidak ada balasan lewat Wi-Fi maupun internet"
        } catch (e: Exception) {
            Log.w(TAG, "Gagal lewat relay internet: ${e.message}")
            false to "Gagal konek relay: ${e.javaClass.simpleName}"
        }
    }

    private fun verifyAckJson(
        jsonStr: String,
        pairCode: String,
        expectedDeviceId: String?,
        nonce: String
    ): JSONObject? {
        return try {
            val resp = JSONObject(jsonStr)
            if (resp.optString("type") != "ACK") return null
            if (resp.optString("nonce") != nonce) return null
            val respId = normalizeId(resp.optString("deviceId"))
            if (respId.isEmpty()) return null
            if (expectedDeviceId != null && respId != normalizeId(expectedDeviceId)) return null
            val ts = resp.optLong("ts", 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            if (ts <= 0L || abs(nowSec - ts) > MAX_TIME_SKEW_SEC) return null
            val expectedToken = makeToken(pairCode, "ACK", respId, nonce, ts)
            if (!constantTimeEquals(resp.optString("token"), expectedToken)) return null
            resp
        } catch (_: Exception) {
            null
        }
    }

    fun scanOnlineDevices(
        context: Context,
        timeoutMs: Long = 2000L,
        onResult: (List<DiscoveredNode>) -> Unit
    ) {
        val appCtx = context.applicationContext
        val pairCode = getPairCode(appCtx)
        if (pairCode.length < 4) {
            onResult(emptyList())
            return
        }

        executor.execute {
            val foundLock = Any()
            val found = LinkedHashMap<String, DiscoveredNode>()

            // 1. Scan Wi-Fi Lokal (UDP Broadcast)
            val nonce = UUID.randomUUID().toString()
            val tsSec = System.currentTimeMillis() / 1000L
            val token = makeToken(pairCode, "DISCOVER", "*", nonce, tsSec)
            val payload = JSONObject().apply {
                put("type", "FAMILY_FINDER")
                put("action", "DISCOVER")
                put("targetId", "*")
                put("nonce", nonce)
                put("ts", tsSec)
                put("token", token)
            }.toString().toByteArray(Charsets.UTF_8)

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = UDP_SOCKET_TIMEOUT_MS
                }
                val targets = buildTargetAddresses("")
                for (ip in targets) {
                    try {
                        val addr = InetAddress.getByName(ip)
                        socket.send(DatagramPacket(payload, payload.size, addr, UDP_PORT))
                    } catch (_: Exception) {
                    }
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val jsonStr = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val resp = verifyAckJson(jsonStr, pairCode, expectedDeviceId = null, nonce = nonce)
                            ?: continue
                        val respId = normalizeId(resp.optString("deviceId"))
                        val respName = resp.optString("deviceName").trim().ifEmpty { respId }
                        val ip = pkt.address?.hostAddress.orEmpty()
                        synchronized(foundLock) {
                            found[respId] = DiscoveredNode(
                                id = respId,
                                name = respName,
                                ip = ip,
                                source = "Wi-Fi Rumah"
                            )
                        }
                        updateLastIp(appCtx, respId, ip)
                    } catch (_: java.net.SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gagal scan UDP: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }

            // 2. Cek perangkat tersimpan yang belum terlihat di Wi-Fi lewat HTTPS Relay
            val relayUrl = getRelayUrl(appCtx)
            if (isValidRelayUrl(relayUrl)) {
                val relayToken = getRelayToken(appCtx)
                val missing = synchronized(foundLock) {
                    loadDevices(appCtx).filter { it.id !in found.keys }
                }
                if (missing.isNotEmpty()) {
                    val latch = CountDownLatch(missing.size)
                    for (dev in missing) {
                        executor.execute {
                            try {
                                val devNonce = UUID.randomUUID().toString()
                                val devTs = System.currentTimeMillis() / 1000L
                                val devPayload = JSONObject().apply {
                                    put("type", "FAMILY_FINDER")
                                    put("action", "DISCOVER")
                                    put("targetId", dev.id)
                                    put("nonce", devNonce)
                                    put("ts", devTs)
                                    put("token", makeToken(pairCode, "DISCOVER", dev.id, devNonce, devTs))
                                }.toString()

                                val (ok, _) = sendCommandViaRelay(
                                    relayUrl = relayUrl,
                                    authToken = relayToken,
                                    pairCode = pairCode,
                                    deviceId = dev.id,
                                    nonce = devNonce,
                                    payloadJson = devPayload,
                                    waitMs = RELAY_DISCOVER_WAIT_MS - 500L
                                )
                                if (ok) {
                                    synchronized(foundLock) {
                                        found[dev.id] = DiscoveredNode(
                                            id = dev.id,
                                            name = dev.name,
                                            ip = dev.lastIp,
                                            source = "Internet"
                                        )
                                    }
                                }
                            } finally {
                                latch.countDown()
                            }
                        }
                    }
                    try {
                        latch.await(RELAY_DISCOVER_WAIT_MS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                    }
                }
            }

            val resultList = synchronized(foundLock) { found.values.toList() }
            onResult(resultList)
        }
    }

    private fun httpPostJson(urlStr: String, body: String, authToken: String): Int {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val conn = (URL(urlStr).openConnection() as HttpURLConnection)
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = HTTP_CONNECT_TIMEOUT_MS
            conn.readTimeout = HTTP_READ_TIMEOUT_MS
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            if (authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $authToken")
            }
            conn.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }
            val code = conn.responseCode
            try {
                (if (code in 200..299) conn.inputStream else conn.errorStream)?.close()
            } catch (_: Exception) {
            }
            code
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetJson(urlStr: String, authToken: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection)
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = HTTP_CONNECT_TIMEOUT_MS
            conn.readTimeout = HTTP_READ_TIMEOUT_MS
            if (authToken.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer $authToken")
            }
            when (conn.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                }
                else -> {
                    try {
                        conn.errorStream?.close()
                    } catch (_: Exception) {
                    }
                    null
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun buildTargetAddresses(lastKnownIp: String): List<String> {
        val result = LinkedHashSet<String>()
        if (lastKnownIp.isNotBlank()) {
            result.add(lastKnownIp.trim())
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr is Inet4Address) {
                        ia.broadcast?.hostAddress?.let { result.add(it) }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membaca subnet broadcast: ${e.message}")
        }
        result.add("255.255.255.255")
        return result.toList()
    }
}
