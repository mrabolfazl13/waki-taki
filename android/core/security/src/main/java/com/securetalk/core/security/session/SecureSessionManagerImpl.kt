package com.securetalk.core.security.session

import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.domain.SecureSessionManager
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.security.engine.CryptoEngine
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Provides remote prekey bundles for session establishment (REST in online mode, host in local mode). */
interface PreKeyBundleDirectory {
    suspend fun bundleFor(deviceId: DeviceId): Result<PreKeyBundleData?>
}

/**
 * Pairwise double-ratchet-lite sessions for key-establishment and control
 * messages (sender-key distribution envelopes) — ARCHITECTURE §3.2/§3.3.
 *
 * Envelope framing:
 * ```
 * x3dh_header: version(1) | ephemeral_pub(32) | initiator_ik_pub(32) | opk_id(8)
 * ratchet_seq: seq(8 BE)
 * body:        AES-256-GCM(ciphertext || tag), nonce = 12B BE(seq), AAD = caller-supplied
 * ```
 * The first envelope sent on a session includes the X3DH header; subsequent ones
 * omit it. The receiver verifies the prekey signature against the remote Ed25519
 * signing key before accepting a session.
 */
class SecureSessionManagerImpl(
    private val engine: CryptoEngine,
    private val identityManager: DeviceIdentityManager,
    private val bundleDirectory: PreKeyBundleDirectory,
    private val pinStore: PeerPinStore = MemoryPeerPinStore(),
) : SecureSessionManager {

    data class SessionState(
        val remoteIdentity: DeviceId,
        val ratchet: DoubleRatchetLite,
        /** Pending X3DH header to prefix on the next outgoing message (null after first). */
        @Volatile var pendingHeader: ByteArray? = null,
    )

    private val sessions = ConcurrentHashMap<String, SessionState>()

    override suspend fun ensureSession(peer: DeviceId, remoteBundle: PreKeyBundleData?): Result<Unit> {
        if (sessions.containsKey(peer.value)) return Result.success(Unit)
        val bundle = remoteBundle ?: bundleDirectory.bundleFor(peer).getOrNull()
        if (bundle == null) {
            DiagLog.e(TAG, "ensureSession: NO prekey bundle for ${peer.value.take(8)}")
            return Result.failure(IllegalStateException("No prekey bundle for $peer"))
        }

        // §3.1/§3.2: authenticate the signed prekey with the peer's Ed25519
        // identity key BEFORE deriving any DH material. Fail closed.
        val verifyKey = bundle.identityEd25519Pub
        if (verifyKey == null) {
            DiagLog.e(TAG, "ensureSession: bundle for ${peer.value.take(8)} has no Ed25519 key")
            return Result.failure(IllegalStateException("Missing Ed25519 identity key for $peer"))
        }
        if (!identityManager.verifyPrekeySignature(bundle, verifyKey)) {
            DiagLog.e(TAG, "ensureSession: INVALID prekey signature for ${peer.value.take(8)}")
            return Result.failure(SecurityException("Invalid prekey signature for $peer"))
        }

        // Trust-on-first-use identity pinning: a self-signed bundle proves only
        // that the bundle is internally consistent. If a relay/server swaps the
        // whole bundle for an attacker-generated one, the signature would still
        // verify - only the pinned identity key reveals the substitution. Fail
        // closed instead of letting a MITM read sender-key envelopes and audio.
        val pinnedX = pinStore.x25519(peer.value)
        val pinnedEd = pinStore.ed25519(peer.value)
        if ((pinnedX != null && !pinnedX.contentEquals(bundle.identitySigningPub)) ||
            (pinnedEd != null && !pinnedEd.contentEquals(verifyKey))
        ) {
            DiagLog.e(TAG, "ensureSession: IDENTITY KEY CHANGED for ${peer.value.take(8)} - refusing (possible MITM)")
            return Result.failure(SecurityException("Identity key changed for $peer (possible MITM)"))
        }

        val bundleData = identityManager.ensureIdentity()
        val (sk, envelope) = X3dhLite.initiate(
            engine,
            bundleData.identity.x25519Private,
            bundleData.identity.x25519Public,
            bundle,
        )
        val ratchet = DoubleRatchetLite(engine)
        ratchet.initializeSend(peer.value, sk)
        ratchet.initializeRecv(peer.value, sk) // same SK on both chains; counters separate directions
        sessions[peer.value] = SessionState(peer, ratchet, envelope.headerBytes)
        if (pinnedX == null) pinStore.pinX25519(peer.value, bundle.identitySigningPub)
        if (pinnedEd == null) pinStore.pinEd25519(peer.value, verifyKey)
        DiagLog.i(TAG, "ensureSession: initiated with ${peer.value.take(8)} (header=${envelope.headerBytes.size}B)")
        return Result.success(Unit)
    }

    override suspend fun encryptForPeer(peer: DeviceId, plaintext: ByteArray, aad: ByteArray): Result<ByteArray> {
        val session = sessions[peer.value]
            ?: return Result.failure(IllegalStateException("No session for $peer — call ensureSession"))
        return try {
            val (seq, mk) = session.ratchet.nextMessageKey(peer.value)
            val header = session.pendingHeader
            session.pendingHeader = null
            val nonce = ByteArray(12)
            ByteBuffer.wrap(nonce, 4, 8).putLong(seq)
            val body = engine.aesGcmEncrypt(mk, nonce, plaintext, aad)
            val seqBytes = ByteBuffer.allocate(8).putLong(seq).array()
            val out = (header ?: ByteArray(0)) + seqBytes + body
            Result.success(out)
        } catch (e: Exception) {
            DiagLog.e(TAG, "encryptForPeer FAILED for=${peer.value.take(8)}", e)
            Result.failure(e)
        }
    }

    override suspend fun decryptFromPeer(peer: DeviceId, ciphertext: ByteArray, aad: ByteArray): Result<ByteArray> {
        // First-ever envelope from a peer arrives WITH its X3DH header: the sender
        // initiated the session against our published bundle. The old code required
        // ensureSession() to have already run — impossible for a first contact
        // offline (no directory answer for OUR side either) — so the very first
        // sender-key envelope from every peer was dropped and media stayed
        // undecryptable. Build the responder session lazily from the header.
        var state = sessions[peer.value]
        val createdHere = state == null && hasX3dhHeader(ciphertext)
        if (createdHere) {
            state = SessionState(peer, DoubleRatchetLite(engine)).also { sessions[peer.value] = it }
        }
        val session = state
            ?: return Result.failure(IllegalStateException("No session for $peer"))
        var offset = 0
        var pinAfterSuccess: ByteArray? = null
        return try {
            if (ciphertext.size >= 1 + 32 + 32 + 8 + 8 && ciphertext[0] == X3dhLite.VERSION) {
                // Incoming X3DH header: recompute the shared secret and reset the recv chain.
                offset = 1 + 32 + 32 + 8 // 73
            }
            if (offset > 0) {
                val bundleData = identityManager.ensureIdentity()
                val header = ciphertext.copyOfRange(0, offset)
                // The header carries the initiator's X25519 identity point; reject a
                // header whose identity differs from the pinned one before touching
                // the session, then pin it once the AEAD tag confirms possession.
                val initiatorIdentity = header.copyOfRange(33, 65)
                val pinned = pinStore.x25519(peer.value)
                if (pinned != null && !pinned.contentEquals(initiatorIdentity)) {
                    DiagLog.e(TAG, "decryptFromPeer: IDENTITY KEY CHANGED for ${peer.value.take(8)} - refusing (possible MITM)")
                    throw SecurityException("Initiator identity key changed for $peer (possible MITM)")
                }
                if (pinned == null) pinAfterSuccess = initiatorIdentity
                val opkId = ByteBuffer.wrap(header, 65, 8).long
                val opkPriv = if (opkId >= 0) identityManager.consumeOneTimePrekey(opkId)?.private else null
                val sk = X3dhLite.respond(
                    engine,
                    bundleData.identity.x25519Private,
                    bundleData.signedPreKey.private,
                    opkPriv,
                    header,
                )
                session.ratchet.initializeRecv(peer.value, sk)
                // The responder must be able to SEND too: this device will later
                // hand out its own sender key over this very session (e.g. the host
                // receives the guest's envelope first, then the host presses PTT).
                // Without a send chain, encryptForPeer threw "no send chain", the
                // reverse direction never delivered a single key and one side of
                // the conversation stayed permanently silent.
                session.ratchet.initializeSend(peer.value, sk)
                DiagLog.i(TAG, "decryptFromPeer: responder session built from X3DH header of ${peer.value.take(8)}")
            }
            val seq = ByteBuffer.wrap(ciphertext, offset, 8).long
            val mk = session.ratchet.messageKeyFor(peer.value, seq)
            val nonce = ByteArray(12)
            ByteBuffer.wrap(nonce, 4, 8).putLong(seq)
            val body = ciphertext.copyOfRange(offset + 8, ciphertext.size)
            val plaintext = engine.aesGcmDecrypt(mk, nonce, body, aad)
            pinAfterSuccess?.let { pinStore.pinX25519(peer.value, it) }
            Result.success(plaintext)
        } catch (e: Exception) {
            if (createdHere) sessions.remove(peer.value)
            DiagLog.e(TAG, "decryptFromPeer FAILED from=${peer.value.take(8)} offset=$offset ct=${ciphertext.size}", e)
            Result.failure(e)
        }
    }

    override suspend fun resetSession(peer: DeviceId) {
        sessions.remove(peer.value)?.ratchet?.drop(peer.value)
    }

    private fun hasX3dhHeader(ciphertext: ByteArray): Boolean =
        ciphertext.size >= 1 + 32 + 32 + 8 + 8 && ciphertext[0] == X3dhLite.VERSION

    override suspend fun resetAll() {
        sessions.keys.toList().forEach { resetSession(DeviceId(it)) }
    }

    private companion object {
        const val TAG = "X3DH"
    }
}
