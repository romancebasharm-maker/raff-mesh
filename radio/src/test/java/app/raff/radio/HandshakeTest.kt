package app.raff.radio

import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.noise.southernstorm.protocol.Noise
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandshakeTest {
    private class Phone {
        val manager: NoiseSessionManager
        val id: String
        init {
            val dh = Noise.createDH("25519").apply { generateKeyPair() }
            val private = ByteArray(32).also { dh.getPrivateKey(it, 0) }
            val public = ByteArray(32).also { dh.getPublicKey(it, 0) }
            manager = NoiseSessionManager(private, public)
            id = MessageDigest.getInstance("SHA-256").digest(public).joinToString("") { "%02x".format(it) }.take(16)
        }
    }

    /** Passes handshake messages back and forth until both sides are quiet. */
    private fun talk(first: List<Triple<Phone, Phone, ByteArray>>) {
        val air = ArrayDeque(first)
        while (air.isNotEmpty()) {
            val (from, to, message) = air.removeFirst()
            val answer = runCatching { to.manager.processHandshakeMessage(from.id, message) }.getOrNull() ?: continue
            air.add(Triple(to, from, answer))
        }
    }

    private fun assertLinked(a: Phone, b: Phone) {
        assertEquals(listOf(true, true), listOf(a.manager.hasEstablishedSession(b.id), b.manager.hasEstablishedSession(a.id)))
        assertArrayEquals(byteArrayOf(7), b.manager.decrypt(a.manager.encrypt(byteArrayOf(7), b.id), a.id))
    }

    @Test fun `phones that start at the same moment still link`() = repeat(20) {
        val a = Phone()
        val b = Phone()
        talk(listOf(Triple(a, b, a.manager.initiateHandshake(b.id)!!), Triple(b, a, b.manager.initiateHandshake(a.id)!!)))
        assertLinked(a, b)
    }

    @Test fun `phones whose first messages were both lost link on either one's retry`() = repeat(20) {
        val a = Phone()
        val b = Phone()
        a.manager.initiateHandshake(b.id)
        b.manager.initiateHandshake(a.id)
        talk(listOf(Triple(a, b, a.manager.initiateHandshake(b.id)!!)))
        talk(listOf(Triple(b, a, b.manager.initiateHandshake(a.id)!!)))
        if (!a.manager.hasEstablishedSession(b.id)) talk(listOf(Triple(a, b, a.manager.initiateHandshake(b.id)!!)))
        assertLinked(a, b)
    }

    @Test fun `a phone that restarted links again at once`() = repeat(20) {
        val a = Phone()
        val b = Phone()
        talk(listOf(Triple(a, b, a.manager.initiateHandshake(b.id)!!)))
        a.manager.shutdown()
        talk(listOf(Triple(a, b, a.manager.initiateHandshake(b.id)!!)))
        assertLinked(a, b)
    }

    /** Run 10 on the emulators: A answered B, then 1.6 s later its own timer started over and threw the answer away. */
    @Test fun `a phone that has just answered does not start over`() = repeat(20) {
        val a = Phone()
        val b = Phone()
        val answer = a.manager.processHandshakeMessage(b.id, b.manager.initiateHandshake(a.id)!!)!!
        assertNull(a.manager.initiateHandshake(b.id))
        talk(listOf(Triple(a, b, answer)))
        assertLinked(a, b)
    }
}
