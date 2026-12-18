package com.jarvis.assistant

import android.content.Context
import android.graphics.Color
import java.util.Locale

object AssistantPersona {

    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_PERSONA = "assistant_persona"

    // Ubah baris ini kalau di Mode Friday mau dipanggil "Bos"
    private const val FRIDAY_HONORIFIC = "Tuan"

    enum class Mode(val id: String) {
        JARVIS("jarvis"),
        FRIDAY("friday")
    }

    data class ThemePalette(
        val bgStops: IntArray,
        val glowTop: Int,
        val glowBottom: Int,
        val streakSoft: Int,
        val streakBright: Int,
        val accentPrimary: Int,
        val accentBright: Int,
        val accentSecondary: Int,
        val accentR: Int,
        val accentG: Int,
        val accentB: Int,
        val secondaryR: Int,
        val secondaryG: Int,
        val secondaryB: Int,
        val textWhite: Int,
        val textDim: Int,
        val textFeaturedSub: Int,
        val cardFillStops: IntArray,
        val heroFillStops: IntArray,
        val statusBarColor: Int,
        val navBarColor: Int,
        val badgeFill: Int,
        val badgeText: Int,
        val toggleOffTrack: Int,
        val toggleOnStart: Int,
        val toggleOnEnd: Int,
        val toggleThumbMid: Int,
        val onlineColor: Int,
        val hintText: Int,
        val pipeColor: Int
    )

    val JARVIS_PALETTE = ThemePalette(
        bgStops = intArrayOf(
            Color.rgb(2, 10, 20),
            Color.rgb(4, 21, 38),
            Color.rgb(2, 11, 22),
            Color.rgb(1, 5, 11)
        ),
        glowTop = Color.argb(90, 0, 178, 255),
        glowBottom = Color.argb(80, 0, 150, 255),
        streakSoft = Color.argb(26, 0, 220, 255),
        streakBright = Color.argb(46, 80, 232, 255),
        accentPrimary = Color.rgb(0, 224, 255),
        accentBright = Color.rgb(112, 244, 255),
        accentSecondary = Color.rgb(66, 255, 198),
        accentR = 0,
        accentG = 224,
        accentB = 255,
        secondaryR = 66,
        secondaryG = 255,
        secondaryB = 198,
        textWhite = Color.rgb(242, 250, 255),
        textDim = Color.rgb(138, 182, 206),
        textFeaturedSub = Color.rgb(156, 222, 244),
        cardFillStops = intArrayOf(
            Color.argb(232, 6, 21, 36),
            Color.argb(226, 9, 28, 48),
            Color.argb(236, 4, 15, 27)
        ),
        heroFillStops = intArrayOf(
            Color.argb(235, 6, 20, 34),
            Color.argb(230, 12, 34, 56),
            Color.argb(238, 4, 15, 28)
        ),
        statusBarColor = Color.rgb(2, 10, 20),
        navBarColor = Color.rgb(1, 5, 11),
        badgeFill = Color.argb(195, 5, 22, 36),
        badgeText = Color.rgb(212, 248, 255),
        toggleOffTrack = Color.argb(230, 18, 34, 48),
        toggleOnStart = Color.rgb(0, 150, 240),
        toggleOnEnd = Color.rgb(10, 228, 255),
        toggleThumbMid = Color.rgb(180, 248, 255),
        onlineColor = Color.rgb(66, 255, 198),
        hintText = Color.argb(125, 160, 215, 235),
        pipeColor = Color.argb(120, 120, 225, 255)
    )

    // Tema F.R.I.D.A.Y. sesuai referensi: oranye neon + glow amber + aksen teal kalem
    val FRIDAY_PALETTE = ThemePalette(
        bgStops = intArrayOf(
            Color.rgb(16, 7, 3),
            Color.rgb(34, 13, 4),
            Color.rgb(18, 7, 3),
            Color.rgb(8, 3, 1)
        ),
        glowTop = Color.argb(95, 255, 102, 0),
        glowBottom = Color.argb(72, 218, 78, 0),
        streakSoft = Color.argb(30, 255, 118, 16),
        streakBright = Color.argb(56, 255, 156, 56),
        accentPrimary = Color.rgb(255, 107, 0),
        accentBright = Color.rgb(255, 166, 77),
        accentSecondary = Color.rgb(50, 142, 128),
        accentR = 255,
        accentG = 107,
        accentB = 0,
        secondaryR = 50,
        secondaryG = 142,
        secondaryB = 128,
        textWhite = Color.rgb(255, 248, 242),
        textDim = Color.rgb(214, 168, 134),
        textFeaturedSub = Color.rgb(255, 196, 146),
        cardFillStops = intArrayOf(
            Color.argb(234, 24, 10, 4),
            Color.argb(228, 38, 15, 5),
            Color.argb(238, 15, 6, 2)
        ),
        heroFillStops = intArrayOf(
            Color.argb(238, 20, 8, 3),
            Color.argb(232, 36, 14, 5),
            Color.argb(240, 13, 5, 2)
        ),
        statusBarColor = Color.rgb(12, 5, 2),
        navBarColor = Color.rgb(8, 3, 1),
        badgeFill = Color.argb(200, 28, 10, 3),
        badgeText = Color.rgb(255, 232, 210),
        toggleOffTrack = Color.argb(230, 36, 22, 16),
        toggleOnStart = Color.rgb(196, 72, 0),
        toggleOnEnd = Color.rgb(255, 138, 28),
        toggleThumbMid = Color.rgb(255, 224, 184),
        onlineColor = Color.rgb(74, 212, 190),
        hintText = Color.argb(145, 232, 180, 142),
        pipeColor = Color.argb(140, 255, 148, 66)
    )

