package com.metrolist.music.playback.audio

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

@UnstableApi
@Suppress("DEPRECATION")
class VolumeNormalizationAudioProcessor : AudioProcessor {

    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var isActive = false

    @Volatile
    var enabled = false
        set(value) {
            if (field != value) {
                field = value
                Timber.tag(TAG).d("Normalization processor enabled: $value")
            }
        }

    private var outputBuffer: ByteBuffer = EMPTY_BUFFER
    private var inputEnded = false

    private data class GainState(val targetGainMb: Int, val linearGain: Double)

    @Volatile
    private var currentGain: GainState = GainState(0, 1.0)

    // Destination gain set by setTargetGain(). currentGain ramps toward it
    // over RAMP_DURATION_MS instead of jumping, so a song-to-song gain
    // change (or a wrong gain) never produces an instant volume jump.
    @Volatile
    private var targetGain: GainState = GainState(0, 1.0)

    @Volatile
    private var rampStartLinearGain: Double = 1.0

    @Volatile
    private var rampStartMs: Long = 0L

    companion object {
        private const val TAG = "VolumeNormalizationProcessor"

        // YouTube's loudness metadata is used to calculate the relative gain needed
        // to reach the selected LUFS target. A 4 dB makeup stage is intentionally
        // kept in the PCM processor rather than in ExoPlayer's player.volume, so it
        // also applies when the Android device volume is already at its normal 1.0
        // player level. This restores the headroom compensation used by Metrolist's
        // earlier normalization implementation and avoids the custom processor
        // making normalized playback noticeably quieter than YouTube.
        private const val NORMALIZATION_MAKEUP_GAIN_MB = 400
        private const val RAMP_DURATION_MS = 1000L
        private const val MIN_GAIN_MB = -1000
        private const val MAX_GAIN_MB = 1000

        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    @Synchronized
    fun setTargetGain(gainMb: Int) {
        val compensatedGainMb =
            (gainMb + NORMALIZATION_MAKEUP_GAIN_MB)
                .coerceIn(MIN_GAIN_MB, MAX_GAIN_MB)

        if (targetGain.targetGainMb != compensatedGainMb) {
            val linearGain = 10.0.pow(compensatedGainMb / 2000.0)
            rampStartLinearGain = currentGain.linearGain
            rampStartMs = SystemClock.elapsedRealtime()
            targetGain = GainState(compensatedGainMb, linearGain)
            Timber.tag(TAG).d(
                "Target gain set to $gainMb mB; makeup=$NORMALIZATION_MAKEUP_GAIN_MB mB; effective=$compensatedGainMb mB (linear=$linearGain)",
            )
        }
    }

    /**
     * Moves [currentGain] toward [targetGain] over [RAMP_DURATION_MS].
     * Called once per input buffer on the audio thread.
     */
    private fun advanceGain(): GainState {
        val target = targetGain
        val current = currentGain
        if (current.linearGain == target.linearGain) return current
        val elapsedMs = SystemClock.elapsedRealtime() - rampStartMs
        val progress = (elapsedMs.toDouble() / RAMP_DURATION_MS).coerceIn(0.0, 1.0)
        // Smoothstep: ease in and out instead of a linear jump.
        val eased = progress * progress * (3.0 - 2.0 * progress)
        val linear = rampStartLinearGain + (target.linearGain - rampStartLinearGain) * eased
        val advanced = GainState(target.targetGainMb, linear)
        currentGain = advanced
        return advanced
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding

        bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT -> 4
            C.ENCODING_PCM_FLOAT -> 4
            else -> throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }

        Timber.tag(TAG).d("Configured: sampleRate=$sampleRate, channels=$channelCount, encoding=$encoding")

        isActive = true
        return AudioProcessor.AudioFormat(sampleRate, channelCount, encoding)
    }

    override fun isActive(): Boolean = isActive

    override fun queueInput(inputBuffer: ByteBuffer) {
        val gain = advanceGain()
        val applyGain = enabled && gain.linearGain != 1.0

        val inputSize = inputBuffer.remaining()
        if (inputSize == 0) return

        val sampleCount = inputSize / bytesPerSample
        val out = replaceOutputBuffer(sampleCount * bytesPerSample)

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                repeat(sampleCount) {
                    val sample = inputBuffer.getShort()
                    val processed = if (applyGain) {
                        (sample * gain.linearGain)
                            .coerceIn(-32768.0, 32767.0)
                            .toInt()
                            .toShort()
                    } else {
                        sample
                    }
                    out.putShort(processed)
                }
            }

            C.ENCODING_PCM_24BIT -> {
                repeat(sampleCount) {
                    val b0 = inputBuffer.get().toInt() and 0xFF
                    val b1 = inputBuffer.get().toInt() and 0xFF
                    val b2 = inputBuffer.get().toInt()
                    val sample = (b2 shl 16) or (b1 shl 8) or b0

                    val processed = if (applyGain) {
                        (sample * gain.linearGain)
                            .coerceIn(-8388608.0, 8388607.0)
                            .toInt()
                    } else {
                        sample
                    }
                    out.put((processed and 0xFF).toByte())
                    out.put(((processed shr 8) and 0xFF).toByte())
                    out.put(((processed shr 16) and 0xFF).toByte())
                }
            }

            C.ENCODING_PCM_32BIT -> {
                repeat(sampleCount) {
                    val sample = inputBuffer.getInt()
                    val processed = if (applyGain) {
                        (sample * gain.linearGain)
                            .coerceIn(-2147483648.0, 2147483647.0)
                            .toLong()
                            .toInt()
                    } else {
                        sample
                    }
                    out.putInt(processed)
                }
            }

            C.ENCODING_PCM_FLOAT -> {
                repeat(sampleCount) {
                    val sample = inputBuffer.getFloat()
                    val processed = if (applyGain) {
                        (sample * gain.linearGain.toFloat()).coerceIn(-1.0f, 1.0f)
                    } else {
                        sample
                    }
                    out.putFloat(processed)
                }
            }
        }

        out.flip()
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val buffer = outputBuffer
        outputBuffer = EMPTY_BUFFER
        return buffer
    }

    override fun isEnded(): Boolean {
        return inputEnded && outputBuffer === EMPTY_BUFFER
    }

    @Deprecated("Deprecated in AudioProcessor")
    override fun flush() {
        outputBuffer = EMPTY_BUFFER
        inputEnded = false
    }

    @Deprecated("Deprecated in AudioProcessor")
    override fun reset() {
        flush()
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        bytesPerSample = 0
        isActive = false
        // DO NOT reset enabled or currentGain, as they are controlled by the service
    }

    private fun replaceOutputBuffer(size: Int): ByteBuffer {
        if (outputBuffer.capacity() < size) {
            outputBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        } else {
            outputBuffer.clear()
        }
        return outputBuffer
    }

    private fun read24Bit(buffer: ByteBuffer): Int {
        val b0 = buffer.get().toInt() and 0xFF
        val b1 = buffer.get().toInt() and 0xFF
        val b2 = buffer.get().toInt()
        return (b2 shl 16) or (b1 shl 8) or b0
    }
}
