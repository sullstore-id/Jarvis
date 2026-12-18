package com.jarvis.assistant

import android.app.Notification
import android.app.Person
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import java.util.Locale

object NotificationReplyManager {

    private const val TAG = "JarvisNotifReply"
    private const val MAX_STORED = 15

    private val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
    private val COUNT_SUFFIX_REGEX = Regex("""\s*\(\d+\s+(pesan|messages?)\)\s*""", RegexOption.IGNORE_CASE)
    private val SUMMARY_TEXT_REGEX = Regex("""^\d+\s+(pesan|messages?)\s*(baru|new)?$""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val NOISE_PHRASES = listOf(
        "memeriksa pesan baru",
        "checking for new messages",
        "mencadangkan pesan",
        "backing up messages",
        "panggilan suara masuk",
        "panggilan video masuk",
        "panggilan suara berlangsung",
        "panggilan video berlangsung",
        "whatsapp web sedang aktif",
        "menghubungkan",
        "mengirim"
    )

    private val CANCEL_WORDS = setOf(
        "batal", "batalkan", "tidak", "nggak", "gak", "gak jadi",
        "engga", "enggak", "skip", "lewati", "jangan", "nanti aja", "nanti saja", "sudah", "cukup"
    )

    data class IncomingMessage(
        val key: String,
        val packageName: String,
        val senderLabel: String,
        val contactLookupName: String,
        val authorName: String,
        val text: String,
        val timestamp: Long,
        val isGroup: Boolean,
        val replyPendingIntent: PendingIntent?,
        val remoteInputs: Array<RemoteInput>?
    )

    data class DirectReplyRequest(
        val targetName: String?,
        val replyText: String
    )

    sealed class PendingReplyAction {
        object Cancel : PendingReplyAction()
        object NextMessage : PendingReplyAction()
        data class Send(val message: IncomingMessage, val replyText: String) : PendingReplyAction()
    }

    sealed class SendResult {
        data class SentSilent(val senderLabel: String) : SendResult()
        data class FallbackNeeded(val contactName: String, val replyText: String) : SendResult()
        data class GroupFallbackUnavailable(val groupLabel: String) : SendResult()
    }

    private val lock = Any()
    private val unreadMap = LinkedHashMap<String, IncomingMessage>()
    private var pendingTarget: IncomingMessage? = null
    private var lastReadIndex = 0

    fun isAccessGranted(context: Context): Boolean {
        return try {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        } catch (_: Exception) {
            false
        }
    }

    // ==================== PARSING NOTIFIKASI WHATSAPP ====================

    fun onNotificationPosted(key: String?, pkg: String?, notification: Notification?) {
        if (key == null || pkg == null || notification == null) return
        if (pkg !in WHATSAPP_PACKAGES) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val rawConvTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val cleanTitle = COUNT_SUFFIX_REGEX.replace(rawTitle, "").trim()
        val cleanConvTitle = rawConvTitle?.let { COUNT_SUFFIX_REGEX.replace(it, "").trim() }.orEmpty()

        var latestText = ""
        var latestAuthor = ""
        var latestTime = notification.`when`.takeIf { it > 0L } ?: System.currentTimeMillis()

        val msgBundles = extractMessageBundles(extras)
        if (!msgBundles.isNullOrEmpty()) {
            var newestBundle: Bundle? = null
            var newestTs = Long.MIN_VALUE
            for (b in msgBundles) {
                val ts = b.getLong("time", 0L)
                if (ts >= newestTs) {
                    newestTs = ts
                    newestBundle = b
                }
            }
            if (newestBundle != null) {
                latestText = newestBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                latestAuthor = extractAuthorFromBundle(newestBundle)
                if (newestTs > 0L) latestTime = newestTs
            }
        }

        if (latestText.isEmpty()) {
            latestText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: ""
        }

        val lowerText = latestText.lowercase(Locale("id", "ID")).trim()
        if (latestText.isEmpty()) return
        if (SUMMARY_TEXT_REGEX.matches(lowerText)) return
        if (NOISE_PHRASES.any { lowerText.contains(it) }) return

        val isGroup = cleanConvTitle.isNotEmpty() &&
            latestAuthor.isNotEmpty() &&
            !latestAuthor.equals(cleanConvTitle, ignoreCase = true)

        val contactLookup = if (isGroup) cleanConvTitle else (cleanTitle.ifEmpty { latestAuthor })
        if (contactLookup.isEmpty()) return

        val senderLabel = when {
            isGroup -> "$latestAuthor di grup $cleanConvTitle"
            cleanTitle.isNotEmpty() -> cleanTitle
            else -> latestAuthor
        }

        val replyAction = findReplyAction(notification)

        val incoming = IncomingMessage(
            key = key,
            packageName = pkg,
            senderLabel = senderLabel,
            contactLookupName = contactLookup,
            authorName = latestAuthor.ifEmpty { contactLookup },
            text = latestText,
            timestamp = latestTime,
            isGroup = isGroup,
            replyPendingIntent = replyAction?.actionIntent,
            remoteInputs = replyAction?.remoteInputs
        )

        synchronized(lock) {
            val prev = unreadMap[key]
            if (prev != null && prev.text == incoming.text && prev.timestamp == incoming.timestamp) {
                // Jangan menggeser urutan kalau notifikasi hanya di-refresh ulang
                unreadMap[key] = incoming
                return
            }
            unreadMap.remove(key)
            unreadMap[key] = incoming
            while (unreadMap.size > MAX_STORED) {
                val oldestKey = unreadMap.keys.firstOrNull() ?: break
                unreadMap.remove(oldestKey)
            }
        }
        Log.d(TAG, "Pesan masuk tersimpan dari $senderLabel: $latestText (directReply=${replyAction != null})")
    }

    fun onNotificationRemoved(key: String?) {
        if (key == null) return
        synchronized(lock) {
            unreadMap.remove(key)
        }
    }

    private fun extractMessageBundles(extras: Bundle): List<Bundle>? {
        return try {
            val arr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            } ?: return null
            arr.mapNotNull { it as? Bundle }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractAuthorFromBundle(bundle: Bundle): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    bundle.getParcelable("sender_person", Person::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    bundle.getParcelable("sender_person") as? Person
                }
                val name = person?.name?.toString()?.trim()
                if (!name.isNullOrEmpty()) return name
            } catch (_: Exception) {
            }
        }
        return bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        var firstWithInput: Notification.Action? = null
        for (act in actions) {
            val inputs = act.remoteInputs
            if (!inputs.isNullOrEmpty() && act.actionIntent != null) {
                val title = act.title?.toString()?.lowercase(Locale("id", "ID")) ?: ""
                if (title.contains("balas") || title.contains("reply")) {
                    return act
                }
                if (firstWithInput == null) {
                    firstWithInput = act
                }
            }
        }
        return firstWithInput
    }

    // ==================== AKSES & BACA PESAN ====================

    fun getUnreadCount(): Int = synchronized(lock) { unreadMap.size }

    fun getLatestMessage(): IncomingMessage? {
        synchronized(lock) {
            val list = unreadMap.values.toList()
            if (list.isEmpty()) return null
            lastReadIndex = list.size - 1
            return list[lastReadIndex]
        }
    }

    fun getNextUnreadMessage(): IncomingMessage? {
        synchronized(lock) {
            val list = unreadMap.values.toList()
            if (list.size <= 1) return null
            lastReadIndex = if (lastReadIndex - 1 >= 0) lastReadIndex - 1 else list.size - 1
            return list[lastReadIndex]
        }
    }

    fun findMessageByName(rawName: String): IncomingMessage? {
        val q = rawName.lowercase(Locale("id", "ID")).trim()
        if (q.isEmpty()) return null
        synchronized(lock) {
            val list = unreadMap.values.toList().asReversed()
            return list.firstOrNull {
                it.contactLookupName.lowercase(Locale("id", "ID")).contains(q) ||
                    it.senderLabel.lowercase(Locale("id", "ID")).contains(q) ||
                    it.authorName.lowercase(Locale("id", "ID")).contains(q)
            }
        }
    }

    fun formatForSpeech(msg: IncomingMessage): String {
        val body = if (msg.text.length > 220) {
            msg.text.substring(0, 220).trimEnd() + ", dan seterusnya"
        } else {
            msg.text
        }
        return body
    }

    fun setPendingReply(msg: IncomingMessage?) {
        synchronized(lock) {
            pendingTarget = msg
        }
    }

    fun clearPendingReply() {
        synchronized(lock) {
            pendingTarget = null
        }
    }

    fun hasPendingReply(): Boolean = synchronized(lock) { pendingTarget != null }

    // ==================== PARSE PERINTAH SUARA ====================

    fun isCheckMessagesCommand(rawText: String): Boolean {
        val clean = rawText.lowercase(Locale("id", "ID"))
            .replace("jarvis", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return clean.contains("ada pesan") ||
            clean.contains("cek pesan") ||
            clean.contains("baca pesan") ||
            clean.contains("bacain pesan") ||
            clean.contains("pesan masuk") ||
            clean.contains("ada chat") ||
            clean.contains("cek chat") ||
            clean.contains("baca chat") ||
            clean.contains("bacain chat") ||
            clean.contains("chat masuk") ||
            clean.contains("notif wa") ||
            clean.contains("notifikasi wa") ||
            clean.contains("ada wa")
    }

    fun parseDirectReplyCommand(rawText: String): DirectReplyRequest? {
        val cleanedRaw = rawText.trim()
            .replace(Regex("""^\s*(halo|hai|hallo)?\s*jarvis[,.\s]*""", RegexOption.IGNORE_CASE), "")
            .trim()
        val lower = cleanedRaw.lowercase(Locale("id", "ID"))

        val replyToPrefixes = listOf("balas ke ", "balasin ke ", "jawab ke ", "balas chat ")
        for (prefix in replyToPrefixes) {
            if (lower.startsWith(prefix)) {
                val after = cleanedRaw.substring(prefix.length).trim()
                val matched = matchNameAndBody(after)
                if (matched != null) return matched
            }
        }

        val quickPrefixes = listOf(
            "balas pesan tadi ", "balas chat tadi ", "balas pesannya ",
            "jawab pesan tadi ", "jawab pesannya ", "balas pesan ", "balas "
        )
        for (prefix in quickPrefixes) {
            if (lower.startsWith(prefix)) {
                val body = stripLeadingFiller(cleanedRaw.substring(prefix.length).trim())
                return DirectReplyRequest(targetName = null, replyText = body)
            }
        }

        return null
    }

    private fun matchNameAndBody(afterPrefix: String): DirectReplyRequest? {
        val lowerAfter = afterPrefix.lowercase(Locale("id", "ID"))
        val snapshot = synchronized(lock) { unreadMap.values.toList().asReversed() }
        for (msg in snapshot) {
            val candidates = listOf(msg.contactLookupName, msg.authorName)
                .map { it.lowercase(Locale("id", "ID")).trim() }
                .filter { it.isNotEmpty() }
                .sortedByDescending { it.length }

            for (cand in candidates) {
                if (lowerAfter.startsWith(cand)) {
                    val rest = afterPrefix.substring(cand.length).trimStart(',', '.', ':', '-', ' ')
                    val body = stripLeadingFiller(rest)
                    return DirectReplyRequest(targetName = msg.contactLookupName, replyText = body)
                }
            }
        }
        val firstSpace = afterPrefix.indexOf(' ')
        if (firstSpace != -1) {
            val maybeName = afterPrefix.substring(0, firstSpace).trim(',', '.')
            val body = stripLeadingFiller(afterPrefix.substring(firstSpace + 1).trim())
            return DirectReplyRequest(targetName = maybeName, replyText = body)
        }
        return null
    }

    fun consumePendingReply(rawText: String): PendingReplyAction? {
        val target = synchronized(lock) {
            val t = pendingTarget
            pendingTarget = null
            t
        } ?: return null

        val lower = rawText.lowercase(Locale("id", "ID"))
            .replace(MULTI_SPACE_REGEX, " ")
            .trim('.', ',', '!', '?')

        if (lower.isEmpty() || lower in CANCEL_WORDS) {
            return PendingReplyAction.Cancel
        }

        if (lower.contains("berikutnya") || lower.contains("selanjutnya") || lower.contains("pesan lain")) {
            return PendingReplyAction.NextMessage
        }

        val cleaned = stripLeadingFiller(
            rawText.trim().replace(
                Regex("""^(balas|balasin|jawab|kirim|kirimkan)\s+(pesan\s+)?""", RegexOption.IGNORE_CASE),
                ""
            )
        )
        return if (cleaned.isEmpty()) {
            PendingReplyAction.Cancel
        } else {
            PendingReplyAction.Send(target, cleaned)
        }
    }

    private fun stripLeadingFiller(text: String): String {
        return text.replace(
            Regex("""^(bilang|katakan|tulis|kalau|bahwa|isinya)\s+""", RegexOption.IGNORE_CASE),
            ""
        ).trim(',', '.', ':', ';', '-', ' ')
    }

    // ==================== KIRIM BALASAN TANPA BUKA WA ====================

    fun sendDirectReply(context: Context, msg: IncomingMessage, replyText: String): SendResult {
        val pi = msg.replyPendingIntent
        val inputs = msg.remoteInputs
        if (pi != null && !inputs.isNullOrEmpty()) {
            try {
                val fillIntent = Intent()
                val resultsBundle = Bundle()
                for (ri in inputs) {
                    resultsBundle.putCharSequence(ri.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(inputs, fillIntent, resultsBundle)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    RemoteInput.setResultsSource(fillIntent, RemoteInput.SOURCE_FREE_FORM_INPUT)
                }
                pi.send(context, 0, fillIntent)

                synchronized(lock) {
                    unreadMap.remove(msg.key)
                }
                Log.d(TAG, "Balasan terkirim senyap via RemoteInput ke ${msg.senderLabel}")
                return SendResult.SentSilent(msg.senderLabel)
            } catch (e: Exception) {
                Log.w(TAG, "RemoteInput gagal (${e.javaClass.simpleName}): ${e.message}")
            }
        }

        return if (msg.isGroup) {
            SendResult.GroupFallbackUnavailable(msg.senderLabel)
        } else {
            SendResult.FallbackNeeded(msg.contactLookupName, replyText)
        }
    }
}
