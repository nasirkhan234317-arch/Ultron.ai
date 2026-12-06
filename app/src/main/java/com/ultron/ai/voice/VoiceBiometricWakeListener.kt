package com.ultron.ai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.ultron.ai.data.UltronPreferences
import com.ultron.ai.data.UltronStateBus
import com.ultron.ai.model.UltronState
import com.ultron.ai.model.VoiceVerifyResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Low-battery continuous AudioRecord wake listener for Biometric Voice Lock mode.
 * Detects speech via Energy VAD, verifies the speaker's voiceprint in <25ms,
 * blocks non-owner voices, and wakes Ultron ONLY when the enrolled owner speaks.
 */
class VoiceBiometricWakeListener(
    private val context: Context,
    private val prefs: UltronPreferences,
    private val voicePrintManager: VoicePrintManager,
    private val onOwnerVoiceVerified: (VoiceVerifyResult) -> Unit,
    private val onUnknownVoiceBlocked: (VoiceVerifyResult) -> Unit
) {

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private var workerThread: Thread? = null

    fun start() {
        if (running.get()) return
        if (!voicePrintManager.isEnrolled()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return

        running.set(true)
        paused.set(false)
        workerThread = Thread({ listenLoop() }, "UltronVoiceBiometricThread").apply {
            isDaemon = true
            start()
        }
    }

    fun setPaused(shouldPause: Boolean) {
        paused.set(shouldPause)
    }

    fun stop() {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
    }

    @SuppressLint("MissingPermission")
    private fun listenLoop() {
        val sampleRate = VoicePrintManager.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            running.set(false)
            return
        }

        val chunkSize = 512 // 32ms
        val chunk = ShortArray(chunkSize)
        val utteranceBuffer = ShortArray(sampleRate * 2) // up to 2.0s utterance
        var utteranceLen = 0
        var inSpeech = false
        var silentChunks = 0
        var noiseFloor = 0.015

        while (running.get()) {
            if (paused.get()) {
                try {
                    Thread.sleep(160L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            var recorder: AudioRecord? = null
            try {
                val activeRecorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf * 2, 4096)
                )
                recorder = activeRecorder
                if (activeRecorder.state != AudioRecord.STATE_INITIALIZED) {
                    activeRecorder.release()
                    recorder = null
                    Thread.sleep(600L)
                    continue
                }
                activeRecorder.startRecording()
                if (UltronStateBus.state.value == UltronState.IDLE) {
                    UltronStateBus.setState(
                        UltronState.WAKE_LISTENING,
                        "🔒 Voice Lock Active — Say \"Hey Ultron\""
                    )
                }

                while (running.get() && !paused.get()) {
                    val read = activeRecorder.read(chunk, 0, chunkSize)
                    if (read <= 0) break

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val v = chunk[i] / 32768.0
                        sumSq += v * v
                    }
                    val rms = sqrt(sumSq / read)
                    val speechThresh = max(0.026, noiseFloor * 2.7)

                    if (!inSpeech) {
                        // Slowly track ambient noise floor
                        noiseFloor = (noiseFloor * 0.97 + rms * 0.03).coerceIn(0.008, 0.06)
                        if (rms >= speechThresh) {
                            inSpeech = true
                            utteranceLen = 0
                            silentChunks = 0
                            val copyLen = minOf(read, utteranceBuffer.size)
                            System.arraycopy(chunk, 0, utteranceBuffer, 0, copyLen)
                            utteranceLen = copyLen
                        }
                    } else {
                        val remaining = utteranceBuffer.size - utteranceLen
                        val copyLen = minOf(read, remaining)
                        if (copyLen > 0) {
                            System.arraycopy(chunk, 0, utteranceBuffer, utteranceLen, copyLen)
                            utteranceLen += copyLen
                        }

                        if (rms < speechThresh * 0.7) {
                            silentChunks++
                        } else {
                            silentChunks = 0
                        }

                        // Utterance ended after ~320ms silence OR max 1.8s reached
                        val utteranceComplete = (silentChunks >= 10 && utteranceLen >= sampleRate / 3) ||
                            utteranceLen >= (sampleRate * 18) / 10

                        if (utteranceComplete) {
                            val clip = utteranceBuffer.copyOf(utteranceLen)
                            inSpeech = false
                            utteranceLen = 0
                            silentChunks = 0

                            val result = voicePrintManager.verifyOwner(clip, prefs.voiceMatchThreshold)
                            if (result.matched) {
                                // Release AudioRecord IMMEDIATELY before SpeechRecognizer takes mic!
                                paused.set(true)
                                try {
                                    activeRecorder.stop()
                                } catch (_: Exception) {
                                }
                                activeRecorder.release()
                                recorder = null
                                onOwnerVoiceVerified(result)
                                break
                            } else if (result.combinedScore >= 25) {
                                onUnknownVoiceBlocked(result)
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Exception) {
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    break
                }
            } finally {
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}
