package com.jarvis.assistant

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import java.net.URLEncoder
import java.util.Locale

object AutoSearchManager {

    private const val TAG = "AutoSearchManager"

    data class SearchRequest(
        val query: String,
        val appKey: String,
        val displayName: String,
        val targetPackage: String?
    )

    private data class AppAlias(
        val alias: String,
        val appKey: String,
        val displayName: String
    )

    // Urutkan dari frasa yang lebih panjang agar pencocokan awalan "cari di ..." akurat
    private val knownAliases = listOf(
        AppAlias("google maps", "maps", "Google Maps"),
        AppAlias("google map", "maps", "Google Maps"),
        AppAlias("play store", "play store", "Play Store"),
        AppAlias("tik tok", "tiktok", "TikTok"),
        AppAlias("you tube", "youtube", "YouTube"),
        AppAlias("mobile legends", "mobile legends", "Mobile Legends"),
        AppAlias("free fire", "free fire", "Free Fire"),
        AppAlias("instagram", "instagram", "Instagram"),
        AppAlias("playstore", "play store", "Play Store"),
        AppAlias("tokopedia", "tokopedia", "Tokopedia"),
        AppAlias("pinterest", "pinterest", "Pinterest"),
        AppAlias("whatsapp", "whatsapp", "WhatsApp"),
        AppAlias("telegram", "telegram", "Telegram"),
        AppAlias("facebook", "facebook", "Facebook"),
        AppAlias("youtube", "youtube", "YouTube"),
        AppAlias("spotify", "spotify", "Spotify"),
        AppAlias("twitter", "twitter", "X"),
        AppAlias("tiktok", "tiktok", "TikTok"),
        AppAlias("google", "google", "Google"),
        AppAlias("gugel", "google", "Google"),
        AppAlias("goggle", "google", "Google"),
        AppAlias("chrome", "chrome", "Chrome"),
        AppAlias("shopee", "shopee", "Shopee"),
        AppAlias("tokped", "tokopedia", "Tokopedia"),
        AppAlias("capcut", "capcut", "CapCut"),
        AppAlias("threads", "threads", "Threads"),
        AppAlias("gmaps", "maps", "Google Maps"),
        AppAlias("maps", "maps", "Google Maps"),
        AppAlias("map", "maps", "Google Maps"),
        AppAlias("peta", "maps", "Google Maps"),
        AppAlias("insta", "instagram", "Instagram"),
        AppAlias("tele", "telegram", "Telegram"),
        AppAlias("ig", "instagram", "Instagram"),
        AppAlias("yt", "youtube", "YouTube"),
        AppAlias("fb", "facebook", "Facebook"),
        AppAlias("wa", "whatsapp", "WhatsApp"),
        AppAlias("x", "twitter", "X")
    )

