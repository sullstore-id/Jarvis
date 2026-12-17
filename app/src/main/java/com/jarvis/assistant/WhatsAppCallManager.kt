package com.jarvis.assistant

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Locale

object WhatsAppCallManager {

    private const val TAG = "WhatsAppCallManager"

    private const val PKG_WA_STANDARD = "com.whatsapp"
    private const val PKG_WA_BUSINESS = "com.whatsapp.w4b"

    private const val MIME_VOICE_STANDARD = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
    private const val MIME_VOICE_BUSINESS = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call"
    private const val MIME_VIDEO_STANDARD = "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
    private const val MIME_VIDEO_BUSINESS = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.video.call"

    private val CLEAN_REGEX = Regex("""[^\p{L}\p{N}\s]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    data class CallRequest(
        val contactName: String,
        val isVideo: Boolean = false,
        val preferBusiness: Boolean = false
    )

    data class ContactCallTarget(
        val dataId: Long,
        val displayName: String,
        val mimeType: String,
        val targetPackage: String,
        val score: Int
    )

    data class PreparedCall(
        val replyMessage: String,
        val launchAction: (() -> Unit)?
    )

    fun parseCommand(rawText: String): CallRequest? {
        var text = rawText.lowercase(Locale("id", "ID"))
            .replace(Regex("""[.,!?"]+"""), " ")
            .replace(MULTI_SPACE_REGEX, " ")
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

        text = cleanTrailingFillers(text)

        // Deteksi awalan perintah telepon (video call dicek duluan agar tidak ketukar "call")
        val videoPrefixes = listOf(
            "video call ", "videocall ", "vidcall ", "vc ",
            "telfon video ", "telpon video ", "telepon video ", "panggil video "
        )
        val voicePrefixes = listOf(
            "teleponin ", "telponin ", "telfonin ", "nelponin ",
            "telepon ", "telpon ", "telfon ", "nelpon ", "nelfon ",
            "telp ", "call ", "panggil ", "hubungi "
        )

        var isVideo = false
        var remainder: String? = null

        for (p in videoPrefixes) {
            if (text.startsWith(p)) {
                isVideo = true
                remainder = text.removePrefix(p).trim()
                break
            }
        }
        if (remainder == null) {
            for (p in voicePrefixes) {
                if (text.startsWith(p)) {
                    remainder = text.removePrefix(p).trim()
                    break
                }
            }
        }
        if (remainder.isNullOrEmpty()) return null

        // Wajib menyebut WhatsApp / WA (sesuai syarat perintah)
        val waSuffixes = listOf(
            " di whatsapp bisnis" to true,
            " di whatsapp business" to true,
            " di wa bisnis" to true,
            " di wa business" to true,
            " di whats app" to false,
            " di what's app" to false,
            " di whatsapp" to false,
            " di watsap" to false,
            " di wea" to false,
            " di wa" to false,
            " lewat whatsapp" to false,
            " lewat whats app" to false,
            " lewat wa" to false,
            " via whatsapp" to false,
            " via wa" to false,
            " pakai whatsapp" to false,
            " pake whatsapp" to false,
            " menggunakan whatsapp" to false,
            " pakai wa" to false,
            " pake wa" to false
        )

        val waLeadingPrefixes = listOf(
            "di wa bisnis " to true,
            "di wa business " to true,
            "di whatsapp " to false,
            "di whats app " to false,
            "di wa " to false,
            "lewat whatsapp " to false,
            "lewat wa " to false,
            "via whatsapp " to false,
            "via wa " to false
        )

        var rawContact: String? = null
        var preferBusiness = false

        for ((suffix, isBiz) in waSuffixes) {
            if (remainder.endsWith(suffix)) {
                rawContact = remainder.removeSuffix(suffix).trim()
                preferBusiness = isBiz
                break
            }
        }

        // Pola balik: "jarvis telfon di whatsapp mama"
        if (rawContact == null) {
            for ((leadWa, isBiz) in waLeadingPrefixes) {
                if (remainder.startsWith(leadWa)) {
                    rawContact = remainder.removePrefix(leadWa).trim()
                    preferBusiness = isBiz
                    break
                }
            }
        }

        if (rawContact.isNullOrEmpty()) return null

