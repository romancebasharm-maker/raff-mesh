package app.raff.radio

import com.bitchat.android.noise.NoiseSessionManager
import com.bitchat.android.noise.southernstorm.protocol.Noise
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    private fun pair() = listOf(Phone(), Phone()).sortedBy { it.id }

    /** Passes handshake messages back and forth until both sides are quiet, dropping a finished session as SecurityManager does. */
    private fun talk(vararg first: Triple<Phone, Phone, ByteArray?>) {
        val air = ArrayDeque(first.toList())
        while (air.isNotEmpty()) {
            val (from, to, message) = air.removeFirst()
            if (message == null) continue
            if (to.manager.hasEstablishedSession(from.id)) to.manager.removeSession(from.id)
            val answer = runCatching { to.manager.processHandshakeMessage(from.id, message) }.getOrNull()
            air.add(Triple(to, from, answer))
        }
    }

    private fun start(from: Phone, to: Phone) = Triple(from, to, from.manager.initiateHandshake(to.id))

    private fun assertLinked(a: Phone, b: Phone) {
        assertEquals(listOf(true, true), listOf(a.manager.hasEstablishedSession(b.id), b.manager.hasEstablishedSession(a.id)))
        assertArrayEquals(byteArrayOf(7), b.manager.decrypt(a.manager.encrypt(byteArrayOf(7), b.id), a.id))
    }

    @Test fun `only the lower id ever opens the handshake`() = repeat(20) {
        val (low, high) = pair()
        assertEquals(32, low.manager.initiateHandshake(high.id)!!.size)
        assertNotEquals(32, high.manager.initiateHandshake(low.id)!!.size)
        assertNull(high.manager.getSession(low.id))
        assertNull(low.manager.processHandshakeMessage(high.id, ByteArray(32) { 9 })) // the higher id has no say, whatever it sends
    }

    @Test fun `phones that try at the same moment link on that first try`() = repeat(20) {
        val (low, high) = pair()
        talk(start(low, high), start(high, low))
        assertLinked(low, high)
        val (low2, high2) = pair()
        talk(start(high2, low2), start(low2, high2))
        assertLinked(low2, high2)
    }

    @Test fun `the higher id alone gets a link by asking for one`() = repeat(20) {
        val (low, high) = pair()
        talk(start(high, low))
        assertLinked(low, high)
    }

    @Test fun `either phone links again after it restarts`() = repeat(20) {
        val (low, high) = pair()
        talk(start(low, high))
        high.manager.shutdown() // the lower one still believes in the old session, so it would never start by itself
        talk(start(high, low))
        assertLinked(low, high)
        low.manager.shutdown()
        talk(start(low, high))
        assertLinked(low, high)
    }

    @Test fun `a lost message at any point only costs one retry`() = repeat(20) {
        val (low, high) = pair()
        low.manager.initiateHandshake(high.id) // the first is lost
        val answer = high.manager.processHandshakeMessage(low.id, low.manager.initiateHandshake(high.id)!!) // the second is lost
        assertEquals(96, answer!!.size)
        low.manager.processHandshakeMessage(high.id, high.manager.processHandshakeMessage(low.id, low.manager.initiateHandshake(high.id)!!)!!) // the third is lost
        talk(start(low, high))
        assertLinked(low, high)
    }

    @Test fun `asks are never the same twice, or the other side would take them for copies`() {
        val (low, high) = pair()
        assertNotEquals(high.manager.initiateHandshake(low.id)!!.toList(), high.manager.initiateHandshake(low.id)!!.toList())
    }

    /** Run 10 on the emulators: A answered B, then 1.6 s later its own timer started over and threw the answer away. */
    @Test fun `a phone that has just answered waits for the reply`() = repeat(20) {
        val (low, high) = pair()
        val answer = high.manager.processHandshakeMessage(low.id, low.manager.initiateHandshake(high.id)!!)
        assertNull(high.manager.initiateHandshake(low.id))
        talk(Triple(high, low, answer))
        assertLinked(low, high)
    }

    @Test fun `a phone that has just started ignores being asked to`() = repeat(20) {
        val (low, high) = pair()
        val ask = high.manager.initiateHandshake(low.id)!!
        val first = low.manager.initiateHandshake(high.id)
        assertNull(low.manager.processHandshakeMessage(high.id, ask))
        talk(Triple(low, high, first))
        assertLinked(low, high)
    }
}
