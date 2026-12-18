package com.jarvis.assistant

import android.content.Context
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt

object VoiceCalculator {

    private const val NUM_PAT = """\d+(?:\.\d+)?"""

    private val THOUSAND_DOT_REGEX = Regex("""\b(\d{1,3}(?:\.\d{3})+)(?:,(\d+))?\b""")
    private val COMMA_DEC_REGEX = Regex("""(\d+),(\d+)""")
    private val RP_PREFIX_REGEX = Regex("""\brp\.?\s*""")
    private val RP_GLUED_REGEX = Regex("""\brp(?=\d)""")
    private val UNIT_RB_REGEX = Regex("""(\d+(?:\.\d+)?)\s*(rb|k)\b""")
    private val UNIT_JT_REGEX = Regex("""(\d+(?:\.\d+)?)\s*jt\b""")
    private val NUM_REGEX = Regex(NUM_PAT)
    private val SPACE_DOT_DECIMAL_REGEX = Regex("""(\d)\s*\.\s*(\d)""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val TAX_REGEX = Regex("""(?:tambah|ditambah|plus|\+)\s*(?:pajak|ppn|service|servis)?\s*($NUM_PAT)%""")
    private val PEOPLE_REGEX = Regex("""($NUM_PAT)\s*orang\b""")

    private val DISCOUNT_FIRST_REGEX = Regex("""\bdiskon\s*($NUM_PAT)%\s*(?:dari|untuk|harga)?\s*($NUM_PAT)""")
    private val DISCOUNT_AFTER_REGEX = Regex("""($NUM_PAT)\s*(?:di)?diskon\s*($NUM_PAT)%""")
    private val PERCENT_OF_REGEX = Regex("""($NUM_PAT)%\s*(?:dari|kali|\*)\s*($NUM_PAT)""")
    private val ADD_SUB_PERCENT_REGEX = Regex(
        """($NUM_PAT)\s*(tambah|ditambah|plus|\+|kurang|dikurang|dikurangi|minus|-)\s*(?:(pajak|ppn)\s*)?($NUM_PAT)%"""
    )

    private val MATH_OP_DETECT_REGEX = Regex(
        """\d\s*([+\-*/×÷^]|\bx\b|\btambah\b|\bditambah\b|\bplus\b|\bkurang\b|\bdikurang\b|\bdikurangi\b|\bminus\b|\bkali\b|\bdikali\b|\bdikalikan\b|\bbagi\b|\bdibagi\b)\s*\d|\bkurung\b"""
    )

    private val BLOCKED_NON_CALC_REGEX = Regex(
        """\b(jam berapa|pukul berapa|tanggal berapa|hari apa|bulan apa|tahun berapa|baterai|batre|batrai|batere)\b"""
    )

    private val DIGIT_WORDS = mapOf(
        "nol" to 0, "kosong" to 0,
        "satu" to 1, "dua" to 2, "tiga" to 3, "empat" to 4,
        "lima" to 5, "enam" to 6, "tujuh" to 7, "delapan" to 8,
        "sembilan" to 9
    )

    private val FIXED_WORDS = mapOf(
        "sepuluh" to 10.0,
        "sebelas" to 11.0,
        "seratus" to 100.0,
        "seribu" to 1000.0,
        "sejuta" to 1_000_000.0,
        "semiliar" to 1_000_000_000.0,
        "semilyar" to 1_000_000_000.0
    )

    private val MULTIPLIER_WORDS = mapOf(
        "belas" to 10.0,
        "puluh" to 10.0,
        "ratus" to 100.0,
        "ribu" to 1_000.0,
        "juta" to 1_000_000.0,
        "miliar" to 1_000_000_000.0,
        "milyar" to 1_000_000_000.0
    )

    fun isCalculatorCommand(rawText: String): Boolean {
        val cmd = rawText.lowercase(Locale("id", "ID")).trim()
        if (cmd.isEmpty()) return false

        val hasExplicitCalc = cmd.contains("hitung") ||
            cmd.contains("kalkulator") ||
            cmd.contains("split bill") ||
            cmd.contains("patungan") ||
            cmd.contains("bagi rata") ||
            cmd.contains("diskon") ||
            cmd.contains("akar") ||
            cmd.contains("kuadrat") ||
            cmd.contains("kubik") ||
            cmd.contains("pangkat") ||
            cmd.contains("jumlahkan") ||
            Regex("""\bjumlah\b.*\bdan\b""").containsMatchIn(cmd)

        // Biarkan "Jarvis buka kalkulator" tanpa angka tetap membuka aplikasi Kalkulator
        if (cmd.contains("buka kalkulator") && !cmd.contains("hitung")) {
            val normCheck = normalizeText(cmd)
            if (!normCheck.contains(Regex("""\d"""))) return false
        }

        if (!hasExplicitCalc && BLOCKED_NON_CALC_REGEX.containsMatchIn(cmd)) {
            return false
        }

        val norm = normalizeText(cmd)
        val hasNumber = norm.contains(Regex("""\d"""))
        if (!hasNumber) return false

        val hasPercentCalc = (norm.contains("%")) && (
            norm.contains("dari") || norm.contains("tambah") || norm.contains("ditambah") ||
                norm.contains("kurang") || norm.contains("dikurang") || norm.contains("diskon") ||
                norm.contains("pajak") || norm.contains("ppn") || norm.contains("plus") ||
                norm.contains("minus")
            )

        return hasExplicitCalc || hasPercentCalc || MATH_OP_DETECT_REGEX.containsMatchIn(norm)
    }

    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onSpeak: (String) -> Unit
    ): Boolean {
        if (!isCalculatorCommand(rawText)) return false

        val honor = try {
            AssistantPersona.getHonorific(context).lowercase(Locale("id", "ID"))
        } catch (_: Exception) {
            "tuan"
        }

        val resultMessage = calculateMessage(rawText, honor) ?: return false
        onSpeak(resultMessage)
        return true
    }

    private fun calculateMessage(rawText: String, honor: String): String? {
        val norm = normalizeText(rawText)

        // 1. Split Bill / Patungan
        if (norm.contains("split bill") || norm.contains("patungan") || norm.contains("bagi rata")) {
            return solveSplitBill(norm, honor)
        }

        // 2. Diskon ("diskon 20% dari 85.000" atau "85.000 diskon 20%")
        val discMatch = DISCOUNT_FIRST_REGEX.find(norm)
        if (discMatch != null) {
            val pct = discMatch.groupValues[1].toDoubleOrNull() ?: return null
            val base = discMatch.groupValues[2].toDoubleOrNull() ?: return null
            val saved = base * (pct / 100.0)
            val finalPrice = base - saved
            return "Diskon ${formatId(pct)} persen dari ${formatId(base)} adalah ${formatId(finalPrice)}, hemat ${formatId(saved)}, $honor."
        }
        val discAfter = DISCOUNT_AFTER_REGEX.find(norm)
        if (discAfter != null) {
            val base = discAfter.groupValues[1].toDoubleOrNull() ?: return null
            val pct = discAfter.groupValues[2].toDoubleOrNull() ?: return null
            val saved = base * (pct / 100.0)
            val finalPrice = base - saved
            return "Diskon ${formatId(pct)} persen dari ${formatId(base)} adalah ${formatId(finalPrice)}, hemat ${formatId(saved)}, $honor."
        }

        // 3. Persen dari ("20% dari 150.000")
        val pctOf = PERCENT_OF_REGEX.find(norm)
        if (pctOf != null) {
            val pct = pctOf.groupValues[1].toDoubleOrNull() ?: return null
            val base = pctOf.groupValues[2].toDoubleOrNull() ?: return null
            val res = base * (pct / 100.0)
            return "${formatId(pct)} persen dari ${formatId(base)} adalah ${formatId(res)}, $honor."
        }

        // 4. Tambah / Kurang persen atau pajak ("100.000 tambah pajak 11%")
        val addSubPct = ADD_SUB_PERCENT_REGEX.find(norm)
        if (addSubPct != null) {
            val base = addSubPct.groupValues[1].toDoubleOrNull() ?: return null
            val op = addSubPct.groupValues[2]
            val taxWord = addSubPct.groupValues[3]
            val pct = addSubPct.groupValues[4].toDoubleOrNull() ?: return null
            val isAdd = op == "tambah" || op == "ditambah" || op == "plus" || op == "+"
            val res = if (isAdd) base * (1.0 + pct / 100.0) else base * (1.0 - pct / 100.0)
            return if (taxWord.isNotEmpty() && isAdd) {
                "Setelah ditambah pajak ${formatId(pct)} persen, totalnya ${formatId(res)}, $honor."
            } else {
                "Hasilnya ${formatId(res)}, $honor."
            }
        }

        // 5. Operasi matematika umum (tambah, kurang, kali, bagi, pangkat, akar, kurung)
        val expr = toMathExpression(norm)
        if (expr.isBlank()) {
            return "Sebutkan angka yang mau dihitung, $honor."
        }

        val value = evaluateMath(expr) ?: return "Maaf $honor, hitungan itu belum bisa saya baca."
        if (value.isInfinite()) {
            return "Tidak bisa membagi dengan nol, $honor."
        }
        if (value.isNaN()) {
            return "Operasi hitungnya tidak valid, $honor."
        }
        return "Hasilnya ${formatId(value)}, $honor."
    }

    private fun solveSplitBill(norm: String, honor: String): String {
        var working = norm
        var taxPct = 0.0

        val taxMatch = TAX_REGEX.find(working)
        if (taxMatch != null) {
            taxPct = taxMatch.groupValues[1].toDoubleOrNull() ?: 0.0
            working = working.removeRange(taxMatch.range)
        }

        var peopleCount: Double? = null
        val peopleMatch = PEOPLE_REGEX.find(working)
        if (peopleMatch != null) {
            peopleCount = peopleMatch.groupValues[1].toDoubleOrNull()
            working = working.removeRange(peopleMatch.range)
        }

        val total: Double?
        if (peopleCount != null) {
            val expr = toMathExpression(
                working.replace(Regex("""\bdan\b"""), "+")
            )
            total = if (expr.isNotBlank()) evaluateMath(expr) else {
                NUM_REGEX.find(working)?.value?.toDoubleOrNull()
            }
        } else {
            val nums = NUM_REGEX.findAll(working).mapNotNull { it.value.toDoubleOrNull() }.toList()
            if (nums.size < 2) {
                return "Sebutkan total tagihan dan jumlah orangnya, $honor."
            }
            total = nums[0]
            peopleCount = nums[1]
        }

        if (total == null || total.isNaN() || total.isInfinite()) {
            return "Sebutkan total tagihannya, $honor."
        }
        if (peopleCount == null || peopleCount <= 0.0) {
            return "Jumlah orang tidak boleh nol, $honor."
        }

        val finalTotal = total * (1.0 + taxPct / 100.0)
        val perPerson = finalTotal / peopleCount

        val taxNote = if (taxPct > 0.0) " termasuk pajak ${formatId(taxPct)} persen" else ""
        return "Patungan ${formatId(finalTotal)}$taxNote untuk ${formatId(peopleCount)} orang, masing-masing ${formatId(perPerson)}, $honor."
    }

    private fun normalizeText(raw: String): String {
        var s = raw.lowercase(Locale("id", "ID")).trim()

        // Bersihkan wake-word & filler
        val noise = listOf(
            "halo jarvis", "hallo jarvis", "hai jarvis", "jarvis", "jarfiz", "jarpis",
            "halo friday", "hai friday", "friday", "fridey", "fraiday",
            "tolong", "coba", "dong", "ya", "bre", "tuan", "bos", "rupiah", "perak"
        )
        for (w in noise) {
            s = s.replace(Regex("""\b${Regex.escape(w)}\b"""), " ")
        }

        // Bersihkan Rp & standarisasi format angka
        s = s.replace(RP_PREFIX_REGEX, " ")
            .replace(RP_GLUED_REGEX, "")
            .replace("×", "*")
            .replace("÷", "/")
            .replace("persen", "%")
            .replace("akar kuadrat dari", "akar ")
            .replace("akar kuadrat", "akar ")
            .replace("akar dari", "akar ")
            .replace("buka kurung", "(")
            .replace("tutup kurung", ")")

        // Ribuan bertitik ("150.000" -> "150000", "1.500.000,5" -> "1500000.5")
        s = THOUSAND_DOT_REGEX.replace(s) { m ->
            val intPart = m.groupValues[1].replace(".", "")
            val decPart = m.groupValues[2]
            if (decPart.isNotEmpty()) "$intPart.$decPart" else intPart
        }
        // Desimal berkoma ("2,5" -> "2.5")
        s = COMMA_DEC_REGEX.replace(s, "$1.$2")

        // Singkatan unit ("50rb" -> "50 ribu", "1.5jt" -> "1.5 juta")
        s = UNIT_RB_REGEX.replace(s, "$1 ribu")
        s = UNIT_JT_REGEX.replace(s, "$1 juta")

        // Beri spasi sekitar operator agar mudah di-tokenize
        s = s.replace(Regex("""([()+\-*/^%])"""), " $1 ")
        s = s.replace(MULTI_SPACE_REGEX, " ").trim()

        // Konversi angka kata bahasa Indonesia ("seratus lima puluh ribu" -> "150000")
        s = convertIndonesianNumbers(s)

        // Rapikan persen & titik desimal yang sempat berjarak
        s = s.replace(SPACE_DOT_DECIMAL_REGEX, "$1.$2")
            .replace(Regex("""(\d)\s+%"""), "$1%")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        return s
    }

    private fun convertIndonesianNumbers(text: String): String {
        val tokens = text.split(" ").filter { it.isNotEmpty() }
        val out = ArrayList<String>(tokens.size)

        var hasNum = false
        var total = 0.0
        var group = 0.0
        var cur = 0.0
        var lastWasDigit = false
        var lastMult = 0.0

        fun flush() {
            if (!hasNum) return
            val value = total + group + cur
            out.add(plainNumberString(value))
            hasNum = false
            total = 0.0
            group = 0.0
            cur = 0.0
            lastWasDigit = false
            lastMult = 0.0
        }

        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            val numVal = tok.toDoubleOrNull()

            when {
                numVal != null -> {
                    if (hasNum) {
                        val nextMult = tokens.getOrNull(i + 1)?.let { MULTIPLIER_WORDS[it] }
                        val canAttach = !lastWasDigit &&
                            cur == 0.0 && group == 0.0 &&
                            total > 0.0 &&
                            nextMult != null && nextMult < lastMult
                        if (!canAttach) {
                            flush()
                        }
                    }
                    hasNum = true
                    cur = numVal
                    lastWasDigit = true
                }

                tok == "setengah" -> {
                    if (!hasNum) {
                        hasNum = true
                        cur = 0.5
                    } else {
                        cur += 0.5
                    }
                    lastWasDigit = false
                }

                tok == "koma" && hasNum && i + 1 < tokens.size -> {
                    val fracDigits = StringBuilder()
                    var j = i + 1
                    while (j < tokens.size) {
                        val nxt = tokens[j]
                        val dWord = DIGIT_WORDS[nxt]
                        if (dWord != null) {
                            fracDigits.append(dWord)
                            j++
                        } else if (fracDigits.isEmpty() && nxt.all { it.isDigit() }) {
                            fracDigits.append(nxt)
                            j++
                            break
                        } else {
                            break
                        }
                    }
                    if (fracDigits.isNotEmpty()) {
                        val fracVal = "0.$fracDigits".toDoubleOrNull() ?: 0.0
                        cur += fracVal
                        i = j - 1
                        lastWasDigit = false
                    } else {
                        flush()
                        out.add(tok)
                    }
                }

                tok in DIGIT_WORDS -> {
                    val d = DIGIT_WORDS[tok]!!.toDouble()
                    if (hasNum && lastWasDigit) {
                        flush()
                    }
                    hasNum = true
                    cur = d
                    lastWasDigit = false
                }

                tok in FIXED_WORDS -> {
                    val f = FIXED_WORDS[tok]!!
                    hasNum = true
                    if (f >= 1_000.0) {
                        total += (group + cur) + f
                        group = 0.0
                        cur = 0.0
                        lastMult = f
                    } else {
                        group += f
                        cur = 0.0
                        lastMult = f
                    }
                    lastWasDigit = false
                }

                tok in MULTIPLIER_WORDS -> {
                    val m = MULTIPLIER_WORDS[tok]!!
                    hasNum = true
                    when (tok) {
                        "belas" -> {
                            group += 10.0 + cur
                            cur = 0.0
                            lastMult = 10.0
                        }
                        "puluh", "ratus" -> {
                            val base = if (cur == 0.0) 1.0 else cur
                            group += base * m
                            cur = 0.0
                            lastMult = m
                        }
                        else -> {
                            val chunk = group + cur
                            val base = if (chunk == 0.0) 1.0 else chunk
                            total += base * m
                            group = 0.0
                            cur = 0.0
                            lastMult = m
                        }
                    }
                    lastWasDigit = false
                }

                else -> {
                    flush()
                    out.add(tok)
                }
            }
            i++
        }
        flush()
        return out.joinToString(" ")
    }

    private fun toMathExpression(norm: String): String {
        var s = norm
            .replace(Regex("""\b(hitungkan|hitung|kalkulator|berapa|hasilnya|hasil dari|hasil|adalah|sama dengan)\b"""), " ")
            .replace(Regex("""\b(ditambah|tambah|plus)\b"""), " + ")
            .replace(Regex("""\b(dikurangi|dikurang|kurang|minus)\b"""), " - ")
            .replace(Regex("""\b(dikalikan|dikali|kali)\b"""), " * ")
            .replace(Regex("""\b(dibagi|bagi)\b"""), " / ")
            .replace(Regex("""\bpangkat\b"""), " ^ ")
            .replace(Regex("""\bkuadrat\b"""), " ^ 2 ")
            .replace(Regex("""\bkubik\b"""), " ^ 3 ")
            .replace(Regex("""\bakar\b"""), " sqrt ")
            .replace(Regex("""\bx\b"""), " * ")
            .replace(Regex("""(\d)\s*:\s*(\d)"""), "$1 / $2")

        // Jika pakai kata "jumlah 50 dan 25" atau "jumlahkan 10 dan 20"
        if (s.contains("jumlah")) {
            s = s.replace(Regex("""\b(jumlahkan|jumlah)\b"""), " ")
                .replace(Regex("""\b(dan|sama)\b"""), " + ")
        }

        // Buang karakter non-matematika yang tersisa
        s = s.replace("sqrt", "@")
            .replace(Regex("""[^0-9.+\-*/^()%@]"""), "")
            .replace("@", "sqrt")

        return s
    }

    private fun evaluateMath(expr: String): Double? {
        return try {
            val parser = ExprParser(expr)
            val result = parser.parse()
            if (parser.isFinished()) result else null
        } catch (_: Exception) {
            null
        }
    }

    private class ExprParser(private val s: String) {
        private var pos = 0

        fun isFinished(): Boolean = pos >= s.length

        fun parse(): Double = parseExpr()

        private fun parseExpr(): Double {
            var x = parseTerm()
            while (pos < s.length) {
                when (s[pos]) {
                    '+' -> {
                        pos++
                        x += parseTerm()
                    }
                    '-' -> {
                        pos++
                        x -= parseTerm()
                    }
                    else -> break
                }
            }
            return x
        }

        private fun parseTerm(): Double {
            var x = parseUnary()
            while (pos < s.length) {
                when (s[pos]) {
                    '*' -> {
                        pos++
                        x *= parseUnary()
                    }
                    '/' -> {
                        pos++
                        val divisor = parseUnary()
                        if (divisor == 0.0) return Double.POSITIVE_INFINITY
                        x /= divisor
                    }
                    '(' -> {
                        // Perkalian implisit: 2(3+4)
                        x *= parseUnary()
                    }
                    else -> {
                        if (s.startsWith("sqrt", pos)) {
                            x *= parseUnary()
                        } else {
                            break
                        }
                    }
                }
            }
            return x
        }

        private fun parseUnary(): Double {
            if (pos < s.length) {
                if (s[pos] == '+') {
                    pos++
                    return parseUnary()
                }
                if (s[pos] == '-') {
                    pos++
                    return -parseUnary()
                }
            }
            return parsePower()
        }

        private fun parsePower(): Double {
            val base = parsePostfix()
            if (pos < s.length && s[pos] == '^') {
                pos++
                val exp = parseUnary()
                return base.pow(exp)
            }
            return base
        }

        private fun parsePostfix(): Double {
            var x = parsePrimary()
            while (pos < s.length && s[pos] == '%') {
                pos++
                x /= 100.0
            }
            return x
        }

        private fun parsePrimary(): Double {
            if (s.startsWith("sqrt", pos)) {
                pos += 4
                val inner = parseUnary()
                return if (inner < 0.0) Double.NaN else sqrt(inner)
            }
            if (pos < s.length && s[pos] == '(') {
                pos++
                val x = parseExpr()
                if (pos < s.length && s[pos] == ')') {
                    pos++
                }
                return x
            }
            val start = pos
            var dotSeen = false
            while (pos < s.length) {
                val c = s[pos]
                if (c.isDigit()) {
                    pos++
                } else if (c == '.' && !dotSeen) {
                    dotSeen = true
                    pos++
                } else {
                    break
                }
            }
            if (start == pos) throw IllegalArgumentException("Angka tidak ditemukan")
            return s.substring(start, pos).toDouble()
        }
    }

    private fun plainNumberString(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }

    private fun formatId(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        val symbols = DecimalFormatSymbols(Locale("id", "ID")).apply {
            groupingSeparator = '.'
            decimalSeparator = ','
        }
        if (abs(value) < 1e15 && abs(value - value.roundToLong()) < 1e-9) {
            return DecimalFormat("#,##0", symbols).format(value.roundToLong())
        }
        val rounded = BigDecimal.valueOf(value)
            .setScale(4, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        return DecimalFormat("#,##0.####", symbols).format(rounded)
    }
}
