package com.jarvis.assistant

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

object FamilyFinder {

    private const val TAG = "FamilyFinder"
    private const val PREFS_NAME = "family_finder_prefs"
    private const val KEY_PAIR_CODE = "pair_code"
    private const val KEY_DEVICES_JSON = "devices_json"

    const val UDP_PORT = 47831
    private const val ACK_WAIT_MS = 2500L
    private const val SOCKET_TIMEOUT_MS = 350

    private val executor = Executors.newCachedThreadPool()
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
        val ip: String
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

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(String.format(Locale.ROOT, "%02x", b))
            }
        }
    }

    fun makeToken(pairCode: String, action: String, targetId: String, nonce: String): String {
        return sha256Hex("${pairCode.trim()}|$action|$targetId|$nonce")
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

    fun loadDevices(context: Context): List<FamilyDevice> {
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

    private fun saveDevices(context: Context, devices: List<FamilyDevice>) {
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

    fun upsertDevice(context: Context, device: FamilyDevice) {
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
        saveDevices(context, current)
    }

    fun deleteDevice(context: Context, deviceId: String) {
        val cleanId = normalizeId(deviceId)
        val filtered = loadDevices(context).filterNot { it.id == cleanId }
        saveDevices(context, filtered)
    }

    private fun updateLastIp(context: Context, deviceId: String, ip: String) {
        if (ip.isBlank()) return
        val cleanId = normalizeId(deviceId)
        val list = loadDevices(context).map { d ->
            if (d.id == cleanId) d.copy(lastIp = ip) else d
        }
        saveDevices(context, list)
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

        // Alias terpanjang dicek duluan agar nama spesifik tidak kalah oleh nama pendek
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
                        onSpeak("Belum ada perangkat keluarga yang merespons di Wi-Fi rumah.")
                    } else {
                        val names = found.joinToString(", ") { it.name }
                        onSpeak("Terdeteksi ${found.size} perangkat aktif: $names.")
                    }
                }
                return true
            }
            Action.PING -> {
                val dev = req.device ?: return false
                sendCommandAsync(appCtx, dev, "PING") { ok, _ ->
                    if (ok) {
                        onSpeak("${dev.name} sedang dibunyikan.")
                    } else {
                        onSpeak(
                            "${dev.name} belum merespons. Pastikan terhubung ke Wi-Fi rumah dan layanan pencari aktif."
                        )
                    }
                }
                return true
            }
            Action.STOP -> {
                val dev = req.device ?: return false
                sendCommandAsync(appCtx, dev, "STOP") { ok, _ ->
                    if (ok) {
                        onSpeak("Alarm ${dev.name} dihentikan.")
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
            val token = makeToken(pairCode, action, device.id, nonce)
            val payload = JSONObject().apply {
                put("type", "FAMILY_FINDER")
                put("action", action)
                put("targetId", device.id)
                put("nonce", nonce)
                put("token", token)
            }.toString().toByteArray(Charsets.UTF_8)

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = SOCKET_TIMEOUT_MS
                }

                val targets = buildTargetAddresses(device.lastIp)
                for (ip in targets) {
                    try {
                        val addr = InetAddress.getByName(ip)
                        socket.send(DatagramPacket(payload, payload.size, addr, UDP_PORT))
                    } catch (e: Exception) {
                        Log.w(TAG, "Gagal kirim $action ke $ip: ${e.message}")
                    }
                }

                val deadline = System.currentTimeMillis() + ACK_WAIT_MS
                val buf = ByteArray(2048)
                val expectedAckToken = makeToken(pairCode, "ACK", device.id, nonce)

                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val jsonStr = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val resp = JSONObject(jsonStr)
                        if (resp.optString("type") != "ACK") continue
                        if (resp.optString("nonce") != nonce) continue
                        val respId = normalizeId(resp.optString("deviceId"))
                        if (respId != device.id) continue
                        if (resp.optString("token") != expectedAckToken) continue

                        val senderIp = pkt.address?.hostAddress.orEmpty()
                        updateLastIp(appCtx, device.id, senderIp)
                        onDone(true, "Terhubung ($senderIp)")
                        return@execute
                    } catch (_: java.net.SocketTimeoutException) {
                        // Lanjut tunggu hingga deadline
                    } catch (e: Exception) {
                        Log.w(TAG, "Paket balasan tidak valid: ${e.message}")
                    }
                }
                onDone(false, "Tidak ada balasan dari ${device.name}")
            } catch (e: Exception) {
                Log.e(TAG, "Error socket $action: ${e.message}")
                onDone(false, "Error jaringan: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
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
            val nonce = UUID.randomUUID().toString()
            val token = makeToken(pairCode, "DISCOVER", "*", nonce)
            val payload = JSONObject().apply {
                put("type", "FAMILY_FINDER")
                put("action", "DISCOVER")
                put("targetId", "*")
                put("nonce", nonce)
                put("token", token)
            }.toString().toByteArray(Charsets.UTF_8)

            val found = LinkedHashMap<String, DiscoveredNode>()
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = SOCKET_TIMEOUT_MS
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
                        val resp = JSONObject(jsonStr)
                        if (resp.optString("type") != "ACK") continue
                        if (resp.optString("nonce") != nonce) continue
                        val respId = normalizeId(resp.optString("deviceId"))
                        if (respId.isEmpty()) continue
                        val expectedToken = makeToken(pairCode, "ACK", respId, nonce)
                        if (resp.optString("token") != expectedToken) continue

                        val respName = resp.optString("deviceName").trim().ifEmpty { respId }
                        val ip = pkt.address?.hostAddress.orEmpty()
                        found[respId] = DiscoveredNode(id = respId, name = respName, ip = ip)
                        updateLastIp(appCtx, respId, ip)
                    } catch (_: java.net.SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gagal scan perangkat: ${e.message}")
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
            onResult(found.values.toList())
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
