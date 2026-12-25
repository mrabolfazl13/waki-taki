package com.securetalk.core.security.session

import com.securetalk.core.security.store.SecretStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Trust-on-first-use pin store for peer identity public keys.
 *
 * [SecureSessionManagerImpl] consults this before opening a pairwise session
 * against a peer's public prekey bundle and before accepting an incoming X3DH
 * header. If a later bundle/header carries a different identity key for the
 * same device id, session establishment fails closed: a malicious relay, a
 * compromised server, or a LAN MITM that substitutes prekey bundles cannot
 * silently take over the pairwise session and read sender-key envelopes
 * (which would let it decrypt all group audio).
 *
 * The first contact is inherently trust-on-first-use; users can additionally
 * compare the identity fingerprints from the security screen out of band.
 */
interface PeerPinStore {
    fun x25519(deviceId: String): ByteArray?
    fun ed25519(deviceId: String): ByteArray?
    fun pinX25519(deviceId: String, key: ByteArray)
    fun pinEd25519(deviceId: String, key: ByteArray)
}

/** In-memory pins (one process lifetime). Used by tests and as a safe default. */
class MemoryPeerPinStore : PeerPinStore {
    private val x25519Pins = ConcurrentHashMap<String, ByteArray>()
    private val ed25519Pins = ConcurrentHashMap<String, ByteArray>()

    override fun x25519(deviceId: String): ByteArray? = x25519Pins[deviceId]?.copyOf()

    override fun ed25519(deviceId: String): ByteArray? = ed25519Pins[deviceId]?.copyOf()

    override fun pinX25519(deviceId: String, key: ByteArray) {
        x25519Pins.putIfAbsent(deviceId, key.copyOf())
    }

    override fun pinEd25519(deviceId: String, key: ByteArray) {
        ed25519Pins.putIfAbsent(deviceId, key.copyOf())
    }
}

/**
 * Persistent pins backed by the same Keystore-sealed [SecretStore] that holds
 * this device's identity. Pins survive app restarts, so a later bundle swap is
 * detected even after a reboot.
 */
class SecretStorePeerPinStore(private val secretStore: SecretStore) : PeerPinStore {
    override fun x25519(deviceId: String): ByteArray? = secretStore.loadSecret(keyX(deviceId))

    override fun ed25519(deviceId: String): ByteArray? = secretStore.loadSecret(keyEd(deviceId))

    override fun pinX25519(deviceId: String, key: ByteArray) {
        if (!secretStore.containsSecret(keyX(deviceId))) {
            secretStore.storeSecret(keyX(deviceId), key.copyOf())
        }
    }

    override fun pinEd25519(deviceId: String, key: ByteArray) {
        if (!secretStore.containsSecret(keyEd(deviceId))) {
            secretStore.storeSecret(keyEd(deviceId), key.copyOf())
        }
    }

    private fun keyX(deviceId: String) = "peer_pin_x25519_$deviceId"
    private fun keyEd(deviceId: String) = "peer_pin_ed25519_$deviceId"
}
