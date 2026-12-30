package app.raff.carry

import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SocketLinkTest {
    private val local = InetAddress.getLoopbackAddress().hostAddress
    private val got = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    private val a = SocketLink("a", idleMs = 1_000) { from, data -> got.add(from to data) }
    private val b = SocketLink("b", idleMs = 1_000) { from, data -> got.add(from to data) }

    @AfterTest fun stop() { a.close(); b.close() }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) { assertTrue(System.currentTimeMillis() < end, what); Thread.sleep(10) }
    }

    /** What Bluetooth does in the app: carry the listener's offer to the other phone. */
    private fun link() {
        a.accept("b", b.offer("a", local)!!)
        until("linked") { "b" in a.linked() && "a" in b.linked() }
    }

    @Test fun `packets cross both ways and keep their sender`() {
        link()
        val big = ByteArray(40_000) { it.toByte() }
        assertTrue(a.send("b", big))
        until("a to b") { got.size == 1 }
        assertTrue(b.send("a", byteArrayOf(5)))
        until("b to a") { got.size == 2 }
        assertEquals(listOf("a", "b"), got.map { it.first })
        assertContentEquals(big, got[0].second)
    }

    @Test fun `an idle link stays up`() {
        link()
        Thread.sleep(2_500)
        assertEquals(setOf("b"), a.linked())
        assertEquals(setOf("a"), b.linked())
    }

    @Test fun `sending fails once the other phone is gone, so Bluetooth can take over`() {
        link()
        b.close()
        until("noticed") { !a.send("b", byteArrayOf(1)) }
        assertEquals(emptySet(), a.linked())
    }

    @Test fun `someone who did not get the offer over Bluetooth cannot link`() {
        val offer = b.offer("a", local)!!
        val stranger = SocketLink("a", idleMs = 1_000) { _, _ -> }
        stranger.accept("b", offer.substringBeforeLast('|') + "|" + "A".repeat(43) + "=")
        Thread.sleep(500)
        assertFalse("a" in b.linked())
        stranger.close()
    }

    @Test fun `rubbish on the port does no harm`() {
        val port = b.offer("a", local)!!.split('|')[1].toInt()
        Socket(local, port).use { it.getOutputStream().write(ByteArray(500) { 0x7f }) }
        a.accept("b", "not an offer")
        link()
    }

    @Test fun `only one side offers, so two phones make one link`() {
        assertEquals(null, a.offer("b", local))
    }
}
