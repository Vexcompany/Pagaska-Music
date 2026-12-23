package com.metrolist.music.playback.audio

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tanh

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

        // No hidden makeup gain: the gain computed in MusicService from the
        // selected LUFS target is applied as-is, so "Loud (-11 dB)" really
        // targets -11 LUFS. (This processor used to add a silent +4 dB on
        // top, which made every level 4 dB hotter than its label: the old
        // Balanced default effectively played at about -10 LUFS and Loud at
        // about -7 LUFS. Anyone who wants that old Loud loudness can pick
        // Aggressive, which is now an honest -7 LUFS.)
        private const val RAMP_DURATION_MS = 1000L

        // Safety clamp for the applied gain. The floor matches the -15 dB
        // cut MusicService can request for very loud tracks (the old
        // -10 dB floor silently ate part of that cut); the ceiling is a
        // guard rail above the +6 dB boost MusicService requests at most.
        private const val MIN_GAIN_MB = -1500
        private const val MAX_GAIN_MB = 1000

        // Soft-limiter knee at -1 dBFS. Samples below the knee pass
        // untouched; above it they are compressed smoothly toward full
        // scale instead of being hard-clipped, so boosting a quiet track
        // (or playing a loud master at the -11 LUFS target) squashes peaks
        // musically rather than distorting them with a flat cut.
        private const val LIMITER_KNEE = 0.8912509381337456 // 10^(-1/20)

        private val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }

    @Synchronized
    fun setTargetGain(gainMb: Int) {
        val clampedGainMb = gainMb.coerceIn(MIN_GAIN_MB, MAX_GAIN_MB)

        if (targetGain.targetGainMb != clampedGainMb) {
            val linearGain = 10.0.pow(clampedGainMb / 2000.0)
            rampStartLinearGain = currentGain.linearGain
            rampStartMs = SystemClock.elapsedRealtime()
            targetGain = GainState(clampedGainMb, linearGain)
            Timber.tag(TAG).d(
                "Target gain set to $gainMb mB; effective=$clampedGainMb mB (linear=$linearGain)",
            )
        }
    }

    /**
     * Soft limiter for a normalized sample (full scale = 1.0). Below the
     * -1 dBFS knee the sample is returned unchanged; above it a tanh curve
     * bends it asymptotically toward full scale, so the output can never
     * exceed 1.0 and peaks are compressed instead of hard-clipped. The
     * curve's slope at the knee is 1, so there is no kink where limiting
     * starts.
     */
    private fun softLimit(sample: Double): Double {
        val magnitude = abs(sample)
        if (magnitude <= LIMITER_KNEE) return sample
        val headroom = 1.0 - LIMITER_KNEE
        val limited = LIMITER_KNEE + headroom * tanh((magnitude - LIMITER_KNEE) / headroom)
        return if (sample < 0) -limited else limited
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
                        (softLimit(sample * gain.linearGain / 32768.0) * 32768.0)
                            .roundToInt()
                            .coerceIn(-32768, 32767)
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
                        (softLimit(sample * gain.linearGain / 8388608.0) * 8388608.0)
                            .roundToInt()
                            .coerceIn(-8388608, 8388607)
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
                        (softLimit(sample.toDouble() * gain.linearGain / 2147483648.0) * 2147483648.0)
                            .roundToLong()
                            .coerceIn(-2147483648L, 2147483647L)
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
                        softLimit(sample.toDouble() * gain.linearGain).toFloat()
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
