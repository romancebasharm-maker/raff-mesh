package app.raff.carry

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.AfterAll

/** Keeps the tests readable: "sealed" for one address, by one address, for one packet. */
private class TestSealer(private val me: String) : Sealer {
    override fun seal(to: String, packetId: String, plain: ByteArray) =
        "$me>$to|$packetId|".encodeToByteArray() + plain
    override fun open(from: String, packetId: String, sealed: ByteArray): ByteArray? {
        val head = "$from>$me|$packetId|".encodeToByteArray()
        return if (sealed.size >= head.size && sealed.copyOf(head.size).contentEquals(head)) sealed.copyOfRange(head.size, sealed.size) else null
    }
}

/**
 * The tests below assert exact, deterministic relay outcomes ("this phone passes that on"), so they
 * run with relayProbability = 1.0. The probabilistic default is exercised in CongestionTest.
 */
private class Phone(
    net: SimNetwork,
    id: String,
    store: CarryStore = MemoryCarryStore(),
    maxCarried: Int = 1_000,
    congestion: Congestion = Congestion(relayProbability = 1.0),
) {
    val got = mutableListOf<Delivery>()
    val at = mutableListOf<Long>()
    val receipts = mutableListOf<String>()
    val node = CarryNode(
        net.transport(id), store, TestSealer(id), clock = { net.nowMs }, maxCarried = maxCarried,
        congestion = congestion,
        onMessage = { got.add(it); at.add(net.nowMs) },
        onReceipt = { receipts.add(it) },
    )
    val texts get() = got.map { it.text }
}

class CarryTest {
    private val net = SimNetwork()
    private fun phones(vararg ids: String) = ids.map { Phone(net, it) }
    private fun line(vararg ids: String): List<Phone> {
        val p = phones(*ids)
        ids.toList().zipWithNext().forEach { (x, y) -> net.connect(x, y) }
        net.run()
        return p
    }

    @Test fun `message crosses the middle phone and the receipt comes back`() {
        val (a, b, c) = line("A", "B", "C")
        val ids = (1..10).map { a.node.send("C", "m$it") }
        net.run()
        row("A→B→C", 10, c)
        assertEquals((1..10).map { "m$it" }, c.texts)
        assertEquals(emptyList(), b.texts)
        assertEquals(ids, a.receipts)
        assertEquals(setOf(2), c.got.map { it.hops }.toSet())
    }

    @Test fun `duplicates are processed once`() {
        val (a, _, c) = line("A", "B", "C")
        Phone(net, "D")
        net.duplicatePackets = true
        net.connect("A", "D"); net.connect("D", "C")
        net.run()
        a.node.send("C", "once")
        net.run()
        row("تكرار: طريقين وكل حزمة مرتين", 1, c)
        assertEquals(listOf("once"), c.texts)
        assertEquals(1, a.receipts.size)
    }

    private fun runTicking(phones: List<Phone>, forMs: Long) {
        repeat((forMs / 10_000).toInt()) { net.run(10_000); phones.forEach { it.node.tick() } }
    }

    @Test fun `others carry it when the recipient only looks present`() {
        val phones = phones("A", "B", "C")
        val (a, b, c) = phones
        net.connect("A", "B"); net.connect("A", "C")
        net.run()
        net.lose = { _, to -> to == "C" } // C was closed, but A's radio still lists it for minutes
        a.node.send("C", "m")
        runTicking(phones, 50_000)
        net.disconnect("A", "B")
        net.lose = { _, _ -> false }
        net.disconnect("A", "C")
        net.connect("B", "C")
        net.run()
        row("المستلم مقفول والراديو لسه شايفه", 1, c)
        assertEquals(listOf("m"), c.texts)
        assertEquals(emptyList(), b.texts)
    }

    @Test fun `a packet lost while phones stay connected is sent again`() {
        val phones = line("A", "B", "C")
        var losses = 1
        net.lose = { from, _ -> from == "B" && losses-- > 0 }
        phones[0].node.send("C", "hi")
        runTicking(phones, 120_000)
        assertEquals(listOf("hi"), phones[2].texts)
        assertEquals(1, phones[0].receipts.size)
    }

    @Test fun `a lost receipt is sent again when the message is repeated`() {
        val phones = line("A", "B")
        var losses = 2
        net.lose = { from, _ -> from == "B" && losses-- > 0 }
        phones[0].node.send("B", "hi")
        runTicking(phones, 300_000)
        assertEquals(listOf("hi"), phones[1].texts)
        assertEquals(1, phones[0].receipts.size)
    }

