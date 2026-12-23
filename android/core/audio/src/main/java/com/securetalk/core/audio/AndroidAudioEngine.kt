package com.securetalk.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.securetalk.core.audio.codec.AudioCodec
import com.securetalk.core.audio.codec.MediaCodecCodec
import com.securetalk.core.audio.jitter.JitterBuffer
import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.EncodedFrame
import com.securetalk.core.common.model.ChannelId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [AudioEngine] over android.media:
 *  - Capture: AudioRecord, VOICE_COMMUNICATION source (AEC/NS in the audio path),
 *    plus explicit AcousticEchoCanceler / NoiseSuppressor when available.
 *  - Playback: AudioTrack PERFORMANCE_MODE_LOW_LATENCY, USAGE_VOICE_COMMUNICATION.
 *  - Codec: MediaCodec Opus on API 29+, AAC-LC fallback on 26-28 (see AudioCodec docs).
 *  - Jitter buffer: adaptive, bounded at 400 ms; PLC = silence frame + plc flag.
 *  - Routing: [AudioRouter] over AudioManager communication devices + device callback.
 */
class AndroidAudioEngine(
    context: Context,
    scope: CoroutineScope? = null,
) : AudioEngine {

    private val appContext = context.applicationContext
    private val engineScope = scope ?: CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val router = AudioRouter(audioManager)

    private val frameSamples = MediaCodecCodec.FRAME_SAMPLES

    private val _captureFrames = MutableSharedFlow<EncodedFrame>(
        replay = 0, extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Capture output is ENCODED (Opus/AAC-LC), never raw PCM.
     *
     * The encoder used to be applied nowhere: capture emitted 16-bit PCM while
     * playback fed every payload straight into [AudioCodec.decode], so the
     * receiver handed plain PCM to an Opus decoder, got zero samples back and
     * played silence — "connected but no audio" in both online and offline mode.
     * Encoding lives here because this class already owns the codec instance.
     */
    override val captureFrames: SharedFlow<EncodedFrame> = _captureFrames.asSharedFlow()

    private val _route = MutableStateFlow(AudioRoute.EARPIECE)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()

    private val _routeOptions = MutableStateFlow<List<AudioRoute>>(emptyList())
    override val routeOptions: StateFlow<List<AudioRoute>> = _routeOptions.asStateFlow()

    private val capturing = AtomicBoolean(false)

    /** Consecutive frames the encoder produced nothing for; drives the rebuild path. */
    private val encodeFailures = java.util.concurrent.atomic.AtomicInteger(0)

    /** Decode misses in a row; a decoder that stays silent gets rebuilt once. */
    private val decodeFailures = java.util.concurrent.atomic.AtomicInteger(0)

    private var record: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null

    private var track: AudioTrack? = null
    private var playbackJob: Job? = null
    private var activePlaybackChannel: ChannelId? = null
    private val jitterBuffers = ConcurrentHashMap<String, JitterBuffer<ByteArray>>()
    private val plcCounters = ConcurrentHashMap<String, Long>()

    /**
     * Encoder and decoder are SEPARATE instances on purpose.
     *
     * [MediaCodecAudioCodec.release] tears down both halves of the object, so a
     * shared instance meant "rebuild the encoder after a glitch" also killed
     * playback, and vice versa. Splitting them makes each side independently
     * recoverable.
     */
    private var captureCodec: AudioCodec? = null
    private var playbackCodec: AudioCodec? = null
    private val codecLock = Any()
    private var unregisterRouter: (() -> Unit)? = null

    override suspend fun startCapture(): Result<Unit> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        try {
            if (capturing.get()) return@withContext Result.success(Unit)

            DiagLog.i(TAG, "startCapture: initializing AudioRecord")
            val minBuf = AudioRecord.getMinBufferSize(
                MediaCodecCodec.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            require(minBuf > 0) { "AudioRecord min buffer invalid" }

            val rec = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(MediaCodecCodec.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, frameSamples * 2 * 10))
                .build()
            require(rec.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized (mic permission?)" }
            DiagLog.i(
                TAG,
                "AudioRecord ready: state=INITIALIZED source=VOICE_COMMUNICATION rate=${MediaCodecCodec.SAMPLE_RATE} " +
                    "minBuf=$minBuf session=${rec.audioSessionId}",
            )

            record = rec
            val session = rec.audioSessionId
            if (session != 0) {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(session)?.apply { enabled = true }
                    DiagLog.i(TAG, "AEC enabled=${echoCanceler?.enabled}")
                }
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(session)?.apply { enabled = true }
                    DiagLog.i(TAG, "NS enabled=${noiseSuppressor?.enabled}")
                }
            }

            ensureCaptureCodec()

            capturing.set(true)
            captureJob = engineScope.launch { captureLoop(rec) }
            Result.success(Unit)
        } catch (e: Exception) {
            DiagLog.e(TAG, "startCapture FAILED", e)
            Result.failure(e)
        }
    }

    /**
     * Reads the microphone, re-blocks whatever AudioRecord returns into exact
     * [frameSamples] windows and publishes the ENCODED packet.
     *
     * `AudioRecord.read` is allowed to return a partial window (driver dependent);
     * feeding such a short buffer straight to MediaCodec changes the frame duration
     * and desynchronises the decoder, so partial reads are accumulated here until a
     * complete 20 ms window is available.
     */
    private suspend fun captureLoop(rec: AudioRecord) {
        val readBuffer = ShortArray(frameSamples)
        val pending = ShortArray(frameSamples)
        var pendingCount = 0
        var framesCaptured = 0
        var framesEmitted = 0
        var readErrors = 0

        try {
            rec.startRecording()
            DiagLog.i(TAG, "captureLoop: recording started state=${rec.recordingState}")
        } catch (e: Exception) {
            DiagLog.e(TAG, "captureLoop: startRecording FAILED", e)
            capturing.set(false)
            return
        }
        try {
            while (engineScope.isActive && capturing.get()) {
                val read = rec.read(readBuffer, 0, readBuffer.size)
                if (read <= 0) {
                    // Negative values are AudioRecord error codes (-3 bad value, -6 dead object...).
                    if (DiagLog.shouldLog("cap_read_err", first = 3, every = 25)) {
                        DiagLog.w(TAG, "captureLoop: read returned $read (errors=$readErrors)")
                    }
                    readErrors++
                    kotlinx.coroutines.delay(5)
                    continue
                }
                var offset = 0
                while (offset < read) {
                    // Fill the pending window; emit once it is exactly one frame long.
                    val take = minOf(read - offset, frameSamples - pendingCount)
                    System.arraycopy(readBuffer, offset, pending, pendingCount, take)
                    pendingCount += take
                    offset += take
                    if (pendingCount == frameSamples) {
                        pendingCount = 0
                        framesCaptured++
                        // RMS of the captured window: proves the mic is actually
                        // delivering audio (a dead/silenced mic reads zeros).
                        if (framesCaptured <= 5 || framesCaptured % 50 == 0) {
                            DiagLog.i(TAG, "mic frame #$framesCaptured rms=${rmsOf(pending)} peak=${peakOf(pending)}")
                        }
                        val encoded = encodeOrRecover(pending) ?: continue
                        framesEmitted++
                        if (framesEmitted <= 3 || framesEmitted % 50 == 0) {
                            DiagLog.i(TAG, "encoded frame #$framesEmitted bytes=${encoded.size} (captured=$framesCaptured)")
                        }
                        _captureFrames.tryEmit(EncodedFrame(encoded, MediaCodecCodec.SAMPLE_RATE))
                    }
                }
            }
        } catch (e: Exception) {
            DiagLog.e(TAG, "captureLoop crashed after captured=$framesCaptured emitted=$framesEmitted", e)
        } finally {
            DiagLog.i(TAG, "captureLoop ended: captured=$framesCaptured emitted=$framesEmitted readErrors=$readErrors")
            runCatching { rec.stop() }
        }
    }

    private fun rmsOf(samples: ShortArray): Int {
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return kotlin.math.sqrt(sum / samples.size).toInt()
    }

    private fun peakOf(samples: ShortArray): Int {
        var max = 0
        for (s in samples) {
            val a = kotlin.math.abs(s.toInt())
            if (a > max) max = a
        }
        return max
    }

    /**
     * Encodes one PCM window, rebuilding the encoder once if it keeps returning
     * nothing.
     *
     * A single empty result is normal (encoder warm-up / pipeline latency in the
     * first 20 ms), so recovery only kicks in after repeated misses; rebuilding on
     * the very first frame would make every press start with a codec restart.
     */
    private fun encodeOrRecover(samples: ShortArray): ByteArray? {
        val codec = ensureCaptureCodec()
        if (codec == null) {
            if (DiagLog.shouldLog("enc_codec_null", first = 1, every = 100)) {
                DiagLog.e(TAG, "encode: capture codec unavailable (MediaCodec create failed)")
            }
            return null
        }
        val first = runCatching { codec.encode(samples) }.getOrNull()
        if (first != null && first.isNotEmpty()) {
            encodeFailures.set(0)
            return first
        }
        if (DiagLog.shouldLog("enc_empty", first = 3, every = 50)) {
            DiagLog.w(TAG, "encode: empty output (failures=${encodeFailures.get()})")
        }
        if (encodeFailures.incrementAndGet() < ENCODE_FAILURES_BEFORE_REBUILD) return null

        encodeFailures.set(0)
        DiagLog.w(TAG, "encode: rebuilding capture codec after repeated empty output")
        val rebuilt = rebuildCaptureCodec() ?: return null
        val retry = runCatching { rebuilt.encode(samples) }.getOrNull()
        return retry?.takeIf { it.isNotEmpty() }
    }

    private fun ensureCaptureCodec(): AudioCodec? = synchronized(codecLock) {
        captureCodec ?: runCatching {
            MediaCodecCodec.create().also { it.startEncoder() }
        }.getOrNull()?.also { captureCodec = it }
    }

    private fun ensurePlaybackCodec(): AudioCodec? = synchronized(codecLock) {
        playbackCodec ?: runCatching {
            MediaCodecCodec.create().also { it.startDecoder() }
        }.getOrNull()?.also { playbackCodec = it }
    }

    /** Drops the current encoder and builds a fresh one; null when the device cannot. */
    private fun rebuildCaptureCodec(): AudioCodec? = synchronized(codecLock) {
        runCatching { captureCodec?.release() }
        captureCodec = null
        runCatching { MediaCodecCodec.create().also { it.startEncoder() } }
            .getOrNull()
            ?.also { captureCodec = it }
    }

    override suspend fun stopCapture() {
        DiagLog.i(TAG, "stopCapture")
        capturing.set(false)
        captureJob?.cancel()
        captureJob = null
        echoCanceler?.release()
        noiseSuppressor?.release()
        echoCanceler = null
        noiseSuppressor = null
        record?.release()
        record = null
        encodeFailures.set(0)
        // Flush (not release) so the next press reuses a warm encoder; the decoder
        // belongs to playback and must not be touched here.
        runCatching { captureCodec?.flush() }
    }

    override suspend fun startPlayback(channelId: ChannelId) {
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            DiagLog.i(TAG, "startPlayback channel=${channelId.value}")
            stopPlaybackInternal()
            jitterBuffers.getOrPut(channelId.value) { JitterBuffer() }.clear()
            activePlaybackChannel = channelId

            val minBuf = AudioTrack.getMinBufferSize(
                MediaCodecCodec.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val newTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(MediaCodecCodec.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minBuf * 2, frameSamples * 2 * 8))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            newTrack.play()
            track = newTrack
            DiagLog.i(TAG, "AudioTrack ready: state=${newTrack.state} playState=${newTrack.playState} minBuf=$minBuf session=${newTrack.audioSessionId}")

            ensurePlaybackCodec()
            decodeFailures.set(0)

            playbackJob = engineScope.launch { playbackLoop(channelId) }
        }
    }

    private suspend fun playbackLoop(channelId: ChannelId) {
        val t = track ?: return
        val silence = ShortArray(frameSamples)
        var packetsDecoded = 0
        var underflows = 0
        while (engineScope.isActive && activePlaybackChannel == channelId && t.state == AudioTrack.STATE_INITIALIZED) {
            val encoded = jitterBuffers[channelId.value]?.pop()
            // Track how many consecutive packets produced no audio, so a decoder
            // stuck in a broken state is rebuilt instead of staying silent for the
            // rest of the call.
            val decoded = if (encoded == null) {
                // Underflow: packet-loss concealment with a silence frame (plc counted).
                plcCounters.merge(channelId.value, 1L, Long::plus)
                underflows++
                if (DiagLog.shouldLog("play_underflow", first = 3, every = 100)) {
                    DiagLog.i(TAG, "playback: jitter underflow (total=$underflows, packetsDecoded=$packetsDecoded)")
                }
                null
            } else {
                decodeOrRecover(encoded)
            }

            // Never write an empty buffer: AudioTrack rejects it and the loop spins.
            val pcm = if (decoded == null || decoded.isEmpty()) silence else decoded
            if (decoded != null && decoded.isNotEmpty()) {
                packetsDecoded++
                if (packetsDecoded <= 3 || packetsDecoded % 50 == 0) {
                    DiagLog.i(TAG, "playback: packet #$packetsDecoded encodedBytes=${encoded?.size} pcmSamples=${decoded.size} rms=${rmsOf(decoded)}")
                }
            }
            val written = t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
            if (written < 0 && DiagLog.shouldLog("play_write_err", first = 3, every = 50)) {
                DiagLog.w(TAG, "playback: AudioTrack.write returned $written")
            }

            // Sound that is not playing at real time either underruns or builds latency.
            // Wait for one frame duration so playback consumes exactly one frame.
            kotlinx.coroutines.delay(FRAME_MS.toLong())
        }
        DiagLog.i(TAG, "playbackLoop ended channel=${channelId.value} decoded=$packetsDecoded underflows=$underflows")
    }

    /**
     * Decodes one packet, rebuilding the decoder once after repeated failures.
     *
     * A single empty decode is normal while the decoder primes its pipeline, so the
     * rebuild only triggers after [DECODE_FAILURES_BEFORE_REBUILD] misses in a row.
     * A rebuilt decoder is stateless, which is acceptable for PTT: the next packet
     * is a fresh independent frame.
     */
    private fun decodeOrRecover(encoded: ByteArray): ShortArray? {
        val codec = ensurePlaybackCodec()
        if (codec == null) {
            if (DiagLog.shouldLog("dec_codec_null", first = 1, every = 100)) {
                DiagLog.e(TAG, "decode: playback codec unavailable (MediaCodec create failed)")
            }
            return null
        }
        val first = runCatching { codec.decode(encoded) }.getOrNull()
        if (first != null && first.isNotEmpty()) {
            decodeFailures.set(0)
            return first
        }
        if (DiagLog.shouldLog("dec_empty", first = 3, every = 50)) {
            DiagLog.w(TAG, "decode: empty output for ${encoded.size}-byte packet (failures=${decodeFailures.get()})")
        }
        if (decodeFailures.incrementAndGet() < DECODE_FAILURES_BEFORE_REBUILD) return null

        decodeFailures.set(0)
        DiagLog.w(TAG, "decode: rebuilding playback codec after repeated empty output")
        val rebuilt = rebuildPlaybackCodec() ?: return null
        return runCatching { rebuilt.decode(encoded) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun rebuildPlaybackCodec(): AudioCodec? = synchronized(codecLock) {
        runCatching { playbackCodec?.release() }
        playbackCodec = null
        runCatching { MediaCodecCodec.create().also { it.startDecoder() } }
            .getOrNull()
            ?.also { playbackCodec = it }
    }

    override suspend fun stopPlayback() {
        kotlinx.coroutines.withContext(Dispatchers.IO) { stopPlaybackInternal() }
    }

    private fun stopPlaybackInternal() {
        playbackJob?.cancel()
        playbackJob = null
        activePlaybackChannel = null
        track?.pause()
        track?.release()
        track = null
        jitterBuffers.values.forEach { it.clear() }
    }

    override fun submitEncoded(channelId: ChannelId, encodedPayload: ByteArray, plc: Boolean) {
        if (DiagLog.shouldLog("submit_${channelId.value}", first = 3, every = 50)) {
            DiagLog.i(TAG, "submitEncoded channel=${channelId.value} bytes=${encodedPayload.size}")
        }
        val jitter = jitterBuffers.getOrPut(channelId.value) { JitterBuffer() }
        jitter.push(encodedPayload)
    }

    override suspend fun setRoute(newRoute: AudioRoute) {
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            router.setRoute(newRoute)
            _route.value = router.currentRoute()
        }
    }

    fun start() {
        _route.value = router.currentRoute()
        _routeOptions.value = router.availableRoutes()
        unregisterRouter = router.registerDeviceChangedListener {
            _routeOptions.value = router.availableRoutes()
        }
    }

    override fun release() {
        capturing.set(false)
        captureJob?.cancel()
        playbackJob?.cancel()
        echoCanceler?.release()
        noiseSuppressor?.release()
        record?.release()
        track?.release()
        synchronized(codecLock) {
            runCatching { captureCodec?.release() }
            runCatching { playbackCodec?.release() }
            captureCodec = null
            playbackCodec = null
        }
        encodeFailures.set(0)
        decodeFailures.set(0)
        record = null
        track = null
        echoCanceler = null
        noiseSuppressor = null
        unregisterRouter?.invoke()
        unregisterRouter = null
        jitterBuffers.clear()
        engineScope.cancel()
    }

    private companion object {
        const val TAG = "Audio"

        /** Rebuild the encoder only after this many consecutive empty results. */
        const val ENCODE_FAILURES_BEFORE_REBUILD = 5

        /** Same idea for playback, slightly more tolerant (decoder priming is slower). */
        const val DECODE_FAILURES_BEFORE_REBUILD = 8

        /** One frame duration at 20 ms/frame — playback pacing. */
        const val FRAME_MS = 20
    }
}
