package com.jarvis.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.util.ArrayDeque
import java.util.Locale

object WhatsAppChatManager {

    private const val TAG = "JarvisWaChat"
    private const val SEND_TIMEOUT_MS = 6500L
    private const val FIRST_POLL_DELAY_MS = 350L
    private const val POLL_INTERVAL_MS = 180L
    private const val PENDING_PROMPT_TTL_MS = 15000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val PAREN_REGEX = Regex("""\([^)]*\)""")

    private val TRIGGER_REGEX = Regex(
        """^(?:kirim(?:\s+kan)?\s+(?:pesan|chat|wa|whatsapp)|chatting|chating|chat|pesan\s+ke|wa\s+ke|whatsapp\s+ke)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val OPTIONAL_PREPOSITIONS = setOf("ke", "sama", "dengan", "untuk", "buat", "si")
    private val MESSAGE_CONNECTORS = listOf("dengan pesan ", "bilang ", "katakan ", "tulis ", "pesannya ", "isinya ")
    private val CANCEL_WORDS = listOf("batal", "batalkan", "gak jadi", "ga jadi", "nggak jadi", "tidak jadi", "cancel")

    data class ContactEntry(
        val displayName: String,
        val normalizedFullTokens: List<String>,
        val normalizedBaseTokens: List<String>,
        val phoneDigits: String
    )

    sealed class ParseResult {
        data class Ready(val contact: ContactEntry, val message: String) : ParseResult()
        data class NeedMessage(val contact: ContactEntry) : ParseResult()
        data class ContactNotFound(val query: String) : ParseResult()
        object NoContactsPermission : ParseResult()
    }

    private data class PendingPrompt(
        val contact: ContactEntry,
        val createdAtMs: Long
    )

    private data class PendingSendAction(
        val targetPackage: String,
        val contactName: String,
        val message: String,
        val normalizedSnippet: String,
        val startedAtMs: Long,
        var didInjectText: Boolean = false,
        var clickAttempts: Int = 0,
        var waitingConfirm: Boolean = false,
        var confirmChecks: Int = 0
    )

    private var pendingPrompt: PendingPrompt? = null
    private var activeSendAction: PendingSendAction? = null
    private var pollRunnable: Runnable? = null

    fun parseCommand(context: Context, rawText: String): ParseResult? {
        val afterWake = stripLeadingWakeWord(rawText)
        if (afterWake.isEmpty()) return null

        val match = TRIGGER_REGEX.find(afterWake) ?: return null
        val restRaw = match.groupValues[1].trim()
        if (restRaw.isEmpty()) return null

        if (!hasContactsPermission(context)) {
            return ParseResult.NoContactsPermission
        }

        val contacts = loadPhoneContacts(context)
        val rawTokens = restRaw.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        if (rawTokens.isEmpty()) return null

        // Cocokkan langsung dulu (aman buat kontak yang depannya "Si ...")
        var matched = matchContactFromTokens(contacts, rawTokens)
        if (matched == null && rawTokens.size >= 2) {
            val firstNorm = normalizeToken(rawTokens[0])
            if (firstNorm in OPTIONAL_PREPOSITIONS) {
                matched = matchContactFromTokens(contacts, rawTokens.drop(1))
            }
        }

        if (matched == null) {
            val cleanedTokens = if (rawTokens.size >= 2 && normalizeToken(rawTokens[0]) in OPTIONAL_PREPOSITIONS) {
                rawTokens.drop(1)
            } else {
                rawTokens
            }
            val guessedQuery = cleanedTokens.take(2).joinToString(" ").trim(',', '.', ':', ';', '-')
            return ParseResult.ContactNotFound(guessedQuery.ifEmpty { restRaw })
        }

        val (contact, consumedCount) = matched
        val messageRaw = extractCleanMessage(matched.third.drop(consumedCount))
        if (messageRaw.isEmpty()) {
            return ParseResult.NeedMessage(contact)
        }
        return ParseResult.Ready(contact, messageRaw)
    }

    fun setPendingPrompt(contact: ContactEntry) {
        pendingPrompt = PendingPrompt(
            contact = contact,
            createdAtMs = SystemClock.elapsedRealtime()
        )
    }

    fun clearPendingPrompt() {
        pendingPrompt = null
    }

    /**
     * Dipanggil saat user menjawab pertanyaan "Mau kirim pesan apa ke [Nama]?"
     * Return Pair(contact, message) jika siap dikirim, atau Pair(contact, "") jika dibatalkan.
     */
    fun consumePendingMessage(rawMessage: String): Pair<ContactEntry, String>? {
        val prompt = pendingPrompt ?: return null
        pendingPrompt = null

        val elapsed = SystemClock.elapsedRealtime() - prompt.createdAtMs
        if (elapsed > PENDING_PROMPT_TTL_MS) return null

        val cleaned = rawMessage.trim()
        if (cleaned.isEmpty()) return null

        val lower = cleaned.lowercase(Locale("id", "ID"))
        if (CANCEL_WORDS.any { lower == it || lower.startsWith("$it ") }) {
            return Pair(prompt.contact, "")
        }

        val tokens = cleaned.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        val finalMsg = extractCleanMessage(tokens)
        return Pair(prompt.contact, finalMsg)
    }

    /**
     * Buka chat WhatsApp ke kontak dengan teks siap kirim, lalu otomatis tekan tombol Kirim.
     * Return pesan status untuk langsung dibacakan TTS.
     */
    fun sendChat(
        context: Context,
        contact: ContactEntry,
        message: String
    ): String {
        val appCtx = context.applicationContext
        val launchedPkg = launchWhatsAppChat(appCtx, contact.phoneDigits, message)
            ?: return "Maaf tuan, aplikasi WhatsApp tidak ditemukan di perangkat ini."

        if (JarvisAccessibilityService.instance == null) {
            return "Pesan untuk ${contact.displayName} sudah saya siapkan, Tuan. Aktifkan Aksesibilitas agar terkirim otomatis."
        }

        cancelActiveSend()
        val normalizedSnippet = normalizePhrase(message).take(18)
        activeSendAction = PendingSendAction(
            targetPackage = launchedPkg,
            contactName = contact.displayName,
            message = message,
            normalizedSnippet = normalizedSnippet,
            startedAtMs = SystemClock.elapsedRealtime()
        )
        schedulePoll(appCtx, FIRST_POLL_DELAY_MS)

        return "Baik tuan, mengirim pesan ke ${contact.displayName}."
    }

    fun cancelActiveSend() {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
        activeSendAction = null
    }

    fun cancelAll() {
        clearPendingPrompt()
        cancelActiveSend()
    }

    // ==================== AUTO-CLICK TOMBOL KIRIM WHATSAPP ====================

    private fun schedulePoll(context: Context, delayMs: Long) {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = Runnable {
            pollRunnable = null
            processSendStep(context)
        }
        mainHandler.postDelayed(pollRunnable!!, delayMs)
    }

    private fun processSendStep(context: Context) {
        val action = activeSendAction ?: return
        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            cancelActiveSend()
            return
        }

        val elapsed = SystemClock.elapsedRealtime() - action.startedAtMs
        if (elapsed > SEND_TIMEOUT_MS) {
            val name = action.contactName
            cancelActiveSend()
            DynamicBarController.show(
                context,
                "Cek tombol kirim ke $name",
                DynamicBarController.STATE_LISTENING
            )
            DynamicBarController.hideWithDelay(2000L)
            return
        }

        val root = svc.rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: ""
        if (root == null || !pkg.startsWith("com.whatsapp")) {
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        val entryNode = findChatEntryNode(root, pkg)
        val entryText = readActualEntryText(entryNode)
        val normEntry = normalizePhrase(entryText)

        // Tahap verifikasi setelah tombol Kirim ditekan
        if (action.waitingConfirm) {
            action.confirmChecks++
            if (entryNode != null && normEntry.isEmpty()) {
                val name = action.contactName
                cancelActiveSend()
                DynamicBarController.show(
                    context,
                    "Terkirim ke $name",
                    DynamicBarController.STATE_LISTENING
                )
                DynamicBarController.hideWithDelay(1800L)
                return
            }
            if (action.clickAttempts < 2 && action.confirmChecks >= 2) {
                val retryBtn = findSendButton(root, pkg)
                if (retryBtn != null) {
                    val tapped = performClickOrTap(svc, retryBtn, forceTap = true)
                    if (tapped) {
                        action.clickAttempts++
                        action.confirmChecks = 0
                        schedulePoll(context, 380L)
                        return
                    }
                }
            }
            if (action.confirmChecks >= 3) {
                val name = action.contactName
                cancelActiveSend()
                DynamicBarController.show(
                    context,
                    "Pesan ke $name diproses",
                    DynamicBarController.STATE_LISTENING
                )
                DynamicBarController.hideWithDelay(1800L)
                return
            }
            schedulePoll(context, 280L)
            return
        }

        // Pastikan teks pesan sudah masuk ke kolom chat sebelum klik kirim
        val textReady = action.normalizedSnippet.isNotEmpty() &&
            normEntry.isNotEmpty() &&
            (normEntry.contains(action.normalizedSnippet) || action.normalizedSnippet.contains(normEntry))

        if (!textReady) {
            // Jika kolom chat kosong setelah 1,3 detik, suntikkan teks sebagai cadangan
            if (entryNode != null && normEntry.isEmpty() && !action.didInjectText && elapsed >= 1300L) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        action.message
                    )
                }
                val injected = entryNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (injected) {
                    action.didInjectText = true
                    Log.d(TAG, "Inject fallback teks WA berhasil")
                    schedulePoll(context, 300L)
                    return
                }
            }
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        // Teks sudah terverifikasi ada di kolom chat -> langsung tekan tombol Kirim!
        val sendBtn = findSendButton(root, pkg)
        if (sendBtn == null) {
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        val clicked = performClickOrTap(svc, sendBtn, forceTap = false)
        Log.d(TAG, "Klik kirim WA (${action.contactName}): ok=$clicked")
        if (clicked) {
            action.clickAttempts++
            action.waitingConfirm = true
            schedulePoll(context, 320L)
        } else {
            schedulePoll(context, POLL_INTERVAL_MS)
        }
    }

    private fun findChatEntryNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")
        if (!byId.isNullOrEmpty()) {
            byId.firstOrNull { it.isVisibleToUser }?.let { return it }
        }

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 140) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 20) continue
            if (node.isVisibleToUser && node.className?.toString()?.contains("EditText") == true) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return null
    }

    private fun readActualEntryText(entryNode: AccessibilityNodeInfo?): String {
        if (entryNode == null) return ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && entryNode.isShowingHintText) {
            return ""
        }
        return entryNode.text?.toString()?.trim() ?: ""
    }

    private fun findSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        // Prioritas 1: View ID resmi tombol kirim WhatsApp
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        if (!byId.isNullOrEmpty()) {
            val candidate = byId.firstOrNull {
                it.isVisibleToUser && it.isEnabled && !isVoiceOrCameraButton(it)
            }
            if (candidate != null) return candidate
        }

        // Prioritas 2: contentDescription persis "kirim" / "send" (hindari voice note & lokasi)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 180) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 22) continue
            if (node.isVisibleToUser && node.isEnabled && !isVoiceOrCameraButton(node)) {
                val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                if (desc == "kirim" || desc == "send") {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return null
    }

    private fun isVoiceOrCameraButton(node: AccessibilityNodeInfo): Boolean {
        val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
        return desc.contains("suara") ||
            desc.contains("voice") ||
            desc.contains("rekam") ||
            desc.contains("record") ||
            desc.contains("mikrofon") ||
            desc.contains("mic") ||
            desc.contains("kamera") ||
            desc.contains("camera")
    }

    private fun performClickOrTap(
        svc: JarvisAccessibilityService,
        node: AccessibilityNodeInfo,
        forceTap: Boolean
    ): Boolean {
        if (!forceTap) {
            var cur: AccessibilityNodeInfo? = node
            var depth = 0
            while (cur != null && depth < 3) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                cur = cur.parent
                depth++
            }
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return svc.dispatchSingleTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 65L)
    }

    // ==================== INTENT WHATSAPP & KONTAK ====================

    private fun launchWhatsAppChat(context: Context, phoneDigits: String, message: String): String? {
        val encoded = Uri.encode(message)
        val waPackages = listOf("com.whatsapp", "com.whatsapp.w4b")
        val uriStrings = listOf(
            "whatsapp://send?phone=$phoneDigits&text=$encoded",
            "https://api.whatsapp.com/send?phone=$phoneDigits&text=$encoded"
        )

        for (pkg in waPackages) {
            for (uriStr in uriStrings) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
                        setPackage(pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(intent)
                    return pkg
                } catch (_: ActivityNotFoundException) {
                    // Coba kombinasi berikutnya
                } catch (e: Exception) {
                    Log.w(TAG, "Gagal membuka $pkg ($uriStr): ${e.message}")
                }
            }
        }
        return null
    }

    private fun hasContactsPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun loadPhoneContacts(context: Context): List<ContactEntry> {
        val list = ArrayList<ContactEntry>(64)
        val seenKeys = HashSet<String>()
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
                    val rawNum = if (numIdx >= 0) cursor.getString(numIdx)?.trim() ?: "" else ""
                    if (name.isEmpty() || rawNum.isEmpty()) continue

                    val phoneDigits = normalizePhoneForWhatsApp(rawNum) ?: continue
                    val fullTokens = normalizePhrase(name).split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
                    if (fullTokens.isEmpty()) continue

                    val baseName = PAREN_REGEX.replace(name, " ").trim()
                    val baseTokens = normalizePhrase(baseName).split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }

                    val dedupKey = "${fullTokens.joinToString("_")}|$phoneDigits"
                    if (!seenKeys.add(dedupKey)) continue

                    list.add(
                        ContactEntry(
                            displayName = name,
                            normalizedFullTokens = fullTokens,
                            normalizedBaseTokens = baseTokens,
                            phoneDigits = phoneDigits
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membaca kontak: ${e.message}")
        }

        // Urutkan nama terpanjang lebih dulu supaya nama 2-3 kata diprioritaskan
        return list.sortedWith(
            compareByDescending<ContactEntry> { it.normalizedFullTokens.size }
                .thenByDescending { it.displayName.length }
        )
    }

    private fun matchContactFromTokens(
        contacts: List<ContactEntry>,
        rawTokens: List<String>
    ): Triple<ContactEntry, Int, List<String>>? {
        val normTokens = rawTokens.map { normalizeToken(it) }

        // 1. Cocokkan nama lengkap (urutan terpanjang dulu)
        for (c in contacts) {
            val ct = c.normalizedFullTokens
            if (ct.isNotEmpty() && startsWithTokens(normTokens, ct)) {
                return Triple(c, ct.size, rawTokens)
            }
        }

        // 2. Cocokkan nama tanpa keterangan dalam kurung, mis. "Mama (Rumah)" -> "mama"
        for (c in contacts) {
            val bt = c.normalizedBaseTokens
            if (bt.isNotEmpty() && bt != c.normalizedFullTokens && startsWithTokens(normTokens, bt)) {
                return Triple(c, bt.size, rawTokens)
            }
        }

        // 3. Fallback nama panggilan / kata pertama saja (minimal 3 huruf), mis. "Adek" -> "Adek Icha"
        val firstWord = normTokens.firstOrNull() ?: ""
        if (firstWord.length >= 3) {
            val firstMatch = contacts.firstOrNull {
                it.normalizedBaseTokens.firstOrNull() == firstWord ||
                    it.normalizedFullTokens.firstOrNull() == firstWord
            }
            if (firstMatch != null) {
                return Triple(firstMatch, 1, rawTokens)
            }
        }

        return null
    }

    private fun startsWithTokens(haystack: List<String>, prefix: List<String>): Boolean {
        if (haystack.size < prefix.size) return false
        for (i in prefix.indices) {
            if (haystack[i] != prefix[i]) return false
        }
        return true
    }

    private fun normalizePhoneForWhatsApp(raw: String): String? {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7) return null

        return when {
            hasPlus -> digits
            digits.startsWith("62") -> digits
            digits.startsWith("0") -> "62" + digits.substring(1)
            digits.startsWith("8") -> "62$digits"
            else -> digits
        }
    }

    // ==================== HELPER TEKS ====================

    private fun stripLeadingWakeWord(raw: String): String {
        val lower = raw.lowercase(Locale("id", "ID")).trim()
        val idx = lower.indexOf("jarvis")
        val sliced = if (idx != -1) {
            raw.substring(idx + "jarvis".length)
        } else {
            raw
        }
        return sliced.trimStart(' ', ',', '.', ':', ';', '-').trim()
    }

    private fun extractCleanMessage(tokens: List<String>): String {
        if (tokens.isEmpty()) return ""
        var msg = tokens.joinToString(" ").trimStart(',', '.', ':', ';', '-', ' ').trim()
        if (msg.isEmpty()) return ""

        val lower = msg.lowercase(Locale("id", "ID"))
        for (conn in MESSAGE_CONNECTORS) {
            if (lower.startsWith(conn)) {
                msg = msg.substring(conn.length).trimStart(',', '.', ':', ';', '-', ' ').trim()
                break
            }
        }
        if (msg.isEmpty()) return ""
        return msg.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
        }
    }

    private fun normalizeToken(token: String): String {
        return NON_ALNUM_REGEX.replace(token.lowercase(Locale("id", "ID")), "").trim()
    }

    private fun normalizePhrase(text: String): String {
        val stripped = NON_ALNUM_REGEX.replace(text.lowercase(Locale("id", "ID")), " ")
        return MULTI_SPACE_REGEX.replace(stripped, " ").trim()
    }
}