    @Test fun `a radio that loses a third of packets still delivers all of them once`() {
        val phones = line("A", "B", "C")
        val random = Random(7)
        net.lose = { _, _ -> random.nextInt(3) == 0 }
        repeat(50) { phones[0].node.send("C", "m$it") }
        runTicking(phones, 3_600_000)
        row("تلت الحزم بيضيع في الجو", 50, phones[2])
        assertEquals((0 until 50).map { "m$it" }.toSet(), phones[2].texts.toSet())
        assertEquals(50, phones[2].texts.size)
        assertEquals(50, phones[0].receipts.size)
    }

    @Test fun `ttl limits the number of hops`() {
        val (a, _, c, d) = line("A", "B", "C", "D")
        a.node.send("D", "too far", ttl = 2)
        a.node.send("C", "just fits", ttl = 2)
        net.run(60_000)
        row("TTL=2 والمستلم على قفزتين", 1, c)
        row("TTL=2 والمستلم على ٣ (المفروض تموت)", 1, d)
        assertEquals(listOf("just fits"), c.texts)
        assertEquals(emptyList(), d.texts)
    }

    @Test fun `messages are shown in order`() {
        val (a, _, c) = line("A", "B", "C")
        net.latencyMs = 500
        a.node.send("C", "first")
        net.run(1)
        net.latencyMs = 10
        a.node.send("C", "second")
        net.run()
        row("ترتيب: التانية سبقت الأولى", 2, c)
        assertEquals(listOf("first", "second"), c.texts)
    }

    @Test fun `a missing message does not block later ones forever and still shows if it turns up`() {
        val (a, c) = phones("A", "C")
        Phone(net, "B1"); Phone(net, "B2")
        net.connect("A", "B1"); net.run()
        a.node.send("C", "slow carrier"); net.run()
        net.disconnect("A", "B1"); net.run()
        // A phone whose store lost the first message, so only the second takes the fast way.
        val fast = MemoryCarryStore().apply { nextSeq("C") }
        val a2 = Phone(net, "A", fast)
        net.connect("A", "B2"); net.connect("B2", "C"); net.run()
        a2.node.send("C", "fast carrier"); net.run()
        assertEquals(emptyList(), c.texts)
        net.run(31_000); c.node.tick()
        assertEquals(listOf("fast carrier"), c.texts)
        net.connect("B1", "C"); net.run()
        assertEquals(listOf("fast carrier", "slow carrier"), c.texts)
    }

    @Test fun `message waits while the middle phone is gone`() {
        val (a, _, c) = line("A", "B", "C")
        net.disconnect("A", "B"); net.disconnect("B", "C"); net.run()
        a.node.send("C", "wait for B")
        net.run(60_000)
        assertEquals(emptyList(), c.texts)
        net.connect("A", "B"); net.connect("B", "C"); net.run()
        row("B اختفى ٦٠ ثانية ورجع", 1, c)
        assertEquals(listOf("wait for B"), c.texts)
        assertEquals(1, a.receipts.size)
    }

    @Test fun `a passing phone carries mail between people who never meet`() {
        val (a, _, c) = phones("A", "B", "C")
        net.connect("A", "B"); net.run()
        a.node.send("C", "carried"); net.run()
        net.disconnect("A", "B"); net.run(60_000)
        net.connect("B", "C"); net.run()
        row("B شالها ومشي لـ C", 1, c)
        assertEquals(listOf("carried"), c.texts)
        assertEquals(0, a.receipts.size)
        net.connect("A", "B"); net.run()
        assertEquals(1, a.receipts.size)
    }

    @Test fun `a newcomer receives and carries what is pending`() {
        val (a, b) = line("A", "B")
        a.node.send("D", "for D"); a.node.send("E", "for E"); net.run()
        val d = Phone(net, "D"); net.connect("B", "D"); net.run()
        val e = Phone(net, "E"); net.connect("D", "E"); net.run()
        row("عقدة جديدة تستلم رسالتها", 1, d)
        row("العقدة الجديدة تشيل رسالة غيرها", 1, e)
        assertEquals(listOf("for D"), d.texts)
        assertEquals(listOf("for E"), e.texts)
        assertEquals(emptyList(), b.texts)
    }

    @Test fun `carried mail survives an app restart`() {
        val a = Phone(net, "A"); val c = Phone(net, "C")
        val disk = MemoryCarryStore()
        Phone(net, "B", disk)
        net.connect("A", "B"); net.run()
        a.node.send("C", "after restart"); net.run()
        net.disconnect("A", "B"); net.run()
        Phone(net, "B", disk)
        net.connect("B", "C"); net.run()
        row("B اتقفل واتفتح وهو شايلها", 1, c)
        assertEquals(listOf("after restart"), c.texts)
    }

