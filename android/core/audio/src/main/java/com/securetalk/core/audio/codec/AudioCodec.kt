package com.securetalk.core.audio.codec

/**
 * Codec abstraction: 20 ms frames of 16-bit mono PCM at 48 kHz.
 *
 * DECISION (documented in android/README.md):
 *  - API 29+: hardware/vendor "audio/opus" MediaCodec encoder + decoder.
 *  - API 26-28: "audio/opus" encoder is not exposed by MediaCodec, so we fall
 *    back to AAC-LC ("audio/mp4a-latm") via MediaCodec, symmetric on both ends.
 *    All members of a channel negotiate the codec through the channel epoch info,
 *    so mixed deployments are avoided.
 */
interface AudioCodec {
    val name: String

    /** Starts both halves at once (convenience for callers that need both). */
    fun start()

    /**
     * Starts ONLY the encoder.
     *
     * Capture and playback own separate codec instances: creating an unused decoder
     * on every press costs a MediaCodec allocation, and a rebuild on one side must
     * never disturb the other.
     */
    fun startEncoder() = start()

    /** Starts ONLY the decoder. See [startEncoder]. */
    fun startDecoder() = start()

    fun encode(pcmFrame: ShortArray): ByteArray
    fun decode(encoded: ByteArray): ShortArray
    fun flush()
    fun release()
}
