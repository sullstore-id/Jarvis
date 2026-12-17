package com.jarvis.assistant

import android.content.Context

object WaCallConfigManager {

    private const val PREFS_NAME = "jarvis_wa_call_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_VOICE_X = "voice_x"
    private const val KEY_VOICE_Y = "voice_y"
    private const val KEY_VIDEO_X = "video_x"
    private const val KEY_VIDEO_Y = "video_y"
    private const val KEY_CONFIRM_ENABLED = "confirm_enabled"
    private const val KEY_CONFIRM_X = "confirm_x"
    private const val KEY_CONFIRM_Y = "confirm_y"
    private const val KEY_TAP_DELAY_MS = "tap_delay_ms"
    private const val KEY_CONFIRM_DELAY_MS = "confirm_delay_ms"
    private const val KEY_TAP_DURATION_MS = "tap_duration_ms"

    data class WaCallConfig(
        val enabled: Boolean,
        val voiceX: Float,
        val voiceY: Float,
        val videoX: Float,
        val videoY: Float,
        val confirmEnabled: Boolean,
        val confirmX: Float,
        val confirmY: Float,
        val tapDelayMs: Long,
        val confirmDelayMs: Long,
        val tapDurationMs: Long
    ) {
        fun hasVoicePoint(): Boolean = voiceX > 0f && voiceY > 0f
        fun hasVideoPoint(): Boolean = videoX > 0f && videoY > 0f
        fun hasConfirmPoint(): Boolean = confirmX > 0f && confirmY > 0f
    }

    fun loadConfig(context: Context): WaCallConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WaCallConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            voiceX = prefs.getFloat(KEY_VOICE_X, 0f),
            voiceY = prefs.getFloat(KEY_VOICE_Y, 0f),
            videoX = prefs.getFloat(KEY_VIDEO_X, 0f),
            videoY = prefs.getFloat(KEY_VIDEO_Y, 0f),
            confirmEnabled = prefs.getBoolean(KEY_CONFIRM_ENABLED, false),
            confirmX = prefs.getFloat(KEY_CONFIRM_X, 0f),
            confirmY = prefs.getFloat(KEY_CONFIRM_Y, 0f),
            tapDelayMs = prefs.getLong(KEY_TAP_DELAY_MS, 550L).coerceIn(200L, 2500L),
            confirmDelayMs = prefs.getLong(KEY_CONFIRM_DELAY_MS, 850L).coerceIn(300L, 3000L),
            tapDurationMs = prefs.getLong(KEY_TAP_DURATION_MS, 80L).coerceIn(40L, 400L)
        )
    }

    fun saveEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun saveVoicePoint(context: Context, x: Float, y: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_VOICE_X, x)
            .putFloat(KEY_VOICE_Y, y)
            .putBoolean(KEY_ENABLED, true)
            .apply()
    }

    fun saveVideoPoint(context: Context, x: Float, y: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_VIDEO_X, x)
            .putFloat(KEY_VIDEO_Y, y)
            .putBoolean(KEY_ENABLED, true)
            .apply()
    }

    fun saveConfirmEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONFIRM_ENABLED, enabled)
            .apply()
    }

    fun saveConfirmPoint(context: Context, x: Float, y: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_CONFIRM_X, x)
            .putFloat(KEY_CONFIRM_Y, y)
            .apply()
    }

    fun saveDelays(context: Context, tapDelayMs: Long, confirmDelayMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_TAP_DELAY_MS, tapDelayMs.coerceIn(200L, 2500L))
            .putLong(KEY_CONFIRM_DELAY_MS, confirmDelayMs.coerceIn(300L, 3000L))
            .apply()
    }

    fun resetPoints(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_VOICE_X)
            .remove(KEY_VOICE_Y)
            .remove(KEY_VIDEO_X)
            .remove(KEY_VIDEO_Y)
            .remove(KEY_CONFIRM_X)
            .remove(KEY_CONFIRM_Y)
            .putBoolean(KEY_ENABLED, false)
            .apply()
    }
}
