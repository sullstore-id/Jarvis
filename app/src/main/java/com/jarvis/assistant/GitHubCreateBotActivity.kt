package com.jarvis.assistant

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class GitHubCreateBotActivity : Activity() {

    private lateinit var statusPermTv: TextView
    private lateinit var etRepo: EditText
    private lateinit var etBranch: EditText
    private lateinit var etFolder: EditText
    private lateinit var cbUseFolder: CheckBox
    private lateinit var cbDirectUrl: CheckBox
    private lateinit var cbAutoCopyGemini: CheckBox
    private lateinit var etChromePkg: EditText
    private lateinit var etGeminiPkg: EditText
    private lateinit var etDelayOpenGh: EditText
    private lateinit var etDelayStep: EditText
    private lateinit var etLongPress: EditText
    private lateinit var etDelayMenu: EditText
    private lateinit var etDelayPastePopup: EditText
    private lateinit var etDelayReturnGh: EditText
    private lateinit var pinInfoTv: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1220"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(36))
        }
        scroll.addView(root)

        // Judul
        root.addView(TextView(this).apply {
            text = "GitHub Auto Create & Paste"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "Atur alur buat file baru, navigasi auto-click, delay, dan 7 pin target."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(4), 0, dp(12))
        })

        // Kartu Status Izin
        val permCard = makeCard()
        statusPermTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        permCard.addView(statusPermTv)
        val permBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        permBtnRow.addView(makeBtn("Izin Aksesibilitas", "#1E293B", "#E2E8F0").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        permBtnRow.addView(makeBtn("Izin Overlay", "#1E293B", "#E2E8F0").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        })
        permCard.addView(permBtnRow)
        root.addView(permCard)

        // Kartu Repo & Target
        val repoCard = makeCard()
        repoCard.addView(makeSectionTitle("1. Repo & Lokasi File Baru"))
        etRepo = addField(repoCard, "Repo GitHub (username/repo)")
        etBranch = addField(repoCard, "Branch")
        etFolder = addField(repoCard, "Folder default (contoh: app/src/main/java/com/jarvis/assistant/)")
        cbUseFolder = CheckBox(this).apply {
            text = "Auto tambahkan folder default jika nama file tanpa '/'"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        repoCard.addView(cbUseFolder)
        root.addView(repoCard)

        // Kartu Mode Alur
        val flowCard = makeCard()
        flowCard.addView(makeSectionTitle("2. Alur Otomasi"))
        cbDirectUrl = CheckBox(this).apply {
            text = "Langsung buka URL /new/main (lebih cepat & anti-meleset)\n(Matikan jika mau klik Pin ⋯ → + Create new file)"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(4), 0, dp(6))
        }
        cbAutoCopyGemini = CheckBox(this).apply {
            text = "Auto-klik Pin 5 (Copy) di Gemini\n(Matikan jika mau pilih & salin kode manual lalu tap Tpl Kode)"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(4), 0, dp(8))
        }
        flowCard.addView(cbDirectUrl)
        flowCard.addView(cbAutoCopyGemini)
        etChromePkg = addField(flowCard, "Package browser GitHub (Chrome)")
        etGeminiPkg = addField(flowCard, "Package aplikasi Gemini")
        root.addView(flowCard)

        // Kartu Delay
        val delayCard = makeCard()
        delayCard.addView(makeSectionTitle("3. Pengaturan Delay (ms)"))
        etDelayOpenGh = addField(delayCard, "Tunggu halaman GitHub terbuka (ms)", isNumber = true)
        etDelayMenu = addField(delayCard, "Jeda setelah klik titik tiga ⋯ (ms)", isNumber = true)
        etLongPress = addField(delayCard, "Durasi tekan lama / long-press (ms)", isNumber = true)
        etDelayPastePopup = addField(delayCard, "Tunggu popup 'Tempel' muncul (ms)", isNumber = true)
        etDelayStep = addField(delayCard, "Jeda antar langkah / setelah paste (ms)", isNumber = true)
        etDelayReturnGh = addField(delayCard, "Tunggu pindah app Gemini / GitHub (ms)", isNumber = true)
        root.addView(delayCard)

        // Tombol Utama
        root.addView(makeBtn("Simpan Pengaturan", "#0EA5E9", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                saveFromInputs()
                Toast.makeText(this@GitHubCreateBotActivity, "Pengaturan disimpan!", Toast.LENGTH_SHORT).show()
            }
        })

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        actionRow.addView(makeBtn("Tampilkan Navigasi", "#16A34A", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) }
            setOnClickListener {
                saveFromInputs()
                GitHubCreateBot.showPanel(this@GitHubCreateBotActivity)
            }
        })
        actionRow.addView(makeBtn("Atur Pin di GitHub", "#D97706", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f)
            setOnClickListener {
                saveFromInputs()
                GitHubCreateBot.showPanel(this@GitHubCreateBotActivity)
                GitHubCreateBot.openGitHubPage(this@GitHubCreateBotActivity)
                GitHubCreateBot.showPinEditor(this@GitHubCreateBotActivity)
            }
        })
        root.addView(actionRow)

        // Kartu Ringkasan Pin
        val pinCard = makeCard()
        pinCard.addView(makeSectionTitle("4. Posisi Pin Saat Ini"))
        pinInfoTv = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(4), 0, dp(8))
        }
        pinCard.addView(pinInfoTv)
        pinCard.addView(makeBtn("Reset 7 Pin ke Default Screenshot", "#334155", "#FDE047").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38)
            )
            setOnClickListener {
                GitHubCreateBot.resetPinsToDefault(this@GitHubCreateBotActivity)
                refreshPinSummary()
                Toast.makeText(this@GitHubCreateBotActivity, "Pin direset ke default!", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(pinCard)

        // Kartu Panduan Suara
        val guideCard = makeCard()
        guideCard.addView(makeSectionTitle("5. Perintah Suara Biar Nggak Lupa"))
        guideCard.addView(TextView(this).apply {
            text = "• \"Jarvis buat file baru dan tempel di github\"\n" +
                "• \"Jarvis buka navigasi github\"\n" +
                "• \"Jarvis buka pengaturan github\"\n" +
                "• \"Jarvis tutup navigasi github\""
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, 0)
        })
        root.addView(guideCard)

        setContentView(scroll)
        loadIntoInputs()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatus()
        refreshPinSummary()
    }

    private fun refreshPermissionStatus() {
        val accOk = JarvisAccessibilityService.instance != null
        val ovOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
        val accTxt = if (accOk) "Aksesibilitas: AKTIF" else "Aksesibilitas: MATI"
        val ovTxt = if (ovOk) "Overlay: AKTIF" else "Overlay: MATI"
        statusPermTv.text = "$accTxt   •   $ovTxt"
        statusPermTv.setTextColor(
            Color.parseColor(if (accOk && ovOk) "#4ADE80" else "#FB7185")
        )
    }

    private fun refreshPinSummary() {
        val sb = StringBuilder()
        GitHubCreateBot.PinId.values().forEach { pin ->
            val (fx, fy) = GitHubCreateBot.getPinFrac(this, pin)
            sb.append("${pin.shortLabel} (${(fx * 100).roundToInt()}%, ${(fy * 100).roundToInt()}%) — ${pin.description}\n")
        }
        pinInfoTv.text = sb.toString().trimEnd()
    }

    private fun loadIntoInputs() {
        val cfg = GitHubCreateBot.loadConfig(this)
        etRepo.setText(cfg.repo)
        etBranch.setText(cfg.branch)
        etFolder.setText(cfg.folderPrefix)
        cbUseFolder.isChecked = cfg.useFolderPrefix
        cbDirectUrl.isChecked = cfg.useDirectNewUrl
        cbAutoCopyGemini.isChecked = cfg.autoCopyInGemini
        etChromePkg.setText(cfg.chromePackage)
        etGeminiPkg.setText(cfg.geminiPackage)
        etDelayOpenGh.setText(cfg.delayOpenGithubMs.toString())
        etDelayStep.setText(cfg.delayStepMs.toString())
        etLongPress.setText(cfg.longPressMs.toString())
        etDelayMenu.setText(cfg.delayAfterMenuMs.toString())
        etDelayPastePopup.setText(cfg.delayPastePopupMs.toString())
        etDelayReturnGh.setText(cfg.delayReturnGithubMs.toString())
    }

    private fun saveFromInputs() {
        val def = GitHubCreateBot.Config()
        val cfg = GitHubCreateBot.Config(
            repo = etRepo.text.toString(),
            branch = etBranch.text.toString(),
            folderPrefix = etFolder.text.toString(),
            useFolderPrefix = cbUseFolder.isChecked,
            useDirectNewUrl = cbDirectUrl.isChecked,
            autoCopyInGemini = cbAutoCopyGemini.isChecked,
            chromePackage = etChromePkg.text.toString(),
            geminiPackage = etGeminiPkg.text.toString(),
            delayOpenGithubMs = etDelayOpenGh.text.toString().toLongOrNull() ?: def.delayOpenGithubMs,
            delayStepMs = etDelayStep.text.toString().toLongOrNull() ?: def.delayStepMs,
            longPressMs = etLongPress.text.toString().toLongOrNull() ?: def.longPressMs,
            delayAfterMenuMs = etDelayMenu.text.toString().toLongOrNull() ?: def.delayAfterMenuMs,
            delayPastePopupMs = etDelayPastePopup.text.toString().toLongOrNull() ?: def.delayPastePopupMs,
            delayReturnGithubMs = etDelayReturnGh.text.toString().toLongOrNull() ?: def.delayReturnGithubMs
        )
        GitHubCreateBot.saveConfig(this, cfg)
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#131D31"))
                setStroke(dp(1), Color.parseColor("#1E293B"))
            }
        }
    }

    private fun makeSectionTitle(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(6))
        }
    }

    private fun addField(parent: LinearLayout, label: String, isNumber: Boolean = false): EditText {
        parent.addView(TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(6), 0, dp(2))
        })
        val et = EditText(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            inputType = if (isNumber) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#0B1220"))
                setStroke(dp(1), Color.parseColor("#334155"))
            }
        }
        parent.addView(et)
        return et
    }

    private fun makeBtn(label: String, bgHex: String, textHex: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(textHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor(bgHex))
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).roundToInt()
    }
}
