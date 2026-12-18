package com.jarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

object GitHubCreateBot {

    private const val TAG = "GitHubCreateBot"
    private const val PREFS_NAME = "jarvis_gh_create_bot"

    private const val KEY_REPO = "repo"
    private const val KEY_BRANCH = "branch"
    private const val KEY_FOLDER_PREFIX = "folder_prefix"
    private const val KEY_USE_FOLDER_PREFIX = "use_folder_prefix"
    private const val KEY_USE_DIRECT_URL = "use_direct_new_url"
    private const val KEY_AUTO_COPY_GEMINI = "auto_copy_gemini"
    private const val KEY_CHROME_PKG = "chrome_pkg"
    private const val KEY_GEMINI_PKG = "gemini_pkg"
    private const val KEY_DELAY_OPEN_GH = "delay_open_gh"
    private const val KEY_DELAY_STEP = "delay_step"
    private const val KEY_LONG_PRESS = "long_press"
    private const val KEY_DELAY_MENU = "delay_menu"
    private const val KEY_DELAY_PASTE_POPUP = "delay_paste_popup"
    private const val KEY_DELAY_RETURN_GH = "delay_return_gh"

    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var statusTextView: TextView? = null
    private var autoBtn: Button? = null

    private var pinBarView: View? = null
    private val pinViews = mutableMapOf<PinId, View>()
    private val pinParamsMap = mutableMapOf<PinId, WindowManager.LayoutParams>()
    private var isPinEditMode = false

    @Volatile
    private var isMacroRunning = false
    private var activeRunId = 0

    enum class PinId(
        val prefKey: String,
        val shortLabel: String,
        val description: String,
        val colorHex: String,
        val defaultX: Float,
        val defaultY: Float
    ) {
        MORE(
            "pin_more", "1 ⋯",
            "Tombol titik tiga (⋯) di kanan atas halaman repo",
            "#2563EB", 0.935f, 0.410f
        ),
        CREATE(
            "pin_create", "2 +New",
            "Menu '+ Create new file' di dalam dropdown",
            "#7C3AED", 0.750f, 0.542f
        ),
        NAME(
            "pin_name", "3 Nama",
            "Kotak input 'Name your file...'",
            "#0891B2", 0.480f, 0.151f
        ),
        PASTE_NAME(
            "pin_paste_name", "4 Tpl1",
            "Popup 'Tempel' di atas Name your file (cadangan)",
            "#059669", 0.310f, 0.114f
        ),
        GEMINI_COPY(
            "pin_gemini_copy", "5 Copy",
            "Tombol Salin kode di aplikasi Gemini (mode Full Auto)",
            "#EA580C", 0.850f, 0.320f
        ),
        EDITOR(
            "pin_editor", "6 Kode",
            "Area editor 'Enter file contents here'",
            "#4F46E5", 0.250f, 0.308f
        ),
        PASTE_CODE(
            "pin_paste_code", "7 Tpl2",
            "Popup 'Tempel' di atas baris 1 kode (cadangan)",
            "#DC2626", 0.110f, 0.276f
        )
    }

    data class Config(
        val repo: String = "sullstore-id/Jarvis",
        val branch: String = "main",
        val folderPrefix: String = "app/src/main/java/com/jarvis/assistant/",
        val useFolderPrefix: Boolean = true,
        val useDirectNewUrl: Boolean = true,
        val autoCopyInGemini: Boolean = false,
        val chromePackage: String = "com.android.chrome",
        val geminiPackage: String = "com.google.android.apps.bard",
        val delayOpenGithubMs: Long = 4000L,
        val delayStepMs: Long = 700L,
        val longPressMs: Long = 650L,
        val delayAfterMenuMs: Long = 900L,
        val delayPastePopupMs: Long = 850L,
        val delayReturnGithubMs: Long = 2200L
    )