    private val knownPackages = mapOf(
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "instagram" to listOf("com.instagram.android"),
        "google" to listOf("com.google.android.googlequicksearchbox"),
        "maps" to listOf("com.google.android.apps.maps"),
        "youtube" to listOf("com.google.android.youtube"),
        "spotify" to listOf("com.spotify.music"),
        "play store" to listOf("com.android.vending"),
        "chrome" to listOf("com.android.chrome"),
        "shopee" to listOf("com.shopee.id"),
        "tokopedia" to listOf("com.tokopedia.tkpd"),
        "facebook" to listOf("com.facebook.katana", "com.facebook.lite"),
        "telegram" to listOf("org.telegram.messenger"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "twitter" to listOf("com.twitter.android"),
        "pinterest" to listOf("com.pinterest"),
        "capcut" to listOf("com.lemon.lvoverseas"),
        "threads" to listOf("com.instagram.barcelona")
    )

    fun parseCommand(context: Context, rawText: String): SearchRequest? {
        var text = rawText.lowercase(Locale("id", "ID"))
            .replace(Regex("[.,!?]+"), " ")
            .replace(Regex("\\s+"), " ")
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

        val triggerPrefixes = listOf(
            "buka pencarian ",
            "searching ",
            "carikan ",
            "cariin ",
            "search ",
            "browsing ",
            "cari "
        )

        var remainder: String? = null
        for (prefix in triggerPrefixes) {
            if (text.startsWith(prefix)) {
                remainder = text.removePrefix(prefix).trim()
                break
            }
        }
        if (remainder.isNullOrEmpty()) return null

        // Pola 1: "cari di tiktok kucing lucu" / "cari di ig ronaldo"
        if (remainder.startsWith("di ")) {
            val afterDi = remainder.removePrefix("di ")
                .removePrefix("aplikasi ")
                .removePrefix("app ")
                .trim()
            for (entry in knownAliases) {
                if (afterDi.startsWith("${entry.alias} ")) {
                    val query = cleanTrailingFiller(afterDi.removePrefix("${entry.alias} ").trim())
                    if (query.length >= 2) {
                        val pkg = resolvePackageForKey(context, entry.appKey)
                        return SearchRequest(query, entry.appKey, entry.displayName, pkg)
                    }
                }
            }
        }

        // Pola 2: "cari kucing lucu di tiktok" (ambil " di " paling belakang supaya query berisi "di" tetap aman)
        val lastDiIdx = remainder.lastIndexOf(" di ")
        if (lastDiIdx > 0) {
            val queryCandidate = remainder.substring(0, lastDiIdx).trim()
            var appRaw = remainder.substring(lastDiIdx + 4).trim()
            appRaw = cleanTrailingFiller(appRaw)
                .removePrefix("aplikasi ")
                .removePrefix("app ")
                .trim()

            if (queryCandidate.length >= 2 && appRaw.isNotEmpty()) {
                // Cek alias terkenal dulu
                val aliasMatch = knownAliases.firstOrNull { it.alias == appRaw }
                if (aliasMatch != null) {
                    val pkg = resolvePackageForKey(context, aliasMatch.appKey)
                    return SearchRequest(queryCandidate, aliasMatch.appKey, aliasMatch.displayName, pkg)
                }

                // Cek semua aplikasi terinstal di HP
                val installedMatch = findInstalledAppByLabel(context, appRaw)
                if (installedMatch != null) {
                    return SearchRequest(
                        query = queryCandidate,
                        appKey = "generic",
                        displayName = installedMatch.second,
                        targetPackage = installedMatch.first
                    )
                }
            }
        }

        // Pola 3: Tidak menyebut aplikasi ("cari cuaca hari ini") -> default ke Google
        val fallbackQuery = cleanTrailingFiller(remainder)
        if (fallbackQuery.length < 2) return null

        val googlePkg = resolvePackageForKey(context, "google")
        return SearchRequest(fallbackQuery, "google", "Google", googlePkg)
    }

    fun executeSearch(context: Context, req: SearchRequest): String {
        val encoded = try {
            URLEncoder.encode(req.query, "UTF-8")
        } catch (_: Exception) {
            req.query.replace(" ", "+")
        }

        Log.d(TAG, "Menjalankan pencarian: query='${req.query}', app='${req.displayName}', pkg='${req.targetPackage}'")

        return when (req.appKey) {
            "google" -> executeGoogleSearch(context, req, encoded)
            "chrome" -> executeChromeSearch(context, req, encoded)
            "maps" -> executeMapsSearch(context, req, encoded)
            "youtube" -> executeYouTubeSearch(context, req, encoded)
            "spotify" -> executeSpotifySearch(context, req, encoded)
            "play store" -> executePlayStoreSearch(context, req, encoded)
            "tiktok" -> executeAppWithAutoType(
                context,
                req,
                browserFallbackUrl = "https://www.tiktok.com/search?q=$encoded"
            )
            "instagram" -> executeAppWithAutoType(
                context,
                req,
                browserFallbackUrl = null
            )
            else -> executeGenericAppSearch(context, req)
        }
    }

    private fun executeGoogleSearch(context: Context, req: SearchRequest, encoded: String): String {
        val googlePkg = req.targetPackage ?: "com.google.android.googlequicksearchbox"
        val targeted = Intent(Intent.ACTION_WEB_SEARCH).apply {
            setPackage(googlePkg)
            putExtra(SearchManager.QUERY, req.query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, targeted)) {
            return "Mencari ${req.query} di Google, Tuan"
        }

        val genericWeb = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, req.query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, genericWeb)) {
            return "Mencari ${req.query} di Google, Tuan"
        }

