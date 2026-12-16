package com.jarvis.assistant

import android.content.Context
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object VoicePrintManager {

    const val SAMPLE_RATE = 16000
    private const val FFT_SIZE = 512
    private const val HOP_SIZE = 256
    private const val NUM_MEL = 26
    private const val NUM_MFCC = 13
    private const val MIN_VOICED_FRAMES = 10

    private const val PREFS_NAME = "jarvis_prefs"
    const val KEY_ENABLED = "voice_lock_enabled"
    const val KEY_THRESHOLD = "voice_lock_threshold"
    const val KEY_PIPE_STATUS = "voice_lock_pipe_status"
    private const val KEY_MFCC_MEAN = "vl_mfcc_mean"
    private const val KEY_MEDIAN_F0 = "vl_median_f0"
    private const val KEY_CENTROID_HZ = "vl_centroid_hz"
    private const val KEY_SAMPLES_COUNT = "vl_samples_count"

    const val THRESHOLD_LOOSE = 58
    const val THRESHOLD_NORMAL = 68
    const val THRESHOLD_STRICT = 78

    data class VoiceProfile(
        val mfccMean: DoubleArray,
        val medianF0: Double,
        val centroidHz: Double
    )

    data class MatchResult(
        val score: Int,
        val cepstralScore: Int,
        val cosineScore: Int,
        val pitchScore: Int,
        val centroidScore: Int
    )

    private val melFilterbank: Array<DoubleArray> by lazy { buildMelFilterbank() }
    private val hammingWindow: DoubleArray by lazy {
        DoubleArray(FFT_SIZE) { i -> 0.54 - 0.46 * cos(2.0 * PI * i / (FFT_SIZE - 1)) }
    }

    fun extractProfile(pcm: ShortArray): VoiceProfile? {
        if (pcm.size < FFT_SIZE * 4) return null

        // Konversi ke float ternormalisasi [-1.0, 1.0]
        val samples = DoubleArray(pcm.size) { pcm[it] / 32768.0 }

        // Cari energi frame maksimum untuk ambang VAD (buang bagian hening)
        val frameRmsList = ArrayList<Double>()
        var offset = 0
        while (offset + FFT_SIZE <= samples.size) {
            var sumSq = 0.0
            for (i in 0 until FFT_SIZE) {
                val v = samples[offset + i]
                sumSq += v * v
            }
            frameRmsList.add(sqrt(sumSq / FFT_SIZE))
            offset += HOP_SIZE
        }
        val maxRms = frameRmsList.maxOrNull() ?: 0.0
        if (maxRms < 0.015) return null // Terlalu hening
        val vadThreshold = max(0.014, maxRms * 0.22)

        val mfccSum = DoubleArray(NUM_MFCC)
        val f0Values = ArrayList<Double>()
        var centroidSum = 0.0
        var voicedFrames = 0

        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)
        val numBins = FFT_SIZE / 2 + 1
        val power = DoubleArray(numBins)
        val logMel = DoubleArray(NUM_MEL)
        val rawFrame = DoubleArray(FFT_SIZE)
        val dctScale = sqrt(2.0 / NUM_MEL)

        var frameIdx = 0
        offset = 0
        while (offset + FFT_SIZE <= samples.size) {
            val rms = frameRmsList[frameIdx]
            frameIdx++
            if (rms >= vadThreshold) {
                // Salin frame mentah (tanpa pre-emphasis) untuk estimasi pitch/F0
                for (i in 0 until FFT_SIZE) {
                    rawFrame[i] = samples[offset + i]
                }

                // Pre-emphasis + Hamming window untuk MFCC & centroid
                real[0] = rawFrame[0] * hammingWindow[0]
                imag[0] = 0.0
                for (i in 1 until FFT_SIZE) {
                    real[i] = (rawFrame[i] - 0.97 * rawFrame[i - 1]) * hammingWindow[i]
                    imag[i] = 0.0
                }

                fft(real, imag)

                var magSum = 0.0
                var freqMagSum = 0.0
                val binHz = SAMPLE_RATE.toDouble() / FFT_SIZE
                for (k in 0 until numBins) {
                    val p = (real[k] * real[k] + imag[k] * imag[k]) / FFT_SIZE
                    power[k] = p
                    if (k > 0) {
                        val mag = sqrt(p)
                        magSum += mag
                        freqMagSum += (k * binHz) * mag
                    }
                }
                if (magSum > 1e-10) {
                    centroidSum += (freqMagSum / magSum)
                }

                // Energi Mel filterbank dalam skala logaritma
                for (m in 0 until NUM_MEL) {
                    val filter = melFilterbank[m]
                    var energy = 0.0
                    for (k in 0 until numBins) {
                        val w = filter[k]
                        if (w > 0.0) {
                            energy += w * power[k]
                        }
                    }
                    logMel[m] = ln(max(energy, 1e-10))
                }

                // DCT-II untuk koefisien MFCC c1..c13 (c0 diabaikan agar tahan perubahan volume)
                for (c in 1..NUM_MFCC) {
                    var sum = 0.0
                    for (m in 0 until NUM_MEL) {
                        sum += logMel[m] * cos(PI * c * (m + 0.5) / NUM_MEL)
                    }
                    mfccSum[c - 1] += sum * dctScale
                }

                // Estimasi nada dasar (F0) menggunakan autokorelasi ternormalisasi
                val f0 = estimatePitchHz(rawFrame)
                if (f0 > 0.0) {
                    f0Values.add(f0)
                }

                voicedFrames++
            }
            offset += HOP_SIZE
        }

        if (voicedFrames < MIN_VOICED_FRAMES) return null

        val mfccMean = DoubleArray(NUM_MFCC) { mfccSum[it] / voicedFrames }
        val medianF0 = median(f0Values)
        val meanCentroid = centroidSum / voicedFrames
        if (mfccMean.any { !it.isFinite() } || !meanCentroid.isFinite()) return null

        return VoiceProfile(mfccMean, medianF0, meanCentroid)
    }

    fun mergeProfiles(profiles: List<VoiceProfile>): VoiceProfile? {
        if (profiles.isEmpty()) return null
        val mfccMean = DoubleArray(NUM_MFCC)
        for (p in profiles) {
            if (p.mfccMean.size != NUM_MFCC) return null
            for (i in 0 until NUM_MFCC) {
                mfccMean[i] += p.mfccMean[i]
            }
        }
        for (i in 0 until NUM_MFCC) {
            mfccMean[i] = mfccMean[i] / profiles.size.toDouble()
        }
        val validF0 = profiles.map { it.medianF0 }.filter { it > 0.0 }
        val mergedF0 = median(validF0)
        val mergedCentroid = profiles.map { it.centroidHz }.average()
        return VoiceProfile(mfccMean, mergedF0, mergedCentroid)
    }

    fun compareProfiles(owner: VoiceProfile, test: VoiceProfile): MatchResult {
        // 1. Jarak cepstral RMS (bebas pengaruh volume)
        var sqDiff = 0.0
        for (i in 0 until NUM_MFCC) {
            val d = owner.mfccMean[i] - test.mfccMean[i]
            sqDiff += d * d
        }
        val rmsCepDist = sqrt(sqDiff / NUM_MFCC)
        val cepstral = exp(-(rmsCepDist * rmsCepDist) / 14.0).coerceIn(0.0, 1.0)

        // 2. Cosine similarity MFCC
        val rawCos = cosineSimilarity(owner.mfccMean, test.mfccMean).coerceIn(-1.0, 1.0)
        val cosNorm = ((rawCos - 0.5) / 0.5).coerceIn(0.0, 1.0)

        // 3. Kemiripan nada dasar (F0) dalam satuan semitone
        val hasPitch = owner.medianF0 > 0.0 && test.medianF0 > 0.0
        val pitch = if (hasPitch) {
            val semitones = abs(12.0 * log2(test.medianF0 / owner.medianF0))
            (1.0 - (semitones / 10.0)).coerceIn(0.0, 1.0)
        } else {
            0.0
        }

        // 4. Kemiripan kecerahan suara (spectral centroid)
        val relCentroidDiff = abs(test.centroidHz - owner.centroidHz) / max(owner.centroidHz, 200.0)
        val centroid = (1.0 - (relCentroidDiff / 0.8)).coerceIn(0.0, 1.0)

        val finalFraction = if (hasPitch) {
            (cepstral * 0.45) + (cosNorm * 0.25) + (pitch * 0.20) + (centroid * 0.10)
        } else {
            (cepstral * 0.55) + (cosNorm * 0.30) + (centroid * 0.15)
        }

        return MatchResult(
            score = (finalFraction * 100.0).toInt().coerceIn(0, 100),
            cepstralScore = (cepstral * 100.0).toInt(),
            cosineScore = (cosNorm * 100.0).toInt(),
            pitchScore = (pitch * 100.0).toInt(),
            centroidScore = (centroid * 100.0).toInt()
        )
    }

    fun saveOwnerProfile(context: Context, profile: VoiceProfile, sampleCount: Int) {
        val serializedMfcc = profile.mfccMean.joinToString(",")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MFCC_MEAN, serializedMfcc)
            .putFloat(KEY_MEDIAN_F0, profile.medianF0.toFloat())
            .putFloat(KEY_CENTROID_HZ, profile.centroidHz.toFloat())
            .putInt(KEY_SAMPLES_COUNT, sampleCount)
            .apply()
    }

    fun loadOwnerProfile(context: Context): VoiceProfile? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMfcc = prefs.getString(KEY_MFCC_MEAN, null) ?: return null
        val values = rawMfcc.split(",").mapNotNull { it.toDoubleOrNull() }
        if (values.size != NUM_MFCC) return null
        val f0 = prefs.getFloat(KEY_MEDIAN_F0, 0f).toDouble()
        val centroid = prefs.getFloat(KEY_CENTROID_HZ, 0f).toDouble()
        return VoiceProfile(values.toDoubleArray(), f0, centroid)
    }

    fun clearOwnerProfile(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_MFCC_MEAN)
            .remove(KEY_MEDIAN_F0)
            .remove(KEY_CENTROID_HZ)
            .remove(KEY_SAMPLES_COUNT)
            .putBoolean(KEY_ENABLED, false)
            .putString(KEY_PIPE_STATUS, "off")
            .apply()
    }

    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLED, false) && loadOwnerProfile(context) != null
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun getThreshold(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THRESHOLD, THRESHOLD_NORMAL)
    }

    fun setThreshold(context: Context, threshold: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THRESHOLD, threshold)
            .apply()
    }

    fun getPipeStatus(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PIPE_STATUS, "off") ?: "off"
    }

    fun setPipeStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PIPE_STATUS, status)
            .apply()
    }

    private fun estimatePitchHz(frame: DoubleArray): Double {
        val n = frame.size
        var mean = 0.0
        for (i in 0 until n) mean += frame[i]
        mean /= n

        val centered = DoubleArray(n) { frame[it] - mean }
        val minLag = SAMPLE_RATE / 400 // 40 (400 Hz)
        val maxLag = SAMPLE_RATE / 65  // 246 (65 Hz)

        var bestLag = -1
        var bestCorr = 0.0

        for (lag in minLag..maxLag) {
            val len = n - lag
            var sumProd = 0.0
            var e1 = 0.0
            var e2 = 0.0
            for (i in 0 until len) {
                val a = centered[i]
                val b = centered[i + lag]
                sumProd += a * b
                e1 += a * a
                e2 += b * b
            }
            val denom = sqrt(e1 * e2)
            if (denom > 1e-8) {
                val corr = sumProd / denom
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
        }

        return if (bestCorr >= 0.45 && bestLag > 0) {
            SAMPLE_RATE.toDouble() / bestLag
        } else {
            0.0
        }
    }

    private fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA * normB)
        return if (denom > 1e-10) dot / denom else 0.0
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildMelFilterbank(): Array<DoubleArray> {
        val numBins = FFT_SIZE / 2 + 1
        val minMel = hzToMel(80.0)
        val maxMel = hzToMel(7600.0)
        val numPoints = NUM_MEL + 2
        val bins = IntArray(numPoints)
        for (i in 0 until numPoints) {
            val mel = minMel + (maxMel - minMel) * i / (numPoints - 1)
            val hz = melToHz(mel)
            bins[i] = floor((FFT_SIZE + 1) * hz / SAMPLE_RATE).toInt().coerceIn(0, FFT_SIZE / 2)
        }

        val bank = Array(NUM_MEL) { DoubleArray(numBins) }
        for (m in 0 until NUM_MEL) {
            val left = bins[m]
            val center = bins[m + 1]
            val right = bins[m + 2]
            if (center > left) {
                for (k in left until center) {
                    bank[m][k] = (k - left).toDouble() / (center - left)
                }
            }
            if (right > center) {
                for (k in center until right) {
                    bank[m][k] = (right - k).toDouble() / (right - center)
                }
            }
        }
        return bank
    }

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val uRe = real[i + k]
                    val uIm = imag[i + k]
                    val vRe = real[i + k + half] * wRe - imag[i + k + half] * wIm
                    val vIm = real[i + k + half] * wIm + imag[i + k + half] * wRe
                    real[i + k] = uRe + vRe
                    imag[i + k] = uIm + vIm
                    real[i + k + half] = uRe - vRe
                    imag[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
