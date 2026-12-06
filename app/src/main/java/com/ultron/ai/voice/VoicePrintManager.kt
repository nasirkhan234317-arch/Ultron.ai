package com.ultron.ai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.ultron.ai.model.VoiceVerifyResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin On-Device Biometric Voiceprint & Speaker Verification Engine.
 * Extracts 16 Log-Mel spectral filterbank features + autocorrelation fundamental pitch (F0)
 * + 8-segment wake-phrase temporal contour so Ultron wakes up ONLY for the enrolled owner's voice.
 */
class VoicePrintManager(private val context: Context) {

    data class VoiceSampleFeature(
        val timbreVector: DoubleArray,
        val medianPitchHz: Double,
        val contourVector: DoubleArray
    )

    private data class StoredVoiceProfile(
        val samples: List<VoiceSampleFeature>,
        val meanTimbre: DoubleArray,
        val meanPitchHz: Double,
        val meanContour: DoubleArray
    )

    private val gson = Gson()
    private val profileFile = File(context.filesDir, "ultron_voiceprint_v2.json")
    private val lock = Any()

    private var profile: StoredVoiceProfile? = null
    private val pendingEnrollSamples = mutableListOf<VoiceSampleFeature>()

    // Precomputed Mel filterbank matrix [MEL_BANDS][FFT_SIZE / 2]
    private val melFilters: Array<DoubleArray> = buildMelFilterBank()

    init {
        loadFromDisk()
    }

    fun isEnrolled(): Boolean = synchronized(lock) { profile != null }

    fun enrolledSampleCount(): Int = synchronized(lock) {
        profile?.samples?.size ?: pendingEnrollSamples.size
    }

    fun pendingSampleCount(): Int = synchronized(lock) { pendingEnrollSamples.size }

    fun resetEnrollment() = synchronized(lock) {
        pendingEnrollSamples.clear()
        profile = null
        if (profileFile.exists()) profileFile.delete()
    }