    @Test fun `delivered mail is no longer carried`() {
        val disk = MemoryCarryStore()
        val a = Phone(net, "A"); Phone(net, "B", disk); val c = Phone(net, "C")
        net.connect("A", "B"); net.connect("B", "C"); net.run()
        a.node.send("C", "hi"); net.run()
        assertEquals(listOf("hi"), c.texts)
        assertEquals(emptyList(), disk.packets().filter { it.acks.isEmpty() })
    }

    @Test fun `old mail expires`() {
        val disk = MemoryCarryStore()
        val a = Phone(net, "A"); val b = Phone(net, "B", disk)
        net.connect("A", "B"); net.run()
        a.node.send("C", "old"); net.run()
        assertEquals(1, disk.packets().size)
        net.run(73 * 3_600_000L); b.node.tick()
        assertEquals(0, disk.packets().size)
    }

    @Test fun `a full carrier drops the oldest mail of others but keeps its own`() {
        val disk = MemoryCarryStore()
        val a = Phone(net, "A"); val b = Phone(net, "B", disk, maxCarried = 2)
        val mine = b.node.send("Z", "mine")
        net.connect("A", "B"); net.run()
        val ids = (1..3).map { a.node.send("C", "x$it").also { net.run() } }
        assertEquals(listOf(mine, ids[1], ids[2]), disk.packets().map { it.id })
    }

    @Test fun `only a few phones are asked to carry a copy`() {
        val a = Phone(net, "A")
        val disks = (1..6).map { i -> MemoryCarryStore().also { Phone(net, "B$i", it) } }
        (1..6).forEach { net.connect("A", "B$it") }; net.run()
        a.node.send("C", "hi"); net.run()
        assertEquals(4, disks.count { it.packets().isNotEmpty() })
        val c = Phone(net, "C"); net.connect("A", "C"); net.run()
        assertEquals(listOf("hi"), c.texts)
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test fun `a carrier cannot fake a receipt or a sender`() {
        val (a, b) = line("A", "B")
        val id = a.node.send("C", "secret")!!; net.run()
        fun inject(p: Packet, to: String) = net.transport("B").send(to, ProtoBuf.encodeToByteArray(p))
        inject(Packet("r:$id", "C", "A", 0, 7, 0, 0, "B>A|r:$id|$id".encodeToByteArray(), acks = id), "A")
        inject(Packet("x", "C", "A", 1, 7, 0, 0, "B>A|x|".encodeToByteArray()), "A")
        net.run()
        assertEquals(emptyList(), a.receipts)
        assertEquals(emptyList(), a.texts)
        assertEquals(emptyList(), b.texts)
        val c = Phone(net, "C"); net.connect("B", "C"); net.run()
        assertEquals(listOf("secret"), c.texts)
        assertEquals(1, a.receipts.size)
    }

    @Test fun `hall updates keep their kind`() {
        val (a, b) = line("A", "B")
        a.node.send("B", "صالة 2", Kind.HALL); net.run()
        assertEquals(listOf(Kind.HALL to "صالة 2"), b.got.map { it.kind to it.text })
    }

    @Test fun `garbage from the radio is ignored`() {
        val (a, b) = line("A", "B")
        net.transport("A").send("B", byteArrayOf(-1, 5, 9)); net.run()
        a.node.send("B", "still fine"); net.run()
        assertEquals(listOf("still fine"), b.texts)
    }

    companion object {
        private val rows = mutableListOf<String>()
        private fun row(case: String, sent: Int, to: Phone) {
            val ms = to.got.indices.map { to.at[it] - to.got[it].sentAtMs }
            val hops = to.got.map { it.hops }.distinct().joinToString("/").ifEmpty { "-" }
            val time = if (ms.isEmpty()) "-" else if (ms.min() == ms.max()) "${ms.min()}" else "${ms.min()}–${ms.max()}"
            rows += "| $case | $sent | ${to.got.size} | ${to.got.size * 100 / sent}% | $hops | $time |"
        }

        @JvmStatic @AfterAll fun writeTable() {
            File("build").mkdirs()
            File("build/results.md").writeText(
                "| الحالة | اتبعت | وصل | النسبة | القفزات | الزمن المحاكى (ms) |\n|---|---|---|---|---|---|\n" + rows.joinToString("\n") + "\n"
            )
        }
    }
}
