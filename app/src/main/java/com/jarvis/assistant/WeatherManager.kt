package com.jarvis.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

object WeatherManager {

    private const val TAG = "WeatherManager"
    private const val PREFS_NAME = "jarvis_weather_prefs"
    private const val KEY_JSON = "cached_json"
    private const val KEY_FETCHED_AT_MS = "cached_fetched_at_ms"
    private const val KEY_LAT = "cached_lat"
    private const val KEY_LON = "cached_lon"
    private const val KEY_LABEL = "cached_label"

    // Default koordinat perkiraan pusat Kota Subulussalam (bisa diganti sesuai kebutuhan)
    private const val DEFAULT_CITY_NAME = "Subulussalam"
    private const val DEFAULT_LAT = 2.6416
    private const val DEFAULT_LON = 98.0044

    // Aturan hemat baterai & kesegaran cache
    private const val CACHE_FRESH_MS = 30L * 60L * 1000L          // 30 menit (tidak fetch ulang)
    private const val PREFETCH_STALE_MS = 6L * 60L * 60L * 1000L  // 6 jam (prefetch khusus Wi-Fi)
    private const val CURRENT_VALID_MS = 90L * 60L * 1000L        // 90 menit (batas pakai blok 'current')
    private const val OFFLINE_MAX_AGE_MS = 48L * 60L * 60L * 1000L // 48 jam (batas usia cache offline)
    private const val MAX_LOCATION_AGE_MS = 24L * 60L * 60L * 1000L
    private const val SAME_CITY_RADIUS_METERS = 25_000f
    private const val CACHE_MOVE_INVALIDATE_METERS = 15_000f

    private const val CONNECT_TIMEOUT_MS = 5000
    private const val READ_TIMEOUT_MS = 6000

    private val isFetching = AtomicBoolean(false)

    // Regex deteksi perintah cuaca + toleransi salah dengar mic (mis. "cuara", "ujan")
    private val EXCLUDED_CONTEXT_REGEX = Regex(
        """\b(putar|play|lagu|musik|video|youtube|tiktok|tik tok|spotify|cari di|search|buka aplikasi|buka app|terjemah|translate|arti kata|baterai|batre|batrai|batere|hp panas|ponsel panas|cpu|mesin|kecerahan|brightness|layar)\b""",
        RegexOption.IGNORE_CASE
    )
    private val WEATHER_KEYWORD_REGEX = Regex(
        """\b(cuaca|cuara|chuaca|quaca|prakiraan|ramalan|hujan(?:nya)?|ujan(?:nya)?|gerimis|badai|petir|mendung|berawan|cerah|suhu(?:nya)?|temperatur|derajat|kelembapan|kelembaban|payung)\b""",
        RegexOption.IGNORE_CASE
    )
    private val FEEL_TEMP_REGEX = Regex(
        """\b(panas|dingin|gerah|sejuk)\b.*\b(hari ini|sekarang|besok|lusa|pagi|siang|sore|malam|nggak|gak|tidak|kah|ya)\b|\b(bakal|akan|apakah|gimana|bagaimana)\b.*\b(panas|dingin|gerah)\b""",
        RegexOption.IGNORE_CASE
    )

    private val RAIN_FOCUS_REGEX = Regex(
        """\b(hujan(?:nya)?|ujan(?:nya)?|gerimis|badai|petir|mendung|payung)\b""",
        RegexOption.IGNORE_CASE
    )
    private val TEMP_FOCUS_REGEX = Regex(
        """\b(suhu(?:nya)?|temperatur|derajat|panas|dingin|gerah|sejuk)\b""",
        RegexOption.IGNORE_CASE
    )

    private enum class TimePart(val label: String, val startHour: Int, val endHour: Int) {
        MORNING("pagi", 5, 10),
        NOON("siang", 11, 14),
        AFTERNOON("sore", 15, 18),
        NIGHT("malam", 19, 23)
    }

