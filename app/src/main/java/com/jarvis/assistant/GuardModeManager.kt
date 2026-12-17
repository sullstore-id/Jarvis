package com.jarvis.assistant

import android.content.Context
import java.util.Locale

object GuardModeManager {

    private const val PREFS_NAME = "jarvis_guard_prefs"
    private const val KEY_ENABLED = "guard_enabled"
    private const val KEY_AUTH_MODE = "guard_auth_mode"
    private const val KEY_SECRET_CODE = "guard_secret_code"
    private const val KEY_VOICE_THRESHOLD = "guard_voice_threshold"
    private const val KEY_SHIELD_ENABLED = "guard_shield_enabled"
    private const val KEY_SHIELD_OPACITY = "guard_shield_opacity"
    private const val KEY_SHIELD_CORNER_DP = "guard_shield_corner_dp"
    private const val KEY_RECT_X = "guard_rect_x"
    private const val KEY_RECT_Y = "guard_rect_y"
    private const val KEY_RECT_W = "guard_rect_w"
    private const val KEY_RECT_H = "guard_rect_h"

    const val DEFAULT_SECRET_CODE = "kode alpha"
    const val DEFAULT_VOICE_THRESHOLD = 55
    const val DEFAULT_SHIELD_OPACITY = 96
    const val DEFAULT_SHIELD_CORNER_DP = 26

    private const val DEFAULT_X = 0.07f
    private const val DEFAULT_Y = 0.50f
    private const val DEFAULT_W = 0.86f
    private const val DEFAULT_H = 0.37f

    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    enum class AuthMode(val key: String, val label: String) {
        HYBRID("hybrid", "Hybrid (Kode Rahasia + Voice Lock)"),
        CODE_ONLY("code_only", "Kode Rahasia Saja"),
        VOICE_ONLY("voice_only", "Voice Lock Saja");

        companion object {
            fun fromKey(key: String?): AuthMode {
                return values().firstOrNull { it.key == key } ?: HYBRID
            }
        }
    }

    data class ShieldRect(
        val xPct: Float,
        val yPct: Float,
        val wPct: Float,
        val hPct: Float
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun getAuthMode(context: Context): AuthMode {
        return AuthMode.fromKey(prefs(context).getString(KEY_AUTH_MODE, AuthMode.HYBRID.key))
    }

    fun setAuthMode(context: Context, mode: AuthMode) {
        prefs(context).edit().putString(KEY_AUTH_MODE, mode.key).apply()
    }

    fun getSecretCode(context: Context): String {
        val saved = prefs(context).getString(KEY_SECRET_CODE, DEFAULT_SECRET_CODE)?.trim() ?: ""
        return if (saved.length >= 2) saved else DEFAULT_SECRET_CODE
    }

    fun setSecretCode(context: Context, rawCode: String) {
        val cleaned = rawCode.trim()
        if (cleaned.length >= 2) {
            prefs(context).edit().putString(KEY_SECRET_CODE, cleaned).apply()
        }
    }

    fun getVoiceThreshold(context: Context): Int {
        return prefs(context).getInt(KEY_VOICE_THRESHOLD, DEFAULT_VOICE_THRESHOLD).coerceIn(30, 95)
    }

    fun setVoiceThreshold(context: Context, threshold: Int) {
        prefs(context).edit().putInt(KEY_VOICE_THRESHOLD, threshold.coerceIn(30, 95)).apply()
    }

    fun isShieldEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHIELD_ENABLED, true)

