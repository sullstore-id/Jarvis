package com.jarvis.assistant

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.ArrayDeque
import java.util.Locale

object LocationShareManager {

    private const val TAG = "JarvisLocationShare"
    private const val PERM_WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"

    private const val LOCATION_TIMEOUT_MS = 12000L
    private const val SEND_BUTTON_POLL_MS = 300L
    private const val SEND_BUTTON_MAX_TRIES = 24
    private const val SETTINGS_POLL_MS = 350L
    private const val SETTINGS_MAX_TRIES = 10

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingRunnables = ArrayList<Runnable>()
    private var activeLocationListener: LocationListener? = null
    private var activeLocationManager: LocationManager? = null

    @Volatile
    private var isBusy = false

    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val TRAILING_NOISE_REGEX = Regex("""\b(sekarang|ya|dong|deh|tuan|jarvis)\b$""")

    private val TRIGGER_PHRASES = listOf(
        "kirim titik lokasi saya ke ",
        "kirim titik lokasiku ke ",
        "kirim titik lokasi ke ",
        "kirim lokasi saya ke ",
        "kirim lokasiku ke ",
        "kirim lokasi ke ",
        "bagikan lokasi saya ke ",
        "bagikan lokasiku ke ",
        "bagikan lokasi ke ",
        "kirim posisi saya ke ",
        "kirim posisiku ke ",
        "kirim posisi ke ",
        "share lokasi ke ",
        "share lok ke ",
        "shareloc ke ",
        "share loc ke ",
        "serlok ke ",
        "kirim shareloc ke ",
        "kirim serlok ke "
    )

    data class ShareRequest(
        val rawTarget: String,
        val isPhoneNumber: Boolean
    )

    data class ContactTarget(
        val displayName: String,
        val phoneWa: String
    )

    sealed class ResolveResult {
        data class Found(val target: ContactTarget) : ResolveResult()
        object NoContactsPermission : ResolveResult()
        data class NotFound(val query: String) : ResolveResult()
    }

    // ==================== PARSE PERINTAH ====================

