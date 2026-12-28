package com.securetalk.core.security.group

import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.domain.SecureSessionManager
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.MediaPacketCodec
import com.securetalk.core.common.domain.GroupKeyManager
import com.securetalk.core.security.engine.CryptoEngine
import com.securetalk.core.security.engine.NonceDeriver
import com.securetalk.core.security.engine.ReplayWindow
import com.securetalk.core.security.session.DeviceIdentityManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap

/** Transport for sender-key envelopes: REST (`keys/distribute`) online, WS relay on local host. */
interface EnvelopeTransport {
    suspend fun distribute(envelopes: List<KeyEnvelope>): Result<Unit>
    val incoming: Flow<KeyEnvelope>
}

/** Directory of member devices for a channel (Room cache + REST refresh). */
interface ChannelMemberDirectory {
    suspend fun memberDevices(channelId: ChannelId): List<DeviceId>
}

/** Persisted sender-key entry. */
data class SenderKeyEntry(
    val channelId: ChannelId,
    val epoch: Long,
    val sender: DeviceId,
    val seed: ByteArray,
)

/**
 * Signal Sender-Key group media scheme (ARCHITECTURE 3.3), hardened:
 *
 *  - Each sender holds a 32-byte sender-key seed per (channel, epoch).
 *  - AES-256 key + 4-byte salt derived via HKDF-SHA256 from the seed.
 *  - Nonce = 12B big-endian sequence counter XOR 4B salt (never reused per key).
 *  - AAD binds the channel, epoch, sender_device_id and sequence, so ciphertext
 *    cannot be replayed into another channel even if a seed were ever shared.
 *  - Every plaintext frame is wrapped in a padded container (`STV2` magic +
 *    length + payload + random padding to a fixed 512-byte block). Speech,
 *    compact VAD silence markers and any other frame type produce identical
 *    ciphertext lengths, so a relay/observer cannot tell when somebody talks.
 *  - Seeds are distributed pairwise-encrypted via [SecureSessionManager], which
 *    verifies the peer's prekey signature and pins the peer identity key.
 *  - Membership change -> epoch sync/rotation -> fresh seed; receivers reject
 *    stale epochs and revoked senders; sliding replay window of 128 sequences.
 *  - Old seeds are zeroed when replaced/rotated and never written to disk.
 */
