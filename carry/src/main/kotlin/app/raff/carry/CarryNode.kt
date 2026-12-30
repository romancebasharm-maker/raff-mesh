package app.raff.carry

import java.util.TreeMap
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf

/**
 * Store, carry and forward. Everything not yet confirmed is kept and offered to each phone we meet,
 * until its recipient's receipt comes back or it gets too old.
 */
@OptIn(ExperimentalSerializationApi::class)
class CarryNode(
    private val transport: Transport,
    private val store: CarryStore,
    private val sealer: Sealer,
    private val clock: () -> Long,
    private val gapWaitMs: Long = 30_000,
    private val keepMs: Long = 72 * 3_600_000L,
    private val maxCarried: Int = 1_000,
    private val maxHandovers: Int = 4,
    private val onMessage: (Delivery) -> Unit = {},
    private val onReceipt: (String) -> Unit = {},
) : TransportListener {
    private val me = transport.localId
    private val peers = LinkedHashSet<String>()
    private val handedTo = HashMap<String, MutableSet<String>>()
    private val waiting = HashMap<String, TreeMap<Long, Packet>>()

    init {
        // Received before a restart but still held back for an earlier message.
        store.packets().filter { it.to == me && it.acks.isEmpty() }
            .forEach { waiting.getOrPut(it.from) { TreeMap() }[it.seq] = it }
        transport.listener = this
    }

    /** Returns the message id, or null when it cannot be sealed for [to]. [ttl] is the maximum number of hops. */
    @Synchronized
    fun send(to: String, text: String, kind: Kind = Kind.TEXT, ttl: Int = 7): String? {
        val id = UUID.randomUUID().toString()
        val body = sealer.seal(to, id, ProtoBuf.encodeToByteArray(Content(kind, text))) ?: return null
        val now = clock()
        keepAndOffer(Packet(id, me, to, store.nextSeq(to), ttl, 0, now, body, arrivedAtMs = now))
        return id
    }

    /** Call now and then: gives up on gaps and drops what is too old. */
    @Synchronized
    fun tick() {
        val now = clock()
        for ((from, queue) in waiting) {
            while (queue.isNotEmpty() && now - queue.firstEntry().value.arrivedAtMs >= gapWaitMs) {
                store.setLastShownSeq(from, queue.firstKey() - 1)
                showReady(from)
            }
        }
        store.packets().filter { now - it.arrivedAtMs > keepMs }.forEach { forget(it.id) }
    }

    @Synchronized
    override fun onPeerConnected(peerId: String) {
        peers.add(peerId)
        store.packets().forEach { offer(it, peerId) }
    }

    @Synchronized
    override fun onPeerDisconnected(peerId: String) {
        peers.remove(peerId)
    }

    @Synchronized
    override fun onPacket(fromPeerId: String, packet: ByteArray) {
        val p = try {
            ProtoBuf.decodeFromByteArray<Packet>(packet).with(arrivedAtMs = clock())
        } catch (_: IllegalArgumentException) {
            return
        }
        when {
            store.hasSeen(p.id) || p.from == me -> return
            p.to != me -> carry(p, fromPeerId)
            p.acks.isEmpty() -> receiveMessage(p)
            else -> receiveReceipt(p)
        }
    }

    private fun carry(p: Packet, cameFrom: String) {
        if (p.acks.isNotEmpty()) forget(p.acks) else if (store.hasSeen(receiptId(p.id))) return
        keepAndOffer(p, cameFrom)
        val others = store.packets().filter { it.from != me && it.to != me }
        others.take((others.size - maxCarried).coerceAtLeast(0)).forEach { forget(it.id) }
    }

    private fun receiveMessage(p: Packet) {
        if (open(p) == null) return
        store.add(p)
        waiting.getOrPut(p.from) { TreeMap() }[p.seq] = p
        val id = receiptId(p.id)
        sealer.seal(p.from, id, p.id.encodeToByteArray())?.let { body ->
            val now = clock()
            keepAndOffer(Packet(id, me, p.from, 0, 7, 0, now, body, acks = p.id, arrivedAtMs = now))
        }
        showReady(p.from)
    }

    private fun receiveReceipt(p: Packet) {
        val confirmed = sealer.open(p.from, p.id, p.body)?.decodeToString()
        val sent = store.packets().find { it.id == p.acks && it.from == me }
        if (confirmed != p.acks || sent?.to != p.from) return
        store.add(p)
        forget(p.id)
        forget(p.acks)
        onReceipt(p.acks)
    }

    private fun showReady(from: String) {
        val queue = waiting[from] ?: return
        while (queue.isNotEmpty() && queue.firstKey() <= store.lastShownSeq(from) + 1) {
            val p = queue.pollFirstEntry().value
            if (p.seq > store.lastShownSeq(from)) store.setLastShownSeq(from, p.seq)
            open(p)?.let { onMessage(Delivery(p.id, p.from, it.text, p.hops, p.sentAtMs, it.kind)) }
            forget(p.id)
        }
    }

    private fun open(p: Packet): Content? = sealer.open(p.from, p.id, p.body)?.let {
        try {
            ProtoBuf.decodeFromByteArray<Content>(it)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun keepAndOffer(p: Packet, except: String? = null) {
        store.add(p)
        peers.filter { it != except }.forEach { offer(p, it) }
    }

    private fun offer(p: Packet, peer: String) {
        if (p.ttl <= 0 || p.to == me || peer == p.from) return
        if (peer != p.to) {
            if (p.to in peers) return
            val handed = handedTo.getOrPut(p.id) { HashSet() }
            if (peer !in handed && handed.size >= maxHandovers) return
            handed.add(peer)
        }
        transport.send(peer, ProtoBuf.encodeToByteArray(p.with(ttl = p.ttl - 1, hops = p.hops + 1, arrivedAtMs = 0)))
    }

    private fun forget(id: String) {
        store.drop(id)
        handedTo.remove(id)
    }

    private fun receiptId(messageId: String) = "r:$messageId"
}
