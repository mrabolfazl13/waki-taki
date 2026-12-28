package com.securetalk.core.security.group

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.security.engine.BcCryptoEngine
import com.securetalk.core.security.session.DeviceIdentityManager
import com.securetalk.core.security.session.MemoryPeerPinStore
import com.securetalk.core.security.session.PreKeyBundleDirectory
import com.securetalk.core.security.session.SecureSessionManagerImpl
import com.securetalk.core.security.store.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security-hardening regressions for the group media path:
 *  - padded media container: speech and 4-byte VAD silence markers produce the
 *    same ciphertext length (no speech-activity side channel);
 *  - channel-bound v2 AAD and old-epoch rejection after [SenderKeyManager.syncEpoch];
 *  - stale/forged sender-key envelopes are rejected; same-epoch rekeys reset the
 *    replay window only after a valid pairwise envelope;
 *  - TOFU identity pinning blocks prekey-bundle substitution (MITM) both for
 *    initiators (bundle fetch) and responders (incoming X3DH header).
 */
class MediaSecurityHardeningTest {

    private val engine = BcCryptoEngine()
    private val channel = ChannelId("channel-secure-1")
    private val aliceId = DeviceId("aaaaaaaa-1111-4111-8111-111111111111")
    private val bobId = DeviceId("bbbbbbbb-2222-4222-8222-222222222222")
    private val attackerId = DeviceId("cccccccc-3333-4333-8333-333333333333")

    private class MemStore(deviceId: String) : SecretStore {
        private val map = HashMap<String, ByteArray>()
        override fun storeSecret(name: String, plaintext: ByteArray) { map[name] = plaintext.copyOf() }
        override fun loadSecret(name: String): ByteArray? = map[name]?.copyOf()
        override fun deleteSecret(name: String) { map.remove(name) }
        override fun containsSecret(name: String): Boolean = map.containsKey(name)
        init {
            map["device_id"] = deviceId.toByteArray()
        }
    }

    private class OutboxTransport : EnvelopeTransport {
        val sent = mutableListOf<KeyEnvelope>()
        override suspend fun distribute(envelopes: List<KeyEnvelope>): Result<Unit> {
            sent += envelopes
            return Result.success(Unit)
        }
        override val incoming: Flow<KeyEnvelope> = emptyFlow()
    }

    private class Directory(private val bundles: Map<String, PreKeyBundleData>) : PreKeyBundleDirectory {
        override suspend fun bundleFor(deviceId: DeviceId): Result<PreKeyBundleData?> =
            Result.success(bundles[deviceId.value])
    }

    private fun members(ids: List<DeviceId>): ChannelMemberDirectory = object : ChannelMemberDirectory {
        override suspend fun memberDevices(channelId: ChannelId): List<DeviceId> = ids
    }

    private data class Device(
        val id: DeviceId,
        val identity: DeviceIdentityManager,
        val transport: OutboxTransport,
        val keys: SenderKeyManager,
    )

    private fun device(
        id: DeviceId,
        bundles: MutableMap<String, PreKeyBundleData>,
        peers: List<DeviceId>,
        pins: MemoryPeerPinStore = MemoryPeerPinStore(),
    ): Device {
        val identity = DeviceIdentityManager(engine, MemStore(id.value))
        bundles[id.value] = identity.publicBundle()
        val transport = OutboxTransport()
        val sessions = SecureSessionManagerImpl(engine, identity, Directory(bundles), pins)
        val keys = SenderKeyManager(engine, sessions, identity, transport, members(peers))
        return Device(id, identity, transport, keys)
    }

