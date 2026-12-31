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
        net.transport(id), MemoryCarryStore(clock = { net.nowMs }), PlainSealer(id), clock = { net.nowMs },
        congestion = congestion,
        // Seeded per phone: the same network then runs the same way twice, so a red build means the
        // delivery changed, not the dice.
        random = kotlin.random.Random(id.hashCode().toLong() * 31 + 17),
        onMessage = { got.add(it) },
    )

    @Test fun `a phone that relays nothing passes nothing on`() {
        val net = SimNetwork()
        val got = mutableListOf<Delivery>()
        /* A writes to C. B is not connected to C at all: it can only hand the packet to a
           carrier (D), and that hand-off is what a refusing phone skips. B handing mail to the
           destination itself is never skipped — that is delivery, not relaying. */
        val a = node(net, "A", Congestion(relayProbability = 1.0))
        val b = node(net, "B", Congestion(relayProbability = 0.0))
        node(net, "D", Congestion(relayProbability = 1.0))
        node(net, "C", Congestion(relayProbability = 1.0), got)
        net.connect("A", "B"); net.connect("B", "D"); net.connect("D", "C"); net.run()

        a.send("C", "hello")
        net.run(30_000)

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

    private fun crowd(
        phones: Int,
        congestion: Congestion,
        messages: Int = 10,
        duplicatePackets: Boolean = false,
        limitMs: Long = 300_000,
    ): Triple<Int, Long, Int> {
        val net = SimNetwork()
        net.duplicatePackets = duplicatePackets
        val inbox = HashMap<String, MutableList<Delivery>>()
        val nodes = (1..phones).map { n ->
            val id = "P%03d".format(n)
            val got = mutableListOf<Delivery>()
            inbox[id] = got
            node(net, id, congestion, got)
        }
        // Everyone can hear everyone: the worst case for a flood.
        for (i in nodes.indices) for (j in i + 1 until nodes.size) {
            net.connect("P%03d".format(i + 1), "P%03d".format(j + 1))
        }
        net.run()
        repeat(messages) { nodes[0].send("P%03d".format(phones), "m$it") }
        var ms = 0L
        val target = inbox.getValue("P%03d".format(phones))
        while (ms < limitMs && target.size < messages) { net.run(1_000); ms += 1_000 }
        val blocked = nodes.sumOf { it.offersBlockedByRate }
        val offers = nodes.sumOf { it.offersSent }
        val perMessage = if (messages == 0) 0.0 else offers.toDouble() / messages
        val maxHops = inbox.values.flatten().maxOfOrNull { it.hops } ?: 0
        println(
            "crowd phones=$phones fanout=${congestion.fanout} degree=${congestion.degree} " +
                "cap=${congestion.maxOffersPerMinute} dup=$duplicatePackets: " +
                "${target.size}/$messages in ${ms}ms, blocked=$blocked, offers=$offers " +
                "(%.1f per message), maxHops=$maxHops, receivedCopies=${target.size}".format(perMessage)
        )
        return Triple(target.size, ms, blocked)
    }

    @Test fun `a crowded hall delivers without flooding`() {
        val (got, ms, _) = crowd(50, Congestion())
        assertEquals(10, got, "a message was lost in the crowd")
        assertTrue(ms <= 5_000, "took ${ms}ms")
    }

    @Test fun `a tighter ceiling still delivers in a crowd`() {
        val (got, ms, _) = crowd(50, Congestion(maxOffersPerMinute = 60))
        assertEquals(10, got, "a message was lost under the tighter ceiling")
        assertTrue(ms <= 10_000, "took ${ms}ms")
    }

    @Test fun `one hundred phones`() {
        val (got, ms, _) = crowd(100, Congestion(), messages = 10)
        assertEquals(10, got, "a message was lost in a 100-phone crowd")
        assertTrue(ms <= 30_000, "took ${ms}ms")
    }

    @Test fun `two hundred phones`() {
        val (got, ms, _) = crowd(200, Congestion(), messages = 5)
        assertEquals(5, got, "a message was lost in a 200-phone crowd")
        assertTrue(ms <= 30_000, "took ${ms}ms")
    }

    @Test fun `a packet the radio hands over twice is shown once`() {
        val net = SimNetwork()
        net.duplicatePackets = true // every send is delivered twice, as a flaky radio does
        val got = mutableListOf<Delivery>()
        val a = node(net, "A", Congestion())
        node(net, "B", Congestion(), got)
        net.connect("A", "B"); net.run()

        a.send("B", "once")
        net.run(5_000)

        assertEquals(listOf("once"), got.map { it.text }, "the duplicate reached the screen")
    }

    @Test fun `a duplicated relay does not become a burst`() {
        val net = SimNetwork()
        net.duplicatePackets = true
        val got = mutableListOf<Delivery>()
        val a = node(net, "A", Congestion())
        val b = node(net, "B", Congestion())
        node(net, "C", Congestion(), got)
        net.connect("A", "B"); net.connect("B", "C"); net.run()

        a.send("C", "relayed")
        net.run(5_000)

        // The radio hands every packet over twice. C must still show it once, whatever the relay does.
        assertEquals(listOf("relayed"), got.map { it.text }, "the duplicate was shown twice")
        println("duplicated relay: B offered ${b.offersSent} times (message + receipts), C showed ${got.size}")
    }

    @Test fun `an id is forgotten once its ttl passes`() {
        // A cache on a movable clock, to prove the window really closes.
        var now = 0L
        val moving = SeenCache(ttlMs = 2_000, clock = { now })
        assertTrue(moving.markSeen("id-1"), "a fresh id was rejected")
        assertTrue(!moving.markSeen("id-1"), "the same id inside the window was accepted again")
        now = 2_500
        assertTrue(moving.markSeen("id-1"), "the id was not forgotten after its ttl")
        assertEquals(1, moving.size())
    }

    @Test fun `one packet is offered a bounded number of times`() {
        val net = SimNetwork()
        val hub = node(net, "HUB", Congestion(relayProbability = 1.0, maxOffersPerPacket = 3))
        (1..6).forEach { node(net, "L$it", Congestion(relayProbability = 1.0)) }
        (1..6).forEach { net.connect("HUB", "L$it") }
        net.run()

        // Nobody in range is the recipient: every offer is a relay, and the cap must hold.
        hub.send("STRANGER", "relayed mail")
        repeat(60) { net.run(1_000); hub.tick() }

        assertEquals(3, hub.offersSent, "the packet was offered ${hub.offersSent} times past a cap of 3")
    }

    @Test fun `a phone keeps only six neighbours active in a crowd`() {
        val net = SimNetwork()
        val nodes = (1..30).map { n ->
            val id = "P%02d".format(n)
            node(net, id, Congestion())
        }
        for (i in nodes.indices) for (j in i + 1 until nodes.size) {
            net.connect("P%02d".format(i + 1), "P%02d".format(j + 1))
        }
        net.run()
        nodes.forEach { it.tick() }

        assertEquals(6, nodes[0].activePeers, "a phone in a 30-phone crowd worked every neighbour")
    }

    @Test fun `a line of twenty phones delivers end to end`() {
        // Every phone hears only the one in front and the one behind: the fanout must not break the chain.
        val net = SimNetwork()
        val got = mutableListOf<Delivery>()
        val line = (1..20).map { n ->
            val id = "L%02d".format(n)
            node(net, id, Congestion(), if (n == 20) got else mutableListOf())
        }
        for (i in 0 until line.size - 1) net.connect("L%02d".format(i + 1), "L%02d".format(i + 2))
        net.run()

        line[0].send("L20", "down the line", ttl = 25)
        var ms = 0L
        while (ms < 120_000 && got.isEmpty()) { net.run(1_000); ms += 1_000; line.forEach { it.tick() } }

        assertEquals(listOf("down the line"), got.map { it.text }, "the line did not carry it end to end")
        println("line of 20: delivered in ${ms}ms, hops=${got.firstOrNull()?.hops}, offers=${line.sumOf { it.offersSent }}")
    }

    @Test fun `a line of twenty stops at the default hop limit`() {
        // Same line, default ttl: a chain longer than seven hops cannot be crossed. Recorded, not fixed.
        val net = SimNetwork()
        val got = mutableListOf<Delivery>()
        val line = (1..20).map { n ->
            node(net, "L%02d".format(n), Congestion(), if (n == 20) got else mutableListOf())
        }
        for (i in 0 until line.size - 1) net.connect("L%02d".format(i + 1), "L%02d".format(i + 2))
        net.run()

        line[0].send("L20", "too far")
        repeat(120) { net.run(1_000); line.forEach { it.tick() } }

        assertEquals(emptyList(), got.map { it.text }, "a 20-hop line is supposed to stop before the end")
    }

    private fun partialHall(routing: Boolean, seed: Int = 7, label: String = ""): Triple<Int, Int, Int> {
        val phones = 200
        val net = SimNetwork()
        net.routing = routing
        val rng = kotlin.random.Random(seed)
        val inbox = HashMap<String, MutableList<Delivery>>()
        val nodes = (1..phones).map { n ->
            val id = "H%03d".format(n)
            val got = mutableListOf<Delivery>()
            inbox[id] = got
            node(net, id, Congestion(), got)
        }
        val links = HashSet<Set<Int>>()
        for (i in 1..phones) {
            var added = 0
            while (added < 10) {
                val j = rng.nextInt(1, phones + 1)
                if (j == i || !links.add(setOf(i, j))) continue
                added++
            }
        }
        links.forEach { pair ->
            val (a, b) = pair.toList()
            net.connect("H%03d".format(a), "H%03d".format(b))
        }
        net.run()

        repeat(5) { nodes[0].send("H%03d".format(phones), "m$it") }
        var ms = 0L
        val target = inbox.getValue("H%03d".format(phones))
        while (ms < 120_000 && target.size < 5) { net.run(1_000); ms += 1_000; nodes.forEach { it.tick() } }

        val routed = nodes.sumOf { it.routedSends }
        val fanout = nodes.sumOf { it.fanoutSends }
        val direct = nodes.sumOf { it.directSends }
        val all = routed + fanout + direct
        println(
            "partial hall routing=$routing $label: ${target.size}/5 in ${ms}ms, offers=$all " +
                "(${"%.1f".format(all / 5.0)}/message), routed=$routed fanout=$fanout direct=$direct " +
                "(routed ${"%.0f".format(100.0 * routed / all.coerceAtLeast(1))}%), " +
                "maxHops=${inbox.values.flatten().maxOfOrNull { it.hops } ?: 0}"
        )
        return Triple(target.size, all, routed)
    }

    @Test fun `a hall where each phone hears only ten others still reaches everyone`() {
        val (got, _, _) = partialHall(routing = false, label = "fanout only")
        assertEquals(5, got, "a message was lost in a partly-connected hall")
    }

    @Test fun `routing the same hall costs fewer sends`() {
        val (plain, plainOffers, _) = partialHall(routing = false, label = "fanout only")
        val (routed, routedOffers, routedSends) = partialHall(routing = true, label = "with routing")
        assertEquals(5, plain, "the fanout run lost a message")
        assertEquals(5, routed, "the routed run lost a message")
        assertTrue(routedSends > 0, "no send went down a route")
        assertTrue(routedOffers < plainOffers, "routing used $routedOffers offers against $plainOffers")
    }

    @Test fun `a known route is one send, not a fanout`() {
        val net = SimNetwork()
        net.routing = true
        val got = mutableListOf<Delivery>()
        // A line, with the radio knowing the whole path: the writer should send once and let the route work.
        val line = (1..6).map { n -> node(net, "R%02d".format(n), Congestion(), if (n == 6) got else mutableListOf()) }
        for (i in 0 until line.size - 1) net.connect("R%02d".format(i + 1), "R%02d".format(i + 2))
        net.run()

        line[0].send("R06", "routed")
        repeat(30) { net.run(1_000); line.forEach { it.tick() } }

        assertEquals(listOf("routed"), got.map { it.text }, "the routed message did not arrive")
        assertEquals(0, line[0].fanoutSends, "the writer fanned out although the radio knew a route")
        assertTrue(line[0].routedSends >= 1, "nothing went down the route")
    }

    @Test fun `no route falls back to fanout`() {
        val net = SimNetwork()
        net.routing = false // the graph has not settled
        val got = mutableListOf<Delivery>()
        val a = node(net, "F1", Congestion())
        node(net, "F2", Congestion())
        node(net, "F3", Congestion(), got)
        net.connect("F1", "F2"); net.connect("F2", "F3"); net.run()

        a.send("F3", "fallback")
        repeat(30) { net.run(1_000) }

        assertEquals(listOf("fallback"), got.map { it.text }, "the fallback lost the message")
        assertEquals(0, a.routedSends, "a route was claimed with no routing")
        assertTrue(a.fanoutSends >= 1, "the fallback never offered")
    }
}
