package com.securetalk.core.audio

import com.securetalk.core.audio.codec.ImaAdpcmCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ImaAdpcmCodecTest {

    private val codec = ImaAdpcmCodec()

    @Test
    fun silence_packet_is_compact_and_next_speech_decodes_cleanly() {
        val quiet = ShortArray(ImaAdpcmCodec.FRAME_SAMPLES) { (it % 7).toShort() }
        val silence = codec.encodeSilence(quiet)
        assertEquals(ImaAdpcmCodec.SILENCE_PACKET_BYTES, silence.size)
        val decodedSilence = codec.decode(silence)
        assertEquals(ImaAdpcmCodec.FRAME_SAMPLES, decodedSilence.size)
        assertTrue(decodedSilence.all { it.toInt() == 0 })

        // Frame independence: loud speech after compact silence must decode with
        // full SNR, with zero state carried over from the silent frames.
        val n = ImaAdpcmCodec.FRAME_SAMPLES
        val loud = ShortArray(n) { i ->
            (sin(2.0 * PI * 440.0 * i / ImaAdpcmCodec.SAMPLE_RATE) * 15000.0).toInt().toShort()
        }
        val decoded = codec.decode(codec.encode(loud))
        var signal = 0.0
        var noise = 0.0
        for (i in 40 until n) {
            val s = loud[i].toDouble()
            signal += s * s
            val err = s - decoded[i]
            noise += err * err
        }
        val snrDb = 10.0 * kotlin.math.log10(signal / noise.coerceAtLeast(1.0))
        assertTrue("speech right after silence must keep SNR > 20 dB, got $snrDb", snrDb > 20.0)
    }

    @Test
    fun valid_packet_always_decodes_to_full_frame() {
        val pcm = ShortArray(ImaAdpcmCodec.FRAME_SAMPLES) { 0 }
        val encoded = codec.encode(pcm)
        assertEquals(ImaAdpcmCodec.PACKET_BYTES, encoded.size)
        val decoded = codec.decode(encoded)
        assertEquals(ImaAdpcmCodec.FRAME_SAMPLES, decoded.size)
    }

    @Test
    fun sine_wave_round_trip_preserves_signal_snr() {
        val n = ImaAdpcmCodec.FRAME_SAMPLES
        val pcm = ShortArray(n) { i ->
            (sin(2.0 * PI * 440.0 * i / ImaAdpcmCodec.SAMPLE_RATE) * 12000.0).toInt().toShort()
        }
        val decoded = codec.decode(codec.encode(pcm))
        assertEquals(n, decoded.size)

        var signal = 0.0
        var noise = 0.0
        for (i in 40 until n) { // skip 1 ms of index settling
            val s = pcm[i].toDouble()
            signal += s * s
            val err = s - decoded[i]
            noise += err * err
        }
        val snrDb = 10.0 * kotlin.math.log10(signal / noise.coerceAtLeast(1.0))
        assertTrue("expected SNR > 20 dB for 440 Hz tone, got $snrDb", snrDb > 20.0)
    }

    @Test
    fun loud_transient_and_silence_alternation_decode_without_loss_or_sticking() {
        val n = ImaAdpcmCodec.FRAME_SAMPLES
        val loud = ShortArray(n) { i -> if (i % 20 < 10) 20000 else -20000 }
        val quiet = ShortArray(n) { 0 }
        val encLoud = codec.encode(loud)
        val encQuiet = codec.encode(quiet)
        assertEquals(n, codec.decode(encLoud).size)
        assertEquals(n, codec.decode(encQuiet).size)
        // Silence frames decode near zero even immediately after a loud frame
        // (frame independence: no cross-packet predictor carry-over).
        val afterLoudQuiet = codec.decode(encQuiet)
        assertTrue(afterLoudQuiet.all { kotlin.math.abs(it.toInt()) < 64 })
    }

    @Test
    fun mixed_tone_and_noise_1000_frames_all_decode_nonempty() {
        val n = ImaAdpcmCodec.FRAME_SAMPLES
        var decodedCount = 0
        var rng = 12345L
        for (f in 0 until 1000) {
            val pcm = ShortArray(n)
            for (i in 0 until n) {
                rng = (rng * 6364136223846793005L + 1442695040888963407L)
                val noise = ((rng ushr 48).toInt() and 0x3FF) - 512
                pcm[i] = ((cos(2.0 * PI * 800.0 * i / ImaAdpcmCodec.SAMPLE_RATE) * 5000.0).toInt() + noise).toShort()
            }
            val out = codec.decode(codec.encode(pcm))
            if (out.size == n) decodedCount++
        }
        assertEquals(1000, decodedCount)
    }

    @Test
    fun non_adpcm_packet_is_rejected_safely() {
        assertEquals(0, codec.decode(ByteArray(61)).size)
        assertEquals(0, codec.decode(byteArrayOf(1, 2, 3)).size)
    }

    @Test
    fun encode_is_fast_enough_for_realtime_50fps() {
        val n = ImaAdpcmCodec.FRAME_SAMPLES
        val pcm = ShortArray(n) { i -> (sqrt(i.toDouble()) * 300).toInt().toShort() }
        val start = System.nanoTime()
        repeat(500) { codec.encode(pcm) }
        val perFrameMs = (System.nanoTime() - start) / 1_000_000.0 / 500.0
        assertTrue("encode must take < 2 ms/frame, took $perFrameMs ms", perFrameMs < 2.0)
    }
}