    fun parseCommand(rawText: String): ShareRequest? {
        var clean = rawText.lowercase(Locale("id", "ID"))
            .replace("jarvis", " ")
            .replace(",", " ")
            .replace(".", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (clean.isEmpty()) return null

        for (phrase in TRIGGER_PHRASES) {
            val idx = clean.indexOf(phrase)
            if (idx != -1) {
                var target = clean.substring(idx + phrase.length).trim()
                target = TRAILING_NOISE_REGEX.replace(target, "").trim()
                // Antisipasi kalimat seperti "mama di whatsapp"
                target = target.removeSuffix("di whatsapp").removeSuffix("lewat whatsapp")
                    .removeSuffix("di wa").removeSuffix("lewat wa").trim()
                if (target.length >= 2) {
                    val digitsOnly = target.filter { it.isDigit() }
                    val isPhone = digitsOnly.length >= 8 &&
                        digitsOnly.length >= target.replace(" ", "").replace("-", "").replace("+", "").length - 1
                    return ShareRequest(rawTarget = target, isPhoneNumber = isPhone)
                }
            }
        }
        return null
    }

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasContactsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, PERM_WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    // ==================== CARI KONTAK ====================

    fun resolveTarget(context: Context, req: ShareRequest): ResolveResult {
        if (req.isPhoneNumber) {
            val phone = normalizeWhatsAppPhone(req.rawTarget)
            return if (phone.length >= 9) {
                ResolveResult.Found(ContactTarget(displayName = req.rawTarget, phoneWa = phone))
            } else {
                ResolveResult.NotFound(req.rawTarget)
            }
        }
        return resolveByName(context, req.rawTarget)
    }

    fun resolveByName(context: Context, rawName: String): ResolveResult {
        if (!hasContactsPermission(context)) {
            return ResolveResult.NoContactsPermission
        }
        val query = rawName.lowercase(Locale("id", "ID")).trim()
        if (query.isEmpty()) return ResolveResult.NotFound(rawName)

        var exactMatch: ContactTarget? = null
        var bestPartial: ContactTarget? = null
        var bestPartialLen = Int.MAX_VALUE

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim() ?: "" else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx)?.trim() ?: "" else ""
                    if (name.isEmpty() || num.isEmpty()) continue
                    val waPhone = normalizeWhatsAppPhone(num)
                    if (waPhone.length < 8) continue

                    val lowerName = name.lowercase(Locale("id", "ID"))
                    if (lowerName == query) {
                        exactMatch = ContactTarget(name, waPhone)
                        break
                    }
                    if (lowerName.contains(query) || query.contains(lowerName)) {
                        if (lowerName.length < bestPartialLen) {
                            bestPartialLen = lowerName.length
                            bestPartial = ContactTarget(name, waPhone)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membaca kontak: ${e.message}")
            return ResolveResult.NotFound(rawName)
        }

        val chosen = exactMatch ?: bestPartial
        return if (chosen != null) {
            ResolveResult.Found(chosen)
        } else {
            ResolveResult.NotFound(rawName)
        }
    }

    private fun normalizeWhatsAppPhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.startsWith("62") -> digits
            digits.startsWith("0") -> "62" + digits.substring(1)
            digits.startsWith("8") -> "62$digits"
            else -> digits
        }
    }

    // ==================== ALUR UTAMA KIRIM LOKASI ====================

    fun shareLocation(
        context: Context,
        target: ContactTarget,
        onStatus: (String) -> Unit,
        onDone: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        if (isBusy) {
            onDone("Proses kirim lokasi sebelumnya masih berjalan, Tuan.")
            return
        }
        if (!hasLocationPermission(appCtx)) {
            onDone("Izin lokasi belum aktif, Tuan. Aktifkan izin lokasi di aplikasi Jarvis dulu.")
            return
        }

        isBusy = true
        val wasLocationOn = isLocationEnabled(appCtx)

        if (wasLocationOn) {
            fetchAndSendLocation(appCtx, target, didWeEnableLocation = false, onStatus = onStatus, onDone = onDone)
            return
        }

        onStatus("Menyalakan lokasi...")
        setLocationEnabled(appCtx, enable = true, returnHomeAfter = false) { turnedOn ->
            if (!turnedOn) {
                isBusy = false
                goHomeSafe()
                onDone("Maaf tuan, lokasi belum bisa dinyalakan otomatis. Nyalakan manual atau aktifkan izin lokasi aman.")
                return@setLocationEnabled
            }
            // Beri jeda sebentar supaya provider jaringan/GPS aktif
            postDelayedSafe(450L) {
                fetchAndSendLocation(
                    appCtx,
                    target,
                    didWeEnableLocation = true,
                    onStatus = onStatus,
                    onDone = onDone
                )
            }
        }
    }

    private fun fetchAndSendLocation(
        context: Context,
        target: ContactTarget,
        didWeEnableLocation: Boolean,
        onStatus: (String) -> Unit,
        onDone: (String) -> Unit
    ) {
        onStatus("Mengambil titik lokasi...")
        getFreshLocation(context) { location ->
            if (location == null) {
                if (didWeEnableLocation) {
                    setLocationEnabled(context, enable = false, returnHomeAfter = true) {
                        isBusy = false
                        onDone("Maaf tuan, titik lokasi belum terbaca. Coba lagi di tempat terbuka.")
                    }
                } else {
                    isBusy = false
                    goHomeSafe()
                    onDone("Maaf tuan, titik lokasi belum terbaca. Coba lagi di tempat terbuka.")
                }
                return@getFreshLocation
            }

            // Penting: Locale.US supaya desimal pakai titik, bukan koma (menjaga link Maps tetap valid)
            val lat = String.format(Locale.US, "%.6f", location.latitude)
            val lng = String.format(Locale.US, "%.6f", location.longitude)
            val mapsMessage = "Lokasi saya saat ini: https://maps.google.com/?q=$lat,$lng"

            onStatus("Mengirim lokasi ke ${target.displayName}...")
            val opened = openWhatsAppChat(context, target.phoneWa, mapsMessage)
            if (!opened) {
                if (didWeEnableLocation) {
                    setLocationEnabled(context, enable = false, returnHomeAfter = true) {
                        isBusy = false
                        onDone("Maaf tuan, WhatsApp tidak ditemukan di perangkat ini.")
                    }
                } else {
                    isBusy = false
                    onDone("Maaf tuan, WhatsApp tidak ditemukan di perangkat ini.")
                }
                return@getFreshLocation
            }

            if (JarvisAccessibilityService.instance == null) {
                isBusy = false
                onDone("Tautan lokasi sudah siap di WhatsApp ${target.displayName}. Tekan kirim ya tuan.")
                return@getFreshLocation
            }

            pollAndClickWhatsAppSend(attempt = 0) { sentClicked ->
                if (!sentClicked) {
                    isBusy = false
                    onDone("Tautan lokasi sudah disiapkan untuk ${target.displayName}. Tekan kirim ya tuan.")
                    return@pollAndClickWhatsAppSend
                }

                // Beri jeda singkat supaya pesan benar-benar terproses WhatsApp sebelum keluar
                postDelayedSafe(750L) {
                    goHomeSafe()
                    if (!didWeEnableLocation) {
                        isBusy = false
                        onDone("Lokasi sudah dikirim ke ${target.displayName}, Tuan.")
                        return@postDelayedSafe
                    }
                    postDelayedSafe(450L) {
                        setLocationEnabled(context, enable = false, returnHomeAfter = true) { turnedOff ->
                            isBusy = false
                            if (turnedOff) {
                                onDone("Lokasi sudah dikirim ke ${target.displayName} dan tombol lokasi dimatikan lagi, Tuan.")
                            } else {
                                onDone("Lokasi sudah dikirim ke ${target.displayName}, tapi tombol lokasi belum bisa dimatikan otomatis.")
                            }
                        }
                    }
                }
            }
        }
    }

    // ==================== FALLBACK BALAS WA LEWAT INTENT ====================

    fun sendWhatsAppTextByName(
        context: Context,
        contactName: String,
        messageText: String,
        onDone: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val resolved = resolveByName(appCtx, contactName)
        if (resolved !is ResolveResult.Found) {
            onDone("Maaf tuan, kontak $contactName tidak ditemukan untuk mengirim balasan.")
            return
        }
        val target = resolved.target
        val opened = openWhatsAppChat(appCtx, target.phoneWa, messageText)
        if (!opened) {
            onDone("Maaf tuan, WhatsApp tidak ditemukan.")
            return
        }
        if (JarvisAccessibilityService.instance == null) {
            onDone("Balasan sudah disiapkan di WhatsApp ${target.displayName}. Tekan kirim ya tuan.")
            return
        }
        pollAndClickWhatsAppSend(attempt = 0) { clicked ->
            if (clicked) {
                postDelayedSafe(650L) {
                    goHomeSafe()
                    onDone("Balasan terkirim ke ${target.displayName}, Tuan.")
                }
            } else {
                onDone("Balasan sudah disiapkan di WhatsApp ${target.displayName}. Tekan kirim ya tuan.")
            }
        }
    }

    private fun openWhatsAppChat(context: Context, phoneWa: String, text: String): Boolean {
        val url = "https://api.whatsapp.com/send?phone=$phoneWa&text=${Uri.encode(text)}"
        val packages = listOf("com.whatsapp", "com.whatsapp.w4b", null)
        for (pkg in packages) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    if (pkg != null) setPackage(pkg)
                }
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    // ==================== AMBIL KOORDINAT GPS / JARINGAN ====================

    @SuppressLint("MissingPermission")
    private fun getFreshLocation(context: Context, callback: (Location?) -> Unit) {
        stopActiveLocationListener()
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        activeLocationManager = lm

        val startMs = System.currentTimeMillis()
        var bestLocation: Location? = null
        var finished = false

        fun finish(loc: Location?) {
            if (finished) return
            finished = true
            stopActiveLocationListener()
            callback(loc)
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (finished) return
                val currentBest = bestLocation
                if (currentBest == null || location.accuracy < currentBest.accuracy) {
                    bestLocation = location
                }
                val elapsed = System.currentTimeMillis() - startMs
                // Langsung pakai kalau akurasi bagus (<= 150m) atau sudah menunggu >= 4 detik
                if (location.accuracy <= 150f || elapsed >= 4000L) {
                    finish(bestLocation ?: location)
                }
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        activeLocationListener = listener

        val providers = ArrayList<String>(3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                    providers.add(LocationManager.FUSED_PROVIDER)
                }
            } catch (_: Exception) {
            }
        }
        try {
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                providers.add(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
        }
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                providers.add(LocationManager.GPS_PROVIDER)
            }
        } catch (_: Exception) {
        }

        for (provider in providers) {
            try {
                lm.requestLocationUpdates(provider, 500L, 0f, listener, Looper.getMainLooper())
            } catch (e: Exception) {
                Log.w(TAG, "Gagal requestLocationUpdates($provider): ${e.message}")
            }
        }

        // Timeout: pakai fix terbaik atau lokasi terakhir yang masih baru (< 15 menit)
        postDelayedSafe(LOCATION_TIMEOUT_MS) {
            if (finished) return@postDelayedSafe
            if (bestLocation != null) {
                finish(bestLocation)
                return@postDelayedSafe
            }
            val fallback = getBestLastKnownLocation(lm, maxAgeMs = 15 * 60 * 1000L)
            finish(fallback)
        }
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(lm: LocationManager, maxAgeMs: Long): Location? {
        val now = System.currentTimeMillis()
        val candidates = ArrayList<String>(3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) candidates.add(LocationManager.FUSED_PROVIDER)
        candidates.add(LocationManager.GPS_PROVIDER)
        candidates.add(LocationManager.NETWORK_PROVIDER)

        var best: Location? = null
        for (p in candidates) {
            try {
                val loc = lm.getLastKnownLocation(p) ?: continue
                if (now - loc.time > maxAgeMs) continue
                if (best == null || loc.time > best.time) {
                    best = loc
                }
            } catch (_: Exception) {
            }
        }
        return best
    }

    private fun stopActiveLocationListener() {
        val lm = activeLocationManager
        val listener = activeLocationListener
        activeLocationListener = null
        activeLocationManager = null
        if (lm != null && listener != null) {
            try {
                lm.removeUpdates(listener)
            } catch (_: Exception) {
            }
        }
    }

    // ==================== TOGGLE LOKASI (ADB / AKSESIBILITAS) ====================

    private fun setLocationEnabled(
        context: Context,
        enable: Boolean,
        returnHomeAfter: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        if (isLocationEnabled(context) == enable) {
            onResult(true)
            return
        }

        // Lapis 1: silent toggle kalau sudah diberi izin WRITE_SECURE_SETTINGS via ADB
        if (hasWriteSecureSettings(context)) {
            val secureOk = trySetLocationViaSecureSettings(context, enable)
            if (secureOk && isLocationEnabled(context) == enable) {
                Log.d(TAG, "Lokasi diubah senyap via WRITE_SECURE_SETTINGS -> $enable")
                onResult(true)
                return
            }
        }

        // Lapis 2: fallback buka Pengaturan Lokasi & klik saklar via Aksesibilitas
        if (JarvisAccessibilityService.instance == null) {
            onResult(false)
            return
        }

        try {
            val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka pengaturan lokasi: ${e.message}")
            onResult(false)
            return
        }

        postDelayedSafe(500L) {
            pollAndToggleLocationSwitch(context, enable, attempt = 0) { flipped ->
                if (returnHomeAfter) {
                    postDelayedSafe(250L) {
                        goHomeSafe()
                        onResult(flipped)
                    }
                } else {
                    onResult(flipped)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun trySetLocationViaSecureSettings(context: Context, enable: Boolean): Boolean {
        return try {
            val mode = if (enable) {
                Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
            } else {
                Settings.Secure.LOCATION_MODE_OFF
            }
            Settings.Secure.putInt(context.contentResolver, Settings.Secure.LOCATION_MODE, mode)
        } catch (e: Exception) {
            Log.w(TAG, "WRITE_SECURE_SETTINGS lokasi gagal: ${e.message}")
            false
        }
    }

    private fun pollAndToggleLocationSwitch(
        context: Context,
        targetEnabled: Boolean,
        attempt: Int,
        onResult: (Boolean) -> Unit
    ) {
        if (isLocationEnabled(context) == targetEnabled) {
            onResult(true)
            return
        }
        val svc = JarvisAccessibilityService.instance
        if (svc == null || attempt >= SETTINGS_MAX_TRIES) {
            onResult(isLocationEnabled(context) == targetEnabled)
            return
        }

        val root = svc.rootInActiveWindow
        if (root != null) {
            val clicked = clickMainLocationSwitch(svc, root, targetEnabled)
            if (clicked) {
                postDelayedSafe(550L) {
                    if (isLocationEnabled(context) == targetEnabled) {
                        onResult(true)
                    } else {
                        pollAndToggleLocationSwitch(context, targetEnabled, attempt + 1, onResult)
                    }
                }
                return
            }
        }

        postDelayedSafe(SETTINGS_POLL_MS) {
            pollAndToggleLocationSwitch(context, targetEnabled, attempt + 1, onResult)
        }
    }

    private fun clickMainLocationSwitch(
        svc: AccessibilityService,
        root: android.view.accessibility.AccessibilityNodeInfo,
        targetEnabled: Boolean
    ): Boolean {
        val screenH = svc.resources.displayMetrics.heightPixels
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(root)
        var scanned = 0
        var topFallback: android.view.accessibility.AccessibilityNodeInfo? = null
        var topFallbackY = Int.MAX_VALUE

        val keywords = listOf("lokasi", "location", "layanan lokasi", "akses lokasi", "gunakan lokasi", "use location")

        while (queue.isNotEmpty() && scanned < 180) {
            val node = queue.removeFirst()
            scanned++

            if (node.isVisibleToUser) {
                val cls = node.className?.toString() ?: ""
                val isSwitch = node.isCheckable ||
                    cls.contains("Switch") ||
                    cls.contains("ToggleButton") ||
                    cls.contains("CompoundButton")

                if (isSwitch) {
                    if (node.isChecked == targetEnabled) {
                        return false
                    }
                    val rowText = collectRowText(node)
                    if (keywords.any { rowText.contains(it) }) {
                        return performClickOrParent(node)
                    }
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.top in 1 until (screenH * 0.45).toInt() && rect.top < topFallbackY) {
                        topFallbackY = rect.top
                        topFallback = node
                    }
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        val fallback = topFallback ?: return false
        if (fallback.isChecked == targetEnabled) return false
        return performClickOrParent(fallback)
    }

    private fun collectRowText(node: android.view.accessibility.AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        fun appendNode(n: android.view.accessibility.AccessibilityNodeInfo?) {
            if (n == null) return
            n.text?.let { sb.append(' ').append(it) }
            n.contentDescription?.let { sb.append(' ').append(it) }
        }
        appendNode(node)
        val parent = node.parent
        appendNode(parent)
        if (parent != null) {
            for (i in 0 until parent.childCount) {
                val sib = parent.getChild(i) ?: continue
                appendNode(sib)
                if (sib.childCount <= 4) {
                    for (j in 0 until sib.childCount) {
                        appendNode(sib.getChild(j))
                    }
                }
            }
        }
        return sb.toString().lowercase(Locale("id", "ID"))
    }

    // ==================== KLIK TOMBOL KIRIM WHATSAPP ====================

    private fun pollAndClickWhatsAppSend(attempt: Int, onResult: (Boolean) -> Unit) {
        val svc = JarvisAccessibilityService.instance
        if (svc == null || attempt >= SEND_BUTTON_MAX_TRIES) {
            onResult(false)
            return
        }

        val root = svc.rootInActiveWindow
        if (root != null) {
            val pkg = root.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (pkg.contains("whatsapp")) {
                val clicked = findAndClickSendNode(root)
                if (clicked) {
                    onResult(true)
                    return
                }
            }
        }

        postDelayedSafe(SEND_BUTTON_POLL_MS) {
            pollAndClickWhatsAppSend(attempt + 1, onResult)
        }
    }

    private fun findAndClickSendNode(root: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        queue.add(root)
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 220) {
            val node = queue.removeFirst()
            scanned++
            if (node.isVisibleToUser && node.isEnabled) {
                val id = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
                val desc = node.contentDescription?.toString()?.lowercase(Locale("id", "ID"))?.trim() ?: ""
                if (id.endsWith(":id/send") || desc == "kirim" || desc == "send") {
                    if (performClickOrParent(node)) return true
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun performClickOrParent(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var cur: android.view.accessibility.AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable &&
                cur.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun goHomeSafe() {
        JarvisAccessibilityService.goHome()
    }

    private fun postDelayedSafe(delayMs: Long, action: () -> Unit) {
        val r = object : Runnable {
            override fun run() {
                pendingRunnables.remove(this)
                action()
            }
        }
        pendingRunnables.add(r)
        mainHandler.postDelayed(r, delayMs)
    }

    fun cancelAll() {
        stopActiveLocationListener()
        for (r in pendingRunnables) {
            mainHandler.removeCallbacks(r)
        }
        pendingRunnables.clear()
        isBusy = false
    }
}