    /**
     * Records a short 16kHz PCM audio clip directly from the phone microphone for enrollment or testing.
     */
    @SuppressLint("MissingPermission")
    suspend fun recordClip(durationMs: Long = 2100L, onLevel: ((Float) -> Unit)? = null): ShortArray? =
        withContext(Dispatchers.IO) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return@withContext null
            }

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return@withContext null

            val totalSamples = ((SAMPLE_RATE * durationMs) / 1000L).toInt()
            val output = ShortArray(totalSamples)
            val chunk = ShortArray(512)

            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf * 2, 4096)
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext null
            }

            var written = 0
            try {
                recorder.startRecording()
                while (written < totalSamples) {
                    val toRead = min(chunk.size, totalSamples - written)
                    val n = recorder.read(chunk, 0, toRead)
                    if (n <= 0) break
                    System.arraycopy(chunk, 0, output, written, n)
                    written += n

                    if (onLevel != null) {
                        var sumSq = 0.0
                        for (i in 0 until n) {
                            val v = chunk[i] / 32768.0
                            sumSq += v * v
                        }
                        val rms = sqrt(sumSq / n).toFloat()
                        onLevel((rms * 6.5f).coerceIn(0f, 1f))
                    }
                }
            } catch (_: Exception) {
                return@withContext null
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
            }

            if (written < SAMPLE_RATE / 4) null else output.copyOf(written)
        }

    /**
     * Adds one enrollment sample ("Hey Ultron"). Once 3 valid samples are collected,
     * builds and saves the owner's persistent biometric voiceprint profile.
     */
    fun addEnrollmentSample(pcm: ShortArray): Pair<Boolean, String> = synchronized(lock) {
        val feature = extractFeatures(pcm)
            ?: return false to "Awaaz bahut dheemi thi. Thoda saaf aur pass se 'Hey Ultron' bolo."

        pendingEnrollSamples.add(feature)
        val count = pendingEnrollSamples.size

        if (count >= REQUIRED_SAMPLES) {
            val meanTimbre = averageNormalized(pendingEnrollSamples.map { it.timbreVector })
            val meanContour = averageNormalized(pendingEnrollSamples.map { it.contourVector })
            val validPitches = pendingEnrollSamples.map { it.medianPitchHz }.filter { it > 65.0 }
            val meanPitch = if (validPitches.isNotEmpty()) validPitches.average() else 140.0

            profile = StoredVoiceProfile(
                samples = pendingEnrollSamples.toList(),
                meanTimbre = meanTimbre,
                meanPitchHz = meanPitch,
                meanContour = meanContour
            )
            saveToDiskLocked()
            pendingEnrollSamples.clear()
            true to "Voice Biometric Enrollment complete! Ab Ultron sirf aapki awaaz se wake up hoga."
        } else {
            true to "Sample $count/$REQUIRED_SAMPLES recorded! Ek baar aur 'Hey Ultron' bolo."
        }
    }

    /**
     * Verifies a captured utterance against the enrolled owner's voiceprint.
     */
    fun verifyOwner(pcm: ShortArray, thresholdPercent: Int): VoiceVerifyResult = synchronized(lock) {
        val stored = profile
            ?: return VoiceVerifyResult(
                matched = false,
                speakerScore = 0,
                pitchScore = 0,
                phraseScore = 0,
                combinedScore = 0,
                reason = "No voiceprint enrolled"
            )

        val candidate = extractFeatures(pcm)
            ?: return VoiceVerifyResult(
                matched = false,
                speakerScore = 0,
                pitchScore = 0,
                phraseScore = 0,
                combinedScore = 0,
                reason = "Voice too quiet or short"
            )

        // 1. Speaker spectral timbre match (mean profile + best individual sample)
        val meanTimbreCos = cosineSimilarity(candidate.timbreVector, stored.meanTimbre)
        val bestSampleCos = stored.samples.maxOf { cosineSimilarity(candidate.timbreVector, it.timbreVector) }
        val timbreRaw = (0.55 * meanTimbreCos + 0.45 * bestSampleCos).coerceIn(0.0, 1.0)
        // Map typical voice cosine range [0.55..0.99] smoothly into [0..100]
        val speakerScore = (((timbreRaw - 0.45) / 0.52) * 100.0).toInt().coerceIn(0, 100)

        // 2. Fundamental vocal pitch (F0) similarity
        val pitchScore = if (candidate.medianPitchHz > 65.0 && stored.meanPitchHz > 65.0) {
            val ratioDiff = abs(candidate.medianPitchHz - stored.meanPitchHz) / stored.meanPitchHz
            // <=12% pitch variance = very strong match; >45% = different speaker
            ((1.0 - (ratioDiff / 0.48)) * 100.0).toInt().coerceIn(0, 100)
        } else {
            65
        }

        // 3. Wake-phrase temporal envelope match
        val contourCos = cosineSimilarity(candidate.contourVector, stored.meanContour).coerceIn(0.0, 1.0)
        val phraseScore = (((contourCos - 0.35) / 0.62) * 100.0).toInt().coerceIn(0, 100)

        val combined = (0.60 * speakerScore + 0.25 * pitchScore + 0.15 * phraseScore)
            .toInt()
            .coerceIn(0, 100)

        val matched = combined >= thresholdPercent && speakerScore >= (thresholdPercent - 8)
        VoiceVerifyResult(
            matched = matched,
            speakerScore = speakerScore,
            pitchScore = pitchScore,
            phraseScore = phraseScore,
            combinedScore = combined,
            reason = if (matched) "Owner voice verified" else "Speaker mismatch"
        )
    }

    /**
     * Extracts normalized Mel-filterbank timbre + pitch + temporal contour from active voice frames.
     */
    private fun extractFeatures(rawPcm: ShortArray): VoiceSampleFeature? {
        if (rawPcm.size < FFT_SIZE * 4) return null

        val floats = DoubleArray(rawPcm.size) { rawPcm[it] / 32768.0 }

        // Compute per-frame RMS to locate voiced segments (adaptive VAD)
        val numFrames = (floats.size - FFT_SIZE) / HOP_SIZE
        if (numFrames < 6) return null

        val frameRms = DoubleArray(numFrames)
        var maxRms = 0.0
        for (f in 0 until numFrames) {
            val start = f * HOP_SIZE
            var sumSq = 0.0
            for (i in 0 until FFT_SIZE) {
                val v = floats[start + i]
                sumSq += v * v
            }
            val rms = sqrt(sumSq / FFT_SIZE)
            frameRms[f] = rms
            if (rms > maxRms) maxRms = rms
        }

        if (maxRms < 0.015) return null // Almost pure silence

        val vadThreshold = max(0.012, maxRms * 0.18)
        val activeFrames = mutableListOf<Int>()
        for (f in 0 until numFrames) {
            if (frameRms[f] >= vadThreshold) activeFrames.add(f)
        }
        if (activeFrames.size < 6) return null

        val melAccum = DoubleArray(MEL_BANDS)
        val melSqAccum = DoubleArray(MEL_BANDS)
        val perFrameEnergy = DoubleArray(activeFrames.size)
        val perFrameCentroid = DoubleArray(activeFrames.size)
        val pitches = mutableListOf<Double>()

        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)

        activeFrames.forEachIndexed { idx, frameIdx ->
            val start = frameIdx * HOP_SIZE
            // Pre-emphasis + Hann window
            for (i in 0 until FFT_SIZE) {
                val sample = floats[start + i] - if (i > 0) 0.95 * floats[start + i - 1] else 0.0
                val hann = 0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
                real[i] = sample * hann
                imag[i] = 0.0
            }

            fft(real, imag)

            val half = FFT_SIZE / 2
            val mag = DoubleArray(half)
            var magSum = 0.0
            var weightedFreq = 0.0
            for (k in 0 until half) {
                val m = sqrt(real[k] * real[k] + imag[k] * imag[k])
                mag[k] = m
                magSum += m
                weightedFreq += k * m
            }

            perFrameEnergy[idx] = frameRms[frameIdx]
            perFrameCentroid[idx] = if (magSum > 1e-9) weightedFreq / (magSum * half) else 0.0

            for (b in 0 until MEL_BANDS) {
                var bandEnergy = 0.0
                val filter = melFilters[b]
                for (k in 0 until half) {
                    bandEnergy += mag[k] * filter[k]
                }
                val logE = ln(1.0 + bandEnergy * 25.0)
                melAccum[b] += logE
                melSqAccum[b] += logE * logE
            }

            // Autocorrelation F0 pitch estimation
            estimatePitchHz(floats, start)?.let { pitches.add(it) }
        }

        val count = activeFrames.size.toDouble()
        // Timbre vector: 16 Mel means + 16 Mel std-devs + spectral centroid mean/std
        val timbre = DoubleArray(MEL_BANDS * 2 + 2)
        for (b in 0 until MEL_BANDS) {
            val mean = melAccum[b] / count
            val variance = max(0.0, (melSqAccum[b] / count) - mean * mean)
            timbre[b] = mean
            timbre[MEL_BANDS + b] = sqrt(variance)
        }
        val centroidMean = perFrameCentroid.average()
        val centroidStd = sqrt(perFrameCentroid.map { (it - centroidMean).pow(2) }.average())
        timbre[MEL_BANDS * 2] = centroidMean * 5.0
        timbre[MEL_BANDS * 2 + 1] = centroidStd * 5.0

        // 8-segment normalized temporal energy+centroid contour for wake-phrase envelope
        val segments = 8
        val contour = DoubleArray(segments * 2)
        for (s in 0 until segments) {
            val from = (s * activeFrames.size) / segments
            val to = max(from + 1, ((s + 1) * activeFrames.size) / segments)
            var eSum = 0.0
            var cSum = 0.0
            for (i in from until min(to, activeFrames.size)) {
                eSum += perFrameEnergy[i]
                cSum += perFrameCentroid[i]
            }
            val n = max(1, to - from).toDouble()
            contour[s] = eSum / n
            contour[segments + s] = cSum / n
        }

        val medianPitch = if (pitches.isNotEmpty()) {
            pitches.sort()
            pitches[pitches.size / 2]
        } else {
            0.0
        }

        return VoiceSampleFeature(
            timbreVector = l2Normalize(timbre),
            medianPitchHz = medianPitch,
            contourVector = l2Normalize(contour)
        )
    }

    private fun estimatePitchHz(samples: DoubleArray, start: Int): Double? {
        val minLag = SAMPLE_RATE / 420 // ~38 samples (420 Hz)
        val maxLag = SAMPLE_RATE / 75  // ~213 samples (75 Hz)
        val win = min(FFT_SIZE, samples.size - start)
        if (win <= maxLag + 8) return null

        var energy0 = 0.0
        for (i in 0 until win - maxLag) {
            val v = samples[start + i]
            energy0 += v * v
        }
        if (energy0 < 1e-5) return null

        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            for (i in 0 until win - maxLag) {
                corr += samples[start + i] * samples[start + i + lag]
            }
            val norm = corr / energy0
            if (norm > bestCorr) {
                bestCorr = norm
                bestLag = lag
            }
        }
        return if (bestLag > 0 && bestCorr >= 0.42) SAMPLE_RATE.toDouble() / bestLag else null
    }

    private fun buildMelFilterBank(): Array<DoubleArray> {
        val half = FFT_SIZE / 2
        val lowMel = hzToMel(110.0)
        val highMel = hzToMel(7400.0)
        val melPoints = DoubleArray(MEL_BANDS + 2) { i ->
            lowMel + i * (highMel - lowMel) / (MEL_BANDS + 1)
        }
        val binPoints = IntArray(MEL_BANDS + 2) { i ->
            val hz = melToHz(melPoints[i])
            ((FFT_SIZE + 1) * hz / SAMPLE_RATE).toInt().coerceIn(0, half - 1)
        }

        return Array(MEL_BANDS) { b ->
            val filter = DoubleArray(half)
            val left = binPoints[b]
            val center = max(left + 1, binPoints[b + 1])
            val right = max(center + 1, binPoints[b + 2])
            for (k in left until min(center, half)) {
                filter[k] = (k - left).toDouble() / max(1, center - left)
            }
            for (k in center until min(right, half)) {
                filter[k] = (right - k).toDouble() / max(1, right - center)
            }
            filter
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * ln(1.0 + hz / 700.0) / ln(10.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    /** Iterative in-place Radix-2 Cooley-Tukey FFT. */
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
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            var i = 0
            while (i < n) {
                var wR = 1.0
                var wI = 0.0
                for (k in 0 until len / 2) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + len / 2] * wR - imag[i + k + len / 2] * wI
                    val vI = real[i + k + len / 2] * wI + imag[i + k + len / 2] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + len / 2] = uR - vR
                    imag[i + k + len / 2] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun l2Normalize(vec: DoubleArray): DoubleArray {
        var normSq = 0.0
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq)
        if (norm < 1e-9) return vec
        return DoubleArray(vec.size) { vec[it] / norm }
    }

    private fun averageNormalized(list: List<DoubleArray>): DoubleArray {
        val dim = list.first().size
        val sum = DoubleArray(dim)
        for (v in list) {
            for (i in 0 until dim) sum[i] += v[i]
        }
        return l2Normalize(sum)
    }

    private fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        if (a.size != b.size) return 0.0
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    private fun loadFromDisk() = synchronized(lock) {
        if (!profileFile.exists()) return
        try {
            profile = gson.fromJson(profileFile.readText(), StoredVoiceProfile::class.java)
        } catch (_: Exception) {
            profile = null
        }
    }

    private fun saveToDiskLocked() {
        try {
            profileFile.writeText(gson.toJson(profile))
        } catch (_: Exception) {
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val REQUIRED_SAMPLES = 3
        private const val FFT_SIZE = 512
        private const val HOP_SIZE = 256
        private const val MEL_BANDS = 16
    }
}
