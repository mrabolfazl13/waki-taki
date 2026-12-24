package com.securetalk.core.audio.codec

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer

/**
 * MediaCodec-backed encoder/decoder for Opus (API 29+) with an AAC-LC fallback
 * for API 26-28 (see [AudioCodec] docs and android/README.md).
 *
 * Synchronous MediaCodec API throughout — no experimental APIs.
 */
object MediaCodecCodec {

    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 1
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE / 1000 * FRAME_MS // 960

    /** Picks the best codec available on this device. */
    fun create(): AudioCodec =
        if (Build.VERSION.SDK_INT >= 29 && hasCodec("audio/opus", isEncoder = true) && hasCodec("audio/opus", isEncoder = false)) {
            MediaCodecAudioCodec(opusFormat(), opusDecodeFormat(), "opus")
        } else {
            MediaCodecAudioCodec(aacEncodeFormat(), aacDecodeFormat(), "aac-lc")
        }

    private fun hasCodec(mime: String, isEncoder: Boolean): Boolean {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return list.codecInfos.any { info ->
            info.isEncoder == isEncoder && info.supportedTypes.contains(mime)
        }
    }

    // ---- Opus ---------------------------------------------------------------------------

    private fun opusFormat(): MediaFormat = MediaFormat.createAudioFormat("audio/opus", SAMPLE_RATE, CHANNELS).apply {
        setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_SAMPLES * 2)
        if (Build.VERSION.SDK_INT >= 30) {
            setInteger(MediaFormat.KEY_COMPLEXITY, 5)
        }
    }

    private fun opusDecodeFormat(): MediaFormat = MediaFormat.createAudioFormat("audio/opus", SAMPLE_RATE, CHANNELS).apply {
        // Minimal OpusHead as csd-0 (19 bytes) so the decoder accepts raw packets.
        val head = opusHead()
        setByteBuffer("csd-0", ByteBuffer.wrap(head))
    }

    private fun opusHead(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("OpusHead".toByteArray(Charsets.US_ASCII))
        out.write(1)                    // version
        out.write(CHANNELS)             // channel count
        val preskip = 312               // standard MediaCodec opus preskip
        out.write(preskip and 0xFF)
        out.write((preskip shr 8) and 0xFF)
        out.write(SAMPLE_RATE and 0xFF) // input sample rate, LE 32-bit
        out.write((SAMPLE_RATE shr 8) and 0xFF)
        out.write((SAMPLE_RATE shr 16) and 0xFF)
        out.write((SAMPLE_RATE shr 24) and 0xFF)
        out.write(0); out.write(0)      // output gain
        out.write(0)                    // mapping family (mono default)
        return out.toByteArray()
    }

    // ---- AAC-LC fallback -----------------------------------------------------------------

    private fun aacEncodeFormat(): MediaFormat = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_SAMPLES * 2)
        setByteBuffer("csd-0", ByteBuffer.wrap(aacSpecificConfig()))
    }

    private fun aacDecodeFormat(): MediaFormat = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS).apply {
        setByteBuffer("csd-0", ByteBuffer.wrap(aacSpecificConfig()))
    }

    /** AudioSpecificConfig for AAC-LC (AOT=2), 48 kHz, mono. */
    private fun aacSpecificConfig(): ByteArray {
        val sampleRateIndex = 3 // 48 kHz per ISO 14496-3 table
        val config = (2 shl 11) or (sampleRateIndex shl 7) or (CHANNELS shl 3)
        return byteArrayOf(
            ((config shr 8) and 0xFF).toByte(),
            (config and 0xFF).toByte(),
        )
    }
}

/**
 * Symmetric encoder/decoder pair over synchronous MediaCodec.
 * One instance owns both an encoder and a decoder.
 */
