package app.raff.radio

import app.raff.carry.Sealer
import com.bitchat.android.noise.southernstorm.protocol.HandshakeState
import java.security.GeneralSecurityException

/**
 * Seals a message for someone who is not here, with Noise's one-way X pattern: only the recipient can
 * open it, and opening it proves which key sealed it. Addresses are Noise static public keys in hex.
 */
class NoiseSealer(private val privateKey: ByteArray) : Sealer {
    override fun seal(to: String, packetId: String, plain: ByteArray): ByteArray? = attempt {
        val noise = start(HandshakeState.INITIATOR, packetId) { it.remotePublicKey.setPublicKey(to.unhex(), 0) }
        try {
            val out = ByteArray(plain.size + OVERHEAD)
            out.copyOf(noise.writeMessage(out, 0, plain, 0, plain.size))
        } finally {
            noise.destroy()
        }
    }

    override fun open(from: String, packetId: String, sealed: ByteArray): ByteArray? = attempt {
        val noise = start(HandshakeState.RESPONDER, packetId) {}
        try {
            val out = ByteArray(sealed.size)
            val size = noise.readMessage(sealed, 0, sealed.size, out, 0)
            val sender = ByteArray(32).also { noise.remotePublicKey.getPublicKey(it, 0) }
            if (sender.contentEquals(from.unhex())) out.copyOf(size) else null
        } finally {
            noise.destroy()
        }
    }

    private fun start(role: Int, packetId: String, prepare: (HandshakeState) -> Unit): HandshakeState {
        val noise = HandshakeState("Noise_X_25519_ChaChaPoly_SHA256", role)
        val prologue = "raff-carry-1|$packetId".encodeToByteArray()
        noise.setPrologue(prologue, 0, prologue.size)
        noise.localKeyPair.setPrivateKey(privateKey, 0)
        prepare(noise)
        noise.start()
        return noise
    }

    private fun attempt(block: () -> ByteArray?): ByteArray? = try {
        block()
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private companion object {
        const val OVERHEAD = 32 + 32 + 16 + 16
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal fun String.unhex(): ByteArray {
    require(length == 64) { "not a key" }
    return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
