package app.raff.carry

import java.util.PriorityQueue

/** Deterministic in-memory radio with virtual time. */
class SimNetwork {
    var nowMs = 0L
        private set
    var latencyMs = 50L
    var duplicatePackets = false
    /** When true the radio answers [nextHop] from the links, as bitchat's mesh graph does once it settles. */
    var routing = false
    /** Return true to lose a packet although the two phones stay connected. */
    var lose: (from: String, to: String) -> Boolean = { _, _ -> false }

    private class Event(val at: Long, val order: Long, val run: () -> Unit)

    private val events = PriorityQueue<Event>(compareBy<Event>({ it.at }, { it.order }))
    private var order = 0L
    private val transports = mutableMapOf<String, SimTransport>()
    private val links = mutableSetOf<Set<String>>()

    /** What the radio's routing graph would say: the next hop towards [to], or null when it knows no path. */
    fun nextHop(from: String, to: String): String? {
        if (from == to) return null
        val seen = HashSet<String>().apply { add(from) }
        val queue = ArrayDeque<Pair<String, String>>() // node, first hop taken to reach it
        links.filter { from in it }.forEach { link ->
            val other = link.first { it != from }
            if (seen.add(other)) queue.add(other to other)
        }
        while (queue.isNotEmpty()) {
            val (node, first) = queue.removeFirst()
            if (node == to) return first
            links.filter { node in it }.forEach { link ->
                val other = link.first { it != node }
                if (seen.add(other)) queue.add(other to first)
            }
        }
        return null
    }

    private inner class SimTransport(override val localId: String) : Transport {
        override var listener: TransportListener? = null

        override fun nextHop(to: String): String? = if (routing) this@SimNetwork.nextHop(localId, to) else null

        override fun send(peerId: String, packet: ByteArray) {
            val link = setOf(localId, peerId)
            if (link !in links) return
            if (lose(localId, peerId)) return
            val copy = packet.copyOf()
            repeat(if (duplicatePackets) 2 else 1) {
                schedule(latencyMs) {
                    // A link cut while the packet is in the air loses it.
                    if (link in links) transports.getValue(peerId).listener?.onPacket(localId, copy.copyOf())
                }
            }
        }
    }

    fun transport(id: String): Transport = transports.getOrPut(id) { SimTransport(id) }

    private fun schedule(delayMs: Long, run: () -> Unit) {
        events.add(Event(nowMs + delayMs, order++, run))
    }

    fun connect(a: String, b: String) {
        if (!links.add(setOf(a, b))) return
        schedule(0) { transports.getValue(a).listener?.onPeerConnected(b) }
        schedule(0) { transports.getValue(b).listener?.onPeerConnected(a) }
    }

    fun disconnect(a: String, b: String) {
        if (!links.remove(setOf(a, b))) return
        schedule(0) { transports.getValue(a).listener?.onPeerDisconnected(b) }
        schedule(0) { transports.getValue(b).listener?.onPeerDisconnected(a) }
    }

    /** Advance virtual time, running everything due. */
    fun run(forMs: Long = 2_000) {
        val end = nowMs + forMs
        while (events.isNotEmpty() && events.peek().at <= end) {
            val e = events.poll()
            nowMs = e.at
            e.run()
        }
        nowMs = end
    }
}