class MediaCodecAudioCodec(
    private val encodeFormat: MediaFormat,
    private val decodeFormat: MediaFormat,
    override val name: String,
) : AudioCodec {

    private var encoder: MediaCodec? = null
    private var decoder: MediaCodec? = null
    private val bufferInfo = MediaCodec.BufferInfo()
    private val outBufferInfo = MediaCodec.BufferInfo()

    /**
     * Monotonic presentation timestamps (µs), one frame step per input buffer.
     * Every frame used to be queued with PTS=0; several Android MediaCodec
     * implementations (notably Qualcomm/MTK Opus and AAC encoders) treat a
     * non-increasing PTS as a duplicate or late frame and silently emit nothing,
     * so the encoder looked "warm-up stuck" and the decoder got nothing to play.
     * These counters are only read/written from the single capture/playback loop
     * that owns this codec half, so no synchronization is needed.
     */
    private var nextEncodePtsUs = 0L
    private var nextDecodePtsUs = 0L

    private companion object {
        /** How long to wait for an input buffer before giving up on a frame. */
        const val INPUT_TIMEOUT_US = 10_000L

        /** Per-poll wait while draining output; the loop is bounded by OUTPUT_TIMEOUT_NS. */
        const val POLL_TIMEOUT_US = 1_000L

        /** Total time budget for one encode/decode round trip (well under one 20 ms frame). */
        const val OUTPUT_TIMEOUT_NS = 15_000_000L
    }

    override fun start() {
        release()
        startEncoder()
        startDecoder()
    }

    override fun startEncoder() {
        if (encoder != null) return
        encoder = MediaCodec.createEncoderByType(encodeFormat.getString(MediaFormat.KEY_MIME) ?: "audio/opus").apply {
            configure(encodeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    override fun startDecoder() {
        if (decoder != null) return
        decoder = MediaCodec.createDecoderByType(decodeFormat.getString(MediaFormat.KEY_MIME) ?: "audio/opus").apply {
            configure(decodeFormat, null, null, 0)
            start()
        }
    }

    override fun encode(pcmFrame: ShortArray): ByteArray {
        val enc = encoder ?: throw IllegalStateException("encoder not started")
        val pcmBytes = ByteArray(pcmFrame.size * 2)
        for (i in pcmFrame.indices) {
            val v = pcmFrame[i].toInt()
            pcmBytes[2 * i] = (v and 0xFF).toByte()
            pcmBytes[2 * i + 1] = (v shr 8).toByte()
        }

        val inIndex = enc.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIndex < 0) return ByteArray(0)
        val inBuf = enc.getInputBuffer(inIndex) ?: return ByteArray(0)
        inBuf.clear()
        val toCopy = minOf(inBuf.remaining(), pcmBytes.size)
        inBuf.put(pcmBytes, 0, toCopy)
        val ptsUs = nextEncodePtsUs
        nextEncodePtsUs += MediaCodecCodec.FRAME_MS * 1_000L
        enc.queueInputBuffer(inIndex, 0, toCopy, ptsUs, 0)

        // MediaCodec is asynchronous: the packet is usually NOT ready on the first
        // dequeue. The old single 10 ms attempt returned empty for most frames on
        // slower devices (and for INFO_OUTPUT_FORMAT_CHANGED), so the capture side
        // threw away a large share of the audio. Poll until the deadline instead,
        // and skip codec-config buffers — feeding those to a decoder produces
        // nothing and used to be counted as an audio packet.
        val deadline = System.nanoTime() + OUTPUT_TIMEOUT_NS
        while (true) {
            val outIndex = enc.dequeueOutputBuffer(bufferInfo, POLL_TIMEOUT_US)
            if (outIndex >= 0) {
                val size = bufferInfo.size
                val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                val buf = enc.getOutputBuffer(outIndex)
                val out = if (buf == null || size <= 0 || isConfig) {
                    ByteArray(0)
                } else {
                    buf.position(bufferInfo.offset)
                    buf.limit(bufferInfo.offset + size)
                    ByteArray(size).also { buf.get(it) }
                }
                enc.releaseOutputBuffer(outIndex, false)
                if (out.isNotEmpty()) return out
                if (System.nanoTime() >= deadline) return ByteArray(0)
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (System.nanoTime() >= deadline) return ByteArray(0)
            } else if (System.nanoTime() >= deadline) {
                return ByteArray(0)
            }
        }
    }

    override fun decode(encoded: ByteArray): ShortArray {
        val dec = decoder ?: throw IllegalStateException("decoder not started")
        val inIndex = dec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIndex < 0) return ShortArray(0)
        val inBuf = dec.getInputBuffer(inIndex) ?: return ShortArray(0)
        inBuf.clear()
        val toCopy = minOf(inBuf.remaining(), encoded.size)
        inBuf.put(encoded, 0, toCopy)
        val ptsUs = nextDecodePtsUs
        nextDecodePtsUs += MediaCodecCodec.FRAME_MS * 1_000L
        dec.queueInputBuffer(inIndex, 0, toCopy, ptsUs, 0)

        // Same asynchronous caveat as encode(): wait for the PCM instead of
        // dropping the packet on the first miss.
        val deadline = System.nanoTime() + OUTPUT_TIMEOUT_NS
        while (true) {
            val outIndex = dec.dequeueOutputBuffer(outBufferInfo, POLL_TIMEOUT_US)
            if (outIndex >= 0) {
                val size = outBufferInfo.size
                val buf = dec.getOutputBuffer(outIndex)
                val out = if (buf == null || size <= 0) {
                    ShortArray(0)
                } else {
                    buf.position(outBufferInfo.offset)
                    buf.limit(outBufferInfo.offset + size)
                    val shorts = ShortArray(size / 2)
                    buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                    shorts
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (out.isNotEmpty()) return out
                if (System.nanoTime() >= deadline) return ShortArray(0)
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (System.nanoTime() >= deadline) return ShortArray(0)
            } else if (System.nanoTime() >= deadline) {
                return ShortArray(0)
            }
        }
    }

    override fun flush() {
        encoder?.flush()
        decoder?.flush()
    }

    override fun release() {
        encoder?.stop()
        encoder?.release()
        encoder = null
        decoder?.stop()
        decoder?.release()
        decoder = null
    }
}