        openBrowserUrl(context, "https://www.google.com/search?q=$encoded")
        return "Mencari ${req.query} di Google, Tuan"
    }

    private fun executeChromeSearch(context: Context, req: SearchRequest, encoded: String): String {
        val chromeIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=$encoded")
        ).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, chromeIntent)) {
            return "Mencari ${req.query} di Chrome, Tuan"
        }
        openBrowserUrl(context, "https://www.google.com/search?q=$encoded")
        return "Mencari ${req.query} di browser, Tuan"
    }

    private fun executeMapsSearch(context: Context, req: SearchRequest, encoded: String): String {
        val mapsPkg = req.targetPackage ?: "com.google.android.apps.maps"
        val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            setPackage(mapsPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, geoIntent)) {
            return "Mencari ${req.query} di Maps, Tuan"
        }

        openBrowserUrl(context, "https://www.google.com/maps/search/?api=1&query=$encoded")
        return "Mencari ${req.query} di Google Maps, Tuan"
    }

    private fun executeYouTubeSearch(context: Context, req: SearchRequest, encoded: String): String {
        val ytPkg = req.targetPackage ?: "com.google.android.youtube"
        val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(ytPkg)
            putExtra(SearchManager.QUERY, req.query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, ytSearch)) {
            return "Mencari ${req.query} di YouTube, Tuan"
        }

        val ytUrl = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        ).apply {
            setPackage(ytPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, ytUrl)) {
            return "Mencari ${req.query} di YouTube, Tuan"
        }

        openBrowserUrl(context, "https://www.youtube.com/results?search_query=$encoded")
        return "Mencari ${req.query} di YouTube, Tuan"
    }

    private fun executeSpotifySearch(context: Context, req: SearchRequest, encoded: String): String {
        val spPkg = req.targetPackage ?: "com.spotify.music"
        val spUri = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded")).apply {
            setPackage(spPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, spUri)) {
            return "Mencari ${req.query} di Spotify, Tuan"
        }
        return executeAppWithAutoType(context, req, browserFallbackUrl = null)
    }

    private fun executePlayStoreSearch(context: Context, req: SearchRequest, encoded: String): String {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://search?q=$encoded&c=apps")
        ).apply {
            setPackage("com.android.vending")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, marketIntent)) {
            return "Mencari ${req.query} di Play Store, Tuan"
        }
        openBrowserUrl(context, "https://play.google.com/store/search?q=$encoded&c=apps")
        return "Mencari ${req.query} di Play Store, Tuan"
    }

    private fun executeGenericAppSearch(context: Context, req: SearchRequest): String {
        val pkg = req.targetPackage
        if (pkg.isNullOrEmpty()) {
            return executeGoogleSearch(
                context,
                req.copy(appKey = "google", displayName = "Google"),
                URLEncoder.encode(req.query, "UTF-8")
            )
        }

        // Coba jalur native ACTION_SEARCH dulu (langsung lompat ke hasil jika aplikasi mendukung)
        val nativeSearch = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(pkg)
            putExtra(SearchManager.QUERY, req.query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(context, nativeSearch)) {
            return "Mencari ${req.query} di ${req.displayName}, Tuan"
        }

        // Fallback: buka aplikasinya lalu ketik otomatis lewat Aksesibilitas
        return executeAppWithAutoType(context, req, browserFallbackUrl = null)
    }

    private fun executeAppWithAutoType(
        context: Context,
        req: SearchRequest,
        browserFallbackUrl: String?
    ): String {
        val pkg = req.targetPackage
        if (pkg.isNullOrEmpty()) {
            return if (!browserFallbackUrl.isNullOrEmpty()) {
                openBrowserUrl(context, browserFallbackUrl)
                "Aplikasi ${req.displayName} tidak terpasang, membuka di browser, Tuan"
            } else {
                "Maaf tuan, aplikasi ${req.displayName} tidak ditemukan"
            }
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent == null) {
            return "Maaf tuan, gagal membuka ${req.displayName}"
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (!tryStartActivity(context, launchIntent)) {
            return "Maaf tuan, gagal membuka ${req.displayName}"
        }

        if (JarvisAccessibilityService.instance == null) {
            return "Membuka ${req.displayName} tuan, aktifkan aksesibilitas agar bisa mengetik otomatis"
        }

        JarvisAccessibilityService.scheduleAutoSearch(
            targetPackage = pkg,
            query = req.query,
            appHint = req.appKey
        )
        return "Mencari ${req.query} di ${req.displayName}, Tuan"
    }

    private fun resolvePackageForKey(context: Context, appKey: String): String? {
        val candidates = knownPackages[appKey] ?: return null
        val pm = context.packageManager
        for (pkg in candidates) {
            if (pm.getLaunchIntentForPackage(pkg) != null) {
                return pkg
            }
        }
        return null
    }

    private fun findInstalledAppByLabel(context: Context, rawAppName: String): Pair<String, String>? {
        val clean = rawAppName.lowercase(Locale("id", "ID")).trim()
        if (clean.length < 2) return null

        val pm = context.packageManager
        val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        var partialMatch: Pair<String, String>? = null

        for (appInfo in installed) {
            if (pm.getLaunchIntentForPackage(appInfo.packageName) == null) continue
            val displayLabel = pm.getApplicationLabel(appInfo).toString()
            val lowerLabel = displayLabel.lowercase(Locale("id", "ID")).trim()
            if (lowerLabel == clean) {
                return Pair(appInfo.packageName, displayLabel)
            }
            if (partialMatch == null && lowerLabel.contains(clean)) {
                partialMatch = Pair(appInfo.packageName, displayLabel)
            }
        }
        return partialMatch
    }

    private fun cleanTrailingFiller(raw: String): String {
        var result = raw.trim()
        val fillers = listOf(" dong", " ya", " yah", " aja", " saja", " sekarang", " tuan", " jarvis")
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

    private fun openBrowserUrl(context: Context, url: String) {
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStartActivity(context, viewIntent)
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membuka intent ${intent.action}: ${e.message}")
            false
        }
    }
}
