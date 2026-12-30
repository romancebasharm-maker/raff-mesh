package app.raff.radio

import com.bitchat.android.noise.southernstorm.protocol.Noise
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoiseSealerTest {
    private class Person {
        private val pair = Noise.createDH("25519").apply { generateKeyPair() }
        val address = ByteArray(32).also { pair.getPublicKey(it, 0) }.hex()
        val sealer = NoiseSealer(ByteArray(32).also { pair.getPrivateKey(it, 0) })
    }

    private val a = Person()
    private val b = Person()
    private val c = Person()
    private val text = "قابلني في صالة 2".encodeToByteArray()

    @Test fun `only the recipient can open it`() {
        val sealed = a.sealer.seal(b.address, "id1", text)!!
        assertArrayEquals(text, b.sealer.open(a.address, "id1", sealed))
        assertNull(c.sealer.open(a.address, "id1", sealed))
    }

    @Test fun `a false sender, another id or changed bytes are refused`() {
        val sealed = a.sealer.seal(b.address, "id1", text)!!
        assertNull(b.sealer.open(c.address, "id1", sealed))
        assertNull(b.sealer.open(a.address, "id2", sealed))
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertNull(b.sealer.open(a.address, "id1", sealed))
        assertNull(b.sealer.open(a.address, "id1", ByteArray(3)))
    }

    @Test fun `a bad address is refused and the text is not visible`() {
        assertNull(a.sealer.seal("nobody", "id1", text))
        val sealed = a.sealer.seal(b.address, "id1", text)!!
        assertEquals(-1, String(sealed, Charsets.ISO_8859_1).indexOf(String(text, Charsets.ISO_8859_1)))
    }
}
