package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object UnlockConfigManager {

    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_ENABLED = "au_enabled"
    private const val KEY_SWIPE_ENABLED = "au_swipe_enabled"
    private const val KEY_SWIPE_SX = "au_swipe_sx"
    private const val KEY_SWIPE_SY = "au_swipe_sy"
    private const val KEY_SWIPE_EX = "au_swipe_ex"
    private const val KEY_SWIPE_EY = "au_swipe_ey"
    private const val KEY_TAPS_JSON = "au_taps_json"
    private const val KEY_WAKE_DELAY = "au_wake_delay_ms"
    private const val KEY_SWIPE_DURATION = "au_swipe_duration_ms"
    private const val KEY_AFTER_SWIPE_DELAY = "au_after_swipe_delay_ms"
    private const val KEY_TAP_DURATION = "au_tap_duration_ms"
    private const val KEY_TAP_GAP = "au_tap_gap_ms"
    private const val KEY_LAST_RESULT = "au_last_result"

    // Default kecepatan: Santai (paling stabil)
    const val PRESET_RELAXED_WAKE = 1000L
    const val PRESET_RELAXED_SWIPE_DUR = 450L
    const val PRESET_RELAXED_AFTER_SWIPE = 850L
    const val PRESET_RELAXED_TAP_DUR = 120L
    const val PRESET_RELAXED_TAP_GAP = 500L

    data class TapPoint(
        val x: Float,
        val y: Float
    )

    data class UnlockConfig(
        val enabled: Boolean,
        val swipeEnabled: Boolean,
        val swipeStartX: Float,
        val swipeStartY: Float,
        val swipeEndX: Float,
        val swipeEndY: Float,
        val taps: List<TapPoint>,
        val wakeDelayMs: Long,
        val swipeDurationMs: Long,
        val afterSwipeDelayMs: Long,
        val tapDurationMs: Long,
        val tapGapMs: Long
    )

    fun loadConfig(context: Context): UnlockConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tapsList = ArrayList<TapPoint>()
        val rawTaps = prefs.getString(KEY_TAPS_JSON, "[]") ?: "[]"
        try {
            val arr = JSONArray(rawTaps)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                if (x >= 0f && y >= 0f) {
                    tapsList.add(TapPoint(x, y))
                }
            }
        } catch (_: Exception) {
        }

        return UnlockConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            swipeEnabled = prefs.getBoolean(KEY_SWIPE_ENABLED, true),
            swipeStartX = prefs.getFloat(KEY_SWIPE_SX, 0f),
            swipeStartY = prefs.getFloat(KEY_SWIPE_SY, 0f),
            swipeEndX = prefs.getFloat(KEY_SWIPE_EX, 0f),
            swipeEndY = prefs.getFloat(KEY_SWIPE_EY, 0f),
            taps = tapsList,
            wakeDelayMs = prefs.getLong(KEY_WAKE_DELAY, PRESET_RELAXED_WAKE),
            swipeDurationMs = prefs.getLong(KEY_SWIPE_DURATION, PRESET_RELAXED_SWIPE_DUR),
            afterSwipeDelayMs = prefs.getLong(KEY_AFTER_SWIPE_DELAY, PRESET_RELAXED_AFTER_SWIPE),
            tapDurationMs = prefs.getLong(KEY_TAP_DURATION, PRESET_RELAXED_TAP_DUR),
            tapGapMs = prefs.getLong(KEY_TAP_GAP, PRESET_RELAXED_TAP_GAP)
        )
    }

    fun savePoints(
        context: Context,
        swipeEnabled: Boolean,
        swipeStartX: Float,
        swipeStartY: Float,
        swipeEndX: Float,
        swipeEndY: Float,
        taps: List<TapPoint>,
        autoEnable: Boolean = true
    ) {
        val arr = JSONArray()
        for (pt in taps) {
            val obj = JSONObject()
            obj.put("x", pt.x.toDouble())
            obj.put("y", pt.y.toDouble())
            arr.put(obj)
        }
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SWIPE_ENABLED, swipeEnabled)
            .putFloat(KEY_SWIPE_SX, swipeStartX)
            .putFloat(KEY_SWIPE_SY, swipeStartY)
            .putFloat(KEY_SWIPE_EX, swipeEndX)
            .putFloat(KEY_SWIPE_EY, swipeEndY)
            .putString(KEY_TAPS_JSON, arr.toString())
        if (autoEnable) {
            editor.putBoolean(KEY_ENABLED, true)
        }
        editor.apply()
    }

    fun clearPoints(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, false)
            .putBoolean(KEY_SWIPE_ENABLED, true)
            .putFloat(KEY_SWIPE_SX, 0f)
            .putFloat(KEY_SWIPE_SY, 0f)
            .putFloat(KEY_SWIPE_EX, 0f)
            .putFloat(KEY_SWIPE_EY, 0f)
            .putString(KEY_TAPS_JSON, "[]")
            .remove(KEY_LAST_RESULT)
            .apply()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun saveTimings(
        context: Context,
        wakeDelayMs: Long,
        swipeDurationMs: Long,
        afterSwipeDelayMs: Long,
        tapDurationMs: Long,
        tapGapMs: Long
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_WAKE_DELAY, wakeDelayMs.coerceIn(300L, 2500L))
            .putLong(KEY_SWIPE_DURATION, swipeDurationMs.coerceIn(100L, 1200L))
            .putLong(KEY_AFTER_SWIPE_DELAY, afterSwipeDelayMs.coerceIn(200L, 2000L))
            .putLong(KEY_TAP_DURATION, tapDurationMs.coerceIn(40L, 400L))
            .putLong(KEY_TAP_GAP, tapGapMs.coerceIn(60L, 1500L))
            .apply()
    }

    fun hasValidSequence(config: UnlockConfig): Boolean {
        val hasSwipe = config.swipeEnabled && config.swipeStartY > 0f && config.swipeEndY > 0f
        return hasSwipe || config.taps.isNotEmpty()
    }

    fun saveLastResult(context: Context, result: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_RESULT, result)
            .apply()
    }

    fun getLastResult(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_RESULT, "") ?: ""
    }

    fun speedLabel(config: UnlockConfig): String {
        return when {
            config.tapGapMs >= 400L && config.afterSwipeDelayMs >= 700L -> "Santai"
            config.tapGapMs <= 180L && config.afterSwipeDelayMs <= 400L -> "Cepat"
            else -> "Normal"
        }
    }
}
