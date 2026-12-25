package com.securetalk.core.audio.codec

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin, frame-independent IMA ADPCM codec (4-bit, 48 kHz mono).
 *
 * Why this exists (field log 2026-12-25, v0.1.13):
 * On a Xiaomi (Android 13) device the audio chain was healthy up to the decoder:
 * mic RMS ~6000, encoded Opus packets ~61 bytes, sender keys distributed and
 * accepted, and 762 media packets decrypted (`decryptMedia: OK`). Yet MediaCodec's
 * Opus decoder produced ZERO PCM samples for every packet (`packetsDecoded=0`),
 * and the auto-recovery loop rebuilt the decoder every ~350 ms — a rebuild storm
 * that discarded queued audio and never recovered.
 *
 * This codec removes MediaCodec from the voice path:
 *  - Pure deterministic math; no vendor codecs, no priming, no 3-byte DTX frames.
 *  - Every 20 ms packet is self-contained (predictor + step index in header), so
 *    any packet decodes independently and a lost packet never corrupts others.
 *  - [decode] always returns [FRAME_SAMPLES] samples for a valid packet.
 *
 * Packet layout ([PACKET_BYTES] = 484 bytes per 20 ms -> ~24 KB/s on LAN):
 *   byte 0      : magic ([MAGIC])
 *   bytes 1..2  : initial predictor (int16 LE) = first PCM sample
 *   byte 3      : initial step index (0..88)
 *   bytes 4..483: 959 ADPCM nibbles packed two per byte (low nibble first)
 */
class ImaAdpcmCodec : AudioCodec {

    override val name: String get() = "ima-adpcm"

    override fun start() = Unit
    override fun startEncoder() = Unit
    override fun startDecoder() = Unit
    override fun flush() = Unit
    override fun release() = Unit

    override fun encode(pcmFrame: ShortArray): ByteArray {
        if (pcmFrame.isEmpty()) return ByteArray(0)
        val out = ByteArray(PACKET_BYTES)
        out[0] = MAGIC

        var predictor = pcmFrame[0].toInt()
        var index = initialIndex(pcmFrame)
        writeLe16(out, 1, predictor)
        out[3] = index.toByte()

        var outPos = HEADER_BYTES
        var highNibble = false
        for (i in 1 until FRAME_SAMPLES) {
            val sample = pcmFrame.getOrElse(i) { 0 }.toInt()
            val step = STEP_TABLE[index]
            var diff = sample - predictor
            var nibble = 0
            if (diff < 0) {
                nibble = 8
                diff = -diff
            }
            if (diff >= step) {
                nibble = nibble or 4
                diff -= step
            }
            if (diff >= (step shr 1)) {
                nibble = nibble or 2
                diff -= (step shr 1)
            }
            if (diff >= (step shr 2)) {
                nibble = nibble or 1
            }

            // Advance predictor with the exact same rule as decode() so the
            // encoder never drifts from what the receiver reconstructs.
            predictor = stepPredictor(predictor, step, nibble)
            index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)

            if (!highNibble) {
                out[outPos] = (nibble and 0x0F).toByte()
                highNibble = true
            } else {
                out[outPos] = (out[outPos].toInt() or (nibble shl 4)).toByte()
                outPos++
                highNibble = false
            }
        }
        return out
    }

    /**
     * Compact VAD silence frame (4 bytes instead of 484). Because every ADPCM
     * packet is frame-independent (carries its own predictor + step index), the
     * decoder needs NO carried-over state from skipped silent samples and the
     * next speech packet decodes identically.
     */
    fun encodeSilence(pcmFrame: ShortArray): ByteArray {
        val out = ByteArray(SILENCE_PACKET_BYTES)
        out[0] = SILENCE_MAGIC
        val predictor = if (pcmFrame.isNotEmpty()) pcmFrame[0].toInt() else 0
        out[1] = (predictor and 0xFF).toByte()
        out[2] = ((predictor shr 8) and 0xFF).toByte()
        out[3] = 0
        return out
    }

    override fun decode(encoded: ByteArray): ShortArray {
        if (encoded.size == SILENCE_PACKET_BYTES && encoded[0] == SILENCE_MAGIC) {
            return ShortArray(FRAME_SAMPLES)
        }
        if (encoded.size < PACKET_BYTES || encoded[0] != MAGIC) return ShortArray(0)
        val pcm = ShortArray(FRAME_SAMPLES)
        var predictor = readLe16(encoded, 1)
        var index = (encoded[3].toInt() and 0xFF).coerceIn(0, 88)
        pcm[0] = predictor.toShort()

        var inPos = HEADER_BYTES
        var highNibble = false
        for (i in 1 until FRAME_SAMPLES) {
            val byte = encoded[inPos].toInt() and 0xFF
            val nibble = if (!highNibble) byte and 0x0F else (byte shr 4) and 0x0F
            highNibble = !highNibble
            if (!highNibble) inPos++ // both nibbles consumed

            val step = STEP_TABLE[index]
            predictor = stepPredictor(predictor, step, nibble)
            index = (index + INDEX_TABLE[nibble]).coerceIn(0, 88)
            pcm[i] = predictor.toShort()
        }
        return pcm
    }

    private fun stepPredictor(predictor: Int, step: Int, nibble: Int): Int {
        var diff = step shr 3
        if ((nibble and 1) != 0) diff += step shr 2
        if ((nibble and 2) != 0) diff += step shr 1
        if ((nibble and 4) != 0) diff += step
        val next = if ((nibble and 8) != 0) predictor - diff else predictor + diff
        return max(-32768, min(32767, next))
    }

    private fun initialIndex(pcm: ShortArray): Int {
        if (pcm.size < 9) return 0
        var deltaSum = 0L
        for (i in 1..8) deltaSum += abs(pcm[i].toInt() - pcm[i - 1].toInt())
        val targetStep = (((deltaSum / 8L) * 2).toInt()).coerceIn(7, 32767)
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in STEP_TABLE.indices) {
            val d = abs(STEP_TABLE[i] - targetStep)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun writeLe16(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun readLe16(src: ByteArray, offset: Int): Int {
        val lo = src[offset].toInt() and 0xFF
        val hi = src[offset + 1].toInt() // signed byte -> sign-extended high byte
        return (hi shl 8) or lo
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_SAMPLES = 960
        const val HEADER_BYTES = 4
        const val PACKET_BYTES = HEADER_BYTES + (FRAME_SAMPLES - 1 + 1) / 2 // 484
        val MAGIC: Byte = 0xA1.toByte()
        val SILENCE_MAGIC: Byte = 0xA2.toByte()
        const val SILENCE_PACKET_BYTES = 4

        private val INDEX_TABLE = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)

        private val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
            19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
            5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )
    }
}