class SenderKeyManager(
    private val engine: CryptoEngine,
    private val sessionManager: SecureSessionManager,
    private val identityManager: DeviceIdentityManager,
    private val envelopeTransport: EnvelopeTransport,
    private val memberDirectory: ChannelMemberDirectory,
) : GroupKeyManager {

    private val mutex = Mutex()

    /** (channel -> epoch) this device's current sender key seeds. */
    private val ownKeys = ConcurrentHashMap<String, Pair<Long, ByteArray>>() // channelId -> (epoch, seed)
    private val peerKeys = ConcurrentHashMap<String, MutableMap<String, SenderKeyEntry>>() // channel -> sender -> entry
    private val replayWindows = ConcurrentHashMap<String, ReplayWindow>() // channel|sender|epoch
    private val revokedSenders = ConcurrentHashMap.newKeySet<String>() // channel|sender
    private val localEpoch = ConcurrentHashMap<String, Long>() // channelId -> epoch
    private val sendSequences = ConcurrentHashMap<String, Long>() // channelId -> next seq

    override suspend fun ensureSenderKey(channelId: ChannelId, members: List<DeviceId>): Result<Unit> = mutex.withLock {
        try {
            val epoch = localEpoch.getOrPut(channelId.value) { DEFAULT_EPOCH }
            val existing = ownKeys[channelId.value]
            if (existing == null || existing.first != epoch) {
                // Never reuse a seed across epochs: a fresh random seed gives a
                // fresh AES key + salt, so nonces can never repeat across rotation.
                existing?.let { wipeKey(it.second) }
                ownKeys[channelId.value] = epoch to engine.randomBytes(32)
            }
            distributeToMembers(channelId, epoch)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun rotateEpoch(channelId: ChannelId): Result<Long> = mutex.withLock {
        try {
            val newEpoch = (localEpoch[channelId.value] ?: DEFAULT_EPOCH) + 1
            advanceEpochLocked(channelId, newEpoch)
            ownKeys[channelId.value] = newEpoch to engine.randomBytes(32)
            distributeToMembers(channelId, newEpoch)
            Result.success(newEpoch)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun syncEpoch(channelId: ChannelId, epoch: Long): Result<Unit> = mutex.withLock {
        try {
            if (epoch <= 0L) return Result.success(Unit)
            val current = localEpoch.getOrPut(channelId.value) { DEFAULT_EPOCH }
            when {
                epoch > current -> {
                    advanceEpochLocked(channelId, epoch)
                    DiagLog.i(TAG, "epoch advanced channel=${channelId.value} $current -> $epoch (keys wiped)")
                }
                epoch == current -> {
                    // Drop a stale own key generated for an earlier epoch.
                    ownKeys[channelId.value]?.let { own ->
                        if (own.first != epoch) {
                            wipeKey(own.second)
                            ownKeys.remove(channelId.value)
                        }
                    }
                }
                else -> {
                    // Authoritative sync (`joined` from the host/server) moved the
                    // epoch DOWN: the host restarted in a fresh process, so the
                    // relay is back at epoch 1 while this client still remembers
                    // epoch N. Ignoring the lower value left the client ahead of
                    // the relay forever — its media was dropped as epoch_mismatch
                    // and its sender-key envelopes rejected as "Stale sender-key
                    // epoch" (one-way silence after a host restart). Adopt the
                    // authoritative value and wipe every key bound to the old one.
                    resetEpochLocked(channelId, epoch)
                    DiagLog.w(
                        TAG,
                        "epoch RESET to authoritative channel=${channelId.value} $current -> $epoch " +
                            "(host restarted; keys wiped)",
                    )
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun distributeToMembers(channelId: ChannelId, epoch: Long) {
        val (_, seed) = ownKeys.getValue(channelId.value)
        val me = identityManager.ensureIdentity().identity.deviceId
        val members = memberDirectory.memberDevices(channelId).filterNot { it == me }
        DiagLog.i(TAG, "distribute: channel=${channelId.value} epoch=$epoch members=${members.map { shortId(it) }}")
        if (members.isEmpty()) {
            DiagLog.w(TAG, "distribute: NO target members known - nobody will receive our sender key")
        }
        val envelopes = members.mapNotNull { peer ->
            val session = sessionManager.ensureSession(peer, null).getOrNull()
            if (session == null) {
                DiagLog.e(TAG, "distribute: ensureSession FAILED for ${shortId(peer)}")
                return@mapNotNull null
            }
            val payload = buildSenderKeyPayload(channelId, epoch, me, seed)
            val aad = aadForEnvelope(channelId, epoch)
            val ciphertext = sessionManager.encryptForPeer(peer, payload, aad).getOrNull()
            if (ciphertext == null) {
                DiagLog.e(TAG, "distribute: encryptForPeer FAILED for ${shortId(peer)}")
                return@mapNotNull null
            }
            KeyEnvelope(channelId, epoch, me, peer, ciphertext)
        }
        DiagLog.i(TAG, "distribute: built ${envelopes.size}/${members.size} envelopes")
        if (envelopes.isNotEmpty()) {
            envelopeTransport.distribute(envelopes)
                .onSuccess { DiagLog.i(TAG, "distribute: transport accepted ${envelopes.size} envelopes") }
                .onFailure { DiagLog.e(TAG, "distribute: transport FAILED", it) }
                .getOrThrow()
        }
    }

    override suspend fun encryptMedia(channelId: ChannelId, plaintextFrame: ByteArray): Result<MediaPacket> {
        return try {
            val (epoch, seed) = ownKeys[channelId.value]
                ?: return Result.failure(IllegalStateException("No sender key for $channelId"))
            val seq = nextSequence(channelId.value)
            val (key, salt) = derivedFor(seed)
            val me = identityManager.ensureIdentity().identity.deviceId
            val senderBytes = MediaPacketCodec.deviceIdToBytes(me)
            val aad = mediaAadV2(channelId, epoch, me, seq)
            val nonce = NonceDeriver.derive(seq, salt)
            // Fixed-block padding hides speech activity and frame type (VAD
            // silence markers are 4 bytes, speech is 484 bytes on the wire).
            val padded = sealPlaintextFrame(plaintextFrame)
            val ciphertext = engine.aesGcmEncrypt(key, nonce, padded, aad)
            // Counted unconditionally: rate-limited log lines cannot tell whether
            // the sender really produced 50 packets/s or the sampler hid them.
            if (DiagLog.tick(TP_TX).let { it.total <= 3 || DiagLog.tickSampled(TP_TX, 5_000) }) {
                val stat = DiagLog.stat(TP_TX)
                DiagLog.i(
                    TAG,
                    "tx throughput: total=${stat?.total} seq=$seq epoch=$epoch " +
                        "lastSecond=${stat?.lastSecond}/s peak=${stat?.peakPerSecond}/s",
                )
            }
            Result.success(MediaPacket(epoch.toInt(), me, seq, ciphertext))
        } catch (e: Exception) {
            if (DiagLog.shouldLog("enc_fail_${channelId.value}", first = 3, every = 50)) {
                DiagLog.e(TAG, "encryptMedia FAILED channel=${channelId.value}", e)
            }
            Result.failure(e)
        }
    }

    override suspend fun decryptMedia(channelId: ChannelId, packet: MediaPacket): Result<ByteArray> {
        return try {
            val senderKey = peerKeys[channelId.value]?.get(packet.sender.value)
            if (senderKey == null) {
                if (DiagLog.shouldLog("dec_nokey_${channelId.value}", first = 3, every = 100)) {
                    DiagLog.e(
                        TAG,
                        "decryptMedia: NO sender key for ${shortId(packet.sender)} in ${channelId.value} " +
                            "(known senders=${peerKeys[channelId.value]?.keys?.map { shortId(DeviceId(it)) }})",
                    )
                }
                return Result.failure(IllegalStateException("No sender key for ${packet.sender} at epoch ${packet.epoch}"))
            }
            if (senderKey.epoch != packet.epoch.toLong()) {
                if (DiagLog.shouldLog("dec_epoch_${channelId.value}", first = 3, every = 100)) {
                    DiagLog.e(TAG, "decryptMedia: epoch mismatch packet=${packet.epoch} key=${senderKey.epoch}")
                }
                return Result.failure(IllegalStateException("Stale epoch ${packet.epoch}; current ${senderKey.epoch}"))
            }
            if (revokedSenders.contains(revocationKey(channelId.value, packet.sender.value))) {
                return Result.failure(IllegalStateException("Sender ${packet.sender} revoked"))
            }
            val window = replayWindows.getOrPut(replayKey(channelId.value, packet.sender.value, packet.epoch.toLong())) {
                ReplayWindow(REPLAY_WINDOW)
            }
            // Check the window WITHOUT consuming the sequence first. Only mark a
            // sequence seen once its AEAD tag has been verified, so a forged packet
            // with a high sequence can never silence the real stream.
            synchronized(window) {
                if (!window.wouldAccept(packet.sequence)) {
                    if (DiagLog.shouldLog("dec_replay_${channelId.value}", first = 3, every = 100)) {
                        DiagLog.w(TAG, "decryptMedia: replay/old seq ${packet.sequence} from ${shortId(packet.sender)}")
                    }
                    return Result.failure(IllegalStateException("Replay detected: seq ${packet.sequence}"))
                }
                val (key, salt) = derivedFor(senderKey.seed)
                val senderBytes = MediaPacketCodec.deviceIdToBytes(packet.sender)
                val nonce = NonceDeriver.derive(packet.sequence, salt)
                val aadV2 = mediaAadV2(channelId, packet.epoch.toLong(), packet.sender, packet.sequence)
                val v2Plain = try {
                    engine.aesGcmDecrypt(key, nonce, packet.payload, aadV2)
                } catch (_: Exception) {
                    null
                }
                val plaintext = if (v2Plain != null) {
                    openPlaintextFrame(v2Plain)
                        ?: return Result.failure(IllegalStateException("Malformed padded media frame"))
                } else {
                    // Backward compatibility with senders from before the padded
                    // container existed. Tampering still fails AEAD verification.
                    val legacyAad = NonceDeriver.mediaAad(packet.epoch, senderBytes, packet.sequence)
                    engine.aesGcmDecrypt(key, nonce, packet.payload, legacyAad)
                }
                window.accept(packet.sequence)
                Result.success(plaintext)
            }
                .also { decoded ->
                    if (decoded.isSuccess && DiagLog.tick(TP_RX).let { it.total <= 3 || DiagLog.tickSampled(TP_RX, 5_000) }) {
                        val stat = DiagLog.stat(TP_RX)
                        DiagLog.i(
                            TAG,
                            "rx throughput: total=${stat?.total} lastSecond=${stat?.lastSecond}/s " +
                                "peak=${stat?.peakPerSecond}/s seq=${packet.sequence} from=${shortId(packet.sender)}",
                        )
                    }
                }
                .also {
                    if (DiagLog.shouldLog("dec_ok_${channelId.value}", first = 3, every = 100)) {
                        DiagLog.i(TAG, "decryptMedia: OK seq=${packet.sequence} from ${shortId(packet.sender)} bytes=${it.getOrNull()?.size}")
                    }
                }
        } catch (e: Exception) {
            if (DiagLog.shouldLog("dec_fail_${channelId.value}", first = 5, every = 100)) {
                DiagLog.e(TAG, "decryptMedia: AEAD/parse FAILED seq=${packet.sequence} from ${shortId(packet.sender)}", e)
            }
            Result.failure(e)
        }
    }

    override suspend fun handleEnvelopeReceived(envelope: KeyEnvelope): Result<Unit> = mutex.withLock {
        try {
            val me = identityManager.ensureIdentity().identity.deviceId
            if (envelope.recipientDeviceId != me) return Result.success(Unit) // not for us; ignore
            // No ensureSession() here: the first envelope from a peer carries the
            // X3DH header; decryptFromPeer builds the responder session from it.
            val aad = aadForEnvelope(envelope.channelId, envelope.epoch)
            val plaintext = sessionManager.decryptFromPeer(envelope.senderDeviceId, envelope.ciphertext, aad)
                .getOrThrow()
            val payload = parseSenderKeyPayload(plaintext)
            // The pairwise session authenticates envelope.senderDeviceId; the
            // payload must agree with it, or a member could inject a key claiming
            // to belong to another device.
            if (payload.channel != envelope.channelId) {
                throw SecurityException("Sender-key envelope channel mismatch")
            }
            if (payload.sender != envelope.senderDeviceId) {
                throw SecurityException("Sender-key envelope sender mismatch")
            }
            if (payload.epoch != envelope.epoch) {
                throw SecurityException("Sender-key envelope epoch mismatch")
            }
            if (payload.sender == me) return Result.success(Unit)
            if (revokedSenders.contains(revocationKey(payload.channel.value, payload.sender.value))) {
                throw SecurityException("Sender-key envelope from revoked sender ${shortId(payload.sender)}")
            }
            val knownEpoch = localEpoch.getOrPut(payload.channel.value) { DEFAULT_EPOCH }
            // Never accept a key downgrade: a captured old envelope must not be
            // able to replace the current epoch's seed.
            if (payload.epoch < knownEpoch) {
                throw SecurityException("Stale sender-key epoch ${payload.epoch} (current $knownEpoch)")
            }
            if (payload.epoch > knownEpoch) {
                advanceEpochLocked(payload.channel, payload.epoch)
            }
            val peers = peerKeys.getOrPut(payload.channel.value) { ConcurrentHashMap() }
            val previous = peers[payload.sender.value]
            if (previous != null && previous.epoch > payload.epoch) {
                throw SecurityException("Sender-key epoch regression")
            }
            if (previous != null) {
                // Same-epoch rekey (e.g. sender restarted and regenerated its key)
                // or an epoch advance: wipe the old seed before replacing it and
                // reset that sender's replay window for the new seed.
                wipeKey(previous.seed)
                replayWindows.remove(replayKey(payload.channel.value, payload.sender.value, previous.epoch))
            }
            replayWindows.remove(replayKey(payload.channel.value, payload.sender.value, payload.epoch))
            peers[payload.sender.value] = SenderKeyEntry(payload.channel, payload.epoch, payload.sender, payload.seed)
            localEpoch[payload.channel.value] = maxOf(localEpoch[payload.channel.value] ?: DEFAULT_EPOCH, payload.epoch)
            DiagLog.i(
                TAG,
                "envelope accepted: channel=${payload.channel.value} epoch=${payload.epoch} from=${shortId(payload.sender)} (ct=${envelope.ciphertext.size})",
            )
            Result.success(Unit)
        } catch (e: Exception) {
            DiagLog.e(
                TAG,
                "envelope REJECTED: from=${shortId(envelope.senderDeviceId)} channel=${envelope.channelId.value} epoch=${envelope.epoch}",
                e,
            )
            Result.failure(e)
        }
    }

    fun revokeSender(channelId: ChannelId, sender: DeviceId) {
        revokedSenders.add(revocationKey(channelId.value, sender.value))
        peerKeys[channelId.value]?.remove(sender.value)?.let { wipeKey(it.seed) }
        replayWindows.keys.removeIf { it.startsWith("${channelId.value}|${sender.value}|") }
    }

    fun currentEpoch(channelId: ChannelId): Long = localEpoch[channelId.value] ?: DEFAULT_EPOCH

    // ---- epoch / key lifecycle ----------------------------------------------------------

    /**
     * Advances to [newEpoch], wiping every older seed. Called while holding [mutex].
     * Sequence counters are intentionally NOT reset: with a fresh random seed they
     * cannot repeat nonces, and keeping them monotonic is harmless extra safety.
     */
    private fun advanceEpochLocked(channelId: ChannelId, newEpoch: Long) {
        val key = channelId.value
        val current = localEpoch[key] ?: DEFAULT_EPOCH
        if (newEpoch <= current) return
        localEpoch[key] = newEpoch
        wipeChannelKeysLocked(key)
    }

    /**
     * Authoritative epoch adoption that may move DOWN (host restarted). Every
     * seed/replay window bound to the previous epoch is wiped so a stale key can
     * never be used at the new epoch.
     */
    private fun resetEpochLocked(channelId: ChannelId, epoch: Long) {
        val key = channelId.value
        localEpoch[key] = epoch
        wipeChannelKeysLocked(key)
    }

    private fun wipeChannelKeysLocked(key: String) {
        ownKeys.remove(key)?.let { wipeKey(it.second) }
        peerKeys.remove(key)?.let { peers -> peers.values.forEach { wipeKey(it.seed) } }
        replayWindows.keys.removeIf { it.startsWith("$key|") }
    }

    private fun wipeKey(seed: ByteArray) {
        synchronized(derivedCache) { derivedCache.remove(seed) }
        Arrays.fill(seed, 0)
    }

    // ---- padded media container ---------------------------------------------------------

    private fun sealPlaintextFrame(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_MEDIA_PAYLOAD) { "Media frame too large: ${payload.size}" }
        val needed = MEDIA_PREFIX_BYTES + payload.size
        val blocks = maxOf(1, (needed + MEDIA_PAD_BLOCK - 1) / MEDIA_PAD_BLOCK)
        val out = ByteArray(blocks * MEDIA_PAD_BLOCK)
        out[0] = MEDIA_MAGIC_0
        out[1] = MEDIA_MAGIC_1
        out[2] = MEDIA_MAGIC_2
        out[3] = MEDIA_MAGIC_3
        out[4] = (payload.size ushr 8).toByte()
        out[5] = payload.size.toByte()
        System.arraycopy(payload, 0, out, MEDIA_PREFIX_BYTES, payload.size)
        val padLen = out.size - needed
        if (padLen > 0) {
            System.arraycopy(engine.randomBytes(padLen), 0, out, needed, padLen)
        }
        return out
    }

    private fun openPlaintextFrame(frame: ByteArray): ByteArray? {
        if (frame.size < MEDIA_PREFIX_BYTES) return null
        if (frame[0] != MEDIA_MAGIC_0 || frame[1] != MEDIA_MAGIC_1 ||
            frame[2] != MEDIA_MAGIC_2 || frame[3] != MEDIA_MAGIC_3
        ) return null
        val len = ((frame[4].toInt() and 0xFF) shl 8) or (frame[5].toInt() and 0xFF)
        if (MEDIA_PREFIX_BYTES + len > frame.size) return null
        return frame.copyOfRange(MEDIA_PREFIX_BYTES, MEDIA_PREFIX_BYTES + len)
    }

    private fun mediaAadV2(channelId: ChannelId, epoch: Long, sender: DeviceId, seq: Long): ByteArray =
        "securetalk-media-v2|${channelId.value}|$epoch|${sender.value}|$seq".toByteArray(Charsets.UTF_8)

    // ---- payload / derivation helpers -------------------------------------------------

    /** channel_id UTF-8 | epoch(8) | sender UTF-8 | seed(32) */
    private fun buildSenderKeyPayload(channel: ChannelId, epoch: Long, sender: DeviceId, seed: ByteArray): ByteArray {
        val ch = channel.value.toByteArray(Charsets.UTF_8)
        val sd = sender.value.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(4 + ch.size + 8 + 4 + sd.size + 32)
        buf.putInt(ch.size).put(ch).putLong(epoch).putInt(sd.size).put(sd).put(seed)
        return buf.array()
    }

    private fun parseSenderKeyPayload(bytes: ByteArray): KeyPayload {
        val buf = ByteBuffer.wrap(bytes)
        if (bytes.size < 4) throw IllegalArgumentException("Sender key payload too short")
        val chLen = buf.int
        if (chLen < 0 || chLen > MAX_ID_BYTES || buf.remaining() < chLen + 8 + 4) {
            throw IllegalArgumentException("Invalid sender-key channel length")
        }
        val ch = ByteArray(chLen).also { buf.get(it) }
        val epoch = buf.long
        val sdLen = buf.int
        if (sdLen < 0 || sdLen > MAX_ID_BYTES || buf.remaining() != sdLen + 32) {
            throw IllegalArgumentException("Invalid sender-key sender length")
        }
        val sd = ByteArray(sdLen).also { buf.get(it) }
        val seed = ByteArray(32).also { buf.get(it) }
        return KeyPayload(ChannelId(String(ch, Charsets.UTF_8)), epoch, DeviceId(String(sd, Charsets.UTF_8)), seed)
    }

    private data class KeyPayload(val channel: ChannelId, val epoch: Long, val sender: DeviceId, val seed: ByteArray)

    /**
     * HKDF-SHA256 key+salt derivation cache keyed by seed ARRAY IDENTITY.
     * Sender seeds are immutable and live once inside ownKeys/peerKeys entries,
     * so identity lookup avoids hex/base64 string work on every 20 ms packet
     * while returning the exact same deterministic key and salt bytes.
     */
    private val derivedCache = java.util.IdentityHashMap<ByteArray, Pair<ByteArray, ByteArray>>()

    private fun derivedFor(seed: ByteArray): Pair<ByteArray, ByteArray> =
        synchronized(derivedCache) {
            derivedCache[seed] ?: (deriveKey(seed) to deriveSalt(seed)).also {
                derivedCache[seed] = it
            }
        }

    private fun deriveKey(seed: ByteArray): ByteArray =
        engine.hkdfSha256(seed, ByteArray(32), INFO_KEY, 32)

    private fun deriveSalt(seed: ByteArray): ByteArray =
        engine.hkdfSha256(seed, ByteArray(32), INFO_SALT, 4)

    /**
     * Strictly increasing packet counter per channel.
     *
     * Field logs showed every media packet carrying `seq=2` even after hundreds of
     * frames: the receiver's ReplayWindow then rejected everything after the first
     * two packets, so audio was inaudible even once the sender key arrived.
     * `compute` makes the increment atomic and unambiguous.
     */
    private fun nextSequence(channelKey: String): Long =
        sendSequences.compute(channelKey) { _, previous -> (previous ?: 0L) + 1L } ?: 1L

    private fun aadForEnvelope(channel: ChannelId, epoch: Long): ByteArray =
        "sk-envelope|${channel.value}|$epoch".toByteArray(Charsets.UTF_8)

    private fun replayKey(channel: String, sender: String, epoch: Long) = "$channel|$sender|$epoch"
    private fun revocationKey(channel: String, sender: String) = "$channel|$sender"

    private fun shortId(id: DeviceId): String = id.value.take(8)

    private companion object {
        const val TAG = "Keys"
        const val REPLAY_WINDOW = 128
        const val DEFAULT_EPOCH = 1L
        const val MAX_ID_BYTES = 512
        const val MAX_MEDIA_PAYLOAD = 16_000

        // Padded plaintext container: "STV2" | len(2 BE) | payload | random padding
        const val MEDIA_PREFIX_BYTES = 6
        const val MEDIA_PAD_BLOCK = 512
        val MEDIA_MAGIC_0 = 'S'.code.toByte()
        val MEDIA_MAGIC_1 = 'T'.code.toByte()
        val MEDIA_MAGIC_2 = 'V'.code.toByte()
        val MEDIA_MAGIC_3 = '2'.code.toByte()

        /**
         * Keys of the counted throughput registers in [DiagLog]. Kept as constants so
         * the sending side and the receiving side cannot drift apart, and so the
         * exported log always shows the same two names under "throughput".
         */
        const val TP_TX = "media.tx"
        const val TP_RX = "media.rx"
        val INFO_KEY = "securetalk-sender-key".toByteArray(Charsets.UTF_8)
        val INFO_SALT = "securetalk-sender-salt".toByteArray(Charsets.UTF_8)
    }
}
