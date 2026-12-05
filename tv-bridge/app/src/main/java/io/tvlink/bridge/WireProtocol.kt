package io.tvlink.bridge

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object WireProtocol {
    const val VERSION = 2
    const val CODEC_PCM_S16LE = 1
    const val DEFAULT_CHANNELS = 2
    const val SURROUND_CHANNELS = 6
    const val SAMPLE_RATE = 48_000
    const val BITS_PER_SAMPLE = 16
    const val FRAME_MILLIS = 10
    fun frameBytes(channels: Int) = SAMPLE_RATE / 1000 * FRAME_MILLIS * channels * (BITS_PER_SAMPLE / 8)

    const val TYPE_CONTROL = 0x01
    const val TYPE_AUDIO = 0x02
    const val MAX_MESSAGE_BYTES = 65_536

    fun writeHandshake(output: DataOutputStream) {
        output.write(encodeHandshake())
        output.flush()
    }

    fun encodeHandshake(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { output ->
            output.write(byteArrayOf('T'.code.toByte(), 'V'.code.toByte(), 'A'.code.toByte(), 'U'.code.toByte()))
            output.writeShort(VERSION)
            output.writeByte(CODEC_PCM_S16LE)
            output.writeByte(0) // The active channel count is announced in the start status.
            output.writeInt(SAMPLE_RATE)
            output.writeByte(BITS_PER_SAMPLE)
            output.write(byteArrayOf(0, 0, 0))
        }
    }.toByteArray()

    fun writeControl(output: DataOutputStream, value: JSONObject) {
        output.write(encodeControl(value))
        output.flush()
    }

    fun encodeControl(value: JSONObject): ByteArray = encodeMessage(TYPE_CONTROL, value.toString().toByteArray(Charsets.UTF_8))

    fun writeAudio(
        output: DataOutputStream,
        sequence: Long,
        timestampNanos: Long,
        pcm: ByteArray
    ) {
        output.write(encodeAudio(sequence, timestampNanos, pcm))
        output.flush()
    }

    fun encodeAudio(sequence: Long, timestampNanos: Long, pcm: ByteArray): ByteArray {
        val packet = ByteBuffer.allocate(16 + pcm.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(sequence.toInt())
            .putLong(timestampNanos)
            .putInt(pcm.size)
            .put(pcm)
            .array()
        return encodeMessage(TYPE_AUDIO, packet)
    }

    /**
     * Folds interleaved 16-bit 5.1 PCM (FL, FR, C, LFE, SL, SR) into stereo using the
     * ITU-R BS.775 coefficients, scaled by 1 / (1 + 0.7071) so typical program material
     * keeps its level without clipping; rare full-scale peaks are clamped. LFE is left out,
     * as in the standard fold-down.
     */
    fun downmix5Point1ToStereo(pcm: ByteArray): ByteArray {
        val inputFrameBytes = SURROUND_CHANNELS * (BITS_PER_SAMPLE / 8)
        val outputFrameBytes = DEFAULT_CHANNELS * (BITS_PER_SAMPLE / 8)
        val frameCount = pcm.size / inputFrameBytes
        val input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocate(frameCount * outputFrameBytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frameCount) {
            val frontLeft = input.short.toFloat()
            val frontRight = input.short.toFloat()
            val center = input.short.toFloat() * CENTER_SURROUND_GAIN
            input.short
            val surroundLeft = input.short.toFloat() * CENTER_SURROUND_GAIN
            val surroundRight = input.short.toFloat() * CENTER_SURROUND_GAIN
            output.putShort(clampToShort((frontLeft + center + surroundLeft) * DOWNMIX_NORMALIZATION))
            output.putShort(clampToShort((frontRight + center + surroundRight) * DOWNMIX_NORMALIZATION))
        }
        return output.array()
    }

    /** True when every sample in a 16-bit PCM block is within [threshold] of zero. */
    fun isSilent(pcm: ByteArray, threshold: Int = 2): Boolean {
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = (pcm[index].toInt() and 0xFF) or (pcm[index + 1].toInt() shl 8)
            if (sample > threshold || sample < -threshold) return false
            index += 2
        }
        return true
    }

    private fun clampToShort(value: Float): Short =
        value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    private const val CENTER_SURROUND_GAIN = 0.7071f
    private const val DOWNMIX_NORMALIZATION = 1f / (1f + CENTER_SURROUND_GAIN)

    private fun encodeMessage(type: Int, body: ByteArray): ByteArray {
        val length = body.size + 1
        require(length in 1..MAX_MESSAGE_BYTES) { "Invalid Audridge message size: $length" }
        return ByteBuffer.allocate(4 + length).order(ByteOrder.BIG_ENDIAN)
            .putInt(length)
            .put(type.toByte())
            .put(body)
            .array()
    }
}