    @Test
    fun `speech and vad silence frames produce equal ciphertext length and decrypt byte-equal`() = runBlocking {
        val bundles = HashMap<String, PreKeyBundleData>()
        val alice = device(aliceId, bundles, listOf(bobId))
        val bob = device(bobId, bundles, listOf(aliceId))

        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        assertEquals(1, alice.transport.sent.size)
        assertTrue(bob.keys.handleEnvelopeReceived(alice.transport.sent.single()).isSuccess)

        val silence = byteArrayOf(1, 2, 3, 4)
        val speech = ByteArray(484) { i -> ((i * 7) and 0xFF).toByte() }
        val pSilence = alice.keys.encryptMedia(channel, silence).getOrThrow()
        val pSpeech = alice.keys.encryptMedia(channel, speech).getOrThrow()
        val pSpeech2 = alice.keys.encryptMedia(channel, speech).getOrThrow()

        assertEquals("all media packets must have the same on-wire size", pSilence.payload.size, pSpeech.payload.size)
        assertEquals(512 + 16, pSpeech.payload.size)
        assertEquals(pSilence.payload.size, pSpeech2.payload.size)
        // Random padding means the same plaintext yields a different ciphertext
        // even before sequence/AAD differences.
        assertFalse(pSpeech.payload.contentEquals(pSpeech2.payload))

        assertArrayEquals(silence, bob.keys.decryptMedia(channel, pSilence).getOrThrow())
        assertArrayEquals(speech, bob.keys.decryptMedia(channel, pSpeech).getOrThrow())
        assertArrayEquals(speech, bob.keys.decryptMedia(channel, pSpeech2).getOrThrow())
    }

    @Test
    fun `syncEpoch wipes old keys, rejects stale envelopes and rekeys at the new epoch`() = runBlocking {
        val bundles = HashMap<String, PreKeyBundleData>()
        val alice = device(aliceId, bundles, listOf(bobId))
        val bob = device(bobId, bundles, listOf(aliceId))

        // Epoch 1 works.
        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        assertTrue(bob.keys.handleEnvelopeReceived(alice.transport.sent.last()).isSuccess)
        val oldFrame = byteArrayOf(9, 8, 7, 6)
        val oldPacket = alice.keys.encryptMedia(channel, oldFrame).getOrThrow()
        assertArrayEquals(oldFrame, bob.keys.decryptMedia(channel, oldPacket).getOrThrow())

        // Stale envelope for epoch 1 arriving after Bob advanced to epoch 2 is rejected.
        val staleEnvelope = alice.keys.let {
            // Alice re-distributes her epoch-1 sender key (same seed, next pairwise seq).
            assertTrue(it.ensureSenderKey(channel, listOf(bobId)).isSuccess)
            alice.transport.sent.last()
        }
        assertTrue(bob.keys.syncEpoch(channel, 2).isSuccess)
        assertTrue("stale epoch envelope must be rejected", bob.keys.handleEnvelopeReceived(staleEnvelope).isFailure)
        assertTrue("old epoch media must not decrypt after sync", bob.keys.decryptMedia(channel, oldPacket).isFailure)

        // Both sides advance: Alice generates a fresh seed for epoch 2.
        assertTrue(alice.keys.syncEpoch(channel, 2).isSuccess)
        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        val epoch2Envelope = alice.transport.sent.last()
        assertEquals(2L, epoch2Envelope.epoch)
        assertTrue(bob.keys.handleEnvelopeReceived(epoch2Envelope).isSuccess)

        val newPacket = alice.keys.encryptMedia(channel, oldFrame).getOrThrow()
        assertEquals(2, newPacket.epoch)
        assertFalse("fresh epoch must not reuse the old seed/nonce", newPacket.payload.contentEquals(oldPacket.payload))
        assertArrayEquals(oldFrame, bob.keys.decryptMedia(channel, newPacket).getOrThrow())
    }

    @Test
    fun `lower authoritative epoch resets keys so audio works again after host restart`() = runBlocking {
        // Regression for one-way silence: the host process restarted, its relay
        // epoch fell back to 1 while clients still remembered epoch 3. The old
        // syncEpoch ignored any lower value, so this client kept encrypting at
        // epoch 3 (dropped by the relay as epoch_mismatch) and rejected the
        // peer's epoch-1 sender-key envelopes as "Stale sender-key epoch".
        val bundles = HashMap<String, PreKeyBundleData>()
        val alice = device(aliceId, bundles, listOf(bobId))
        val bob = device(bobId, bundles, listOf(aliceId))

        // Both devices are at epoch 3 and audio flows.
        assertTrue(alice.keys.syncEpoch(channel, 3).isSuccess)
        assertTrue(bob.keys.syncEpoch(channel, 3).isSuccess)
        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        assertTrue(bob.keys.handleEnvelopeReceived(alice.transport.sent.last()).isSuccess)
        val frame = byteArrayOf(4, 3, 2, 1)
        val epoch3Packet = alice.keys.encryptMedia(channel, frame).getOrThrow()
        assertEquals(3, epoch3Packet.epoch)
        assertArrayEquals(frame, bob.keys.decryptMedia(channel, epoch3Packet).getOrThrow())

        // Host restarted: the authoritative `joined` epoch is 1 again on both sides.
        assertTrue(alice.keys.syncEpoch(channel, 1).isSuccess)
        assertTrue(bob.keys.syncEpoch(channel, 1).isSuccess)
        assertEquals(1L, alice.keys.currentEpoch(channel))
        assertEquals(1L, bob.keys.currentEpoch(channel))
        assertTrue("epoch-3 media must not decrypt after reset", bob.keys.decryptMedia(channel, epoch3Packet).isFailure)

        // Fresh epoch-1 key exchange restores two-way audio.
        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        val epoch1Envelope = alice.transport.sent.last()
        assertEquals(1L, epoch1Envelope.epoch)
        assertTrue(bob.keys.handleEnvelopeReceived(epoch1Envelope).isSuccess)
        val fresh = alice.keys.encryptMedia(channel, frame).getOrThrow()
        assertEquals(1, fresh.epoch)
        assertArrayEquals(frame, bob.keys.decryptMedia(channel, fresh).getOrThrow())
    }

