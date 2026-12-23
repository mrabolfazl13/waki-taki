package com.securetalk.core.security.session

import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.security.engine.BcCryptoEngine
import com.securetalk.core.security.store.SecretStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Full pairwise round trip over the REAL crypto primitives (BouncyCastle):
 *
 *   Alice ensureSession (X3DH initiate) -> encrypt -> Bob decryptFromPeer
 *   (responder session built from the X3DH header) -> Bob encrypt -> Alice decrypt.
 *
 * The second half is the regression: the responder used to be created with a
 * receive chain only, so `encryptForPeer` threw "no send chain" and the reverse
 * direction never delivered a single sender-key envelope — one side of the
 * offline conversation stayed permanently silent while the connection looked
 * perfectly healthy.
 */
class PairwiseSessionRoundTripTest {

    private val engine = BcCryptoEngine()

    private class MemStore : SecretStore {
        private val map = HashMap<String, ByteArray>()
        override fun storeSecret(name: String, plaintext: ByteArray) { map[name] = plaintext }
        override fun loadSecret(name: String): ByteArray? = map[name]
        override fun deleteSecret(name: String) { map.remove(name) }
        override fun containsSecret(name: String): Boolean = map.containsKey(name)
    }

    private val aliceId = DeviceId("aaaaaaaa-1111-4111-8111-111111111111")
    private val bobId = DeviceId("bbbbbbbb-2222-4222-8222-222222222222")

    /** Both devices' PUBLIC bundles, keyed by device id — the offline relay directory. */
    private val bundles = HashMap<String, PreKeyBundleData>()

    private fun manager(identity: DeviceIdentityManager): SecureSessionManagerImpl =
        SecureSessionManagerImpl(
            engine,
            identity,
            object : PreKeyBundleDirectory {
                override suspend fun bundleFor(deviceId: DeviceId): Result<PreKeyBundleData?> =
                    Result.success(bundles[deviceId.value])
            },
        )

    @Test
    fun `both directions exchange keys after first contact`() = runBlocking {
        val aliceIdentity = DeviceIdentityManager(engine, MemStore().also {
            it.storeSecret("device_id", aliceId.value.toByteArray())
        })
        val bobIdentity = DeviceIdentityManager(engine, MemStore().also {
            it.storeSecret("device_id", bobId.value.toByteArray())
        })
        // What SessionController does the moment the socket opens: publish the
        // PUBLIC bundle so peers can open a session against us.
        bundles[aliceId.value] = aliceIdentity.publicBundle()
        bundles[bobId.value] = bobIdentity.publicBundle()

        val alice = manager(aliceIdentity)
        val bob = manager(bobIdentity)
        val aad = "sk-envelope|channel|0".toByteArray()

        // ---- direction 1: Alice -> Bob, first contact -------------------------
        alice.ensureSession(bobId, null).getOrThrow()
        val msg1 = alice.encryptForPeer(bobId, "sender-key-from-alice".toByteArray(), aad).getOrThrow()
        assertEquals(
            "sender-key-from-alice",
            String(bob.decryptFromPeer(aliceId, msg1, aad).getOrThrow()),
        )

        // ---- direction 2 (the regression): Bob must be able to ANSWER ---------
        // Bob never ran ensureSession for Alice; his session was built lazily
        // from the incoming X3DH header. Without a send chain the next line
        // threw and Bob's sender key never reached Alice.
        val msg2 = bob.encryptForPeer(aliceId, "sender-key-from-bob".toByteArray(), aad).getOrThrow()
        assertEquals(
            "sender-key-from-bob",
            String(alice.decryptFromPeer(bobId, msg2, aad).getOrThrow()),
        )

        // ---- multi-message stability in both directions -----------------------
        repeat(4) { n ->
            val up = alice.encryptForPeer(bobId, "up-$n".toByteArray(), aad).getOrThrow()
            assertEquals("up-$n", String(bob.decryptFromPeer(aliceId, up, aad).getOrThrow()))
            val down = bob.encryptForPeer(aliceId, "down-$n".toByteArray(), aad).getOrThrow()
            assertEquals("down-$n", String(alice.decryptFromPeer(bobId, down, aad).getOrThrow()))
        }
    }
}
