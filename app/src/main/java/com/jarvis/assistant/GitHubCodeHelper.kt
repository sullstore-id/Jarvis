package com.jarvis.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object GitHubCodeHelper {

    enum class SpeedMode(val label: String, val pageLoadMs: Long, val stepDelayMs: Long) {
        SANTAI("Santai", 4_500L, 900L),
        NORMAL("Normal", 3_000L, 500L),
        CEPAT("Cepat", 1_800L, 250L)
    }

    const val POINT_EDITOR = "editor"
    const val POINT_SELECT = "select"
    const val POINT_PASTE = "paste"
    const val POINT_DELETE = "delete"

    private const val TAG = "GitHubCodeHelper"
    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_OWNER = "gh_owner"
    private const val KEY_REPO = "gh_repo"
    private const val KEY_BRANCH = "gh_branch"
    private const val KEY_TOKEN = "gh_token"
    private const val KEY_SPEED = "gh_speed_mode"
    private const val KEY_CUSTOM_LOAD_MS = "gh_custom_load_ms"
    private const val KEY_CUSTOM_STEP_MS = "gh_custom_step_ms"
    private const val KEY_SELECT_KW = "gh_select_kw"
    private const val KEY_PASTE_KW = "gh_paste_kw"
    private const val KEY_USE_DELETE_PIN = "gh_use_delete_pin"
    private const val KEY_TREE_CACHE = "gh_tree_cache"

    private const val DEFAULT_BRANCH = "main"
    const val DEFAULT_SELECT_KW = "pilih semua,select all"
    const val DEFAULT_PASTE_KW = "tempel,paste"

    private val mainHandler = Handler(Looper.getMainLooper())

    private val AUTO_PASTE_REGEX = Regex("\\b(update|ganti|paste|tempel|timpa|perbarui|ubah|replace)\\b")
    private val OPEN_REGEX = Regex("\\b(buka|cari|edit|lihat|tampilkan|open)\\b")
    private val FILE_CONTEXT_REGEX = Regex("\\b(github|git hub|repo|file|kode|code|script|skrip)\\b|\\.(kt|java|xml|json|gradle|kts|md|txt)\\b")

    fun configureRepo(
        context: Context,
        owner: String,
        repo: String,
        branch: String = DEFAULT_BRANCH,
        token: String = ""
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OWNER, owner.trim())
            .putString(KEY_REPO, repo.trim())
            .putString(KEY_BRANCH, branch.trim().ifEmpty { DEFAULT_BRANCH })
            .putString(KEY_TOKEN, token.trim())
            .remove(KEY_TREE_CACHE)
            .apply()
    }

    fun getOwner(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_OWNER, "").orEmpty().trim()

    fun getRepo(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_REPO, "").orEmpty().trim()

    fun getBranch(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BRANCH, DEFAULT_BRANCH).orEmpty().trim().ifEmpty { DEFAULT_BRANCH }

    fun getToken(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TOKEN, "").orEmpty().trim()

    fun isRepoConfigured(context: Context): Boolean =
        getOwner(context).isNotEmpty() && getRepo(context).isNotEmpty()

    fun getSpeedMode(context: Context): SpeedMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SPEED, SpeedMode.SANTAI.name)
        return SpeedMode.values().firstOrNull { it.name == raw } ?: SpeedMode.SANTAI
    }

    fun setSpeedMode(context: Context, mode: SpeedMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SPEED, mode.name)
            .putLong(KEY_CUSTOM_LOAD_MS, mode.pageLoadMs)
            .putLong(KEY_CUSTOM_STEP_MS, mode.stepDelayMs)
            .apply()
    }

    fun cycleSpeedMode(context: Context): SpeedMode {
        val values = SpeedMode.values()
        val next = values[(getSpeedMode(context).ordinal + 1) % values.size]
        setSpeedMode(context, next)
        return next
    }

    fun getEffectivePageLoadMs(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fallback = getSpeedMode(context).pageLoadMs
        val saved = prefs.getLong(KEY_CUSTOM_LOAD_MS, fallback)
        return saved.coerceIn(800L, 20_000L)
    }

    fun getEffectiveStepDelayMs(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fallback = getSpeedMode(context).stepDelayMs
        val saved = prefs.getLong(KEY_CUSTOM_STEP_MS, fallback)
        return saved.coerceIn(120L, 5_000L)
    }

    fun setCustomDelays(context: Context, pageLoadMs: Long, stepDelayMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_CUSTOM_LOAD_MS, pageLoadMs.coerceIn(800L, 20_000L))
            .putLong(KEY_CUSTOM_STEP_MS, stepDelayMs.coerceIn(120L, 5_000L))
            .apply()
    }

    fun getSelectAllKeywordsRaw(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SELECT_KW, DEFAULT_SELECT_KW)
            .orEmpty()
            .ifBlank { DEFAULT_SELECT_KW }

    fun getPasteKeywordsRaw(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PASTE_KW, DEFAULT_PASTE_KW)
            .orEmpty()
            .ifBlank { DEFAULT_PASTE_KW }

    fun setButtonKeywords(context: Context, selectKw: String, pasteKw: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECT_KW, selectKw.trim().ifEmpty { DEFAULT_SELECT_KW })
            .putString(KEY_PASTE_KW, pasteKw.trim().ifEmpty { DEFAULT_PASTE_KW })
            .apply()
    }

    fun isUseDeletePin(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_USE_DELETE_PIN, false)

    fun setUseDeletePin(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_USE_DELETE_PIN, enabled)
            .apply()
    }

    fun getPoint(context: Context, key: String): Pair<Float, Float>? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val x = prefs.getFloat("gh_pt_${key}_x", -1f)
        val y = prefs.getFloat("gh_pt_${key}_y", -1f)
        if (x !in 0f..1f || y !in 0f..1f) return null
        return Pair(x, y)
    }

    fun setPoint(context: Context, key: String, xRatio: Float, yRatio: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat("gh_pt_${key}_x", xRatio.coerceIn(0f, 1f))
            .putFloat("gh_pt_${key}_y", yRatio.coerceIn(0f, 1f))
            .apply()
    }

    fun clearAllPoints(context: Context) {
        val keys = listOf(POINT_EDITOR, POINT_SELECT, POINT_PASTE, POINT_DELETE)
        val ed = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        for (k in keys) {
            ed.remove("gh_pt_${k}_x")
            ed.remove("gh_pt_${k}_y")
        }
        ed.apply()
    }

    fun clearTreeCache(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_TREE_CACHE)
            .apply()
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: ((String) -> Unit)? = null
    ): Boolean {
        val cmd = rawText.lowercase(Locale("id", "ID")).trim()
        if (cmd.isEmpty()) return false
        val appCtx = context.applicationContext

        // 1. Tutup / buka panel GitHub
        if ((cmd.contains("tutup") || cmd.contains("hilangkan") || cmd.contains("sembunyi")) &&
            (cmd.contains("panel github") || cmd.contains("tombol github") || cmd.contains("panel paste"))
        ) {
            GitHubAutoPasteManager.hideControlPanel()
            mainHandler.post { onSpeak?.invoke("Panel GitHub ditutup, tuan.") }
            return true
        }
        if ((cmd.contains("buka") || cmd.contains("munculkan") || cmd.contains("tampilkan")) &&
            (cmd.contains("panel github") || cmd.contains("tombol github") || cmd.contains("panel paste"))
        ) {
            GitHubAutoPasteManager.showControlPanel(appCtx, "GitHub")
            mainHandler.post { onSpeak?.invoke("Panel GitHub dibuka, tuan.") }
            return true
        }

        // 2. Ubah preset kecepatan paste
        if (cmd.contains("kecepatan") && (cmd.contains("paste") || cmd.contains("github") || cmd.contains("git hub"))) {
            val mode = extractSpeedMode(cmd) ?: return false
            setSpeedMode(appCtx, mode)
            mainHandler.post {
                onSpeak?.invoke("Kecepatan auto-paste GitHub diatur ke ${mode.label}, tuan.")
            }
            return true
        }

        // 3. Perintah buka / auto-paste file di GitHub
        val wantsAutoPaste = AUTO_PASTE_REGEX.containsMatchIn(cmd)
        val wantsOpen = OPEN_REGEX.containsMatchIn(cmd)
        if (!wantsAutoPaste && !wantsOpen) return false
        if (!FILE_CONTEXT_REGEX.containsMatchIn(cmd)) return false

        // Hindari salah menangkap perintah umum non-GitHub seperti "buka file galeri"
        val isExplicitGithub = cmd.contains("github") || cmd.contains("git hub") || cmd.contains("repo")
        val hasCodeHint = cmd.contains("kode") || cmd.contains("code") ||
            Regex("\\.(kt|java|xml|json|gradle|kts|md|txt)\\b").containsMatchIn(cmd) ||
            cmd.contains("titik kt") || cmd.contains("dot kt") ||
            cmd.contains("titik xml") || cmd.contains("dot xml") ||
            cmd.contains("phone finder") || cmd.contains("phonefinder") ||
            cmd.contains("jarvis service") || cmd.contains("jarvisservice") ||
            cmd.contains("android manifest") || cmd.contains("androidmanifest")
        if (!isExplicitGithub && !hasCodeHint) return false

        val speedOverride = extractSpeedMode(cmd)
        val fileQuery = cleanSpokenFileQuery(cmd)
        if (fileQuery.isEmpty()) {
            mainHandler.post { onSpeak?.invoke("Nama filenya apa, tuan?") }
            return true
        }

        openFileForEdit(
            context = appCtx,
            spokenFileName = fileQuery,
            autoPaste = wantsAutoPaste,
            overrideSpeed = speedOverride,
            onSpeak = onSpeak
        )
        return true
    }

    private fun extractSpeedMode(cmd: String): SpeedMode? {
        return when {
            cmd.contains("santai") || cmd.contains("pelan") || cmd.contains("lambat") -> SpeedMode.SANTAI
            cmd.contains("cepat") || cmd.contains("ngebut") || cmd.contains("kencang") -> SpeedMode.CEPAT
            cmd.contains("normal") || cmd.contains("sedang") -> SpeedMode.NORMAL
            else -> null
        }
    }

    private fun cleanSpokenFileQuery(raw: String): String {
        var s = raw.lowercase(Locale("id", "ID"))
            .replace("titik kt", ".kt")
            .replace("dot kt", ".kt")
            .replace("dot k t", ".kt")
            .replace("titik xml", ".xml")
            .replace("dot xml", ".xml")
            .replace("titik java", ".java")
            .replace("dot java", ".java")
            .replace("titik json", ".json")
            .replace("titik gradle", ".gradle")
            .replace("titik md", ".md")

        val noisePhrases = listOf(
            "jarvis", "jarfiz", "jarpis", "friday", "fridey", "fraiday",
            "tolong", "coba", "langsung", "semua", "seluruh", "salinan", "baru",
            "di git hub", "di github", "git hub", "github", "di repo", "repo",
            "di chrome", "di browser", "ke file", "file", "kode", "code", "script", "skrip",
            "update", "ganti", "paste", "tempel", "timpa", "perbarui", "ubah", "replace",
            "buka", "cari", "edit", "lihat", "tampilkan", "open",
            "mode", "santai", "pelan", "lambat", "normal", "sedang", "cepat", "ngebut", "kencang",
            "nya", "aja", "dong", "ya", "bre", "tuan", "di"
        )
        for (word in noisePhrases) {
            s = s.replace(Regex("\\b${Regex.escape(word)}\\b"), " ")
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun openFileForEdit(
        context: Context,
        spokenFileName: String,
        autoPaste: Boolean = false,
        overrideSpeed: SpeedMode? = null,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val owner = getOwner(appCtx)
        val repo = getRepo(appCtx)
        val branch = getBranch(appCtx)
        val token = getToken(appCtx)

        if (owner.isEmpty() || repo.isEmpty()) {
            mainHandler.post {
                onSpeak?.invoke("Username dan nama repo GitHub belum diatur, tuan. Silakan isi di panel Edit.")
                GitHubAutoPasteManager.showControlPanel(appCtx, "Setup Repo")
                GitHubAutoPasteManager.openEditorOverlay(appCtx)
            }
            return
        }

        val query = spokenFileName.trim()
        if (query.isEmpty()) {
            mainHandler.post { onSpeak?.invoke("Nama filenya apa, tuan?") }
            return
        }

        if (overrideSpeed != null) {
            setSpeedMode(appCtx, overrideSpeed)
        }
        val activeSpeed = overrideSpeed ?: getSpeedMode(appCtx)

        Thread {
            var paths = loadCachedPaths(appCtx)
            var matched = findBestMatch(query, paths)

            if (matched == null) {
                val refreshed = fetchRepoFilePaths(owner, repo, branch, token)
                if (refreshed != null) {
                    saveCachedPaths(appCtx, refreshed)
                    paths = refreshed
                    matched = findBestMatch(query, paths)
                }
            }

            if (matched == null) {
                mainHandler.post {
                    onSpeak?.invoke("Maaf tuan, file $query tidak ditemukan di repo $repo.")
                }
                return@Thread
            }

            val encodedPath = matched.split("/").joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
            val editUrl = "https://github.com/$owner/$repo/edit/$branch/$encodedPath"
            val fileNameOnly = matched.substringAfterLast("/")

            mainHandler.post {
                launchInBrowser(appCtx, editUrl)
                if (autoPaste) {
                    GitHubAutoPasteManager.startAutoPasteSession(
                        context = appCtx,
                        fileName = fileNameOnly,
                        speedMode = activeSpeed,
                        onSpeak = onSpeak
                    )
                } else {
                    onSpeak?.invoke("Membuka $fileNameOnly di GitHub mode edit, tuan.")
                    GitHubAutoPasteManager.showControlPanel(appCtx, fileNameOnly)
                }
            }
        }.apply {
            name = "GitHubCodeHelper-Open"
            isDaemon = true
            start()
        }
    }

    private fun launchInBrowser(context: Context, url: String) {
        val uri = Uri.parse(url)
        val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(chromeIntent)
            return
        } catch (_: ActivityNotFoundException) {
        } catch (e: Exception) {
            Log.w(TAG, "Gagal membuka lewat Chrome: ${e.message}")
        }

        val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(fallbackIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Tidak ada browser untuk membuka URL: ${e.message}")
        }
    }

    private fun fetchRepoFilePaths(
        owner: String,
        repo: String,
        branch: String,
        token: String
    ): List<String>? {
        val apiUrl = "https://api.github.com/repos/$owner/$repo/git/trees/$branch?recursive=1"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "JarvisAssistant-Android")
                if (token.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "GitHub API gagal dengan HTTP $code")
                return null
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            val tree = JSONObject(body).optJSONArray("tree") ?: return null
            val out = mutableListOf<String>()
            for (i in 0 until tree.length()) {
                val item = tree.optJSONObject(i) ?: continue
                if (item.optString("type") == "blob") {
                    val path = item.optString("path")
                    if (path.isNotEmpty()) out.add(path)
                }
            }
            out
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mengambil daftar file GitHub: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun loadCachedPaths(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TREE_CACHE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveCachedPaths(context: Context, paths: List<String>) {
        val arr = JSONArray()
        paths.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TREE_CACHE, arr.toString())
            .apply()
    }

    private fun normalize(input: String): String {
        return input.lowercase()
            .replace(Regex("\\.(kt|java|xml|gradle|kts|json|txt|md)$"), "")
            .replace(Regex("[^a-z0-9]"), "")
    }

    private fun findBestMatch(query: String, paths: List<String>): String? {
        if (paths.isEmpty()) return null
        val qLower = query.lowercase().trim()
        val qNorm = normalize(qLower)
        if (qNorm.length < 2) return null

        paths.firstOrNull {
            it.substringAfterLast("/").equals(qLower, ignoreCase = true)
        }?.let { return it }

        paths.firstOrNull {
            normalize(it.substringAfterLast("/")) == qNorm
        }?.let { return it }

        paths.filter {
            normalize(it.substringAfterLast("/")).contains(qNorm)
        }.minByOrNull { it.length }?.let { return it }

        return paths.filter {
            normalize(it).contains(qNorm)
        }.minByOrNull { it.length }
    }
}
