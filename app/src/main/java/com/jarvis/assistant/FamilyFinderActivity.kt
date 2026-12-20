package com.jarvis.assistant

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class FamilyFinderActivity : AppCompatActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var pairCodeInput: EditText
    private lateinit var relayUrlInput: EditText
    private lateinit var relayTokenInput: EditText
    private lateinit var deviceIdInput: EditText
    private lateinit var deviceNameInput: EditText
    private lateinit var aliasesInput: EditText
    private lateinit var statusText: TextView
    private lateinit var discoveredContainer: LinearLayout
    private lateinit var devicesContainer: LinearLayout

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
            text = "Cari Perangkat Keluarga"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#38BDF8"))
        })
        content.addView(TextView(this).apply {
            text = "Prioritas Wi-Fi rumah (UDP). Jika Wi-Fi mati dan URL Relay HTTPS diisi, otomatis lewat internet (data seluler / Wi-Fi lain). Tanpa GPS atau mikrofon."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, dp(14))
        })

        statusText = TextView(this).apply {
            text = "Status: siap."
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            background = cardBg("#162033", "#2D3B55")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(statusText, marginBottom(14))

        // Kartu Kode Pairing & Relay HTTPS
        val pairCard = buildCard()
        pairCard.addView(sectionTitle("1. Kode Pairing & Relay Internet"))
        pairCodeInput = buildInput("Kode pairing keluarga (min. 4 karakter)")
        pairCodeInput.setText(FamilyFinder.getPairCode(this))
        pairCard.addView(pairCodeInput, marginBottom(8))

        relayUrlInput = buildInput("URL Relay HTTPS (opsional, contoh: https://domain-relay)")
        relayUrlInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        relayUrlInput.setText(FamilyFinder.getRelayUrl(this))
        pairCard.addView(relayUrlInput, marginBottom(8))

        relayTokenInput = buildInput("Token Auth Relay (opsional, samakan dengan server)")
        relayTokenInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        relayTokenInput.setText(FamilyFinder.getRelayToken(this))
        pairCard.addView(relayTokenInput, marginBottom(6))

        pairCard.addView(TextView(this).apply {
            text = "Kosongkan URL Relay jika hanya ingin memakai Wi-Fi rumah. Wajib diawali https:// bila diisi."
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, dp(10))
        })

        val savePairBtn = buildButton("Simpan Pengaturan", "#0284C7")
        savePairBtn.setOnClickListener {
            val code = pairCodeInput.text.toString().trim()
            val relayUrl = FamilyFinder.normalizeRelayUrl(relayUrlInput.text.toString())
            val relayToken = relayTokenInput.text.toString().trim()
            if (code.length < 4) {
                toast("Kode pairing minimal 4 karakter")
                return@setOnClickListener
            }
            if (relayUrl.isNotEmpty() && !FamilyFinder.isValidRelayUrl(relayUrl)) {
                toast("URL Relay harus valid dan diawali https://")
                return@setOnClickListener
            }
            FamilyFinder.setPairCode(this, code)
            FamilyFinder.setRelayUrl(this, relayUrl)
            FamilyFinder.setRelayToken(this, relayToken)
            relayUrlInput.setText(relayUrl)
            val modeMsg = if (relayUrl.isNotEmpty()) "Wi-Fi + Internet Relay" else "Wi-Fi rumah saja"
            setStatus("Pengaturan tersimpan ($modeMsg).")
            toast("Pengaturan disimpan")
        }
        pairCard.addView(savePairBtn)
        content.addView(pairCard, marginBottom(14))

        // Kartu Scan Wi-Fi & Cek Internet
        val scanCard = buildCard()
        scanCard.addView(sectionTitle("2. Scan Perangkat Aktif"))
        val scanBtn = buildButton("Scan Wi-Fi & Cek Internet", "#0D9488")
        scanBtn.setOnClickListener {
            if (FamilyFinder.getPairCode(this).length < 4) {
                toast("Simpan kode pairing dulu")
                return@setOnClickListener
            }
            val checkingRelay = FamilyFinder.isValidRelayUrl(FamilyFinder.getRelayUrl(this))
            setStatus(
                if (checkingRelay) "Memindai Wi-Fi rumah & mengecek relay internet..."
                else "Memindai Wi-Fi rumah..."
            )
            discoveredContainer.removeAllViews()
            FamilyFinder.scanOnlineDevices(this, timeoutMs = 2000L) { list ->
                mainHandler.post {
                    renderDiscovered(list)
                }
            }
        }
        scanCard.addView(scanBtn, marginBottom(8))
        discoveredContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scanCard.addView(discoveredContainer)
        content.addView(scanCard, marginBottom(14))

        // Kartu Tambah/Edit Manual
        val addCard = buildCard()
        addCard.addView(sectionTitle("3. Tambah / Edit Perangkat"))
        deviceIdInput = buildInput("Device ID (contoh: hp_adek)")
        deviceNameInput = buildInput("Nama Tampilan (contoh: HP adek)")
        aliasesInput = buildInput("Alias suara dipisah koma (contoh: adek, adik, dek)")
        addCard.addView(deviceIdInput, marginBottom(8))
        addCard.addView(deviceNameInput, marginBottom(8))
        addCard.addView(aliasesInput, marginBottom(10))

        val addBtn = buildButton("Simpan Perangkat", "#2563EB")
        addBtn.setOnClickListener {
            val id = FamilyFinder.normalizeId(deviceIdInput.text.toString())
            val name = deviceNameInput.text.toString().trim()
            val aliases = aliasesInput.text.toString()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (id.isEmpty() || name.isEmpty()) {
                toast("Device ID dan Nama wajib diisi")
                return@setOnClickListener
            }
            FamilyFinder.upsertDevice(this, FamilyFinder.FamilyDevice(id, name, aliases))
            deviceIdInput.setText("")
            deviceNameInput.setText("")
            aliasesInput.setText("")
            renderDevices()
            setStatus("Perangkat '$name' disimpan.")
        }
        addCard.addView(addBtn)
        content.addView(addCard, marginBottom(14))

        // Daftar Perangkat Tersimpan
        val listCard = buildCard()
        listCard.addView(sectionTitle("4. Perangkat Keluarga Tersimpan"))
        devicesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listCard.addView(devicesContainer)
        content.addView(listCard)

        setContentView(root)
        renderDevices()
    }

    private fun renderDiscovered(nodes: List<FamilyFinder.DiscoveredNode>) {
        discoveredContainer.removeAllViews()
        if (nodes.isEmpty()) {
            setStatus("Tidak ada perangkat yang merespons. Pastikan HP menyala, ada koneksi, & layanan node aktif.")
            return
        }
        setStatus("Ditemukan ${nodes.size} perangkat aktif.")
        for (node in nodes) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg("#0F172A", "#334155")
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            val ipText = node.ip.ifBlank { "-" }
            val info = TextView(this).apply {
                text = "${node.name}\nID: ${node.id} • $ipText • ${node.source}"
                textSize = 12f
                setTextColor(Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val addBtn = buildSmallButton("Tambah", "#0284C7")
            addBtn.setOnClickListener {
                deviceIdInput.setText(node.id)
                deviceNameInput.setText(node.name)
                val guessedAlias = node.name.lowercase(Locale.ROOT).removePrefix("hp ").trim()
                aliasesInput.setText(guessedAlias)
                FamilyFinder.upsertDevice(
                    this,
                    FamilyFinder.FamilyDevice(
                        id = node.id,
                        name = node.name,
                        aliases = if (guessedAlias.isNotEmpty()) listOf(guessedAlias) else emptyList(),
                        lastIp = node.ip
                    )
                )
                renderDevices()
                setStatus("${node.name} ditambahkan (${node.source}).")
            }
            row.addView(info)
            row.addView(addBtn)
            discoveredContainer.addView(row, marginBottom(6))
        }
    }

    private fun renderDevices() {
        devicesContainer.removeAllViews()
        val devices = FamilyFinder.loadDevices(this)
        if (devices.isEmpty()) {
            devicesContainer.addView(TextView(this).apply {
                text = "Belum ada perangkat tersimpan."
                textSize = 13f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(4), 0, dp(4))
            })
            return
        }

        for (dev in devices) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBg("#0F172A", "#334155")
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val aliasLabel = if (dev.aliases.isEmpty()) "-" else dev.aliases.joinToString(", ")
            val ipLabel = if (dev.lastIp.isEmpty()) "belum terdeteksi" else dev.lastIp
            box.addView(TextView(this).apply {
                text = dev.name
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
            box.addView(TextView(this).apply {
                text = "ID: ${dev.id} | Alias: $aliasLabel\nIP Wi-Fi terakhir: $ipLabel"
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, dp(2), 0, dp(8))
            })

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val pingBtn = buildSmallButton("BUNYIKAN", "#EA580C")
            val stopBtn = buildSmallButton("STOP", "#16A34A")
            val editBtn = buildSmallButton("EDIT", "#475569")
            val delBtn = buildSmallButton("HAPUS", "#DC2626")

            pingBtn.setOnClickListener {
                setStatus("Memanggil ${dev.name} (Wi-Fi dulu, lalu internet bila diatur)...")
                FamilyFinder.sendCommandAsync(this, dev, "PING") { ok, detail ->
                    mainHandler.post {
                        setStatus(if (ok) "${dev.name} berbunyi — $detail" else "Gagal: $detail")
                        renderDevices()
                    }
                }
            }
            stopBtn.setOnClickListener {
                setStatus("Menghentikan alarm ${dev.name}...")
                FamilyFinder.sendCommandAsync(this, dev, "STOP") { ok, detail ->
                    mainHandler.post {
                        setStatus(if (ok) "Alarm ${dev.name} dihentikan — $detail" else "Gagal: $detail")
                    }
                }
            }
            editBtn.setOnClickListener {
                deviceIdInput.setText(dev.id)
                deviceNameInput.setText(dev.name)
                aliasesInput.setText(dev.aliases.joinToString(", "))
            }
            delBtn.setOnClickListener {
                FamilyFinder.deleteDevice(this, dev.id)
                renderDevices()
                setStatus("${dev.name} dihapus.")
            }

            fun btnLp(isLast: Boolean) = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                if (!isLast) setMargins(0, 0, dp(6), 0)
            }

            actions.addView(pingBtn, btnLp(false))
            actions.addView(stopBtn, btnLp(false))
            actions.addView(editBtn, btnLp(false))
            actions.addView(delBtn, btnLp(true))
            box.addView(actions)

            devicesContainer.addView(box, marginBottom(10))
        }
    }

    private fun setStatus(msg: String) {
        statusText.text = "Status: $msg"
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun buildCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg("#131C2E", "#26324A")
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#7DD3FC"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun buildInput(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#64748B"))
        textSize = 14f
        background = cardBg("#0B1220", "#334155")
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun buildButton(label: String, colorHex: String): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = cardBg(colorHex, colorHex)
    }

    private fun buildSmallButton(label: String, colorHex: String): Button = Button(this).apply {
        text = label
        textSize = 11f
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = cardBg(colorHex, colorHex)
        minimumHeight = dp(38)
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    private fun cardBg(fillHex: String, strokeHex: String): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(10).toFloat()
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
    }

    private fun marginBottom(dpVal: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, dp(dpVal))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
