package com.jarvis.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class PinSetupActivity : AppCompatActivity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var keypadContainer: LinearLayout
    private lateinit var tvGuide: TextView

    private val recordedPoints = mutableListOf<Pair<Float, Float>>()
    private val markerViews = mutableListOf<TextView>()

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Layar penuh sampai ke area status bar & navigasi agar koordinat X/Y presisi
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val metrics = resources.displayMetrics
        val screenHeight = metrics.heightPixels

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0A0E17"))
        }

        // Template papan angka 1-9 & 0 tanpa perlu screenshot
        keypadContainer = buildVisualKeypad(screenHeight)
        rootLayout.addView(keypadContainer)

        // Panel kontrol di bagian atas
        val topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E6131A2A"))
            setPadding(32, 48, 32, 24)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        tvGuide = TextView(this).apply {
            text = "Ketuk 4 angka sandi HP-mu di papan angka bawah (0/4).\nGunakan Naik/Turun jika posisi tombol di lockscreen agak berbeda."
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        topPanel.addView(tvGuide)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 18, 0, 0)
        }

        val btnUp = Button(this).apply {
            text = "Naik"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#1E2738"))
            setTextColor(Color.parseColor("#00E5FF"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8
            }
            setOnClickListener { shiftKeypad(-35) }
        }

        val btnDown = Button(this).apply {
            text = "Turun"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#1E2738"))
            setTextColor(Color.parseColor("#00E5FF"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8
            }
            setOnClickListener { shiftKeypad(35) }
        }

        val btnReset = Button(this).apply {
            text = "Reset"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#263238"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 8
            }
            setOnClickListener { clearPoints() }
        }

        val btnSave = Button(this).apply {
            text = "Simpan"
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#00E5FF"))
            setTextColor(Color.parseColor("#0A0E17"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f)
            setOnClickListener { savePointsAndFinish() }
        }

        buttonRow.addView(btnUp)
        buttonRow.addView(btnDown)
        buttonRow.addView(btnReset)
        buttonRow.addView(btnSave)
        topPanel.addView(buttonRow)
        rootLayout.addView(topPanel)

        // Rekam koordinat X & Y saat user mengetuk 4 angka sandi
        rootLayout.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                if (recordedPoints.size >= 4) {
                    Toast.makeText(this, "Sudah 4 titik! Klik 'Simpan' atau 'Reset'.", Toast.LENGTH_SHORT).show()
                } else {
                    val rawX = event.rawX
                    val rawY = event.rawY
                    recordedPoints.add(Pair(rawX, rawY))
                    addVisualMarker(recordedPoints.size, rawX, rawY)
                    tvGuide.text = "Titik terekam: ${recordedPoints.size}/4 angka. ${if (recordedPoints.size == 4) "Klik Simpan!" else "Ketuk angka berikutnya."}"
                }
            }
            true
        }

        setContentView(rootLayout)
    }

    private fun buildVisualKeypad(screenHeight: Int): LinearLayout {
        val keypadHeight = (screenHeight * 0.38f).toInt()
        val topMarginDefault = (screenHeight * 0.50f).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 0, 48, 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                keypadHeight
            ).apply {
                topMargin = topMarginDefault
            }
        }

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "")
        )

        for (rowLabels in rows) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            for (label in rowLabels) {
                val cell = TextView(this).apply {
                    text = label
                    textSize = 24f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        setMargins(18, 12, 18, 12)
                    }
                    if (label.isNotEmpty()) {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = 36f
                            setColor(Color.parseColor("#131A2A"))
                            setStroke(2, Color.parseColor("#2E3C54"))
                        }
                    }
                }
                rowLayout.addView(cell)
            }
            container.addView(rowLayout)
        }

        return container
    }

    private fun shiftKeypad(deltaY: Int) {
        val params = keypadContainer.layoutParams as FrameLayout.LayoutParams
        params.topMargin = (params.topMargin + deltaY).coerceAtLeast(220)
        keypadContainer.layoutParams = params
        clearPoints()
    }

    private fun addVisualMarker(number: Int, rawX: Float, rawY: Float) {
        val sizePx = 92
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#CC00E5FF"))
            setStroke(4, Color.WHITE)
        }

        val marker = TextView(this).apply {
            text = number.toString()
            setTextColor(Color.parseColor("#0A0E17"))
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = circle
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx).apply {
                leftMargin = (rawX - sizePx / 2f).toInt()
                topMargin = (rawY - sizePx / 2f).toInt()
            }
        }

        markerViews.add(marker)
        rootLayout.addView(marker)
    }

    private fun clearPoints() {
        recordedPoints.clear()
        markerViews.forEach { rootLayout.removeView(it) }
        markerViews.clear()
        tvGuide.text = "Titik direset (0/4). Ketuk 4 angka sandi HP-mu."
    }

    private fun savePointsAndFinish() {
        if (recordedPoints.size != 4) {
            Toast.makeText(this, "Ketuk tepat 4 angka sandi dulu!", Toast.LENGTH_SHORT).show()
            return
        }

        val editor = getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE).edit()
        editor.putBoolean("pin_points_set", true)
        recordedPoints.forEachIndexed { index, pair ->
            editor.putFloat("pin_x_$index", pair.first)
            editor.putFloat("pin_y_$index", pair.second)
        }
        editor.apply()

        Toast.makeText(this, "4 titik sandi berhasil disimpan!", Toast.LENGTH_SHORT).show()
        finish()
    }
}