    @Volatile
    var activeMode: Mode = Mode.JARVIS
        private set

    @Volatile
    var activePalette: ThemePalette = JARVIS_PALETTE
        private set

    private val JARVIS_WORD_REGEX = Regex("""\bjarvis\b""", RegexOption.IGNORE_CASE)
    private val FRIDAY_ALIAS_REGEX = Regex(
        """f\.r\.i\.d\.a\.y\.?|\b(friday|fraiday|frayday|fryday|freiday|fraidai|fridey|fraidi|fraide)\b""",
        RegexOption.IGNORE_CASE
    )

    data class NormalizedInput(
        val raw: String,
        val lower: String,
        val hasWakeWord: Boolean
    )

    fun syncActiveTheme(context: Context): Mode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_PERSONA, Mode.JARVIS.id)
        val mode = if (saved == Mode.FRIDAY.id) Mode.FRIDAY else Mode.JARVIS
        activeMode = mode
        activePalette = if (mode == Mode.FRIDAY) FRIDAY_PALETTE else JARVIS_PALETTE
        return mode
    }

    fun getMode(context: Context): Mode = syncActiveTheme(context)

    fun isFriday(context: Context): Boolean = getMode(context) == Mode.FRIDAY

    fun setFriday(context: Context, enabled: Boolean) {
        val mode = if (enabled) Mode.FRIDAY else Mode.JARVIS
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PERSONA, mode.id)
            .apply()
        activeMode = mode
        activePalette = if (mode == Mode.FRIDAY) FRIDAY_PALETTE else JARVIS_PALETTE
    }

    fun getBrandTitle(context: Context): String {
        return if (isFriday(context)) "F.R.I.D.A.Y." else "J.A.R.V.I.S."
    }

    fun getDisplayName(context: Context): String {
        return if (isFriday(context)) "Friday" else "Jarvis"
    }

    fun getControlHeaderTitle(context: Context): String {
        return if (isFriday(context)) "Friday Control" else "Jarvis Control"
    }

    fun getWakeHint(context: Context): String {
        return if (isFriday(context)) {
            "'Friday bangun' / 'Halo Friday'"
        } else {
            "'Jarvis bangun' / 'Halo Jarvis'"
        }
    }

    fun getHonorific(context: Context): String {
        return if (isFriday(context)) FRIDAY_HONORIFIC else "Tuan"
    }

    fun getTtsPitch(context: Context): Float {
        return if (isFriday(context)) 1.12f else 1.0f
    }

    fun getTtsSpeechRate(context: Context): Float {
        return if (isFriday(context)) 1.08f else 1.05f
    }

    /**
     * Satu pintu normalisasi kata panggil.
     * - Mode Jarvis: hanya bereaksi ke "jarvis".
     * - Mode Friday: hanya bereaksi ke alias "friday", lalu menormalkan kemunculan pertama
     *   ke "jarvis" khusus untuk parser internal agar semua manager tetap berjalan tanpa diubah.
     */
    fun normalizeForActiveMode(context: Context, rawText: String): NormalizedInput {
        val mode = syncActiveTheme(context)
        val locale = Locale("id", "ID")
        return if (mode == Mode.JARVIS) {
            val hasWake = JARVIS_WORD_REGEX.containsMatchIn(rawText)
            NormalizedInput(
                raw = rawText,
                lower = rawText.lowercase(locale).trim(),
                hasWakeWord = hasWake
            )
        } else {
            val match = FRIDAY_ALIAS_REGEX.find(rawText)
            if (match != null) {
                val replaced = rawText.replaceRange(match.range, "jarvis")
                NormalizedInput(
                    raw = replaced,
                    lower = replaced.lowercase(locale).trim(),
                    hasWakeWord = true
                )
            } else {
                NormalizedInput(
                    raw = rawText,
                    lower = rawText.lowercase(locale).trim(),
                    hasWakeWord = false
                )
            }
        }
    }
}
