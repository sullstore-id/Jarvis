package com.jarvis.assistant

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

object CommandChain {
    private const val TAG = "CommandChain"
    private const val MAX_STEPS = 5

    // Jeda antar langkah agar transisi sistem/aplikasi tidak saling bertabrakan
    private const val INITIAL_START_DELAY_MS = 300L
    private const val DEFAULT_STEP_DELAY_MS = 900L
    private const val APP_LAUNCH_DELAY_MS = 1300L

    // Pengaturan tunggu layar terbuka setelah langkah "buka kunci"
    private const val WAIT_AFTER_UNLOCK_START_MS = 600L
    private const val UNLOCK_POLL_INTERVAL_MS = 250L
    private const val UNLOCK_TIMEOUT_MS = 6000L
    private const val UNLOCK_SETTLE_DELAY_MS = 400L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val currentRunId = AtomicInteger(0)
    private val ID_LOCALE = Locale("id", "ID")

    // Kata sambung yang aman dipakai untuk memecah perintah berantai
    private val CONNECTOR_REGEX = Regex(
        """(?:\s*,\s*|\s+)(?:lalu|terus|trus|kemudian|habis\s+itu|setelah\s+itu|dan)(?=\s+)""",
        RegexOption.IGNORE_CASE
    )

    // Perintah berformat teks bebas yang kata "dan"-nya tidak boleh dipecah
    private val FREE_TEXT_PREFIX_REGEX = Regex(
        """^(?:catat|tulis(?:\s+catatan)?|tambah(?:\s+catatan)?|terjemah(?:kan)?|translate|arti\s+kata|kirim(?:\s+pesan|\s+wa|\s+sms|\s+email)?|pesan\s+ke|chat|wa\b|whatsapp|sms\b|email\b|bilang\s+ke|tanya|jelaskan|ceritakan|apa\s+itu|apa\s+arti|apa\s+bedanya|siapa|kenapa|mengapa|bagaimana|cari\s+di\s+(?:google|youtube|web|internet)|googling|google\b|putar\s+lagu|setel\s+lagu|mainkan\s+lagu|nyanyi(?:kan)?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val UNLOCK_STEP_REGEX = Regex(
        """\b(buka kunci|unlock|buka layar|buka pin|buka hp)\b""",
        RegexOption.IGNORE_CASE
    )

    private val OPEN_APP_REGEX = Regex(
        """^\s*(?:buka|jalankan|open)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Memecah kalimat menjadi daftar langkah.
     * Contoh:
     * - "buka kunci dan buka tiktok" -> ["buka kunci", "buka tiktok"]
     * - "buka youtube dan putar lagu langit dan bumi" -> ["buka youtube", "putar lagu langit dan bumi"]
     * - "catat beli roti dan susu" -> ["catat beli roti dan susu"] (tidak dipecah)
     */
    fun splitSteps(rawCommand: String): List<String> {
        val cleaned = rawCommand.trim().replace(Regex("""\s+"""), " ")
        if (cleaned.isEmpty()) return emptyList()

        val steps = mutableListOf<String>()
        var startIdx = 0

        for (match in CONNECTOR_REGEX.findAll(cleaned)) {
            if (match.range.first < startIdx) continue

            val before = cleaned.substring(startIdx, match.range.first).trim()
            if (before.length < 2) {
                // Lewati kata sambung ganda hasil pengucapan (mis. "dan dan")
                startIdx = match.range.last + 1
                continue
            }

            // Jika potongan saat ini mulai dengan perintah teks bebas,
            // hentikan pemecahan agar sisa kalimat tetap utuh.
            if (FREE_TEXT_PREFIX_REGEX.containsMatchIn(before)) {
                break
            }

            steps.add(before)
            startIdx = match.range.last + 1
        }

        val tail = cleaned.substring(startIdx).trim()
        if (tail.length >= 2) {
            steps.add(tail)
        }

        return if (steps.size <= 1) listOf(cleaned) else steps.take(MAX_STEPS)
    }

    /**
     * Membatalkan sisa langkah berantai yang masih menunggu.
     */
    fun cancel() {
        currentRunId.incrementAndGet()
    }

    /**
     * Mengembalikan true jika perintah merupakan rangkaian >= 2 langkah dan mulai dijalankan.
     * Mengembalikan false jika perintah cuma 1 langkah (biar alur normal Jarvis yang menangani).
     */
    fun tryExecuteChain(
        context: Context,
        rawCommand: String,
        greeting: String = "Baik tuan",
        onSpeak: (String) -> Unit,
        executeSingleStep: (step: String, isFromChain: Boolean) -> Unit
    ): Boolean {
        val steps = splitSteps(rawCommand)
        if (steps.size < 2) return false

        val appCtx = context.applicationContext
        val runId = currentRunId.incrementAndGet()

        val openingText = buildOpeningSpeech(greeting, steps)
        onSpeak(openingText)
        Log.d(TAG, "Menjalankan ${steps.size} langkah: $steps")

        mainHandler.postDelayed({
            runStepAt(appCtx, runId, steps, 0, onSpeak, executeSingleStep)
        }, INITIAL_START_DELAY_MS)

        return true
    }

    private fun runStepAt(
        appCtx: Context,
        runId: Int,
        steps: List<String>,
        index: Int,
        onSpeak: (String) -> Unit,
        executeSingleStep: (step: String, isFromChain: Boolean) -> Unit
    ) {
        if (currentRunId.get() != runId || index >= steps.size) return

        val step = steps[index]
        Log.d(TAG, "Eksekusi langkah ${index + 1}/${steps.size}: $step")

        try {
            executeSingleStep(step, true)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menjalankan langkah '$step': ${e.message}")
        }

        val hasNext = index + 1 < steps.size
        if (!hasNext) return

        if (isUnlockStep(step)) {
            mainHandler.postDelayed({
                waitForUnlockThenNext(
                    appCtx = appCtx,
                    runId = runId,
                    steps = steps,
                    nextIndex = index + 1,
                    elapsedMs = 0L,
                    onSpeak = onSpeak,
                    executeSingleStep = executeSingleStep
                )
            }, WAIT_AFTER_UNLOCK_START_MS)
        } else {
            val delayMs = if (OPEN_APP_REGEX.containsMatchIn(step)) {
                APP_LAUNCH_DELAY_MS
            } else {
                DEFAULT_STEP_DELAY_MS
            }
            mainHandler.postDelayed({
                runStepAt(appCtx, runId, steps, index + 1, onSpeak, executeSingleStep)
            }, delayMs)
        }
    }

    private fun waitForUnlockThenNext(
        appCtx: Context,
        runId: Int,
        steps: List<String>,
        nextIndex: Int,
        elapsedMs: Long,
        onSpeak: (String) -> Unit,
        executeSingleStep: (step: String, isFromChain: Boolean) -> Unit
    ) {
        if (currentRunId.get() != runId) return

        val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val stillLocked = km?.isKeyguardLocked == true

        if (!stillLocked) {
            mainHandler.postDelayed({
                runStepAt(appCtx, runId, steps, nextIndex, onSpeak, executeSingleStep)
            }, UNLOCK_SETTLE_DELAY_MS)
            return
        }

        if (elapsedMs >= UNLOCK_TIMEOUT_MS) {
            Log.w(TAG, "Timeout menunggu layar terbuka; sisa langkah dibatalkan.")
            currentRunId.incrementAndGet()
            onSpeak("Gagal membuka kunci, perintah berikutnya dibatalkan.")
            return
        }

        mainHandler.postDelayed({
            waitForUnlockThenNext(
                appCtx = appCtx,
                runId = runId,
                steps = steps,
                nextIndex = nextIndex,
                elapsedMs = elapsedMs + UNLOCK_POLL_INTERVAL_MS,
                onSpeak = onSpeak,
                executeSingleStep = executeSingleStep
            )
        }, UNLOCK_POLL_INTERVAL_MS)
    }

    private fun isUnlockStep(step: String): Boolean {
        return UNLOCK_STEP_REGEX.containsMatchIn(step.lowercase(ID_LOCALE))
    }

    private fun buildOpeningSpeech(greeting: String, steps: List<String>): String {
        val cleanGreeting = greeting.trim().trimEnd(',', '.', '!')
        val joined = when (steps.size) {
            2 -> "${steps[0]}, lalu ${steps[1]}"
            else -> steps.dropLast(1).joinToString(", ") + ", lalu ${steps.last()}"
        }
        return "$cleanGreeting, siap. Menjalankan $joined."
    }
}