    fun loadConfig(context: Context): Config {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val def = Config()
        return Config(
            repo = prefs.getString(KEY_REPO, def.repo)?.trim().orEmpty().ifEmpty { def.repo },
            branch = prefs.getString(KEY_BRANCH, def.branch)?.trim().orEmpty().ifEmpty { def.branch },
            folderPrefix = prefs.getString(KEY_FOLDER_PREFIX, def.folderPrefix)?.trim().orEmpty(),
            useFolderPrefix = prefs.getBoolean(KEY_USE_FOLDER_PREFIX, def.useFolderPrefix),
            useDirectNewUrl = prefs.getBoolean(KEY_USE_DIRECT_URL, def.useDirectNewUrl),
            autoCopyInGemini = prefs.getBoolean(KEY_AUTO_COPY_GEMINI, def.autoCopyInGemini),
            chromePackage = prefs.getString(KEY_CHROME_PKG, def.chromePackage)?.trim().orEmpty()
                .ifEmpty { def.chromePackage },
            geminiPackage = prefs.getString(KEY_GEMINI_PKG, def.geminiPackage)?.trim().orEmpty()
                .ifEmpty { def.geminiPackage },
            delayOpenGithubMs = prefs.getLong(KEY_DELAY_OPEN_GH, def.delayOpenGithubMs).coerceIn(1000L, 15000L),
            delayStepMs = prefs.getLong(KEY_DELAY_STEP, def.delayStepMs).coerceIn(200L, 6000L),
            longPressMs = prefs.getLong(KEY_LONG_PRESS, def.longPressMs).coerceIn(450L, 2000L),
            delayAfterMenuMs = prefs.getLong(KEY_DELAY_MENU, def.delayAfterMenuMs).coerceIn(300L, 5000L),
            delayPastePopupMs = prefs.getLong(KEY_DELAY_PASTE_POPUP, def.delayPastePopupMs).coerceIn(300L, 5000L),
            delayReturnGithubMs = prefs.getLong(KEY_DELAY_RETURN_GH, def.delayReturnGithubMs).coerceIn(700L, 10000L)
        )
    }

    fun saveConfig(context: Context, cfg: Config) {
        val cleanRepo = cfg.repo.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
        val cleanFolder = cfg.folderPrefix.trim().trimStart('/').let {
            if (it.isNotEmpty() && !it.endsWith("/")) "$it/" else it
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_REPO, cleanRepo.ifEmpty { "sullstore-id/Jarvis" })
            .putString(KEY_BRANCH, cfg.branch.trim().ifEmpty { "main" })
            .putString(KEY_FOLDER_PREFIX, cleanFolder)
            .putBoolean(KEY_USE_FOLDER_PREFIX, cfg.useFolderPrefix)
            .putBoolean(KEY_USE_DIRECT_URL, cfg.useDirectNewUrl)
            .putBoolean(KEY_AUTO_COPY_GEMINI, cfg.autoCopyInGemini)
            .putString(KEY_CHROME_PKG, cfg.chromePackage.trim().ifEmpty { "com.android.chrome" })
            .putString(KEY_GEMINI_PKG, cfg.geminiPackage.trim().ifEmpty { "com.google.android.apps.bard" })
            .putLong(KEY_DELAY_OPEN_GH, cfg.delayOpenGithubMs.coerceIn(1000L, 15000L))
            .putLong(KEY_DELAY_STEP, cfg.delayStepMs.coerceIn(200L, 6000L))
            .putLong(KEY_LONG_PRESS, cfg.longPressMs.coerceIn(450L, 2000L))
            .putLong(KEY_DELAY_MENU, cfg.delayAfterMenuMs.coerceIn(300L, 5000L))
            .putLong(KEY_DELAY_PASTE_POPUP, cfg.delayPastePopupMs.coerceIn(300L, 5000L))
            .putLong(KEY_DELAY_RETURN_GH, cfg.delayReturnGithubMs.coerceIn(700L, 10000L))
            .apply()
    }