    fun setShieldEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHIELD_ENABLED, enabled).apply()
    }

    fun getShieldOpacity(context: Context): Int {
        return prefs(context).getInt(KEY_SHIELD_OPACITY, DEFAULT_SHIELD_OPACITY).coerceIn(55, 100)
    }

    fun setShieldOpacity(context: Context, opacityPct: Int) {
        prefs(context).edit().putInt(KEY_SHIELD_OPACITY, opacityPct.coerceIn(55, 100)).apply()
    }

    fun getShieldCornerDp(context: Context): Int {
        return prefs(context).getInt(KEY_SHIELD_CORNER_DP, DEFAULT_SHIELD_CORNER_DP).coerceIn(8, 48)
    }

    fun setShieldCornerDp(context: Context, cornerDp: Int) {
        prefs(context).edit().putInt(KEY_SHIELD_CORNER_DP, cornerDp.coerceIn(8, 48)).apply()
    }

    fun getShieldRect(context: Context): ShieldRect {
        val p = prefs(context)
        val w = p.getFloat(KEY_RECT_W, DEFAULT_W).coerceIn(0.20f, 1.0f)
        val h = p.getFloat(KEY_RECT_H, DEFAULT_H).coerceIn(0.12f, 0.90f)
        val x = p.getFloat(KEY_RECT_X, DEFAULT_X).coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val y = p.getFloat(KEY_RECT_Y, DEFAULT_Y).coerceIn(0f, (1f - h).coerceAtLeast(0f))
        return ShieldRect(x, y, w, h)
    }

    fun saveShieldRect(context: Context, rect: ShieldRect) {
        val w = rect.wPct.coerceIn(0.20f, 1.0f)
        val h = rect.hPct.coerceIn(0.12f, 0.90f)
        val x = rect.xPct.coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val y = rect.yPct.coerceIn(0f, (1f - h).coerceAtLeast(0f))
        prefs(context).edit()
            .putFloat(KEY_RECT_X, x)
            .putFloat(KEY_RECT_Y, y)
            .putFloat(KEY_RECT_W, w)
            .putFloat(KEY_RECT_H, h)
            .apply()
    }

    fun resetShieldRect(context: Context) {
        saveShieldRect(context, ShieldRect(DEFAULT_X, DEFAULT_Y, DEFAULT_W, DEFAULT_H))
    }

    // ==================== DETEKSI PERINTAH & KODE RAHASIA ====================

    fun isActivateGuardCommand(rawText: String): Boolean {
        val clean = normalizePhrase(rawText)
        return clean.contains("aktifkan mode waspada") ||
            clean.contains("nyalakan mode waspada") ||
            clean.contains("nyalain mode waspada") ||
            clean.contains("hidupkan mode waspada") ||
            clean.contains("hidupin mode waspada") ||
            clean.contains("masuk mode waspada") ||
            clean.contains("mode waspada aktif") ||
            clean.contains("mode waspada on")
    }

    fun isDeactivateGuardCommand(rawText: String): Boolean {
        val clean = normalizePhrase(rawText)
        return clean.contains("matikan mode waspada") ||
            clean.contains("matiin mode waspada") ||
            clean.contains("nonaktifkan mode waspada") ||
            clean.contains("keluar mode waspada") ||
            clean.contains("matikan waspada") ||
            clean.contains("mode waspada mati") ||
            clean.contains("mode waspada off") ||
            clean.contains("hapus mode waspada")
    }

    fun isOpenGuardSetupCommand(rawText: String): Boolean {
        val clean = normalizePhrase(rawText)
        return clean.contains("pengaturan mode waspada") ||
            clean.contains("setting mode waspada") ||
            clean.contains("seting mode waspada") ||
            clean.contains("atur mode waspada") ||
            clean.contains("atur perisai") ||
            clean.contains("pengaturan waspada") ||
            clean.contains("setting waspada") ||
            clean.contains("seting waspada")
    }

    fun containsSecretCode(rawText: String, secretCode: String): Boolean {
        val textTokens = normalizePhrase(rawText).split(MULTI_SPACE_REGEX)
            .filter { it.isNotEmpty() }
            .map { normalizePhonetic(it) }
        val codeTokens = normalizePhrase(secretCode).split(MULTI_SPACE_REGEX)
            .filter { it.isNotEmpty() }
            .map { normalizePhonetic(it) }

        if (codeTokens.isEmpty() || textTokens.size < codeTokens.size) return false
        return findSubsequenceIndex(textTokens, codeTokens) != -1
    }

    fun stripSecretCode(rawText: String, secretCode: String): String {
        val rawTokens = rawText.trim().split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        val normTokens = rawTokens.map { normalizePhonetic(normalizePhrase(it)) }
        val codeTokens = normalizePhrase(secretCode).split(MULTI_SPACE_REGEX)
            .filter { it.isNotEmpty() }
            .map { normalizePhonetic(it) }

        if (codeTokens.isEmpty() || rawTokens.size < codeTokens.size) return rawText.trim()

        val idx = findSubsequenceIndex(normTokens, codeTokens)
        if (idx == -1) return rawText.trim()

        val before = rawTokens.subList(0, idx)
        val after = rawTokens.subList(idx + codeTokens.size, rawTokens.size)
        return (before + after).joinToString(" ").trimStart(',', '.', ':', ';', '-').trim()
    }

    private fun findSubsequenceIndex(haystack: List<String>, needle: List<String>): Int {
        val maxStart = haystack.size - needle.size
        for (i in 0..maxStart) {
            var matched = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
        }
        return -1
    }

    private fun normalizePhrase(text: String): String {
        val stripped = NON_ALNUM_REGEX.replace(text.lowercase(Locale("id", "ID")), " ")
        return MULTI_SPACE_REGEX.replace(stripped, " ").trim()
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
}