        var contact = cleanTrailingFillers(rawContact)
        val contactLeadFillers = listOf("ke ", "kontak ", "nomor ", "nomer ")
        for (f in contactLeadFillers) {
            if (contact.startsWith(f)) {
                contact = contact.removePrefix(f).trim()
            }
        }

        if (contact.length < 2) return null

        return CallRequest(
            contactName = contact,
            isVideo = isVideo,
            preferBusiness = preferBusiness
        )
    }

    fun prepareCall(context: Context, req: CallRequest): PreparedCall {
        val waPkg = resolveWhatsAppPackage(context, req.preferBusiness)
        if (waPkg == null) {
            return PreparedCall(
                replyMessage = "Maaf tuan, aplikasi WhatsApp tidak ditemukan di HP ini",
                launchAction = null
            )
        }

        val waLabel = if (waPkg == PKG_WA_BUSINESS) "WhatsApp Business" else "WhatsApp"
        val verbText = if (req.isVideo) "video call" else "menelepon"

        // JALUR 1: Coba langsung tembak panggilan lewat ContactsContract (tanpa buka daftar chat)
        val hasContactsPermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (hasContactsPermission) {
            val directTarget = findWhatsAppContactTarget(context, req)
            if (directTarget != null) {
                val targetWaLabel = if (directTarget.targetPackage == PKG_WA_BUSINESS) {
                    "WhatsApp Business"
                } else {
                    "WhatsApp"
                }
                return PreparedCall(
                    replyMessage = "Baik tuan, $verbText ${directTarget.displayName} di $targetWaLabel",
                    launchAction = {
                        val started = tryDirectCallIntent(context, directTarget)
                        if (started) {
                            Log.d(TAG, "Direct call intent berhasil ke ${directTarget.displayName}")
                            JarvisAccessibilityService.scheduleWhatsAppCall(
                                targetPackage = directTarget.targetPackage,
                                contactName = directTarget.displayName,
                                isVideo = req.isVideo,
                                startAtConfirmOnly = true
                            )
                        } else {
                            Log.w(TAG, "Direct call gagal, lanjut fallback buka WhatsApp")
                            launchFallbackViaAccessibility(context, directTarget.targetPackage, directTarget.displayName, req.isVideo)
                        }
                    }
                )
            }
        }

        // JALUR 2: Cadangan otomatis buka WhatsApp -> cari nama -> klik chat -> tekan ikon telepon
        if (JarvisAccessibilityService.instance == null) {
            return PreparedCall(
                replyMessage = "Maaf tuan, aktifkan Aksesibilitas Jarvis atau beri izin Kontak agar bisa menelepon otomatis",
                launchAction = null
            )
        }

        val displayQuery = req.contactName.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
        }

        return PreparedCall(
            replyMessage = "Baik tuan, mencari dan $verbText $displayQuery di $waLabel",
            launchAction = {
                launchFallbackViaAccessibility(context, waPkg, req.contactName, req.isVideo)
            }
        )
    }

    private fun tryDirectCallIntent(context: Context, target: ContactCallTarget): Boolean {
        return try {
            val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, target.dataId)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, target.mimeType)
                setPackage(target.targetPackage)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menjalankan direct call intent: ${e.message}")
            false
        }
    }

    private fun launchFallbackViaAccessibility(
        context: Context,
        waPkg: String,
        contactName: String,
        isVideo: Boolean
    ) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(waPkg)
        if (launchIntent == null) {
            DynamicBarController.show(context, "Gagal membuka WhatsApp", DynamicBarController.STATE_LISTENING)
            DynamicBarController.hideWithDelay(1800L)
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            context.startActivity(launchIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membuka $waPkg: ${e.message}")
            return
        }

        JarvisAccessibilityService.scheduleWhatsAppCall(
            targetPackage = waPkg,
            contactName = contactName,
            isVideo = isVideo,
            startAtConfirmOnly = false
        )
    }

    private fun findWhatsAppContactTarget(
        context: Context,
        req: CallRequest
    ): ContactCallTarget? {
        val mimes = if (req.isVideo) {
            arrayOf(MIME_VIDEO_STANDARD, MIME_VIDEO_BUSINESS)
        } else {
            arrayOf(MIME_VOICE_STANDARD, MIME_VOICE_BUSINESS)
        }

        val pm = context.packageManager
        val standardInstalled = pm.getLaunchIntentForPackage(PKG_WA_STANDARD) != null
        val businessInstalled = pm.getLaunchIntentForPackage(PKG_WA_BUSINESS) != null

        val projection = arrayOf(
            ContactsContract.Data._ID,
            ContactsContract.Data.DISPLAY_NAME,
            ContactsContract.Data.MIMETYPE
        )
        val selection = "${ContactsContract.Data.MIMETYPE} IN (?, ?)"

        var best: ContactCallTarget? = null

        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                projection,
                selection,
                mimes,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                if (idIdx < 0 || nameIdx < 0 || mimeIdx < 0) return null

                while (cursor.moveToNext()) {
                    val dataId = cursor.getLong(idIdx)
                    val displayName = cursor.getString(nameIdx)?.trim() ?: continue
                    val mime = cursor.getString(mimeIdx) ?: continue

                    val targetPkg = if (mime.contains(".w4b.")) PKG_WA_BUSINESS else PKG_WA_STANDARD
                    if (targetPkg == PKG_WA_STANDARD && !standardInstalled) continue
                    if (targetPkg == PKG_WA_BUSINESS && !businessInstalled) continue

                    val score = scoreNameMatch(displayName, req.contactName)
                    if (score < 55) continue

                    val pkgBonus = if (req.preferBusiness && targetPkg == PKG_WA_BUSINESS) {
                        5
                    } else if (!req.preferBusiness && targetPkg == PKG_WA_STANDARD) {
                        5
                    } else {
                        0
                    }
                    val totalScore = score + pkgBonus

                    val candidate = ContactCallTarget(
                        dataId = dataId,
                        displayName = displayName,
                        mimeType = mime,
                        targetPackage = targetPkg,
                        score = totalScore
                    )

                    if (best == null ||
                        candidate.score > best!!.score ||
                        (candidate.score == best!!.score && candidate.displayName.length < best!!.displayName.length)
                    ) {
                        best = candidate
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal membaca kontak WhatsApp: ${e.message}")
            return null
        }

        return best
    }

    fun resolveWhatsAppPackage(context: Context, preferBusiness: Boolean): String? {
        val pm = context.packageManager
        val order = if (preferBusiness) {
            listOf(PKG_WA_BUSINESS, PKG_WA_STANDARD)
        } else {
            listOf(PKG_WA_STANDARD, PKG_WA_BUSINESS)
        }
        return order.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }

    fun normalizeName(raw: String): String {
        return CLEAN_REGEX.replace(raw.lowercase(Locale("id", "ID")), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun scoreNameMatch(candidateRaw: String, queryRaw: String): Int {
        val candidate = normalizeName(candidateRaw)
        val query = normalizeName(queryRaw)
        if (candidate.isEmpty() || query.isEmpty()) return 0

        if (candidate == query) return 100

        val candTokens = candidate.split(" ").filter { it.isNotEmpty() }
        val queryTokens = query.split(" ").filter { it.isNotEmpty() }

        if (candidate.startsWith("$query ")) return 90
        if (candidate.contains(" $query ") || candidate.endsWith(" $query")) return 85
        if (queryTokens.size >= 2 && queryTokens.all { qt -> candTokens.contains(qt) }) return 84
        if (candTokens.contains(query)) return 80
        if (candidate.contains(query)) return 65
        if (candidate.length >= 3 && query.contains(candidate) && queryTokens.contains(candidate)) return 60

        val overlap = queryTokens.count { qt -> candTokens.any { it == qt || (qt.length >= 3 && it.contains(qt)) } }
        if (overlap > 0 && overlap == queryTokens.size) return 58

        return 0
    }

    private fun cleanTrailingFillers(raw: String): String {
        var result = raw.trim()
        val fillers = listOf(" dong", " ya", " yah", " aja", " saja", " sekarang", " tuan", " jarvis", " plis", " please", " cepat", " cepet")
        var changed = true
        while (changed) {
            changed = false
            for (f in fillers) {
                if (result.endsWith(f)) {
                    result = result.removeSuffix(f).trim()
                    changed = true
                }
            }
        }
        return result
    }
}
