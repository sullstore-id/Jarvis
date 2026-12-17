package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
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
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

object WhatsAppChatManager {

    private const val TAG = "JarvisWaChat"
    private const val DIRECT_TIMEOUT_MS = 6500L
    private const val SEARCH_TIMEOUT_MS = 10500L
    private const val POLL_INTERVAL_MS = 170L
    private const val PENDING_PROMPT_TTL_MS = 15000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val PAREN_REGEX = Regex("""\([^)]*\)""")
    private val TIME_ONLY_REGEX = Regex("""^\d{1,2}[:.]\d{2}$""")

    private val TRIGGER_REGEX = Regex(
        """^(?:kirim(?:\s+kan)?\s+(?:pesan|chat|wa|whatsapp)|chatting|chating|chat|pesan\s+ke|wa\s+ke|whatsapp\s+ke)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val OPTIONAL_PREPOSITIONS = setOf("ke", "sama", "dengan", "untuk", "buat", "si")
    private val MESSAGE_CONNECTORS = listOf("dengan pesan ", "bilang ", "katakan ", "tulis ", "pesannya ", "isinya ")
    private val SINGLE_CONNECTORS = setOf("bilang", "katakan", "tulis", "pesannya", "isinya")
    private val CANCEL_WORDS = listOf("batal", "batalkan", "gak jadi", "ga jadi", "nggak jadi", "tidak jadi", "cancel")

    private val BLOCKED_SEARCH_LABELS = setOf(
        "chat", "chats", "kontak", "contacts", "pesan", "messages",
        "meta ai", "tanya meta ai atau cari", "ask meta ai or search",
        "cari", "search", "belum dibaca", "unread", "foto", "photos",
        "video", "videos", "gif", "tautan", "links", "dokumen", "documents",
        "audio", "polling", "polls", "lainnya", "other", "saluran", "channels"
    )

    private enum class SendMode {
        DIRECT_LINK,
        SEARCH_IN_WHATSAPP
    }

    private enum class FlowStep {
        OPEN_SEARCH,
        TYPE_QUERY,
        PICK_CONTACT,
        WAIT_CHAT_OPEN,
        TYPE_MESSAGE,
        WAITING_SEND_BTN,
        VERIFYING_SEND
    }

    data class ContactEntry(
        val displayName: String,
        val normalizedFullTokens: List<String>,
        val normalizedBaseTokens: List<String>,
        val phoneDigits: String // Kosong berarti pakai fallback cari langsung di WhatsApp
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
        val mode: SendMode,
        var step: FlowStep,
        val targetPackage: String,
        val contactName: String,
        val message: String,
        val normalizedSnippet: String,
        val startedAtMs: Long,
        var didInjectText: Boolean = false,
        var searchBackAttempts: Int = 0,
        var searchTypeAttempts: Int = 0,
        var pickAttempts: Int = 0,
        var clickAttempts: Int = 0,
        var confirmChecks: Int = 0,
        var headerVerified: Boolean = false
    )

    private var pendingPrompt: PendingPrompt? = null
    private var activeSendAction: PendingSendAction? = null
    private var pollRunnable: Runnable? = null
    private var returnRunnable: Runnable? = null

    fun parseCommand(context: Context, rawText: String): ParseResult? {
        val afterWake = stripLeadingWakeWord(rawText)
        if (afterWake.isEmpty()) return null

        val match = TRIGGER_REGEX.find(afterWake) ?: return null
        val restRaw = match.groupValues[1].trim()
        if (restRaw.isEmpty()) return null

        val rawTokens = restRaw.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        if (rawTokens.isEmpty()) return null

        val contacts = if (hasContactsPermission(context)) loadPhoneContacts(context) else emptyList()

        // 1. Coba cocokkan langsung ke kontak HP (mendukung nama panjang, kata depan, & typo ejaan)
        var matched = matchContactFromTokens(contacts, rawTokens)
        if (matched == null && rawTokens.size >= 2) {
            val firstNorm = normalizeToken(rawTokens[0])
            if (firstNorm in OPTIONAL_PREPOSITIONS) {
                matched = matchContactFromTokens(contacts, rawTokens.drop(1))
            }
        }

        if (matched != null) {
            val (contact, consumedCount, usedTokens) = matched
            val messageRaw = extractCleanMessage(usedTokens.drop(consumedCount))
            return if (messageRaw.isEmpty()) {
                ParseResult.NeedMessage(contact)
            } else {
                ParseResult.Ready(contact, messageRaw)
            }
        }

        // 2. Fallback: tidak ketemu di kontak HP -> tetap lanjut cari langsung di dalam WhatsApp
        val workTokens = if (rawTokens.size >= 2 && normalizeToken(rawTokens[0]) in OPTIONAL_PREPOSITIONS) {
            rawTokens.drop(1)
        } else {
            rawTokens
        }
        if (workTokens.isEmpty()) return null

        val (fallbackName, messageTokens) = splitFallbackNameAndMessage(workTokens)
        val cleanFallbackName = fallbackName.trim(',', '.', ':', ';', '-').trim()
        if (normalizePhrase(cleanFallbackName).length < 2) {
            return ParseResult.ContactNotFound(restRaw)
        }

        val fallbackEntry = ContactEntry(
            displayName = cleanFallbackName.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
            },
            normalizedFullTokens = normalizePhrase(cleanFallbackName).split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() },
            normalizedBaseTokens = normalizePhrase(cleanFallbackName).split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() },
            phoneDigits = ""
        )

        val messageRaw = extractCleanMessage(messageTokens)
        return if (messageRaw.isEmpty()) {
            ParseResult.NeedMessage(fallbackEntry)
        } else {
            ParseResult.Ready(fallbackEntry, messageRaw)
        }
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

    fun sendChat(
        context: Context,
        contact: ContactEntry,
        message: String
    ): String {
        val appCtx = context.applicationContext
        val hasAccessibility = JarvisAccessibilityService.instance != null

        // Jalur 1: Kontak ditemukan di HP -> langsung buka chat pakai nomor (paling cepat)
        if (contact.phoneDigits.isNotEmpty()) {
            val launchedPkg = launchWhatsAppChat(appCtx, contact.phoneDigits, message)
                ?: return "Maaf tuan, aplikasi WhatsApp tidak ditemukan di perangkat ini."

            if (!hasAccessibility) {
                return "Pesan untuk ${contact.displayName} sudah saya siapkan, Tuan. Aktifkan Aksesibilitas agar terkirim otomatis."
            }

            cancelActiveSend()
            activeSendAction = PendingSendAction(
                mode = SendMode.DIRECT_LINK,
                step = FlowStep.WAITING_SEND_BTN,
                targetPackage = launchedPkg,
                contactName = contact.displayName,
                message = message,
                normalizedSnippet = normalizePhrase(message).take(18),
                startedAtMs = SystemClock.elapsedRealtime()
            )
            schedulePoll(appCtx, 320L)
            return "Baik tuan, mengirim pesan ke ${contact.displayName}."
        }

        // Jalur 2: Fallback -> buka WhatsApp, cari nama langsung, kirim, lalu balik ke awal WA
        val launchedPkg = launchWhatsAppMain(appCtx)
            ?: return "Maaf tuan, aplikasi WhatsApp tidak ditemukan di perangkat ini."

        if (!hasAccessibility) {
            return "WhatsApp sudah dibuka, Tuan. Aktifkan Aksesibilitas agar saya bisa mencari ${contact.displayName} otomatis."
        }

        cancelActiveSend()
        activeSendAction = PendingSendAction(
            mode = SendMode.SEARCH_IN_WHATSAPP,
            step = FlowStep.OPEN_SEARCH,
            targetPackage = launchedPkg,
            contactName = contact.displayName,
            message = message,
            normalizedSnippet = normalizePhrase(message).take(18),
            startedAtMs = SystemClock.elapsedRealtime()
        )
        schedulePoll(appCtx, 500L)
        return "Baik tuan, mencari ${contact.displayName} di WhatsApp."
    }

    fun cancelActiveSend() {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
        returnRunnable?.let { mainHandler.removeCallbacks(it) }
        returnRunnable = null
        activeSendAction = null
    }

    fun cancelAll() {
        clearPendingPrompt()
        cancelActiveSend()
    }

    // ==================== STATE MACHINE AUTO SEARCH + SEND + RETURN ====================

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

        val timeoutMs = if (action.mode == SendMode.DIRECT_LINK) DIRECT_TIMEOUT_MS else SEARCH_TIMEOUT_MS
        val elapsed = SystemClock.elapsedRealtime() - action.startedAtMs
        if (elapsed > timeoutMs) {
            val name = action.contactName
            val stepName = action.step
            cancelActiveSend()
            val hudMsg = if (stepName == FlowStep.PICK_CONTACT || stepName == FlowStep.OPEN_SEARCH) {
                "Tidak ketemu di WA: $name"
            } else {
                "Cek tombol kirim ke $name"
            }
            showHud(context, hudMsg, 2200L)
            return
        }

        val root = svc.rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: ""
        if (root == null || !pkg.startsWith("com.whatsapp")) {
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        when (action.step) {
            FlowStep.OPEN_SEARCH -> handleOpenSearchStep(context, svc, root, pkg, action)
            FlowStep.TYPE_QUERY -> handleTypeQueryStep(context, svc, root, pkg, action)
            FlowStep.PICK_CONTACT -> handlePickContactStep(context, svc, root, pkg, action)
            FlowStep.WAIT_CHAT_OPEN -> handleWaitChatOpenStep(context, root, pkg, action)
            FlowStep.TYPE_MESSAGE -> handleTypeMessageStep(context, svc, root, pkg, action)
            FlowStep.WAITING_SEND_BTN -> handleWaitingSendStep(context, svc, root, pkg, action, elapsed)
            FlowStep.VERIFYING_SEND -> handleVerifyingSendStep(context, svc, root, pkg, action)
        }
    }

    private fun handleOpenSearchStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        // Jika kolom pencarian sudah terbuka, langsung ketik nama kontak
        if (findSearchInputNode(root, pkg) != null) {
            action.step = FlowStep.TYPE_QUERY
            schedulePoll(context, 120L)
            return
        }

        // Jika WhatsApp sedang membuka ruang chat
        val entryNode = findChatEntryNode(root, pkg)
        if (entryNode != null) {
            val headerName = readChatHeaderName(root, pkg)
            if (headerName.isNotEmpty() && scoreNameMatch(headerName, action.contactName) >= 75) {
                action.headerVerified = true
                action.step = FlowStep.TYPE_MESSAGE
                schedulePoll(context, 160L)
                return
            }
            if (action.searchBackAttempts < 2) {
                action.searchBackAttempts++
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                schedulePoll(context, 380L)
                return
            }
        }

        // Cari ikon / kolom pencarian di layar utama WhatsApp
        val searchTrigger = findSearchTriggerNode(root, pkg)
        if (searchTrigger != null) {
            val tapped = performClickOrTap(svc, searchTrigger, forceTap = action.clickAttempts > 0)
            Log.d(TAG, "Klik Search WA: ok=$tapped")
            if (tapped) {
                action.clickAttempts = 0
                action.step = FlowStep.TYPE_QUERY
                schedulePoll(context, 380L)
                return
            }
            action.clickAttempts++
        }

        schedulePoll(context, 260L)
    }

    private fun handleTypeQueryStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        val searchInput = findSearchInputNode(root, pkg)
        if (searchInput == null) {
            action.searchTypeAttempts++
            if (action.searchTypeAttempts >= 4) {
                action.searchTypeAttempts = 0
                action.step = FlowStep.OPEN_SEARCH
            }
            schedulePoll(context, 250L)
            return
        }

        searchInput.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                action.contactName
            )
        }
        val ok = searchInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Log.d(TAG, "Ketik pencarian WA '${action.contactName}': ok=$ok")
        if (ok) {
            action.step = FlowStep.PICK_CONTACT
            schedulePoll(context, 620L)
        } else {
            schedulePoll(context, 260L)
        }
    }

    private fun handlePickContactStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        val (_, screenH) = getRealScreenSize(context)
        val matchNode = findMatchingSearchResult(root, pkg, action.contactName, screenH)
        if (matchNode == null) {
            action.pickAttempts++
            schedulePoll(context, if (action.pickAttempts <= 3) 350L else 280L)
            return
        }

        val tapped = performClickOrTap(svc, matchNode, forceTap = action.clickAttempts > 0)
        Log.d(TAG, "Pilih kontak hasil cari WA '${action.contactName}': ok=$tapped")
        if (tapped) {
            action.clickAttempts = 0
            action.step = FlowStep.WAIT_CHAT_OPEN
            schedulePoll(context, 400L)
        } else {
            action.clickAttempts++
            schedulePoll(context, 260L)
        }
    }

    private fun handleWaitChatOpenStep(
        context: Context,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        val entryNode = findChatEntryNode(root, pkg)
        if (entryNode != null) {
            action.step = FlowStep.TYPE_MESSAGE
            schedulePoll(context, 160L)
            return
        }
        action.pickAttempts++
        if (action.pickAttempts >= 7) {
            action.pickAttempts = 0
            action.step = FlowStep.PICK_CONTACT
        }
        schedulePoll(context, 240L)
    }

    private fun handleTypeMessageStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        // Pengaman: pastikan nama chat yang terbuka cocok sebelum mengirim pesan
        if (!action.headerVerified && action.mode == SendMode.SEARCH_IN_WHATSAPP) {
            val headerName = readChatHeaderName(root, pkg)
            if (headerName.isNotEmpty() && scoreNameMatch(headerName, action.contactName) < 60) {
                Log.w(TAG, "Header chat '$headerName' tidak cocok dengan '${action.contactName}', dibatalkan")
                cancelActiveSend()
                showHud(context, "Batal: chat bukan ${action.contactName}", 2200L)
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                return
            }
            action.headerVerified = true
        }

        val entryNode = findChatEntryNode(root, pkg)
        if (entryNode == null) {
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        entryNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                action.message
            )
        }
        val injected = entryNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Log.d(TAG, "Ketik pesan ke WA '${action.contactName}': ok=$injected")
        if (injected) {
            action.didInjectText = true
            action.step = FlowStep.WAITING_SEND_BTN
            schedulePoll(context, 250L)
        } else {
            schedulePoll(context, 220L)
        }
    }

    private fun handleWaitingSendStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction,
        elapsedMs: Long
    ) {
        val entryNode = findChatEntryNode(root, pkg)
        val normEntry = normalizePhrase(readActualEntryText(entryNode))
        val textReady = action.normalizedSnippet.isNotEmpty() &&
            normEntry.isNotEmpty() &&
            (normEntry.contains(action.normalizedSnippet) || action.normalizedSnippet.contains(normEntry))

        if (!textReady) {
            if (entryNode != null && normEntry.isEmpty() && !action.didInjectText && elapsedMs >= 1100L) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        action.message
                    )
                }
                if (entryNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    action.didInjectText = true
                    schedulePoll(context, 260L)
                    return
                }
            }
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        val sendBtn = findSendButton(root, pkg)
        if (sendBtn == null) {
            schedulePoll(context, POLL_INTERVAL_MS)
            return
        }

        val clicked = performClickOrTap(svc, sendBtn, forceTap = false)
        Log.d(TAG, "Klik kirim WA (${action.contactName}): ok=$clicked")
        if (clicked) {
            action.clickAttempts++
            action.confirmChecks = 0
            action.step = FlowStep.VERIFYING_SEND
            schedulePoll(context, 300L)
        } else {
            schedulePoll(context, POLL_INTERVAL_MS)
        }
    }

    private fun handleVerifyingSendStep(
        context: Context,
        svc: JarvisAccessibilityService,
        root: AccessibilityNodeInfo,
        pkg: String,
        action: PendingSendAction
    ) {
        action.confirmChecks++
        val entryNode = findChatEntryNode(root, pkg)
        val normEntry = normalizePhrase(readActualEntryText(entryNode))

        if (entryNode != null && normEntry.isEmpty()) {
            val name = action.contactName
            val mode = action.mode
            finishSendAndReturn(context, svc, mode, "Terkirim ke $name")
            return
        }

        if (action.clickAttempts < 2 && action.confirmChecks >= 2) {
            val retryBtn = findSendButton(root, pkg)
            if (retryBtn != null && performClickOrTap(svc, retryBtn, forceTap = true)) {
                action.clickAttempts++
                action.confirmChecks = 0
                schedulePoll(context, 340L)
                return
            }
        }

        if (action.confirmChecks >= 3) {
            val name = action.contactName
            val mode = action.mode
            finishSendAndReturn(context, svc, mode, "Pesan ke $name diproses")
            return
        }

        schedulePoll(context, 260L)
    }

    private fun finishSendAndReturn(
        context: Context,
        svc: JarvisAccessibilityService,
        mode: SendMode,
        statusMessage: String
    ) {
        cancelActiveSend()
        showHud(context, statusMessage, 1900L)

        // Kembali ke tampilan awal WhatsApp / layar sebelumnya setelah pesan terkirim
        returnRunnable = Runnable {
            returnRunnable = null
            val activeSvc = JarvisAccessibilityService.instance ?: return@Runnable
            activeSvc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)

            if (mode == SendMode.SEARCH_IN_WHATSAPP) {
                returnRunnable = Runnable {
                    returnRunnable = null
                    val s = JarvisAccessibilityService.instance ?: return@Runnable
                    val curRoot = s.rootInActiveWindow
                    val curPkg = curRoot?.packageName?.toString() ?: ""
                    if (curRoot != null && curPkg.startsWith("com.whatsapp") &&
                        findSearchInputNode(curRoot, curPkg) != null
                    ) {
                        s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    }
                }
                mainHandler.postDelayed(returnRunnable!!, 260L)
            }
        }
        mainHandler.postDelayed(returnRunnable!!, 350L)
    }

    // ==================== PENCARIAN NODE WHATSAPP ====================

    private fun findSearchTriggerNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val candidateIds = listOf(
            "$pkg:id/menuitem_search",
            "$pkg:id/my_search_bar",
            "$pkg:id/search_bar",
            "$pkg:id/search_bar_inner_layout"
        )
        for (id in candidateIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            if (!found.isNullOrEmpty()) {
                found.firstOrNull { it.isVisibleToUser }?.let { return it }
            }
        }

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 160) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 18) continue
            if (node.isVisibleToUser) {
                val desc = node.contentDescription?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                val txt = node.text?.toString()?.lowercase(Locale.ROOT)?.trim() ?: ""
                val matchDesc = desc == "cari" || desc == "search" ||
                    desc.contains("meta ai atau cari") || desc.contains("meta ai or search")
                val matchTxt = txt == "cari" || txt == "search" ||
                    txt.contains("meta ai atau cari") || txt.contains("meta ai or search")
                if (matchDesc || matchTxt) return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return null
    }

    private fun findSearchInputNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val candidateIds = listOf(
            "$pkg:id/search_src_text",
            "$pkg:id/search_input"
        )
        for (id in candidateIds) {
            val found = root.findAccessibilityNodeInfosByViewId(id)
            if (!found.isNullOrEmpty()) {
                found.firstOrNull { it.isVisibleToUser }?.let { return it }
            }
        }

        val entryNode = findChatEntryNode(root, pkg)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 120) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 18) continue
            if (node.isVisibleToUser &&
                node.className?.toString()?.contains("EditText") == true &&
                node != entryNode
            ) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return null
    }

    private fun findMatchingSearchResult(
        root: AccessibilityNodeInfo,
        pkg: String,
        targetName: String,
        screenH: Int
    ): AccessibilityNodeInfo? {
        val searchInput = findSearchInputNode(root, pkg)
        val searchRect = Rect()
        val minY = if (searchInput != null) {
            searchInput.getBoundsInScreen(searchRect)
            searchRect.bottom
        } else {
            (screenH * 0.14f).toInt()
        }

        // Prioritas 1: View ID resmi nama chat/kontak di hasil pencarian WhatsApp
        val idCandidates = ArrayList<AccessibilityNodeInfo>(16)
        for (id in listOf("$pkg:id/conversations_row_contact_name", "$pkg:id/contactpicker_row_name")) {
            root.findAccessibilityNodeInfosByViewId(id)?.let { found ->
                idCandidates.addAll(found.filter { it.isVisibleToUser })
            }
        }
        pickBestCandidate(idCandidates, targetName, minY, screenH, strictMode = false)?.let {
            return it
        }

        // Prioritas 2: Fallback scan TextView di bawah search bar
        val fallbackCandidates = ArrayList<AccessibilityNodeInfo>(24)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(Pair(root, 0))
        var scanned = 0
        while (queue.isNotEmpty() && scanned < 220) {
            val (node, depth) = queue.removeFirst()
            scanned++
            if (depth > 22) continue
            if (node.isVisibleToUser &&
                node.className?.toString()?.contains("TextView") == true
            ) {
                fallbackCandidates.add(node)
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(Pair(it, depth + 1)) }
            }
        }
        return pickBestCandidate(fallbackCandidates, targetName, minY, screenH, strictMode = true)
    }

    private fun pickBestCandidate(
        nodes: List<AccessibilityNodeInfo>,
        targetName: String,
        minY: Int,
        screenH: Int,
        strictMode: Boolean
    ): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestLen = Int.MAX_VALUE
        var bestTop = Int.MAX_VALUE
        val rect = Rect()

        for (node in nodes) {
            node.getBoundsInScreen(rect)
            if (rect.top <= minY || rect.bottom >= screenH * 0.92f) continue
            if (rect.width() <= 0 || rect.height() <= 0) continue

            val text = node.text?.toString()?.trim() ?: ""
            if (text.isEmpty() || text.length > 48) continue
            val lower = text.lowercase(Locale("id", "ID"))
            if (lower in BLOCKED_SEARCH_LABELS) continue
            if (TIME_ONLY_REGEX.matches(lower)) continue
            if (strictMode && lower.split(MULTI_SPACE_REGEX).size > 5) continue

            val score = scoreNameMatch(text, targetName)
            val minAcceptable = if (strictMode) 75 else 60
            if (score < minAcceptable) continue

            val isBetter = score > bestScore ||
                (score == bestScore && text.length < bestLen) ||
                (score == bestScore && text.length == bestLen && rect.top < bestTop)

            if (isBetter) {
                bestScore = score
                bestLen = text.length
                bestTop = rect.top
                bestNode = node
            }
        }
        return bestNode
    }

    private fun readChatHeaderName(root: AccessibilityNodeInfo, pkg: String): String {
        val found = root.findAccessibilityNodeInfosByViewId("$pkg:id/conversation_contact_name")
        return found?.firstOrNull { it.isVisibleToUser }?.text?.toString()?.trim() ?: ""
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
                val idName = node.viewIdResourceName?.lowercase(Locale.ROOT) ?: ""
                if (!idName.contains("search")) return node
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
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
        if (!byId.isNullOrEmpty()) {
            val candidate = byId.firstOrNull {
                it.isVisibleToUser && it.isEnabled && !isVoiceOrCameraButton(it)
            }
            if (candidate != null) return candidate
        }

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
            while (cur != null && depth < 4) {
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
                } catch (e: Exception) {
                    Log.w(TAG, "Gagal membuka $pkg ($uriStr): ${e.message}")
                }
            }
        }
        return null
    }

    private fun launchWhatsAppMain(context: Context): String? {
        val waPackages = listOf("com.whatsapp", "com.whatsapp.w4b")
        for (pkg in waPackages) {
            try {
                val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                context.startActivity(intent)
                return pkg
            } catch (e: Exception) {
                Log.w(TAG, "Gagal membuka $pkg: ${e.message}")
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

        return list.sortedWith(
            compareByDescending<ContactEntry> { it.normalizedFullTokens.size }
                .thenByDescending { it.displayName.length }
        )
    }

    private fun matchContactFromTokens(
        contacts: List<ContactEntry>,
        rawTokens: List<String>
    ): Triple<ContactEntry, Int, List<String>>? {
        if (contacts.isEmpty()) return null
        val normTokens = rawTokens.map { normalizeToken(it) }
        val phonTokens = normTokens.map { normalizePhonetic(it) }

        // 1. Cocokkan nama lengkap persis (urutan terpanjang dulu)
        for (c in contacts) {
            val ct = c.normalizedFullTokens
            if (ct.isNotEmpty() && startsWithTokens(normTokens, ct)) {
                return Triple(c, ct.size, rawTokens)
            }
        }

        // 2. Cocokkan nama tanpa keterangan dalam kurung
        for (c in contacts) {
            val bt = c.normalizedBaseTokens
            if (bt.isNotEmpty() && bt != c.normalizedFullTokens && startsWithTokens(normTokens, bt)) {
                return Triple(c, bt.size, rawTokens)
            }
        }

        // 3. Cocokkan nama lengkap secara fonetik (mis. "Nindy" == "Nindi", "Rizky" == "Rizki")
        for (c in contacts) {
            val ctPhon = c.normalizedFullTokens.map { normalizePhonetic(it) }
            if (ctPhon.isNotEmpty() && startsWithTokens(phonTokens, ctPhon)) {
                return Triple(c, ctPhon.size, rawTokens)
            }
            val btPhon = c.normalizedBaseTokens.map { normalizePhonetic(it) }
            if (btPhon.isNotEmpty() && btPhon != ctPhon && startsWithTokens(phonTokens, btPhon)) {
                return Triple(c, btPhon.size, rawTokens)
            }
        }

        // 4. Cocokkan kata pertama saja (persis / fonetik, min 3 huruf)
        val firstNorm = normTokens.firstOrNull() ?: ""
        val firstPhon = phonTokens.firstOrNull() ?: ""
        if (firstNorm.length >= 3) {
            val firstMatch = contacts.firstOrNull {
                val b0 = it.normalizedBaseTokens.firstOrNull() ?: ""
                val f0 = it.normalizedFullTokens.firstOrNull() ?: ""
                b0 == firstNorm || f0 == firstNorm ||
                    normalizePhonetic(b0) == firstPhon || normalizePhonetic(f0) == firstPhon
            }
            if (firstMatch != null) {
                return Triple(firstMatch, 1, rawTokens)
            }
        }

        // 5. Cocokkan kata yang ada di tengah/belakang nama kontak (mis. "Kak Nindy", "Dek Nindi")
        if (firstNorm.length >= 3) {
            val containsMatch = contacts
                .filter { c ->
                    c.normalizedFullTokens.any { tok ->
                        tok == firstNorm || normalizePhonetic(tok) == firstPhon
                    }
                }
                .minByOrNull { it.normalizedFullTokens.size }
            if (containsMatch != null) {
                return Triple(containsMatch, 1, rawTokens)
            }
        }

        // 6. Fuzzy match untuk salah tangkap 1-2 huruf oleh speech recognizer (min 4 huruf)
        if (firstPhon.length >= 4) {
            var bestFuzzy: ContactEntry? = null
            var bestDist = Int.MAX_VALUE
            for (c in contacts) {
                for (tok in c.normalizedFullTokens) {
                    val tokPhon = normalizePhonetic(tok)
                    if (tokPhon.length < 4) continue
                    val dist = levenshtein(firstPhon, tokPhon)
                    val maxAllowed = if (maxOf(firstPhon.length, tokPhon.length) >= 7) 2 else 1
                    if (dist <= maxAllowed && dist < bestDist) {
                        bestDist = dist
                        bestFuzzy = c
                    }
                }
            }
            if (bestFuzzy != null) {
                return Triple(bestFuzzy, 1, rawTokens)
            }
        }

        return null
    }

    private fun splitFallbackNameAndMessage(workTokens: List<String>): Pair<String, List<String>> {
        // Jika ada kata penghubung eksplisit (mis. "Bang Reza bilang aku di jalan"), pisahkan di situ
        val connIdx = workTokens.indexOfFirst { idxToken ->
            normalizeToken(idxToken) in SINGLE_CONNECTORS
        }
        if (connIdx > 0) {
            return Pair(
                workTokens.take(connIdx).joinToString(" "),
                workTokens.drop(connIdx)
            )
        }
        if (workTokens.size >= 3) {
            for (i in 1 until workTokens.size - 1) {
                if (normalizeToken(workTokens[i]) == "dengan" && normalizeToken(workTokens[i + 1]) == "pesan") {
                    return Pair(
                        workTokens.take(i).joinToString(" "),
                        workTokens.drop(i)
                    )
                }
            }
        }

        // Default: kata pertama dianggap nama target WA, sisanya isi pesan
        return Pair(workTokens[0], workTokens.drop(1))
    }

    // ==================== HELPER PENCOCOKAN & TEKS ====================

    private fun scoreNameMatch(candidateName: String, query: String): Int {
        val candNorm = normalizePhrase(candidateName)
        val queryNorm = normalizePhrase(query)
        if (candNorm.isEmpty() || queryNorm.isEmpty()) return 0

        val candPhon = normalizePhonetic(candNorm)
        val queryPhon = normalizePhonetic(queryNorm)

        if (candNorm == queryNorm) return 120
        if (candPhon == queryPhon) return 110
        if (candNorm.startsWith("$queryNorm ") || candPhon.startsWith("$queryPhon ")) return 100

        val candTokens = candNorm.split(MULTI_SPACE_REGEX)
        val candPhonTokens = candTokens.map { normalizePhonetic(it) }
        if (candTokens.any { it == queryNorm }) return 92
        if (candPhonTokens.any { it == queryPhon }) return 88

        if (queryNorm.length >= 3 && (candNorm.contains(queryNorm) || candPhon.contains(queryPhon))) {
            return 78
        }

        if (queryPhon.length >= 4) {
            for (tokPhon in candPhonTokens) {
                if (tokPhon.length < 4) continue
                val maxAllowed = if (maxOf(queryPhon.length, tokPhon.length) >= 7) 2 else 1
                if (levenshtein(queryPhon, tokPhon) <= maxAllowed) return 65
            }
        }
        return 0
    }

    private fun normalizePhonetic(text: String): String {
        val base = text.lowercase(Locale("id", "ID"))
            .replace("ie", "i")
            .replace("oe", "u")
            .replace("tj", "c")
            .replace("dj", "j")
            .replace("kh", "h")
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("y", "i")
        if (base.length <= 1) return base
        val sb = StringBuilder(base.length)
        var prev = '\u0000'
        for (ch in base) {
            if (ch != prev || ch == ' ') {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (abs(a.length - b.length) > 2) return 99
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            System.arraycopy(cur, 0, prev, 0, b.length + 1)
        }
        return prev[b.length]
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

    private fun getRealScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun showHud(context: Context, message: String, hideDelayMs: Long) {
        DynamicBarController.show(context, message, DynamicBarController.STATE_LISTENING)
        DynamicBarController.hideWithDelay(hideDelayMs)
    }
}