    @Test
    fun `forged envelope with mismatched epoch is rejected`() = runBlocking {
        val bundles = HashMap<String, PreKeyBundleData>()
        val alice = device(aliceId, bundles, listOf(bobId))
        val bob = device(bobId, bundles, listOf(aliceId))
        assertTrue(alice.keys.ensureSenderKey(channel, listOf(bobId)).isSuccess)
        val envelope = alice.transport.sent.single()
        val tampered = KeyEnvelope(
            envelope.channelId,
            envelope.epoch + 5,
            envelope.senderDeviceId,
            envelope.recipientDeviceId,
            envelope.ciphertext,
        )
        assertTrue(bob.keys.handleEnvelopeReceived(tampered).isFailure)
    }

    @Test
    fun `tofu pinning rejects substituted prekey bundle and forged responder header`() = runBlocking {
        val bundles = HashMap<String, PreKeyBundleData>()
        val pins = MemoryPeerPinStore()
        val alice = device(aliceId, bundles, listOf(bobId), pins)
        val bob = device(bobId, bundles, listOf(aliceId), pins)
        val attacker = device(attackerId, bundles, emptyList(), pins)

        val aliceSessions = SecureSessionManagerImpl(engine, alice.identity, Directory(bundles), pins)
        val bobSessions = SecureSessionManagerImpl(engine, bob.identity, Directory(bundles), pins)
        val aad = "sk-envelope|${channel.value}|1".toByteArray()

        // First contact pins Bob's identity keys in Alice's store.
        assertTrue(aliceSessions.ensureSession(bobId, null).isSuccess)
        val hello = aliceSessions.encryptForPeer(bobId, "hello".toByteArray(), aad).getOrThrow()
        assertEquals("hello", String(bobSessions.decryptFromPeer(aliceId, hello, aad).getOrThrow()))
        assertFalse("Alice's X25519 identity must now be pinned", pins.x25519(aliceId.value) == null)

        // A malicious relay swaps Bob's whole bundle for an attacker-generated one.
        // The self-signature still checks out; the pin must reject it.
        val realBobBundle = bundles.getValue(bobId.value)
        bundles[bobId.value] = attacker.identity.publicBundle()
        val aliceSecond = SecureSessionManagerImpl(engine, alice.identity, Directory(bundles), pins)
        val swapped = aliceSecond.ensureSession(bobId, null)
        assertTrue("bundle substitution must fail closed", swapped.isFailure)
        assertTrue(swapped.exceptionOrNull() is SecurityException)
        bundles[bobId.value] = realBobBundle

        // Responder side: an attacker opens X3DH against Bob's bundle but claims
        // Alice's device id. Bob's pin on Alice's X25519 identity must reject it.
        val attackerSessions = SecureSessionManagerImpl(engine, attacker.identity, Directory(bundles), pins)
        assertTrue(attackerSessions.ensureSession(bobId, null).isSuccess)
        val forged = attackerSessions.encryptForPeer(bobId, "forged".toByteArray(), aad).getOrThrow()
        val rejected = bobSessions.decryptFromPeer(aliceId, forged, aad)
        assertTrue("forged initiator identity must fail closed", rejected.isFailure)
        assertTrue(rejected.exceptionOrNull() is SecurityException)
    }
}