    fun getPinFrac(context: Context, pin: PinId): Pair<Float, Float> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val x = prefs.getFloat("${pin.prefKey}_x", pin.defaultX).coerceIn(0.02f, 0.98f)
        val y = prefs.getFloat("${pin.prefKey}_y", pin.defaultY).coerceIn(0.02f, 0.98f)
        return x to y
    }

    fun savePinFrac(context: Context, pin: PinId, x: Float, y: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putFloat("${pin.prefKey}_x", x.coerceIn(0.02f, 0.98f))
            .putFloat("${pin.prefKey}_y", y.coerceIn(0.02f, 0.98f))
            .apply()
    }

    fun resetPinsToDefault(context: Context) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        PinId.values().forEach { pin ->
            editor.remove("${pin.prefKey}_x")
            editor.remove("${pin.prefKey}_y")
        }
        editor.apply()
    }

    // ==================== DETEKSI PERINTAH SUARA ====================

    fun isCreateCommand(rawText: String): Boolean {
        val cmd = rawText.lowercase().trim()
        if (cmd.isEmpty()) return false

        val closeNav = (cmd.contains("tutup") || cmd.contains("hilangkan") || cmd.contains("sembunyi")) &&
            (cmd.contains("navigasi github") || cmd.contains("bot github") || cmd.contains("panel buat file"))
        if (closeNav) return true

        val openSettings = (cmd.contains("pengaturan") || cmd.contains("setting") || cmd.contains("menu") || cmd.contains("atur")) &&
            (cmd.contains("bot github") || cmd.contains("pin github") || cmd.contains("buat file github") || cmd.contains("github"))
        if (openSettings && !cmd.contains("update")) return true

        val openNav = (cmd.contains("buka") || cmd.contains("tampilkan") || cmd.contains("munculkan")) &&
            (cmd.contains("navigasi github") || cmd.contains("panel buat file") || cmd.contains("bot github"))
        if (openNav) return true

        val wantsNew = cmd.contains("buat") || cmd.contains("bikin") || cmd.contains("tambah") || cmd.contains("create")
        val hasNewFilePhrase = cmd.contains("file baru") || cmd.contains("new file")
        val hasGithubOrPaste = cmd.contains("github") || cmd.contains("git hub") || cmd.contains("repo") ||
            cmd.contains("tempel") || cmd.contains("telpel") || cmd.contains("paste")

        return (wantsNew && hasNewFilePhrase) ||
            (wantsNew && cmd.contains("file") && hasGithubOrPaste)
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: (String) -> Unit
    ): Boolean {
        val cmd = rawText.lowercase().trim()
        if (!isCreateCommand(cmd)) return false

        if ((cmd.contains("tutup") || cmd.contains("hilangkan") || cmd.contains("sembunyi")) &&
            (cmd.contains("navigasi github") || cmd.contains("bot github") || cmd.contains("panel buat file"))
        ) {
            hideAll()
            onSpeak("Navigasi GitHub ditutup, tuan.")
            return true
        }

        if ((cmd.contains("pengaturan") || cmd.contains("setting") || cmd.contains("menu") || cmd.contains("atur")) &&
            cmd.contains("github")
        ) {
            openSettingsActivity(context)
            onSpeak("Membuka pengaturan bot GitHub, tuan.")
            return true
        }

        if (!ensureOverlayPermission(context, onSpeak)) return true

        showPanel(context)

        val wantsImmediateFlow = cmd.contains("file baru") || cmd.contains("new file") ||
            cmd.contains("tempel") || cmd.contains("telpel") || cmd.contains("paste")

        if (wantsImmediateFlow && !cmd.contains("navigasi github") && !cmd.contains("panel buat file")) {
            startAutoCreateFlow(context, onSpeak)
        } else {
            onSpeak("Navigasi buat file GitHub siap, tuan.")
        }
        return true
    }

    fun openSettingsActivity(context: Context) {
        val intent = Intent(context, GitHubCreateBotActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        context.startActivity(intent)
    }

    private fun ensureOverlayPermission(context: Context, onSpeak: ((String) -> Unit)?): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            onSpeak?.invoke("Aktifkan dulu izin tampil di atas aplikasi lain untuk Jarvis, tuan.")
            val i = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(i)
            } catch (_: Exception) {
            }
            return false
        }
        return true
    }

    // ==================== FLOATING PANEL NAVIGASI ====================

    @SuppressLint("ClickableViewAccessibility")
    fun showPanel(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            if (!ensureOverlayPermission(appCtx, null)) return@post
            if (panelView != null) {
                panelView?.visibility = View.VISIBLE
                return@post
            }

            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowManager = wm

            val root = LinearLayout(appCtx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(appCtx, 8), dp(appCtx, 6), dp(appCtx, 8), dp(appCtx, 8))
                background = roundedBg("#E60F172A", 14f, appCtx, "#38BDF8", 1f)
            }

            // Header (bisa diseret)
            val header = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(appCtx, 4), dp(appCtx, 2), dp(appCtx, 2), dp(appCtx, 4))
            }

            val titleTv = TextView(appCtx).apply {
                text = "GH Create • Siap"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            statusTextView = titleTv

            val closeBtn = makeMiniBtn(appCtx, "✕", "#334155", "#F8FAFC", 11f).apply {
                layoutParams = LinearLayout.LayoutParams(dp(appCtx, 26), dp(appCtx, 24))
                setOnClickListener { hideAll() }
            }

            header.addView(titleTv)
            header.addView(closeBtn)
            root.addView(header)

            // Baris 1: AUTO FULL + STOP
            val row1 = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(appCtx, 2) }
            }

            val runBtn = makeMiniBtn(appCtx, "⚡ AUTO FULL", "#0EA5E9", "#FFFFFF", 11f).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(appCtx, 30), 1.5f).apply {
                    marginEnd = dp(appCtx, 4)
                }
                setOnClickListener { startAutoCreateFlow(appCtx, null) }
            }
            autoBtn = runBtn

            val stopBtn = makeMiniBtn(appCtx, "⏹ Stop", "#DC2626", "#FFFFFF", 11f).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(appCtx, 30), 0.9f)
                setOnClickListener { stopMacro("Dihentikan") }
            }

            row1.addView(runBtn)
            row1.addView(stopBtn)
            root.addView(row1)

            // Baris 2: Tombol step manual (kayak auto-clicker)
            val row2 = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(appCtx, 4) }
            }
            val btnOpenGh = makeMiniBtn(appCtx, "Buka GH", "#1E293B", "#E2E8F0", 9.5f).apply {
                setOnClickListener {
                    openGitHubPage(appCtx)
                    updateStatus("Membuka GitHub...")
                }
            }
            val btnNew = makeMiniBtn(appCtx, "+New", "#1E293B", "#E2E8F0", 9.5f).apply {
                setOnClickListener { runSingleClickCreateNew(appCtx) }
            }
            val btnName = makeMiniBtn(appCtx, "Tpl Nama", "#0E7490", "#FFFFFF", 9.5f).apply {
                setOnClickListener { runSinglePasteFilename(appCtx, null) }
            }
            val btnGem = makeMiniBtn(appCtx, "Gemini", "#9A3412", "#FFFFFF", 9.5f).apply {
                setOnClickListener {
                    bringGeminiToFront(appCtx)
                    updateStatus("Di Gemini")
                }
            }
            val btnCode = makeMiniBtn(appCtx, "Tpl Kode", "#047857", "#FFFFFF", 9.5f).apply {
                setOnClickListener { runReturnAndPasteCode(appCtx, null) }
            }

            listOf(btnOpenGh, btnNew, btnName, btnGem, btnCode).forEachIndexed { idx, b ->
                b.layoutParams = LinearLayout.LayoutParams(0, dp(appCtx, 28), 1f).apply {
                    if (idx > 0) marginStart = dp(appCtx, 3)
                }
                row2.addView(b)
            }
            root.addView(row2)

            // Baris 3: Pin & Buka Pengaturan App
            val row3 = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(appCtx, 4) }
            }

            val pinBtn = makeMiniBtn(appCtx, "🎯 Atur Pin", "#334155", "#FDE047", 10f).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(appCtx, 27), 1f).apply {
                    marginEnd = dp(appCtx, 4)
                }
                setOnClickListener { togglePinEditor(appCtx) }
            }
            val appBtn = makeMiniBtn(appCtx, "⚙ Setting App", "#334155", "#CBD5E1", 10f).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(appCtx, 27), 1f)
                setOnClickListener { openSettingsActivity(appCtx) }
            }

            row3.addView(pinBtn)
            row3.addView(appBtn)
            root.addView(row3)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val (_, screenH) = getScreenSize(appCtx)
            val params = WindowManager.LayoutParams(
                dp(appCtx, 290),
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(appCtx, 14)
                y = (screenH * 0.62f).roundToInt()
            }

            // Seret panel dari header
            var startX = 0
            var startY = 0
            var touchX = 0f
            var touchY = 0f
            header.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchX = ev.rawX
                        touchY = ev.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = startX + (ev.rawX - touchX).roundToInt()
                        params.y = startY + (ev.rawY - touchY).roundToInt()
                        try {
                            wm.updateViewLayout(root, params)
                        } catch (_: Exception) {
                        }
                        true
                    }
                    else -> false
                }
            }

            try {
                wm.addView(root, params)
                panelView = root
                panelParams = params
            } catch (e: Exception) {
                Log.e(TAG, "Gagal tampilkan panel: ${e.message}")
            }
        }
    }

    fun hideAll() {
        mainHandler.post {
            stopMacro("Ditutup")
            hidePinEditor()
            val wm = windowManager
            val pv = panelView
            if (wm != null && pv != null) {
                try {
                    wm.removeView(pv)
                } catch (_: Exception) {
                }
            }
            panelView = null
            panelParams = null
            statusTextView = null
            autoBtn = null
        }
    }

    private fun updateStatus(msg: String) {
        mainHandler.post {
            statusTextView?.text = "GH • $msg"
        }
    }

    private fun stopMacro(reason: String) {
        activeRunId++
        isMacroRunning = false
        restorePanelTouchability()
        updateStatus(reason)
        mainHandler.post {
            autoBtn?.isEnabled = true
            autoBtn?.alpha = 1f
        }
    }

    // ==================== EDITOR 7 PIN (DRAGGABLE) ====================

    fun togglePinEditor(context: Context) {
        if (isPinEditMode) hidePinEditor() else showPinEditor(context)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showPinEditor(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            if (!ensureOverlayPermission(appCtx, null)) return@post
            if (isPinEditMode) return@post
            val wm = windowManager ?: (appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also {
                windowManager = it
            }

            isPinEditMode = true
            val (screenW, screenH) = getScreenSize(appCtx)
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            // Bar simpan pin di bagian bawah
            val bar = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(appCtx, 10), dp(appCtx, 8), dp(appCtx, 10), dp(appCtx, 8))
                background = roundedBg("#F20F172A", 14f, appCtx, "#FDE047", 1.2f)
            }
            val info = TextView(appCtx).apply {
                text = "Geser Pin 1–7 ke target"
                setTextColor(Color.parseColor("#FDE047"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val saveBtn = makeMiniBtn(appCtx, "Simpan & Tutup", "#16A34A", "#FFFFFF", 11f).apply {
                setPadding(dp(appCtx, 12), dp(appCtx, 4), dp(appCtx, 12), dp(appCtx, 4))
                setOnClickListener {
                    hidePinEditor()
                    updateStatus("Pin tersimpan!")
                }
            }
            bar.addView(info)
            bar.addView(saveBtn)

            val barParams = WindowManager.LayoutParams(
                (screenW * 0.90f).roundToInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(appCtx, 34)
            }
            try {
                wm.addView(bar, barParams)
                pinBarView = bar
            } catch (_: Exception) {
            }

            val pinSize = dp(appCtx, 48)
            PinId.values().forEach { pin ->
                val (fx, fy) = getPinFrac(appCtx, pin)
                val badge = TextView(appCtx).apply {
                    text = pin.shortLabel
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(pin.colorHex))
                        alpha = 225
                        setStroke(dp(appCtx, 2), Color.WHITE)
                    }
                }
                val p = WindowManager.LayoutParams(
                    pinSize,
                    pinSize,
                    overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (fx * screenW - pinSize / 2f).roundToInt()
                    y = (fy * screenH - pinSize / 2f).roundToInt()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }

                badge.setOnTouchListener { _, ev ->
                    when (ev.action) {
                        MotionEvent.ACTION_DOWN -> {
                            info.text = pin.description
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val newCx = ev.rawX.coerceIn(20f, screenW - 20f)
                            val newCy = ev.rawY.coerceIn(20f, screenH - 20f)
                            p.x = (newCx - pinSize / 2f).roundToInt()
                            p.y = (newCy - pinSize / 2f).roundToInt()
                            try {
                                wm.updateViewLayout(badge, p)
                            } catch (_: Exception) {
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val cx = (p.x + pinSize / 2f) / screenW.toFloat()
                            val cy = (p.y + pinSize / 2f) / screenH.toFloat()
                            savePinFrac(appCtx, pin, cx, cy)
                            info.text = "${pin.shortLabel} disimpan (${(cx * 100).roundToInt()}%, ${(cy * 100).roundToInt()}%)"
                            true
                        }
                        else -> false
                    }
                }

                try {
                    wm.addView(badge, p)
                    pinViews[pin] = badge
                    pinParamsMap[pin] = p
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun hidePinEditor() {
        val wm = windowManager
        if (wm != null) {
            pinBarView?.let {
                try {
                    wm.removeView(it)
                } catch (_: Exception) {
                }
            }
            pinViews.values.forEach { v ->
                try {
                    wm.removeView(v)
                } catch (_: Exception) {
                }
            }
        }
        pinBarView = null
        pinViews.clear()
        pinParamsMap.clear()
        isPinEditMode = false
    }

    // ==================== ALUR AUTO-CLICK LENGKAP ====================

    private fun startAutoCreateFlow(context: Context, onSpeak: ((String) -> Unit)?) {
        val service = JarvisAccessibilityService.instance
        if (service == null) {
            val msg = "Aksesibilitas Jarvis belum aktif, tuan."
            updateStatus("Aksesibilitas OFF")
            onSpeak?.invoke(msg)
            return
        }

        if (isPinEditMode) hidePinEditor()
        val cfg = loadConfig(context)
        val runId = ++activeRunId
        isMacroRunning = true
        mainHandler.post {
            autoBtn?.isEnabled = false
            autoBtn?.alpha = 0.55f
        }

        // Coba sisipkan folder default jika nama file terbaca di clipboard saat fokus
        if (cfg.useFolderPrefix && cfg.folderPrefix.isNotBlank()) {
            tryPrependFolderPrefix(context, cfg.folderPrefix)
        }

        onSpeak?.invoke("Membuka GitHub untuk buat file baru, tuan.")
        updateStatus("1/5 Buka GitHub...")
        openGitHubPage(context)

        scheduleStep(runId, cfg.delayOpenGithubMs) {
            if (cfg.useDirectNewUrl) {
                stepPasteFilenameThenGemini(context, service, cfg, runId, onSpeak)
            } else {
                updateStatus("2/5 Klik ⋯")
                val (mx, my) = getPinPx(context, PinId.MORE)
                tapScreen(service, mx, my) {
                    scheduleStep(runId, cfg.delayAfterMenuMs) {
                        updateStatus("2/5 Klik +Create")
                        clickCreateNewFileNodeOrPin(context, service) {
                            scheduleStep(runId, cfg.delayOpenGithubMs) {
                                stepPasteFilenameThenGemini(context, service, cfg, runId, onSpeak)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun stepPasteFilenameThenGemini(
        context: Context,
        service: AccessibilityService,
        cfg: Config,
        runId: Int,
        onSpeak: ((String) -> Unit)?
    ) {
        updateStatus("3/5 Tempel Nama...")
        val (nx, ny) = getPinPx(context, PinId.NAME)
        tapScreen(service, nx, ny) {
            scheduleStep(runId, 320L) {
                longPressScreen(service, nx, ny, cfg.longPressMs) {
                    scheduleStep(runId, cfg.delayPastePopupMs) {
                        clickPastePopupOrPin(context, service, PinId.PASTE_NAME) {
                            scheduleStep(runId, cfg.delayStepMs) {
                                updateStatus("4/5 Balik Gemini...")
                                bringGeminiToFront(context)
                                scheduleStep(runId, cfg.delayReturnGithubMs) {
                                    if (cfg.autoCopyInGemini) {
                                        updateStatus("5/5 Salin Kode...")
                                        val (cx, cy) = getPinPx(context, PinId.GEMINI_COPY)
                                        tapScreen(service, cx, cy) {
                                            scheduleStep(runId, cfg.delayStepMs) {
                                                runReturnAndPasteCodeInternal(context, service, cfg, runId, onSpeak)
                                            }
                                        }
                                    } else {
                                        isMacroRunning = false
                                        mainHandler.post {
                                            autoBtn?.isEnabled = true
                                            autoBtn?.alpha = 1f
                                        }
                                        updateStatus("Salin → klik Tpl Kode")
                                        onSpeak?.invoke("Nama file sudah ditempel. Silakan salin kodenya, lalu tekan tombol Tpl Kode.")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun runSingleClickCreateNew(context: Context) {
        val service = JarvisAccessibilityService.instance ?: run {
            updateStatus("Aksesibilitas OFF")
            return
        }
        val cfg = loadConfig(context)
        val runId = ++activeRunId
        isMacroRunning = true
        updateStatus("Klik ⋯ → +New")
        val (mx, my) = getPinPx(context, PinId.MORE)
        tapScreen(service, mx, my) {
            scheduleStep(runId, cfg.delayAfterMenuMs) {
                clickCreateNewFileNodeOrPin(context, service) {
                    isMacroRunning = false
                    updateStatus("+Create diklik")
                }
            }
        }
    }

    private fun runSinglePasteFilename(context: Context, onSpeak: ((String) -> Unit)?) {
        val service = JarvisAccessibilityService.instance ?: run {
            updateStatus("Aksesibilitas OFF")
            return
        }
        val cfg = loadConfig(context)
        if (cfg.useFolderPrefix && cfg.folderPrefix.isNotBlank()) {
            tryPrependFolderPrefix(context, cfg.folderPrefix)
        }
        val runId = ++activeRunId
        isMacroRunning = true
        updateStatus("Tempel nama...")
        val (nx, ny) = getPinPx(context, PinId.NAME)
        tapScreen(service, nx, ny) {
            scheduleStep(runId, 320L) {
                longPressScreen(service, nx, ny, cfg.longPressMs) {
                    scheduleStep(runId, cfg.delayPastePopupMs) {
                        clickPastePopupOrPin(context, service, PinId.PASTE_NAME) {
                            isMacroRunning = false
                            updateStatus("Nama ditempel!")
                            onSpeak?.invoke("Nama file sudah ditempel, tuan.")
                        }
                    }
                }
            }
        }
    }

    fun runReturnAndPasteCode(context: Context, onSpeak: ((String) -> Unit)?) {
        val service = JarvisAccessibilityService.instance ?: run {
            updateStatus("Aksesibilitas OFF")
            onSpeak?.invoke("Aksesibilitas Jarvis belum aktif, tuan.")
            return
        }
        val cfg = loadConfig(context)
        val runId = ++activeRunId
        isMacroRunning = true
        runReturnAndPasteCodeInternal(context, service, cfg, runId, onSpeak)
    }

    private fun runReturnAndPasteCodeInternal(
        context: Context,
        service: AccessibilityService,
        cfg: Config,
        runId: Int,
        onSpeak: ((String) -> Unit)?
    ) {
        updateStatus("Balik ke GitHub...")
        bringChromeToFront(context, cfg.chromePackage)

        scheduleStep(runId, cfg.delayReturnGithubMs) {
            updateStatus("Tempel isi kode...")
            val (ex, ey) = getPinPx(context, PinId.EDITOR)
            tapScreen(service, ex, ey) {
                scheduleStep(runId, 320L) {
                    longPressScreen(service, ex, ey, cfg.longPressMs) {
                        scheduleStep(runId, cfg.delayPastePopupMs) {
                            clickPastePopupOrPin(context, service, PinId.PASTE_CODE) {
                                isMacroRunning = false
                                mainHandler.post {
                                    autoBtn?.isEnabled = true
                                    autoBtn?.alpha = 1f
                                }
                                updateStatus("Selesai! Cek & Commit")
                                onSpeak?.invoke("Kode sudah ditempel, tuan. Silakan cek lalu commit sendiri.")
                            }
                        }
                    }
                }
            }
        }
    }

    // ==================== NAVIGASI APP & CLIPBOARD ====================

    fun openGitHubPage(context: Context) {
        val cfg = loadConfig(context)
        val url = if (cfg.useDirectNewUrl) {
            "https://github.com/${cfg.repo}/new/${cfg.branch}"
        } else {
            "https://github.com/${cfg.repo}/tree/${cfg.branch}"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (cfg.chromePackage.isNotBlank()) {
                setPackage(cfg.chromePackage)
            }
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Gagal membuka GitHub URL: ${e.message}")
            }
        }
    }

    private fun bringChromeToFront(context: Context, chromePkg: String) {
        val pm = context.packageManager
        val launch = pm.getLaunchIntentForPackage(chromePkg)
            ?: pm.getLaunchIntentForPackage("com.android.chrome")
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            try {
                context.startActivity(launch)
                return
            } catch (_: Exception) {
            }
        }
        JarvisAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
    }

    private fun bringGeminiToFront(context: Context) {
        val cfg = loadConfig(context)
        val pm = context.packageManager
        val candidates = listOf(
            cfg.geminiPackage,
            "com.google.android.apps.bard",
            "com.google.android.googlequicksearchbox"
        ).distinct()
        for (pkg in candidates) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                try {
                    context.startActivity(launch)
                    return
                } catch (_: Exception) {
                }
            }
        }
        JarvisAccessibilityService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
    }

    private fun tryPrependFolderPrefix(context: Context, prefix: String) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val raw = clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: return
            // Hanya tambahkan prefix kalau isi clipboard terlihat seperti nama file tunggal
            val looksLikeFilename = raw.isNotEmpty() &&
                raw.length <= 80 &&
                raw.contains(".") &&
                !raw.contains("\n") &&
                !raw.contains("/") &&
                !raw.contains(" ")
            if (looksLikeFilename) {
                val cleanPrefix = if (prefix.endsWith("/")) prefix else "$prefix/"
                cm.setPrimaryClip(ClipData.newPlainText("gh_filename", "$cleanPrefix$raw"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Skip folder prefix (clipboard background): ${e.message}")
        }
    }

    // ==================== GESTURE & AKSESIBILITAS ====================

    private fun clickCreateNewFileNodeOrPin(
        context: Context,
        service: AccessibilityService,
        onDone: () -> Unit
    ) {
        val foundRect = findNodeRectByKeywords(service, listOf("create new file", "+ create new file"))
        if (foundRect != null) {
            tapScreen(service, foundRect.exactCenterX(), foundRect.exactCenterY(), onDone)
        } else {
            val (px, py) = getPinPx(context, PinId.CREATE)
            tapScreen(service, px, py, onDone)
        }
    }

    private fun clickPastePopupOrPin(
        context: Context,
        service: AccessibilityService,
        fallbackPin: PinId,
        onDone: () -> Unit
    ) {
        val pasteRect = findNodeRectByKeywords(
            service,
            listOf("tempel", "paste", "tempel teks", "paste text"),
            exactOrShort = true
        )
        if (pasteRect != null) {
            tapScreen(service, pasteRect.exactCenterX(), pasteRect.exactCenterY(), onDone)
        } else {
            val (px, py) = getPinPx(context, fallbackPin)
            tapScreen(service, px, py, onDone)
        }
    }

    private fun findNodeRectByKeywords(
        service: AccessibilityService,
        keywords: List<String>,
        exactOrShort: Boolean = false
    ): Rect? {
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            service.windows?.forEach { w ->
                w.root?.let { roots.add(it) }
            }
        } catch (_: Exception) {
        }
        if (roots.isEmpty()) {
            service.rootInActiveWindow?.let { roots.add(it) }
        }

        val rect = Rect()
        for (root in roots) {
            val hit = searchNode(root, keywords, exactOrShort, intArrayOf(0))
            if (hit != null) {
                hit.getBoundsInScreen(rect)
                if (rect.width() > 4 && rect.height() > 4) return rect
            }
        }
        return null
    }

    private fun searchNode(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        exactOrShort: Boolean,
        visited: IntArray
    ): AccessibilityNodeInfo? {
        if (node == null || visited[0] > 300) return null
        visited[0]++

        val t = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val d = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val matched = if (node.isEditable) {
            false
        } else if (exactOrShort) {
            keywords.any { k -> t == k || d == k }
        } else {
            keywords.any { k -> t.contains(k) || d.contains(k) }
        }
        if (matched) return node

        for (i in 0 until node.childCount) {
            val found = searchNode(node.getChild(i), keywords, exactOrShort, visited)
            if (found != null) return found
        }
        return null
    }

    private fun tapScreen(
        service: AccessibilityService,
        x: Float,
        y: Float,
        onDone: () -> Unit
    ) {
        dispatchStroke(service, x, y, durationMs = 70L, onDone = onDone)
    }

    private fun longPressScreen(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long,
        onDone: () -> Unit
    ) {
        dispatchStroke(service, x, y, durationMs = durationMs.coerceAtLeast(450L), onDone = onDone)
    }

    private fun dispatchStroke(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long,
        onDone: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onDone()
            return
        }
        setPanelClickThrough(true)
        var finished = false
        val finishOnce = {
            if (!finished) {
                finished = true
                restorePanelTouchability()
                onDone()
            }
        }
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()

        val dispatched = try {
            service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        mainHandler.post { finishOnce() }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        mainHandler.post { finishOnce() }
                    }
                },
                mainHandler
            )
        } catch (_: Exception) {
            false
        }

        if (!dispatched) {
            mainHandler.post { finishOnce() }
        } else {
            mainHandler.postDelayed({ finishOnce() }, durationMs + 350L)
        }
    }

    private fun setPanelClickThrough(enabled: Boolean) {
        val wm = windowManager ?: return
        val pv = panelView ?: return
        val pp = panelParams ?: return
        mainHandler.post {
            try {
                if (enabled) {
                    pp.flags = pp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    pv.alpha = 0.22f
                } else {
                    pp.flags = pp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    pv.alpha = 1f
                }
                wm.updateViewLayout(pv, pp)
            } catch (_: Exception) {
            }
        }
    }

    private fun restorePanelTouchability() = setPanelClickThrough(false)

    private fun scheduleStep(runId: Int, delayMs: Long, block: () -> Unit) {
        mainHandler.postDelayed({
            if (isMacroRunning && activeRunId == runId) {
                block()
            }
        }, delayMs)
    }

    // ==================== HELPER UI & UKURAN LAYAR ====================

    private fun getPinPx(context: Context, pin: PinId): Pair<Float, Float> {
        val (fx, fy) = getPinFrac(context, pin)
        val (w, h) = getScreenSize(context)
        return (fx * w) to (fy * h)
    }

    private fun getScreenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    private fun roundedBg(
        fillHex: String,
        radiusDp: Float,
        context: Context,
        strokeHex: String? = null,
        strokeDp: Float = 0f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, radiusDp, context.resources.displayMetrics
            )
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null && strokeDp > 0f) {
                setStroke(
                    TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP, strokeDp, context.resources.displayMetrics
                    ).roundToInt(),
                    Color.parseColor(strokeHex)
                )
            }
        }
    }

    private fun makeMiniBtn(
        context: Context,
        label: String,
        bgHex: String,
        textHex: String,
        sizeSp: Float
    ): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.parseColor(textHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(context, 4), 0, dp(context, 4), 0)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            background = roundedBg(bgHex, 8f, context)
        }
    }
}
