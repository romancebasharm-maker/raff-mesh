package app.raff.carry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Seals for one address, by one address — same idea as CarryTest's helper. */
private class PlainSealer(private val me: String) : Sealer {
    override fun seal(to: String, packetId: String, plain: ByteArray) =
        "$me>$to|$packetId|".encodeToByteArray() + plain

    override fun open(from: String, packetId: String, sealed: ByteArray): ByteArray? {
        val head = "$from>$me|$packetId|".encodeToByteArray()
        return if (sealed.size >= head.size && sealed.copyOf(head.size).contentEquals(head))
            sealed.copyOfRange(head.size, sealed.size) else null
    }
}

class CongestionTest {

    private fun node(
        net: SimNetwork,
        id: String,
        congestion: Congestion,
        got: MutableList<Delivery> = mutableListOf(),
    ): CarryNode = CarryNode(
        net.transport(id), MemoryCarryStore(), PlainSealer(id), clock = { net.nowMs },
        congestion = congestion,
        onMessage = { got.add(it) },
    )

    @Test fun `a phone that relays nothing passes nothing on`() {
        val net = SimNetwork()
        val got = mutableListOf<Delivery>()
        // B is the only road from A to C, and B refuses to relay.
        node(net, "A", Congestion(relayProbability = 0.0))
        val b = node(net, "B", Congestion(relayProbability = 0.0))
        val c = node(net, "C", Congestion(relayProbability = 0.0), got)
        net.connect("A", "B"); net.connect("B", "C"); net.run()

        b.send("A", "hello")
        net.run(5_000)

        assertEquals(emptyList(), got.map { it.text }, "C heard a message B refused to relay")
        assertTrue(b.offersSkippedByChance > 0, "the relay skip never fired")
    }

    @Test fun `a message for the phone in front of us is never skipped`() {
        val net = SimNetwork()
        val got = mutableListOf<Delivery>()
        // relayProbability = 0 would block any relay, but this is a direct delivery.
        val a = node(net, "A", Congestion(relayProbability = 0.0))
        node(net, "B", Congestion(relayProbability = 0.0), got)
        net.connect("A", "B"); net.run()

        a.send("B", "direct")
        net.run(2_000)

        assertEquals(listOf("direct"), got.map { it.text })
    }

    @Test fun `the per-minute ceiling stops offers and says so`() {
        val net = SimNetwork()
        val hub = node(net, "HUB", Congestion(relayProbability = 1.0, maxOffersPerMinute = 3))
        val leaves = (1..6).map { node(net, "L$it", Congestion(relayProbability = 1.0)) }
        leaves.forEach { net.connect("HUB", "L${leaves.indexOf(it) + 1}") }
        net.run()

        // Six messages in the same minute, each wanting six offers: 36 offers, ceiling is 3.
        repeat(6) { hub.send("L1", "m$it") }
        net.run(1_000)

        assertTrue(hub.offersSent <= 3, "sent ${hub.offersSent} offers past a ceiling of 3")
        assertTrue(hub.offersBlockedByRate > 0, "the ceiling never blocked anything")
    }

    @Test fun `a zero ceiling means no ceiling`() {
        val net = SimNetwork()
        val hub = node(net, "HUB", Congestion(relayProbability = 1.0, maxOffersPerMinute = 0))
        val leaves = (1..4).map { node(net, "L$it", Congestion(relayProbability = 1.0)) }
        leaves.forEach { net.connect("HUB", "L${leaves.indexOf(it) + 1}") }
        net.run()

        hub.send("L1", "hello")
        net.run(1_000)

        assertEquals(0, hub.offersBlockedByRate)
        assertTrue(hub.offersSent >= 1)
    }
}
