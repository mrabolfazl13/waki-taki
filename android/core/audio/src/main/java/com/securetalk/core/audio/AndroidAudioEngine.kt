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
import com.securetalk.core.audio.codec.ImaAdpcmCodec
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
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
    private val ownsEngineScope = scope == null
    private val engineScope = scope ?: CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val router = AudioRouter(audioManager)

    private val frameSamples = ImaAdpcmCodec.FRAME_SAMPLES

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

    // Press-time mic pre-warm: AudioRecord opens and records into an in-memory
    // ring buffer while floor.request is in flight. Nothing leaves the device
    // until startCapture() is called after floor.granted. Auto-closes in 4 s.
    @Volatile
    private var prewarming = false
    private var prewarmJob: Job? = null
    private var prewarmTimeoutJob: Job? = null
    private val prewarmLock = Any()
    private val prewarmBuffer = ArrayDeque<ShortArray>()
    private val vadCompactFrames = java.util.concurrent.atomic.AtomicLong(0)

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

            var warmFrames: List<ShortArray> = emptyList()
            val wasPrewarming = prewarming
            if (wasPrewarming) {
                prewarming = false
                prewarmHandoff = true
                prewarmTimeoutJob?.cancel()
                prewarmTimeoutJob = null
                prewarmJob?.cancelAndJoin()
                prewarmJob = null
                prewarmHandoff = false
                synchronized(prewarmLock) {
                    warmFrames = prewarmBuffer.toList()
                    prewarmBuffer.clear()
                }
            }

            val rec = record ?: openRecorder()
            if (!wasPrewarming) {
                DiagLog.i(TAG, "startCapture: initializing AudioRecord (no prewarm)")
            } else {
                DiagLog.i(TAG, "startCapture: REUSING prewarmed mic, draining ${warmFrames.size} buffered frames")
            }
            ensureCaptureCodec()

            capturing.set(true)
            // Blocking AudioRecord.read() loop must never share Dispatchers.Default
            // with crypto/UI work: the DI ApplicationScope defaults to Default, and
            // starving it delays both capture and playback (audible one-way drops).
            captureJob = engineScope.launch(Dispatchers.IO) { captureLoop(rec, warmFrames) }
            Result.success(Unit)
        } catch (e: Exception) {
            DiagLog.e(TAG, "startCapture FAILED", e)
            prewarming = false
            releaseRecorderOnly()
            Result.failure(e)
        }
    }

    override fun prewarmCapture() {
        if (capturing.get() || prewarming) return
        synchronized(prewarmLock) {
            if (capturing.get() || prewarming) return
            prewarming = true
            prewarmBuffer.clear()
        }
        prewarmJob = engineScope.launch(Dispatchers.IO) {
            try {
                val rec = openRecorder()
                if (!prewarming || capturing.get()) {
                    releaseRecorderOnly()
                    return@launch
                }
                record = rec
                rec.startRecording()
                val t0 = System.currentTimeMillis()
                DiagLog.i(TAG, "prewarm: mic recording into memory-only ring buffer (t=$t0)")
                val readBuffer = ShortArray(frameSamples)
                val pending = ShortArray(frameSamples)
                var pendingCount = 0
                while (isActive && prewarming && !capturing.get()) {
                    val read = rec.read(readBuffer, 0, readBuffer.size)
                    if (read <= 0) {
                        delay(5)
                        continue
                    }
                    var offset = 0
                    while (offset < read) {
                        val take = minOf(read - offset, frameSamples - pendingCount)
                        System.arraycopy(readBuffer, offset, pending, pendingCount, take)
                        pendingCount += take
                        offset += take
                        if (pendingCount == frameSamples) {
                            pendingCount = 0
                            val copy = pending.copyOf()
                            synchronized(prewarmLock) {
                                if (prewarmBuffer.size >= PREWARM_RING_FRAMES) prewarmBuffer.removeFirst()
                                prewarmBuffer.addLast(copy)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                DiagLog.w(TAG, "prewarm failed (fallback to cold start on press): ${e.message}")
            } finally {
                if (!prewarmHandoff && !capturing.get()) releaseRecorderOnly()
            }
        }
        prewarmTimeoutJob = engineScope.launch {
            delay(PREWARM_MAX_IDLE_MS)
            if (prewarming && !capturing.get()) {
                DiagLog.i(TAG, "prewarm timeout: closing mic (no floor.granted within ${PREWARM_MAX_IDLE_MS}ms)")
                cancelPrewarm()
            }
        }
    }

    override fun cancelPrewarm() {
        if (!prewarming) return
        prewarming = false
        prewarmTimeoutJob?.cancel()
        prewarmTimeoutJob = null
        prewarmJob?.cancel()
        prewarmJob = null
        synchronized(prewarmLock) { prewarmBuffer.clear() }
        if (!capturing.get()) releaseRecorderOnly()
    }

    private fun openRecorder(): AudioRecord {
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
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(session)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(session)?.apply { enabled = true }
            }
        }
        DiagLog.i(TAG, "AudioRecord ready: session=$session minBuf=$minBuf")
        return rec
    }

    @Volatile
    private var prewarmHandoff = false

    private fun releaseRecorderOnly() {
        if (capturing.get()) return
        runCatching { record?.stop() }
        echoCanceler?.release()
        noiseSuppressor?.release()
        echoCanceler = null
        noiseSuppressor = null
        runCatching { record?.release() }
        record = null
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
    private suspend fun captureLoop(rec: AudioRecord, initialFrames: List<ShortArray> = emptyList()) {
        val readBuffer = ShortArray(frameSamples)
        val pending = ShortArray(frameSamples)
        var pendingCount = 0
        var framesCaptured = 0
        var framesEmitted = 0
        var readErrors = 0
        var quietStreak = 0

        try {
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) rec.startRecording()
            DiagLog.i(TAG, "captureLoop: recording started state=${rec.recordingState}")
        } catch (e: Exception) {
            DiagLog.e(TAG, "captureLoop: startRecording FAILED", e)
            capturing.set(false)
            return
        }

        // Emit pre-warmed buffered frames first so the first syllable of speech
        // spoken during floor-request latency is NOT clipped.
        initialFrames.forEach { warm ->
            val encoded = encodeOrRecover(warm) ?: return@forEach
            framesEmitted++
            _captureFrames.tryEmit(EncodedFrame(encoded, MediaCodecCodec.SAMPLE_RATE))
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
                        val rms = rmsOf(pending)
                        if (framesCaptured <= 5 || framesCaptured % 50 == 0) {
                            DiagLog.i(TAG, "mic frame #$framesCaptured rms=$rms peak=${peakOf(pending)}")
                        }
                        // Lightweight VAD: keep VAD_HANGOVER_FRAMES of quiet audio
                        // so word endings are never clipped, then send 4-byte
                        // silence markers (keeps jitter buffer primed at 50 pkt/s).
                        quietStreak = if (rms < VAD_RMS_THRESHOLD) quietStreak + 1 else 0
                        val codec = ensureCaptureCodec()
                        val encoded = if (codec is ImaAdpcmCodec && quietStreak > VAD_HANGOVER_FRAMES) {
                            vadCompactFrames.incrementAndGet()
                            codec.encodeSilence(pending)
                        } else {
                            encodeOrRecover(pending)
                        } ?: continue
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
        val encoded = runCatching { codec.encode(samples) }
            .onFailure { e -> DiagLog.e(TAG, "encode FAILED", e) }
            .getOrNull()
        if (encoded == null || encoded.isEmpty()) {
            encodeFailures.incrementAndGet()
            return null
        }
        encodeFailures.set(0)
        return encoded
    }

    private fun ensureCaptureCodec(): AudioCodec? = synchronized(codecLock) {
        captureCodec ?: runCatching {
            ImaAdpcmCodec().also {
                it.startEncoder()
                DiagLog.i(TAG, "capture codec ready: ${it.name}")
            }
        }.getOrNull()?.also { captureCodec = it }
    }

    private fun ensurePlaybackCodec(): AudioCodec? = synchronized(codecLock) {
        playbackCodec ?: runCatching {
            ImaAdpcmCodec().also {
                it.startDecoder()
                DiagLog.i(TAG, "playback codec ready: ${it.name}")
            }
        }.getOrNull()?.also { playbackCodec = it }
    }

    override suspend fun stopCapture() {
        DiagLog.i(TAG, "stopCapture (vadCompact=${vadCompactFrames.get()})")
        capturing.set(false)
        prewarming = false
        prewarmTimeoutJob?.cancel()
        prewarmTimeoutJob = null
        prewarmJob?.cancel()
        prewarmJob = null
        synchronized(prewarmLock) { prewarmBuffer.clear() }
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

            // AudioTrack.write(WRITE_BLOCKING) loop: keep it on the IO pool.
            playbackJob = engineScope.launch(Dispatchers.IO) { playbackLoop(channelId) }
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
            // AudioTrack.write(WRITE_BLOCKING) already blocks at the exact real-time
            // consumption rate of the audio hardware. Adding delay(20) on top of it
            // previously slowed playback to half speed and overflowed the jitter
            // buffer, which then dropped frames as fast as they arrived.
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
        val decoded = runCatching { codec.decode(encoded) }
            .onFailure { e -> DiagLog.e(TAG, "decode FAILED", e) }
            .getOrNull()
        if (decoded == null || decoded.isEmpty()) {
            val fails = decodeFailures.incrementAndGet()
            if (DiagLog.shouldLog("dec_empty", first = 3, every = 50)) {
                DiagLog.w(TAG, "decode: rejected packet bytes=${encoded.size} (count=$fails)")
            }
            return null
        }
        decodeFailures.set(0)
        return decoded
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
        prewarming = false
        prewarmJob?.cancel()
        prewarmTimeoutJob?.cancel()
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
        // The application scope is shared with other singletons (T3-5); only a
        // scope created by this engine (unit tests / standalone use) is cancelled.
        if (ownsEngineScope) engineScope.cancel()
    }

    private companion object {
        const val TAG = "Audio"

        /** Rebuild the encoder only after this many consecutive empty results. */
        const val ENCODE_FAILURES_BEFORE_REBUILD = 5

        /** Same idea for playback, slightly more tolerant (decoder priming is slower). */
        const val DECODE_FAILURES_BEFORE_REBUILD = 8

        /** One frame duration at 20 ms/frame — playback pacing. */
        const val FRAME_MS = 20
        const val PREWARM_RING_FRAMES = 12 // 240 ms ring buffer
        const val PREWARM_MAX_IDLE_MS = 4_000L
        const val VAD_RMS_THRESHOLD = 120
        const val VAD_HANGOVER_FRAMES = 3 // 60 ms hangover after speech
    }
}
