package com.jarvis.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class LaptopBridgeActivity : AppCompatActivity() {

    private lateinit var ipInput: EditText
    private lateinit var macInput: EditText
    private lateinit var portInput: EditText
    private lateinit var pinInput: EditText
    private lateinit var cmdInput: EditText
    private lateinit var statusText: TextView
    private lateinit var filesContainer: LinearLayout

    private var savedHostname: String = ""
    private var pendingFocusAction: String? = null
    private val urlRegex = Regex("""https?://[^\s<>"'\)]+""", RegexOption.IGNORE_CASE)

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val cfg = currentConfigFromInputs()
        if (!cfg.isHttpReady) {
            setStatus("Isi IP dan PIN 6 digit dulu sebelum kirim file.")
            return@registerForActivityResult
        }
        LaptopBridge.saveConfig(this, cfg)
        setStatus("Mengirim file ke laptop...")
        LaptopBridge.uploadFile(this, cfg, uri) { _, msg ->
            updateUiSafe {
                setStatus(msg)
                toast(msg)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingFocusAction = intent.getStringExtra("FOCUS_ACTION")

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
            text = "Jembatan Laptop (Wi-Fi)"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
        })
        content.addView(TextView(this).apply {
            text = "Hubungkan HP dan JarvisDesktop Windows 11 di jaringan Wi-Fi yang sama."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(12))
        })

        // Status Box
        statusText = TextView(this).apply {
            text = "Siap dihubungkan. Buka 'Info Sambungan HP' di tray laptop untuk melihat IP, MAC, dan PIN."
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            background = cardBg("#162033", "#2D3B55")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(statusText, marginBottom(12))

        // Kartu Pairing
        val pairCard = buildCard("#131C2E", "#26324A")
        pairCard.addView(sectionTitle("Pairing Wi-Fi & WoWLAN"))

        val cfg = LaptopBridge.loadConfig(this)
        savedHostname = cfg.hostname

        ipInput = buildInput("IP Laptop (contoh: 192.168.1.15)", cfg.ip, InputType.TYPE_CLASS_TEXT)
        macInput = buildInput("MAC Wi-Fi (contoh: AA:BB:CC:DD:EE:FF)", cfg.mac, InputType.TYPE_CLASS_TEXT)
        portInput = buildInput("Port (default: 8765)", cfg.port.toString(), InputType.TYPE_CLASS_NUMBER)
        pinInput = buildInput("PIN 6 digit dari laptop", cfg.pin, InputType.TYPE_CLASS_NUMBER)

        pairCard.addView(ipInput, marginBottom(8))
        pairCard.addView(macInput, marginBottom(8))
        pairCard.addView(portInput, marginBottom(8))
        pairCard.addView(pinInput, marginBottom(10))

        val pairRow1 = buttonRow()
        val discoverBtn = buildSmallButton("Cari Otomatis", "#0D9488")
        val saveBtn = buildSmallButton("Simpan", "#0284C7")
        val testBtn = buildSmallButton("Tes Koneksi", "#2563EB")
        pairRow1.addView(discoverBtn, rowBtnLp(false))
        pairRow1.addView(saveBtn, rowBtnLp(false))
        pairRow1.addView(testBtn, rowBtnLp(true))
        pairCard.addView(pairRow1)
        content.addView(pairCard, marginBottom(12))

        // Kartu Kontrol Cepat
        val ctrlCard = buildCard("#131C2E", "#26324A")
        ctrlCard.addView(sectionTitle("Kontrol Cepat Laptop"))

        val rowPower = buttonRow()
        val wolBtn = buildSmallButton("Bangunkan", "#16A34A")
        val lockBtn = buildSmallButton("Kunci", "#475569")
        val sleepBtn = buildSmallButton("Sleep", "#D97706")
        val ringBtn = buildSmallButton("Bunyikan", "#DC2626")
        rowPower.addView(wolBtn, rowBtnLp(false))
        rowPower.addView(lockBtn, rowBtnLp(false))
        rowPower.addView(sleepBtn, rowBtnLp(false))
        rowPower.addView(ringBtn, rowBtnLp(true))
        ctrlCard.addView(rowPower, marginBottom(8))

        val rowMedia = buttonRow()
        val volDownBtn = buildSmallButton("Vol -", "#334155")
        val muteBtn = buildSmallButton("Mute", "#334155")
        val volUpBtn = buildSmallButton("Vol +", "#334155")
        val ssBtn = buildSmallButton("Screenshot", "#0E7490")
        rowMedia.addView(volDownBtn, rowBtnLp(false))
        rowMedia.addView(muteBtn, rowBtnLp(false))
        rowMedia.addView(volUpBtn, rowBtnLp(false))
        rowMedia.addView(ssBtn, rowBtnLp(true))
        ctrlCard.addView(rowMedia, marginBottom(10))

        cmdInput = buildInput("Perintah bebas (misal: buka vscode)", "", InputType.TYPE_CLASS_TEXT)
        val sendCmdBtn = buildSmallButton("Kirim Perintah ke Laptop", "#0284C7")
        ctrlCard.addView(cmdInput, marginBottom(8))
        ctrlCard.addView(sendCmdBtn)
        content.addView(ctrlCard, marginBottom(12))

        // Kartu Clipboard & File Dua Arah
        val shareCard = buildCard("#131C2E", "#26324A")
        shareCard.addView(sectionTitle("Clipboard & File Dua Arah"))

        val clipRow = buttonRow()
        val pushClipBtn = buildSmallButton("Kirim Clipboard", "#0D9488")
        val pullClipBtn = buildSmallButton("Ambil Clipboard", "#4F46E5")
        clipRow.addView(pushClipBtn, rowBtnLp(false))
        clipRow.addView(pullClipBtn, rowBtnLp(true))
        shareCard.addView(clipRow, marginBottom(8))

        val fileRow = buttonRow()
        val sendFileBtn = buildSmallButton("Kirim File ke Laptop", "#2563EB")
        val pullListBtn = buildSmallButton("Cek File dari Laptop", "#7C3AED")
        fileRow.addView(sendFileBtn, rowBtnLp(false))
        fileRow.addView(pullListBtn, rowBtnLp(true))
        shareCard.addView(fileRow, marginBottom(10))

        filesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        shareCard.addView(filesContainer)
        content.addView(shareCard)

        setContentView(root)

        // Actions
        discoverBtn.setOnClickListener {
            setStatus("Mencari JarvisDesktop di Wi-Fi...")
            LaptopBridge.discoverOnWifi(cfg.discoveryPort) { found ->
                updateUiSafe {
                    if (found.isEmpty()) {
                        setStatus("Laptop belum ditemukan. Pastikan JarvisDesktop aktif, satu Wi-Fi, dan Firewall mengizinkan.")
                    } else {
                        val first = found[0]
                        savedHostname = first.hostname
                        ipInput.setText(first.ip)
                        portInput.setText(first.port.toString())
                        if (first.mac.isNotBlank()) macInput.setText(first.mac)
                        setStatus("Ditemukan: ${first.hostname} (${first.ip}). Masukkan PIN 6 digit lalu Simpan.")
                    }
                }
            }
        }

        saveBtn.setOnClickListener {
            val saved = currentConfigFromInputs()
            LaptopBridge.saveConfig(this, saved)
            setStatus("Pengaturan disimpan (${saved.ip}:${saved.port}).")
            toast("Tersimpan")
        }

        testBtn.setOnClickListener {
            val cur = currentConfigFromInputs()
            if (!cur.isHttpReady) {
                setStatus("Isi IP dan PIN 6 digit terlebih dahulu.")
                return@setOnClickListener
            }
            LaptopBridge.saveConfig(this, cur)
            setStatus("Menguji koneksi...")
            LaptopBridge.testConnection(cur) { _, msg ->
                updateUiSafe { setStatus(msg) }
            }
        }

        wolBtn.setOnClickListener {
            val cur = currentConfigFromInputs()
            LaptopBridge.saveConfig(this, cur)
            LaptopBridge.sendWakeOnLan(this, cur.mac, cur.ip) { _, msg ->
                updateUiSafe {
                    setStatus(msg)
                    toast("Sinyal bangun dikirim")
                }
            }
        }

        lockBtn.setOnClickListener { runRemote("kunci laptop") }
        sleepBtn.setOnClickListener { runRemote("sleep laptop") }
        volDownBtn.setOnClickListener { runRemote("volume turun") }
        muteBtn.setOnClickListener { runRemote("mute") }
        volUpBtn.setOnClickListener { runRemote("volume naik") }
        ssBtn.setOnClickListener { runRemote("screenshot") }

        ringBtn.setOnClickListener {
            val cur = currentConfigFromInputs()
            if (!cur.isHttpReady) {
                setStatus("Isi IP dan PIN 6 digit dulu.")
                return@setOnClickListener
            }
            LaptopBridge.ringLaptop(cur) { _, msg -> updateUiSafe { setStatus(msg) } }
        }

        sendCmdBtn.setOnClickListener {
            val raw = cmdInput.text.toString().trim()
            if (raw.isEmpty()) {
                toast("Ketik perintah dulu")
                return@setOnClickListener
            }
            runRemote(raw)
        }

        pushClipBtn.setOnClickListener { executePushClipboard(onlyUrl = false) }

        pullClipBtn.setOnClickListener {
            val cur = currentConfigFromInputs()
            if (!cur.isHttpReady) {
                setStatus("Isi IP dan PIN 6 digit dulu.")
                return@setOnClickListener
            }
            LaptopBridge.fetchClipboard(cur) { ok, body ->
                updateUiSafe {
                    if (ok && body.isNotEmpty()) {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Dari Laptop", body))
                        setStatus("Clipboard laptop disalin ke HP:\n$body")
                    } else {
                        setStatus(body.ifEmpty { "Clipboard laptop kosong." })
                    }
                }
            }
        }

        sendFileBtn.setOnClickListener {
            filePicker.launch(arrayOf("*/*"))
        }

        pullListBtn.setOnClickListener {
            val cur = currentConfigFromInputs()
            if (!cur.isHttpReady) {
                setStatus("Isi IP dan PIN 6 digit dulu.")
                return@setOnClickListener
            }
            setStatus("Mengecek file dari laptop...")
            LaptopBridge.listOutgoingFiles(cur) { ok, files, err ->
                updateUiSafe {
                    if (!ok) {
                        setStatus(err)
                    } else {
                        renderOutgoingFiles(cur, files)
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && pendingFocusAction != null) {
            val act = pendingFocusAction
            pendingFocusAction = null
            when (act) {
                "send_clipboard" -> executePushClipboard(onlyUrl = false)
                "send_url" -> executePushClipboard(onlyUrl = true)
            }
        }
    }

    private fun executePushClipboard(onlyUrl: Boolean) {
        val cur = currentConfigFromInputs()
        if (!cur.isHttpReady) {
            setStatus("Isi IP dan PIN 6 digit dulu.")
            return
        }
        val clip = AntiScamAnalyzer.readClipboardText(this)
        if (clip.isNullOrEmpty()) {
            setStatus("Clipboard HP kosong.")
            return
        }
        if (onlyUrl) {
            val foundUrl = urlRegex.find(clip)?.value
            if (foundUrl == null) {
                setStatus("Tidak ada link http/https di clipboard HP.")
                return
            }
            LaptopBridge.openUrlOnLaptop(cur, foundUrl) { _, msg ->
                updateUiSafe { setStatus(msg) }
            }
        } else {
            LaptopBridge.sendClipboard(cur, clip) { _, msg ->
                updateUiSafe { setStatus(msg) }
            }
        }
    }

    private fun runRemote(command: String) {
        val cur = currentConfigFromInputs()
        if (!cur.isHttpReady) {
            setStatus("Isi IP dan PIN 6 digit dulu.")
            return
        }
        LaptopBridge.saveConfig(this, cur)
        setStatus("Mengirim: $command ...")
        LaptopBridge.sendCommand(cur, command) { _, reply ->
            updateUiSafe { setStatus(reply) }
        }
    }

    private fun renderOutgoingFiles(cfg: LaptopBridge.LaptopConfig, files: List<LaptopBridge.QueuedFile>) {
        filesContainer.removeAllViews()
        if (files.isEmpty()) {
            setStatus("Belum ada file yang dikirim dari laptop (pakai menu 'Kirim File ke HP' di tray laptop).")
            return
        }
        setStatus("Ada ${files.size} file siap diunduh dari laptop.")
        for (item in files) {
            val kb = (item.size / 1024L).coerceAtLeast(1L)
            val btn = buildSmallButton("Unduh: ${item.name} (${kb} KB)", "#1E293B")
            btn.setOnClickListener {
                setStatus("Mengunduh ${item.name}...")
                LaptopBridge.downloadFileToDownloads(this, cfg, item) { _, msg ->
                    updateUiSafe {
                        setStatus(msg)
                        toast(msg)
                    }
                }
            }
            filesContainer.addView(btn, marginBottom(6))
        }
    }

    private fun currentConfigFromInputs(): LaptopBridge.LaptopConfig {
        val portNum = portInput.text.toString().trim().toIntOrNull() ?: 8765
        return LaptopBridge.LaptopConfig(
            ip = ipInput.text.toString().trim(),
            mac = macInput.text.toString().trim().uppercase(),
            port = portNum,
            pin = pinInput.text.toString().trim(),
            hostname = savedHostname
        )
    }

    private fun updateUiSafe(block: () -> Unit) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    private fun setStatus(msg: String) {
        statusText.text = msg
    }

    private fun sectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#7DD3FC"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun buildInput(hintLabel: String, initialValue: String, type: Int): EditText = EditText(this).apply {
        hint = hintLabel
        setText(initialValue)
        inputType = type
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        textSize = 13.5f
        background = cardBg("#0B1220", "#334155")
        setPadding(dp(12), dp(9), dp(12), dp(9))
    }

    private fun buildCard(fillHex: String, strokeHex: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg(fillHex, strokeHex)
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun buttonRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    private fun rowBtnLp(isLast: Boolean) = LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
    ).apply {
        if (!isLast) setMargins(0, 0, dp(6), 0)
    }

    private fun buildSmallButton(label: String, colorHex: String): Button = Button(this).apply {
        text = label
        textSize = 11.5f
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
