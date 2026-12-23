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

            record = rec
            val session = rec.audioSessionId
            if (session != 0) {
                if (AcousticEchoCanceler.isAvailable()) echoCanceler = AcousticEchoCanceler.create(session)?.apply { enabled = true }
                if (NoiseSuppressor.isAvailable()) noiseSuppressor = NoiseSuppressor.create(session)?.apply { enabled = true }
            }

            ensureCaptureCodec()

            capturing.set(true)
            captureJob = engineScope.launch { captureLoop(rec) }
            Result.success(Unit)
        } catch (e: Exception) {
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

        rec.startRecording()
        try {
            while (engineScope.isActive && capturing.get()) {
                val read = rec.read(readBuffer, 0, readBuffer.size)
                if (read <= 0) {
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
                        val encoded = encodeOrRecover(pending) ?: continue
                        _captureFrames.tryEmit(EncodedFrame(encoded, MediaCodecCodec.SAMPLE_RATE))
                    }
                }
            }
        } finally {
            runCatching { rec.stop() }
        }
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
        val codec = ensureCaptureCodec() ?: return null
        val first = runCatching { codec.encode(samples) }.getOrNull()
        if (first != null && first.isNotEmpty()) {
            encodeFailures.set(0)
            return first
        }
        if (encodeFailures.incrementAndGet() < ENCODE_FAILURES_BEFORE_REBUILD) return null

        encodeFailures.set(0)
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

            ensurePlaybackCodec()
            decodeFailures.set(0)

            playbackJob = engineScope.launch { playbackLoop(channelId) }
        }
    }

    private suspend fun playbackLoop(channelId: ChannelId) {
        val t = track ?: return
        val silence = ShortArray(frameSamples)
        while (engineScope.isActive && activePlaybackChannel == channelId && t.state == AudioTrack.STATE_INITIALIZED) {
            val encoded = jitterBuffers[channelId.value]?.pop()
            // Track how many consecutive packets produced no audio, so a decoder
            // stuck in a broken state is rebuilt instead of staying silent for the
            // rest of the call.
            val decoded = if (encoded == null) {
                // Underflow: packet-loss concealment with a silence frame (plc counted).
                plcCounters.merge(channelId.value, 1L, Long::plus)
                null
            } else {
                decodeOrRecover(encoded)
            }

            // Never write an empty buffer: AudioTrack rejects it and the loop spins.
            val pcm = if (decoded == null || decoded.isEmpty()) silence else decoded
            t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)

            // Sound that is not playing at real time either underruns or builds latency.
            // Wait for one frame duration so playback consumes exactly one frame.
            kotlinx.coroutines.delay(FRAME_MS.toLong())
        }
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
        val codec = ensurePlaybackCodec() ?: return null
        val first = runCatching { codec.decode(encoded) }.getOrNull()
        if (first != null && first.isNotEmpty()) {
            decodeFailures.set(0)
            return first
        }
        if (decodeFailures.incrementAndGet() < DECODE_FAILURES_BEFORE_REBUILD) return null

        decodeFailures.set(0)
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
        /** Rebuild the encoder only after this many consecutive empty results. */
        const val ENCODE_FAILURES_BEFORE_REBUILD = 5

        /** Same idea for playback, slightly more tolerant (decoder priming is slower). */
        const val DECODE_FAILURES_BEFORE_REBUILD = 8

        /** One frame duration at 20 ms/frame — playback pacing. */
        const val FRAME_MS = 20
    }
}
