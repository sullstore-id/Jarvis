package com.jarvis.assistant

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileShareActivity : AppCompatActivity(), LanFileShare.UiListener {

    private lateinit var targetStatusView: TextView
    private lateinit var ipInput: EditText
    private lateinit var pairCodeInput: EditText
    private lateinit var selectedFileView: TextView
    private lateinit var transferStatusView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var incomingContainer: LinearLayout

    private var accentColor: Int = Color.parseColor("#00D4FF")

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val info = LanFileShare.setSelectedFile(this, uri)
            updateSelectedFileUi()
            transferStatusView.text = "File siap! Bilang \"kirim\" atau tekan Kirim Sekarang."
            Toast.makeText(this, "Dipilih: ${info.name}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        AssistantPersona.syncActiveTheme(this)
        LanFileShare.startServer(this)

        val p = AssistantPersona.activePalette
        accentColor = if (AssistantPersona.isFriday(this)) {
            Color.parseColor("#FF8A3D")
        } else {
            Color.parseColor("#00D4FF")
        }

        @Suppress("DEPRECATION")
        window.statusBarColor = p.statusBarColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = p.navBarColor

        val rootBg = JarvisHudUi.HudBackgroundView(this)
        val outerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(outerCol) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        val backBtn = TextView(this).apply {
            text = "←"
            setTextColor(p.textWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(4), 0, dp(12), 0)
            setOnClickListener { finish() }
        }
        val pipe = TextView(this).apply {
            text = "|"
            setTextColor(p.pipeColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setPadding(0, 0, dp(10), 0)
        }
        val title = TextView(this).apply {
            text = "BERBAGI FILE LAN"
            setTextColor(p.textWhite)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(backBtn)
        header.addView(pipe)
        header.addView(title)
        outerCol.addView(header)

        // Scroll Area
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(20))
        }

        // ==================== KARTU KONEKSI & PAIRING ====================
        val connCard = createCard()
        connCard.addView(sectionTitle("KONEKSI WI-FI / HOTSPOT"))

        val myIp = TextView(this).apply {
            text = "IP HP ini (${AssistantPersona.getDisplayName(this@FileShareActivity)}): ${LanFileShare.getLocalIpAddress()}"
            setTextColor(Color.parseColor("#B6C8DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(4), 0, dp(4))
        }
        connCard.addView(myIp)

        targetStatusView = TextView(this).apply {
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(8))
        }
        connCard.addView(targetStatusView)

        ipInput = createInput("IP tujuan manual (contoh: 192.168.1.15)").apply {
            setText(LanFileShare.getLastPeer(this@FileShareActivity)?.ip.orEmpty())
        }
        connCard.addView(ipInput)

        val discoverBtn = createButton("CARI PERANGKAT OTOMATIS", outlined = true).apply {
            setOnClickListener { runDiscover() }
        }
        connCard.addView(discoverBtn, topMargin(8))

        connCard.addView(labelSmall("Kode Pairing (harus sama di kedua HP; ganti dari default saat pakai Wi-Fi bersama):"))
        val pairRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pairCodeInput = createInput("Kode pairing").apply {
            setText(LanFileShare.getPairCode(this@FileShareActivity))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val savePairBtn = createButton("SIMPAN", outlined = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
            setOnClickListener {
                val code = pairCodeInput.text.toString().trim()
                LanFileShare.setPairCode(this@FileShareActivity, code)
                pairCodeInput.setText(LanFileShare.getPairCode(this@FileShareActivity))
                Toast.makeText(this@FileShareActivity, "Kode pairing disimpan.", Toast.LENGTH_SHORT).show()
            }
        }
        pairRow.addView(pairCodeInput)
        pairRow.addView(savePairBtn)
        connCard.addView(pairRow, topMargin(4))
        content.addView(connCard)

        // ==================== KARTU KIRIM FILE ====================
        val sendCard = createCard()
        sendCard.addView(sectionTitle("KIRIM FILE"))

        selectedFileView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, dp(6), 0, dp(8))
        }
        sendCard.addView(selectedFileView)

        val pickBtn = createButton("PILIH FILE", outlined = false).apply {
            setOnClickListener {
                try {
                    filePickerLauncher.launch(arrayOf("*/*"))
                } catch (e: Exception) {
                    Toast.makeText(
                        this@FileShareActivity,
                        "Gagal membuka pemilih file: ${e.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        sendCard.addView(pickBtn)

        val sendNowBtn = createButton("KIRIM SEKARANG", outlined = true).apply {
            setOnClickListener {
                val ip = ipInput.text.toString().trim()
                if (ip.isNotEmpty()) {
                    val peerName = LanFileShare.getLastPeer(this@FileShareActivity)?.name ?: "Perangkat"
                    LanFileShare.sendSelectedFile(this@FileShareActivity, ip, peerName)
                } else {
                    LanFileShare.triggerVoiceSend(this@FileShareActivity) { msg ->
                        Toast.makeText(this@FileShareActivity, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        sendCard.addView(sendNowBtn, topMargin(8))

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        sendCard.addView(progressBar, topMargin(10))

        transferStatusView = TextView(this).apply {
            text = "Pilih file lalu bilang \"${AssistantPersona.getDisplayName(this@FileShareActivity)}, kirim\"."
            setTextColor(Color.parseColor("#B6C8DC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, dp(6), 0, 0)
        }
        sendCard.addView(transferStatusView)
        content.addView(sendCard)

        // ==================== KARTU FILE MASUK ====================
        val recvCard = createCard()
        recvCard.addView(sectionTitle("FILE MASUK"))

        incomingContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        recvCard.addView(incomingContainer)
        content.addView(recvCard)

        scroll.addView(content)
        outerCol.addView(scroll)

        rootBg.addView(outerCol)
        setContentView(rootBg)

        updateTargetStatus(LanFileShare.getLastPeer(this))
        updateSelectedFileUi()
        renderIncomingFiles()
        runDiscover()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        renderIncomingFiles()
    }

    override fun onResume() {
        super.onResume()
        LanFileShare.isShareScreenOpen = true
        LanFileShare.setUiListener(this)
        updateSelectedFileUi()
        renderIncomingFiles()
    }

    override fun onPause() {
        LanFileShare.isShareScreenOpen = false
        LanFileShare.setUiListener(null)
        super.onPause()
    }

    // ==================== CALLBACK UI ====================

    override fun onTransferProgress(percent: Int, statusText: String) {
        progressBar.visibility = View.VISIBLE
        progressBar.progress = percent
        transferStatusView.text = statusText
    }

    override fun onTransferFinished(success: Boolean, message: String) {
        progressBar.visibility = if (success) View.VISIBLE else View.GONE
        if (success) progressBar.progress = 100
        transferStatusView.text = message
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onIncomingUpdated() {
        renderIncomingFiles()
    }

    // ==================== AKSI INTERNAL ====================

    private fun runDiscover() {
        targetStatusView.text = "Mencari perangkat di Wi-Fi / hotspot..."
        LanFileShare.discoverPeer(this) { peer ->
            if (peer != null) {
                ipInput.setText(peer.ip)
                updateTargetStatus(peer)
            } else {
                val cached = LanFileShare.getLastPeer(this)
                if (cached != null) {
                    targetStatusView.text = "Belum terdeteksi otomatis. IP tersimpan: ${cached.name} (${cached.ip})"
                } else {
                    targetStatusView.text = "Perangkat belum terdeteksi. Pastikan satu Wi-Fi/hotspot & kode pairing sama."
                }
            }
        }
    }

    private fun updateTargetStatus(peer: LanFileShare.PeerInfo?) {
        targetStatusView.text = if (peer != null) {
            "Target terhubung: ${peer.name} (${peer.ip})"
        } else {
            "Belum ada target terdeteksi"
        }
    }

    private fun updateSelectedFileUi() {
        val info = LanFileShare.getSelectedFile()
        selectedFileView.text = if (info != null) {
            "${info.name}\nUkuran: ${LanFileShare.formatBytes(info.sizeBytes)}"
        } else {
            "Belum ada file dipilih."
        }
    }

    private fun renderIncomingFiles() {
        incomingContainer.removeAllViews()
        val files = LanFileShare.getReceivedFiles(this)
        if (files.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Belum ada file masuk."
                setTextColor(Color.parseColor("#8FA6BF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            incomingContainer.addView(empty)
            return
        }

        val timeFmt = SimpleDateFormat("dd MMM HH:mm", Locale("id", "ID"))
        for (file in files) {
            val itemBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#112236"))
                    setStroke(dp(1), Color.argb(90, 255, 255, 255))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val nameView = TextView(this).apply {
                text = file.displayName
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val metaView = TextView(this).apply {
                text = "Dari ${file.senderName} • ${LanFileShare.formatBytes(file.sizeBytes)} • ${timeFmt.format(Date(file.receivedAtMs))}"
                setTextColor(Color.parseColor("#9EB4CC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, dp(2), 0, dp(8))
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val isSaved = !file.savedUri.isNullOrBlank()
            val primaryBtn = createButton(
                if (isSaved) "BUKA FILE" else "DOWNLOAD",
                outlined = false
            ).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (isSaved) {
                        val opened = LanFileShare.openSavedFile(this@FileShareActivity, file)
                        if (!opened) {
                            Toast.makeText(
                                this@FileShareActivity,
                                "Buka lewat aplikasi File Manager di folder Downloads/JarvisShare.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } else {
                        isEnabled = false
                        text = "MENYIMPAN..."
                        LanFileShare.saveToDownloads(this@FileShareActivity, file) { ok, msg ->
                            Toast.makeText(this@FileShareActivity, msg, Toast.LENGTH_LONG).show()
                            if (!ok) {
                                isEnabled = true
                                text = "DOWNLOAD"
                            }
                        }
                    }
                }
            }

            val deleteBtn = createButton("HAPUS", outlined = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) }
                setOnClickListener {
                    LanFileShare.removeReceivedFile(this@FileShareActivity, file.id)
                }
            }

            btnRow.addView(primaryBtn)
            btnRow.addView(deleteBtn)

            itemBox.addView(nameView)
            itemBox.addView(metaView)
            itemBox.addView(btnRow)
            incomingContainer.addView(itemBox)
        }
    }

    // ==================== HELPER UI ====================

    private fun createCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#CC0D1B2A"))
                setStroke(dp(1), accentColor)
            }
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
    }

    private fun sectionTitle(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    private fun labelSmall(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#9EB4CC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(10), 0, 0)
        }
    }

    private fun createInput(hintText: String): EditText {
        return EditText(this).apply {
            hint = hintText
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6D859F"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#0A1522"))
                setStroke(dp(1), Color.parseColor("#2B445E"))
            }
        }
    }

    private fun createButton(label: String, outlined: Boolean): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            if (outlined) {
                setTextColor(accentColor)
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), accentColor)
                }
            } else {
                setTextColor(Color.parseColor("#07111C"))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(accentColor)
                }
            }
        }
    }

    private fun topMargin(dpVal: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(dpVal) }
    }

    private fun dp(value: Int): Int = JarvisHudUi.dp(this, value)
}