    private enum class QueryFocus { RAIN, TEMPERATURE, GENERAL }

    private data class CoordInfo(val lat: Double, val lon: Double, val label: String)

    private data class CachedWeather(
        val json: JSONObject,
        val fetchedAtMs: Long,
        val lat: Double,
        val lon: Double,
        val label: String
    )

    private data class ParsedQuery(
        val dayOffset: Int,
        val timePart: TimePart?,
        val focus: QueryFocus
    )

    private data class HourlyPoint(
        val timeKey: String,
        val dateStr: String,
        val hour: Int,
        val temp: Double?,
        val precipProb: Int?,
        val precipMm: Double?,
        val code: Int?
    )

    fun isWeatherCommand(rawText: String): Boolean {
        val lower = rawText.lowercase(Locale("id", "ID")).trim()
        if (lower.isEmpty()) return false
        if (EXCLUDED_CONTEXT_REGEX.containsMatchIn(lower)) return false
        return WEATHER_KEYWORD_REGEX.containsMatchIn(lower) ||
            FEEL_TEMP_REGEX.containsMatchIn(lower)
    }

    /**
     * Dipanggil sekali saat JarvisService aktif: hanya berjalan jika tersambung Wi-Fi
     * (unmetered) dan cache sudah lebih dari 6 jam. Aman untuk baterai & kuota.
     */
    fun prefetchIfStaleOnWifi(context: Context) {
        val appCtx = context.applicationContext
        if (!isWifiConnected(appCtx)) return

        val coords = resolveCoordinates(appCtx)
        val cache = loadCache(appCtx)
        val now = System.currentTimeMillis()
        val stale = cache == null ||
            (now - cache.fetchedAtMs) > PREFETCH_STALE_MS ||
            distanceMeters(cache.lat, cache.lon, coords.lat, coords.lon) > CACHE_MOVE_INVALIDATE_METERS
        if (!stale) return

        if (!isFetching.compareAndSet(false, true)) return
        Thread {
            try {
                val json = fetchFromOpenMeteo(coords.lat, coords.lon)
                if (json != null) {
                    saveCache(appCtx, json, coords, System.currentTimeMillis())
                    Log.d(TAG, "Prefetch cuaca Wi-Fi selesai untuk ${coords.label}.")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Prefetch cuaca dilewati: ${e.message}")
            } finally {
                isFetching.set(false)
            }
        }.apply {
            name = "JarvisWeatherPrefetch"
            isDaemon = true
            start()
        }
    }

    /**
     * Menjawab pertanyaan cuaca secara asinkron. Selalu mengembalikan kalimat siap baca TTS
     * lewat [onReply] (baik online maupun offline dari cache).
     */
    fun handleVoiceCommand(
        context: Context,
        rawText: String,
        onReply: (String) -> Unit
    ): Boolean {
        if (!isWeatherCommand(rawText)) return false

        val appCtx = context.applicationContext
        val honor = AssistantPersona.getHonorific(appCtx).lowercase(Locale("id", "ID"))
        val query = parseQuery(rawText)
        val coords = resolveCoordinates(appCtx)
        val cache = loadCache(appCtx)
        val now = System.currentTimeMillis()

        val movedFar = cache != null &&
            distanceMeters(cache.lat, cache.lon, coords.lat, coords.lon) > CACHE_MOVE_INVALIDATE_METERS
        val cacheIsFresh = cache != null && !movedFar && (now - cache.fetchedAtMs) <= CACHE_FRESH_MS

        // 1. Jika cache masih segar (< 30 menit), langsung jawab tanpa sentuh jaringan
        if (cacheIsFresh && cache != null) {
            onReply(buildSpeech(cache, query, honor, isOffline = false))
            return true
        }

        // 2. Jika tidak ada internet, langsung baca dari cache offline
        if (!isNetworkAvailable(appCtx)) {
            val reply = if (cache != null) {
                buildOfflineSpeech(cache, query, honor, now)
            } else {
                "Saat ini sedang offline dan belum ada data cuaca tersimpan untuk ${coords.label}, $honor."
            }
            onReply(reply)
            return true
        }

        // 3. Cegah request paralel ganda jika masih ada fetch yang berjalan
        if (!isFetching.compareAndSet(false, true)) {
            val reply = if (cache != null) {
                buildOfflineSpeech(cache, query, honor, now)
            } else {
                "Sedang mengambil data cuaca ${coords.label}, tunggu sebentar ya $honor."
            }
            onReply(reply)
            return true
        }

        Thread {
            try {
                val freshJson = fetchFromOpenMeteo(coords.lat, coords.lon)
                if (freshJson != null) {
                    val savedAt = System.currentTimeMillis()
                    saveCache(appCtx, freshJson, coords, savedAt)
                    val freshCache = CachedWeather(freshJson, savedAt, coords.lat, coords.lon, coords.label)
                    onReply(buildSpeech(freshCache, query, honor, isOffline = false))
                } else {
                    val fallback = if (cache != null) {
                        buildOfflineSpeech(cache, query, honor, System.currentTimeMillis())
                    } else {
                        "Maaf $honor, data cuaca ${coords.label} sedang tidak bisa diambil."
                    }
                    onReply(fallback)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gagal mengambil cuaca: ${e.message}")
                val fallback = if (cache != null) {
                    buildOfflineSpeech(cache, query, honor, System.currentTimeMillis())
                } else {
                    "Maaf $honor, gagal terhubung ke layanan cuaca."
                }
                onReply(fallback)
            } finally {
                isFetching.set(false)
            }
        }.apply {
            name = "JarvisWeatherFetch"
            isDaemon = true
            start()
        }
        return true
    }

    private fun parseQuery(rawText: String): ParsedQuery {
        val lower = rawText.lowercase(Locale("id", "ID"))

        val dayOffset = when {
            lower.contains("lusa") -> 2
            lower.contains("besok") || lower.contains("esok") -> 1
            else -> 0
        }

        val timePart = when {
            Regex("""\bpagi\b""").containsMatchIn(lower) -> TimePart.MORNING
            Regex("""\bsiang\b""").containsMatchIn(lower) -> TimePart.NOON
            Regex("""\bsore\b""").containsMatchIn(lower) -> TimePart.AFTERNOON
            Regex("""\bmalam\b""").containsMatchIn(lower) -> TimePart.NIGHT
            else -> null
        }

        val focus = when {
            RAIN_FOCUS_REGEX.containsMatchIn(lower) -> QueryFocus.RAIN
            TEMP_FOCUS_REGEX.containsMatchIn(lower) -> QueryFocus.TEMPERATURE
            else -> QueryFocus.GENERAL
        }

        return ParsedQuery(dayOffset, timePart, focus)
    }

    private fun fetchFromOpenMeteo(lat: Double, lon: Double): JSONObject? {
        val latStr = String.format(Locale.US, "%.4f", lat)
        val lonStr = String.format(Locale.US, "%.4f", lon)
        val urlStr = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$latStr&longitude=$lonStr" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code" +
            "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum" +
            "&timezone=auto&forecast_days=3"

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "JarvisAssistant-Android/1.0")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "HTTP Open-Meteo tidak OK: $code")
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (body.isBlank()) null else JSONObject(body)
        } finally {
            conn?.disconnect()
        }
    }

    private fun buildOfflineSpeech(
        cache: CachedWeather,
        query: ParsedQuery,
        honor: String,
        nowMs: Long
    ): String {
        val ageMs = (nowMs - cache.fetchedAtMs).coerceAtLeast(0L)
        if (ageMs > OFFLINE_MAX_AGE_MS) {
            return "Saat ini sedang offline, $honor, dan data cuaca tersimpan dari ${formatCacheAge(cache.fetchedAtMs, nowMs)} sudah terlalu lama."
        }
        return buildSpeech(cache, query, honor, isOffline = true)
    }

    private fun buildSpeech(
        cache: CachedWeather,
        query: ParsedQuery,
        honor: String,
        isOffline: Boolean
    ): String {
        val nowCal = Calendar.getInstance()
        val nowMs = nowCal.timeInMillis
        val currentHour = nowCal.get(Calendar.HOUR_OF_DAY)
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        val targetCal = (nowCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, query.dayOffset)
        }
        val targetDate = dateFmt.format(targetCal.time)
        val dayLabel = when (query.dayOffset) {
            0 -> if (query.timePart != null) "${query.timePart.label} ini" else "hari ini"
            1 -> if (query.timePart != null) "besok ${query.timePart.label}" else "besok"
            else -> if (query.timePart != null) "lusa ${query.timePart.label}" else "lusa"
        }

        val hourlyList = parseHourly(cache.json).filter { it.dateStr == targetDate }
        if (hourlyList.isEmpty()) {
            return if (isOffline) {
                "Sedang offline, $honor. Data cuaca tersimpan belum mencakup $dayLabel."
            } else {
                "Maaf $honor, prakiraan cuaca untuk $dayLabel belum tersedia."
            }
        }

        val scopedHours = when {
            query.timePart != null -> hourlyList.filter {
                it.hour in query.timePart.startHour..query.timePart.endHour
            }.ifEmpty { hourlyList }
            query.dayOffset == 0 -> hourlyList.filter { it.hour >= currentHour }.ifEmpty { hourlyList }
            else -> hourlyList
        }

        val dailyIndex = findDailyIndex(cache.json, targetDate)
        val dailyObj = cache.json.optJSONObject("daily")
        val dayMaxTemp = dailyObj?.optJSONArray("temperature_2m_max").doubleOrNull(dailyIndex)
        val dayMinTemp = dailyObj?.optJSONArray("temperature_2m_min").doubleOrNull(dailyIndex)

        val useCurrentBlock = query.dayOffset == 0 &&
            (nowMs - cache.fetchedAtMs) <= CURRENT_VALID_MS
        val currentObj = if (useCurrentBlock) cache.json.optJSONObject("current") else null
        val fallbackHourSlot = hourlyList.firstOrNull { it.hour == currentHour } ?: scopedHours.first()

        val nowTemp = currentObj?.optDouble("temperature_2m")?.takeIf { it.isFinite() }
            ?: fallbackHourSlot.temp
        val nowFeelsLike = currentObj?.optDouble("apparent_temperature")?.takeIf { it.isFinite() }
        val nowHumidity = currentObj?.optInt("relative_humidity_2m", -1)?.takeIf { it >= 0 }
        val nowPrecip = currentObj?.optDouble("precipitation")?.takeIf { it.isFinite() }
            ?: fallbackHourSlot.precipMm
        val nowCode = currentObj?.optInt("weather_code", -1)?.takeIf { it >= 0 }
            ?: fallbackHourSlot.code

        val maxProb = scopedHours.mapNotNull { it.precipProb }.maxOrNull() ?: 0
        val peakRainSlot = scopedHours.maxByOrNull { it.precipProb ?: -1 }
        val firstRainSlot = scopedHours.firstOrNull {
            (it.precipProb ?: 0) >= 50 || isRainCode(it.code) || (it.precipMm ?: 0.0) >= 0.3
        }
        val hasRainCodeInScope = scopedHours.any { isRainCode(it.code) }
        val isRainingNow = query.dayOffset == 0 &&
            query.timePart == null &&
            (isRainCode(nowCode) || (nowPrecip ?: 0.0) >= 0.2)

        val scopeMinTemp = scopedHours.mapNotNull { it.temp }.minOrNull() ?: dayMinTemp
        val scopeMaxTemp = scopedHours.mapNotNull { it.temp }.maxOrNull() ?: dayMaxTemp

        val prefix = if (isOffline) {
            "Sedang offline. Menurut data tersimpan ${formatCacheAge(cache.fetchedAtMs, nowMs)}, "
        } else {
            ""
        }

        val body = when (query.focus) {
            QueryFocus.RAIN -> {
                when {
                    isRainingNow -> {
                        val desc = describeCode(nowCode)
                        val tempPart = nowTemp?.let { " Suhu saat ini ${it.roundToInt()} derajat." }.orEmpty()
                        "saat ini di ${cache.label} sedang $desc. Sisa hari ini peluang hujan masih sampai $maxProb persen.$tempPart"
                    }
                    firstRainSlot != null || maxProb >= 50 || hasRainCodeInScope -> {
                        val whenSlot = firstRainSlot ?: peakRainSlot
                        val timeText = whenSlot?.let { " sekitar jam ${formatHourSpeech(it.hour)}" }.orEmpty()
                        val rainKind = describeCode(whenSlot?.code).takeIf { isRainCode(whenSlot?.code) } ?: "hujan"
                        val tempPart = if (query.dayOffset == 0 && query.timePart == null && nowTemp != null) {
                            " Suhu sekarang ${nowTemp.roundToInt()} derajat."
                        } else {
                            ""
                        }
                        "di ${cache.label} $dayLabel berpeluang $rainKind sekitar $maxProb persen, terutama$timeText.$tempPart"
                    }
                    maxProb >= 30 -> {
                        val peakTime = peakRainSlot?.let { " sekitar jam ${formatHourSpeech(it.hour)}" }.orEmpty()
                        "di ${cache.label} $dayLabel peluang hujannya kecil, sekitar $maxProb persen$peakTime. Cuaca cenderung ${describeCode(peakRainSlot?.code ?: nowCode)}."
                    }
                    else -> {
                        val cond = describeCode(if (query.dayOffset == 0 && query.timePart == null) nowCode else scopedHours.first().code)
                        "di ${cache.label} $dayLabel diperkirakan tidak hujan. Kondisi cenderung $cond dengan peluang hujan hanya $maxProb persen."
                    }
                }
            }

            QueryFocus.TEMPERATURE -> {
                if (query.dayOffset == 0 && query.timePart == null && nowTemp != null) {
                    val feelsPart = nowFeelsLike?.let { ", terasa seperti ${it.roundToInt()} derajat" }.orEmpty()
                    val rangePart = if (dayMinTemp != null && dayMaxTemp != null) {
                        " Kisaran hari ini antara ${dayMinTemp.roundToInt()} sampai ${dayMaxTemp.roundToInt()} derajat."
                    } else {
                        ""
                    }
                    "suhu di ${cache.label} sekarang ${nowTemp.roundToInt()} derajat Celsius$feelsPart.$rangePart"
                } else if (scopeMinTemp != null && scopeMaxTemp != null) {
                    "suhu di ${cache.label} $dayLabel diperkirakan antara ${scopeMinTemp.roundToInt()} sampai ${scopeMaxTemp.roundToInt()} derajat Celsius."
                } else {
                    "data suhu di ${cache.label} $dayLabel belum lengkap."
                }
            }

            QueryFocus.GENERAL -> {
                if (query.dayOffset == 0 && query.timePart == null) {
                    val desc = describeCode(nowCode)
                    val tempPart = nowTemp?.let { ", suhu ${it.roundToInt()} derajat" }.orEmpty()
                    val humPart = nowHumidity?.let { ", kelembapan $it persen" }.orEmpty()
                    val rangePart = if (dayMinTemp != null && dayMaxTemp != null) {
                        " Kisaran hari ini ${dayMinTemp.roundToInt()} sampai ${dayMaxTemp.roundToInt()} derajat"
                    } else {
                        ""
                    }
                    val rainPart = when {
                        isRainingNow -> ", dan saat ini masih berpeluang hujan hingga $maxProb persen."
                        maxProb >= 50 -> {
                            val peakTime = peakRainSlot?.let { " sekitar jam ${formatHourSpeech(it.hour)}" }.orEmpty()
                            ", dengan peluang hujan hingga $maxProb persen$peakTime."
                        }
                        else -> ", peluang hujan rendah sekitar $maxProb persen."
                    }
                    "cuaca di ${cache.label} saat ini $desc$tempPart$humPart.$rangePart$rainPart"
                } else {
                    val repSlot = scopedHours[scopedHours.size / 2]
                    val desc = describeCode(if (maxProb >= 50 && peakRainSlot != null) peakRainSlot.code else repSlot.code)
                    val rangePart = if (scopeMinTemp != null && scopeMaxTemp != null) {
                        " Suhu antara ${scopeMinTemp.roundToInt()} sampai ${scopeMaxTemp.roundToInt()} derajat"
                    } else {
                        ""
                    }
                    val rainPart = if (maxProb >= 50) {
                        ", dengan peluang hujan sekitar $maxProb persen."
                    } else {
                        ", peluang hujan rendah sekitar $maxProb persen."
                    }
                    "prakiraan cuaca di ${cache.label} $dayLabel cenderung $desc.$rangePart$rainPart"
                }
            }
        }

        val finalSentence = if (prefix.isEmpty()) {
            body.replaceFirstChar { it.uppercaseChar() }
        } else {
            prefix + body
        }
        return "$finalSentence Baik, $honor."
    }

    private fun parseHourly(root: JSONObject): List<HourlyPoint> {
        val hourly = root.optJSONObject("hourly") ?: return emptyList()
        val times = hourly.optJSONArray("time") ?: return emptyList()
        val temps = hourly.optJSONArray("temperature_2m")
        val probs = hourly.optJSONArray("precipitation_probability")
        val precips = hourly.optJSONArray("precipitation")
        val codes = hourly.optJSONArray("weather_code")

        val list = ArrayList<HourlyPoint>(times.length())
        for (i in 0 until times.length()) {
            val t = times.optString(i, "")
            if (t.length < 13) continue
            val datePart = t.substring(0, 10)
            val hourPart = t.substring(11, 13).toIntOrNull() ?: continue
            list.add(
                HourlyPoint(
                    timeKey = t,
                    dateStr = datePart,
                    hour = hourPart,
                    temp = temps.doubleOrNull(i),
                    precipProb = probs.intOrNull(i),
                    precipMm = precips.doubleOrNull(i),
                    code = codes.intOrNull(i)
                )
            )
        }
        return list
    }

    private fun findDailyIndex(root: JSONObject, targetDate: String): Int {
        val times = root.optJSONObject("daily")?.optJSONArray("time") ?: return -1
        for (i in 0 until times.length()) {
            if (times.optString(i) == targetDate) return i
        }
        return -1
    }

    private fun isRainCode(code: Int?): Boolean {
        return when (code) {
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99 -> true
            else -> false
        }
    }

    private fun describeCode(code: Int?): String {
        return when (code) {
            0 -> "cerah"
            1 -> "cerah berawan"
            2 -> "berawan sebagian"
            3 -> "berawan tebal"
            45, 48 -> "berkabut"
            51, 53, 55 -> "gerimis"
            56, 57 -> "gerimis dingin"
            61 -> "hujan ringan"
            63 -> "hujan sedang"
            65 -> "hujan lebat"
            66, 67 -> "hujan dingin"
            71, 73, 75, 77 -> "bersalju"
            80 -> "hujan lokal ringan"
            81 -> "hujan lokal sedang"
            82 -> "hujan lokal lebat"
            85, 86 -> "hujan salju"
            95 -> "hujan petir"
            96, 99 -> "badai petir"
            else -> "berawan"
        }
    }

    private fun formatHourSpeech(hour: Int): String {
        return when (hour) {
            0 -> "12 malam"
            in 1..3 -> "$hour dini hari"
            in 4..10 -> "$hour pagi"
            11 -> "11 siang"
            12 -> "12 siang"
            in 13..14 -> "${hour - 12} siang"
            in 15..18 -> "${hour - 12} sore"
            else -> "${hour - 12} malam"
        }
    }

    private fun formatCacheAge(fetchedAtMs: Long, nowMs: Long): String {
        val diffMin = ((nowMs - fetchedAtMs) / 60_000L).coerceAtLeast(0L)
        return when {
            diffMin < 2L -> "baru saja"
            diffMin < 60L -> "$diffMin menit lalu"
            diffMin < 24L * 60L -> {
                val fmt = SimpleDateFormat("HH.mm", Locale.US)
                val sameDay = SimpleDateFormat("yyyy-MM-dd", Locale.US).let {
                    it.format(fetchedAtMs) == it.format(nowMs)
                }
                if (sameDay) "pukul ${fmt.format(fetchedAtMs)}" else "${diffMin / 60L} jam lalu"
            }
            else -> "${diffMin / (24L * 60L)} hari lalu"
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveCoordinates(context: Context): CoordInfo {
        val hasFine = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (hasFine || hasCoarse) {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                val candidates = listOf(
                    LocationManager.PASSIVE_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.GPS_PROVIDER
                ).mapNotNull { provider ->
                    try {
                        lm.getLastKnownLocation(provider)
                    } catch (_: Exception) {
                        null
                    }
                }
                val now = System.currentTimeMillis()
                val best = candidates
                    .filter { (now - it.time) <= MAX_LOCATION_AGE_MS }
                    .maxByOrNull { it.time }

                if (best != null) {
                    val dist = distanceMeters(best.latitude, best.longitude, DEFAULT_LAT, DEFAULT_LON)
                    val label = if (dist <= SAME_CITY_RADIUS_METERS) DEFAULT_CITY_NAME else "lokasimu"
                    return CoordInfo(best.latitude, best.longitude, label)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Lokasi pasif tidak terbaca: ${e.message}")
            }
        }

        // Fallback tanpa menyalakan GPS
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedLat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull()
        val savedLon = prefs.getString(KEY_LON, null)?.toDoubleOrNull()
        val savedLabel = prefs.getString(KEY_LABEL, null)
        if (savedLat != null && savedLon != null && !savedLabel.isNullOrBlank()) {
            return CoordInfo(savedLat, savedLon, savedLabel)
        }
        return CoordInfo(DEFAULT_LAT, DEFAULT_LON, DEFAULT_CITY_NAME)
    }

    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0]
    }

    private fun saveCache(context: Context, json: JSONObject, coords: CoordInfo, savedAtMs: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_JSON, json.toString())
            .putLong(KEY_FETCHED_AT_MS, savedAtMs)
            .putString(KEY_LAT, coords.lat.toString())
            .putString(KEY_LON, coords.lon.toString())
            .putString(KEY_LABEL, coords.label)
            .apply()
    }

    private fun loadCache(context: Context): CachedWeather? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_JSON, null) ?: return null
        val fetchedAt = prefs.getLong(KEY_FETCHED_AT_MS, 0L)
        if (fetchedAt <= 0L) return null
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: DEFAULT_LAT
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull() ?: DEFAULT_LON
        val label = prefs.getString(KEY_LABEL, null) ?: DEFAULT_CITY_NAME
        return try {
            CachedWeather(JSONObject(raw), fetchedAt, lat, lon, label)
        } catch (_: Exception) {
            null
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.isConnected == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isWifiConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.let {
                    it.isConnected && it.type == ConnectivityManager.TYPE_WIFI
                } == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun JSONArray?.doubleOrNull(index: Int): Double? {
        if (this == null || index < 0 || index >= length() || isNull(index)) return null
        return optDouble(index).takeIf { it.isFinite() }
    }

    private fun JSONArray?.intOrNull(index: Int): Int? {
        if (this == null || index < 0 || index >= length() || isNull(index)) return null
        return optInt(index)
    }
}
