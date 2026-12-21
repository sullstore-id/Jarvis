package com.jarvis.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class AntiScamActivity : AppCompatActivity() {

    private lateinit var inputBox: EditText
    private lateinit var resultCard: LinearLayout
    private lateinit var badgeText: TextView
    private lateinit var scoreText: TextView
    private lateinit var summaryAdviceText: TextView
    private lateinit var urlsText: TextView
    private lateinit var findingsContainer: LinearLayout
    private lateinit var copyResultBtn: Button

    private var lastSummaryText: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B101B"))
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(32))
        }
        root.addView(content)

        content.addView(TextView(this).apply {
            text = "Anti-Scam & Cek Link"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
        })
        content.addView(TextView(this).apply {
            text = "Analisis 100% offline di HP untuk mendeteksi pola tautan phishing, file APK jebakan, dan pesan penipuan."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(12))
        })

        // Catatan batas analisis offline
        content.addView(TextView(this).apply {
            text = "Catatan: Hasil ini adalah pengecekan awal berbasis pola (bukan jaminan 100%). Jika tetap ragu, jangan klik atau kirim data/uang — tanyakan ke saluran resmi atau orang dewasa tepercaya."
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            background = cardBg("#162033", "#2D3B55")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }, marginBottom(14))

        // Kartu Input
        val inputCard = buildCard("#131C2E", "#26324A")
        inputCard.addView(TextView(this).apply {
            text = "Teks Pesan atau Tautan"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7DD3FC"))
            setPadding(0, 0, 0, dp(8))
        })

        inputBox = EditText(this).apply {
            hint = "Tempel pesan WA, SMS, link, atau nama file yang mencurigakan..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 14f
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            background = cardBg("#0B1220", "#334155")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        inputCard.addView(inputBox, marginBottom(10))

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pasteBtn = buildSmallButton("Tempel", "#0D9488")
        val analyzeBtn = buildSmallButton("Analisis", "#0284C7")
        val clearBtn = buildSmallButton("Hapus", "#475569")

        pasteBtn.setOnClickListener {
            val clip = AntiScamAnalyzer.readClipboardText(this)
            if (clip == null) {
                toast("Clipboard kosong")
                return@setOnClickListener
            }
            inputBox.setText(clip)
            inputBox.setSelection(clip.length)
            runAnalysis(clip)
        }
        analyzeBtn.setOnClickListener {
            val text = inputBox.text.toString().trim()
            if (text.isEmpty()) {
                toast("Tempel atau ketik teks dulu")
                return@setOnClickListener
            }
            runAnalysis(text)
        }
        clearBtn.setOnClickListener {
            inputBox.setText("")
            resetResultView()
        }

        fun rowBtnLp(isLast: Boolean) = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply {
            if (!isLast) setMargins(0, 0, dp(8), 0)
        }
        btnRow.addView(pasteBtn, rowBtnLp(false))
        btnRow.addView(analyzeBtn, rowBtnLp(false))
        btnRow.addView(clearBtn, rowBtnLp(true))
        inputCard.addView(btnRow)
        content.addView(inputCard, marginBottom(14))

        // Kartu Hasil Analisis
        resultCard = buildCard("#131C2E", "#26324A")

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        badgeText = TextView(this).apply {
            text = "SIAP"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = cardBg("#334155", "#475569")
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        scoreText = TextView(this).apply {
            text = "Skor Risiko: - / 100"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(badgeText)
        headerRow.addView(scoreText)
        resultCard.addView(headerRow, marginBottom(10))

        summaryAdviceText = TextView(this).apply {
            text = "Tekan 'Tempel' atau 'Analisis' untuk memulai pemeriksaan."
            textSize = 13f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        resultCard.addView(summaryAdviceText, marginBottom(8))

        urlsText = TextView(this).apply {
            visibility = View.GONE
            textSize = 12f
            setTextColor(Color.parseColor("#7DD3FC"))
            background = cardBg("#0B1220", "#334155")
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        resultCard.addView(urlsText, marginBottom(8))

        findingsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resultCard.addView(findingsContainer, marginBottom(10))

        copyResultBtn = buildSmallButton("Salin Ringkasan", "#2563EB").apply {
            visibility = View.GONE
            setOnClickListener {
                if (lastSummaryText.isNotEmpty()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Hasil Anti-Scam", lastSummaryText))
                    toast("Ringkasan disalin")
                }
            }
        }
        resultCard.addView(copyResultBtn)

        content.addView(resultCard)
        setContentView(root)

        // Jika dibuka sambil membawa teks dari Intent
        val incoming = intent.getStringExtra("TEXT_TO_CHECK")?.trim().orEmpty()
        if (incoming.isNotEmpty()) {
            inputBox.setText(incoming)
            runAnalysis(incoming)
        }
    }

    private fun runAnalysis(inputText: String) {
        val result = AntiScamAnalyzer.analyze(inputText)
        lastSummaryText = result.summaryText

        val levelColor = result.level.colorHex
        resultCard.background = cardBg("#131C2E", levelColor)
        badgeText.text = result.level.label
        badgeText.background = cardBg(levelColor, levelColor)
        scoreText.text = "Skor Risiko: ${result.score} / 100"
        scoreText.setTextColor(Color.parseColor(levelColor))
        summaryAdviceText.text = result.summarySpeech

        if (result.urlsFound.isNotEmpty()) {
            urlsText.visibility = View.VISIBLE
            urlsText.text = "Tautan ditemukan (${result.urlsFound.size}):\n" +
                result.urlsFound.joinToString("\n") { "• $it" }
        } else {
            urlsText.visibility = View.GONE
        }

        findingsContainer.removeAllViews()
        if (result.findings.isEmpty()) {
            findingsContainer.addView(TextView(this).apply {
                text = "Tidak ada indikator penipuan umum yang terpicu."
                textSize = 12.5f
                setTextColor(Color.parseColor("#86EFAC"))
                background = cardBg("#0F172A", "#1E293B")
                setPadding(dp(10), dp(8), dp(10), dp(8))
            })
        } else {
            for (f in result.findings) {
                val itemColor = when {
                    f.points >= 40 -> "#EF4444"
                    f.points >= 20 -> "#F59E0B"
                    else -> "#64748B"
                }
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = cardBg("#0F172A", itemColor)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                }
                item.addView(TextView(this).apply {
                    text = "[+${f.points}] ${f.label}"
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                })
                item.addView(TextView(this).apply {
                    text = f.detail
                    textSize = 12f
                    setTextColor(Color.parseColor("#CBD5E1"))
                    setPadding(0, dp(2), 0, 0)
                })
                findingsContainer.addView(item, marginBottom(6))
            }
        }
        copyResultBtn.visibility = View.VISIBLE
    }

    private fun resetResultView() {
        lastSummaryText = ""
        resultCard.background = cardBg("#131C2E", "#26324A")
        badgeText.text = "SIAP"
        badgeText.background = cardBg("#334155", "#475569")
        scoreText.text = "Skor Risiko: - / 100"
        scoreText.setTextColor(Color.parseColor("#E2E8F0"))
        summaryAdviceText.text = "Tekan 'Tempel' atau 'Analisis' untuk memulai pemeriksaan."
        urlsText.visibility = View.GONE
        findingsContainer.removeAllViews()
        copyResultBtn.visibility = View.GONE
    }

    private fun buildCard(fillHex: String, strokeHex: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg(fillHex, strokeHex)
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun buildSmallButton(label: String, colorHex: String): Button = Button(this).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = cardBg(colorHex, colorHex)
        minimumHeight = dp(40)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }

    private fun cardBg(fillHex: String, strokeHex: String): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
    }

    private fun marginBottom(dpVal: Int): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        setMargins(0, 0, 0, dp(dpVal))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
