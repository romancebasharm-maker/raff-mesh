package app.raff.carry

import java.util.TreeMap
import kotlin.random.Random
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
    // 31 Dec 2026: 1s, doubling to a 60s ceiling, with jitter — a flat 30s retry made every phone in
    // range offer on the same beat, and a packet could wait half a minute for a link that was already up.
    private val retryMs: Long = 1_000,
    private val maxRetryMs: Long = 60_000,
    private val keepMs: Long = 24 * 3_600_000L,
    private val maxCarried: Int = 1_000,
    /**
     * Spray budget: copies handed out in total. Halved at every new courier, so 16 copies reach exactly
     * four couriers — the same ceiling as [maxHandovers], which is what stops a busy hall being flooded.
     */
    private val sprayCopies: Int = 16,
    private val maxHandovers: Int = 4,
    /** Congestion knobs. Readable on purpose: nobody should hunt for a buried number. */
    private val congestion: Congestion = Congestion(),
    private val onMessage: (Delivery) -> Unit = {},
    private val onReceipt: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
) : TransportListener {
    private val me = transport.localId
    private val peers = LinkedHashSet<String>()
    private val handedTo = HashMap<String, MutableSet<String>>()
    private val waiting = HashMap<String, TreeMap<Long, Packet>>()

    private class Retry(var at: Long, var delay: Long)
    private val retries = HashMap<String, Retry>()
    /** Copies still ours to hand out, per packet id. The store is the source of truth for the packet itself. */
    private val budget = HashMap<String, Int>()
    private val random = Random(System.nanoTime())

    private var present = emptySet<String>()

    /** Recent offer timestamps, for [Congestion.maxOffersPerMinute]. */
    private val offerTimes = ArrayDeque<Long>()

    /** How this node behaved, for tests and the debug screen. */
    var offersSent: Int = 0
        private set
    var offersBlockedByRate: Int = 0
        private set
    var offersSkippedByChance: Int = 0
        private set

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
        keepAndOffer(Packet(id, me, to, store.nextSeq(to), ttl, 0, now, body, arrivedAtMs = now, copies = sprayCopies))
        return id
    }

    /**
     * Addresses we are holding unconfirmed mail for. A carrier must be allowed to reach them even when
     * they are strangers to us: that is what carrying means. The radio reads this to decide whom to link to.
     */
    @Synchronized
    fun destinations(): Set<String> =
        store.packets().filter { it.to != me && it.acks.isEmpty() }.map { it.to }.toSet()

    /** Call now and then: gives up on gaps, repeats what is unconfirmed, and drops what is too old. */
    @Synchronized
    fun tick() {
        val now = clock()
        if (peers != present) {
            val appeared = peers - present
            present = peers.toSet()
            store.packets().filter { it.to in appeared || (it.from == me && appeared.isNotEmpty()) }
                .forEach { retries.remove(it.id) }
        }
        for ((from, queue) in waiting) {
            while (queue.isNotEmpty() && now - queue.firstEntry().value.arrivedAtMs >= gapWaitMs) {
                store.setLastShownSeq(from, queue.firstKey() - 1)
                showReady(from)
            }
        }
        for (p in store.packets()) {
            if (now - p.arrivedAtMs > keepMs) forget(p.id) else if (p.acks.isEmpty() && p.to != me) repeatIfDue(p, now)
        }
    }

    /** The radio does not say whether a packet arrived. Waits longer after each try. */
    private fun repeatIfDue(p: Packet, now: Long) {
        if (peers.isEmpty()) return
        val retry = retries.getOrPut(p.id) { Retry(now + retryMs, retryMs) }
        if (now < retry.at) return
        // Doubles to the ceiling, for our own mail and other people's alike. It used to be unbounded for
        // other people's mail, so a carried packet stopped being offered within minutes.
        retry.delay = minOf(retry.delay * 2, maxRetryMs)
        // +/-25% so two phones that met at the same moment do not keep offering in lockstep.
        val jitter = (retry.delay / 4.0 * (random.nextDouble() * 2 - 1)).toLong()
        retry.at = now + retry.delay + jitter
        // No receipt although the recipient looks present: the radio may be wrong, so let others carry it too.
        for (peer in targets(p, null)) offer(p, peer, trustRadio = false)
    }

    @Synchronized
    override fun onPeerConnected(peerId: String) {
        peers.add(peerId)
        store.packets().forEach {
            if (it.to == peerId || it.from == me) retries.remove(it.id)
            offer(it, peerId)
        }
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
            p.from == me -> return
            store.hasSeen(p.id) || store.hasSeen(receiptId(p.id)) -> onRepeat(p, fromPeerId)
            p.to != me -> carry(p, fromPeerId)
            p.acks.isEmpty() -> receiveMessage(p)
            else -> receiveReceipt(p)
        }
    }

    private fun carry(p: Packet, cameFrom: String) {
        if (p.acks.isNotEmpty()) forget(p.acks)
        keepAndOffer(p, cameFrom)
        val others = store.packets().filter { it.from != me && it.to != me }
        others.take((others.size - maxCarried).coerceAtLeast(0)).forEach { forget(it.id) }
    }

    /** [peer] still has no receipt for [message]: give it if we have it, else try the recipient again. */
    private fun onRepeat(message: Packet, peer: String) {
        val held = store.packets()
        val receipt = held.find { it.id == receiptId(message.id) }
        if (receipt != null) offer(receipt, peer)
        else if (message.to in peers) held.find { it.id == message.id }?.let { offer(it, message.to) }
    }

    private fun receiveMessage(p: Packet) {
        if (open(p) == null) {
            // Silent before: the packet was dropped with no receipt and no trace.
            log("drop id=${p.id.take(8)} from=${p.from.take(8)}: could not open it")
            return
        }
        store.add(p)
        waiting.getOrPut(p.from) { TreeMap() }[p.seq] = p
        val id = receiptId(p.id)
        sealer.seal(p.from, id, p.id.encodeToByteArray())?.let { body ->
            val now = clock()
            keepAndOffer(Packet(id, me, p.from, 0, 7, 0, now, body, acks = p.id, arrivedAtMs = now, copies = sprayCopies))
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
        for (peer in targets(p, except)) offer(p, peer)
    }

    /**
     * Who gets this packet on this hop.
     *
     * In a hall where every phone hears every other, offering to all of them turns one message into
     * forty-nine sends and the crowd amplifies itself. So a packet goes to [Congestion.fanout]
     * neighbours picked at random — unless there are fewer than [Congestion.fanoutWhenFewerThan]
     * neighbours, where picking a few of them only adds delay. The destination is always included:
     * handing the packet to the person it is for is delivery, not relaying.
     */
    private fun targets(p: Packet, except: String?): List<String> {
        val all = peers.filter { it != except && it != p.from }
        if (all.isEmpty()) return all
        if (all.size < congestion.fanoutWhenFewerThan) return all
        val picked = all.filter { it == p.to }.toMutableList()
        val rest = all.filter { it != p.to }.shuffled(random)
        for (peer in rest) {
            if (picked.size >= congestion.fanout) break
            picked.add(peer)
        }
        return picked
    }

    private fun offer(p: Packet, peer: String, trustRadio: Boolean = true) {
        if (p.ttl <= 0 || p.to == me || peer == p.from) return
        /* Congestion control, in this order:
           1. Someone else's mail (a relay) may be skipped at random. Our own mail is never skipped:
              the writer's copy is the one that has to reach the recipient.
           2. Every offer takes a slot in a one-minute window. When the window is full we stop
              offering for now — the packet stays in the store and the next tick tries again. */
        /* Only mail we are CARRYING for someone else may be skipped. A packet we wrote
           (p.from == me) is always offered to every peer: skipping the writer's own copy
           meant a line of phones delivered nothing at all. */
        if (p.from != me && peer != p.to && congestion.relayProbability < 1.0 &&
            random.nextDouble() >= congestion.relayProbability
        ) {
            offersSkippedByChance++
            return
        }
        if (!takeOfferSlot(clock())) return
        var out = p
        if (peer != p.to) {
            if (trustRadio && p.to in peers) return
            val handed = handedTo.getOrPut(p.id) { HashSet() }
            val first = peer !in handed
            if (first) {
                if (handed.size >= maxHandovers) return
                // Spray-and-wait: a courier that meets a NEW courier gives it half of what it still holds and
                // keeps the other half to deliver itself. One copy left means it is ours to hand over.
                val left = budget.getOrPut(p.id) { p.copies }
                if (left <= 1) return
                val give = left / 2
                handed.add(peer)
                budget[p.id] = left - give
                store.replace(p.with(copies = left - give))
                out = p.with(copies = give)
            } else {
                // A repeat to a courier we already gave it to: the radio loses packets, so this is a retry,
                // not a second copy. Sends the same budget again, never a fresh one.
                out = p.with(copies = maxOf(1, p.copies / 2))
            }
        }
        // 31 Dec 2026: the emulator run failed with no way to tell a missing link from a dropped packet.
        // One line per offer, ids truncated, no message text.
        log(
            "offer id=${p.id.take(8)} from=${p.from.take(8)} to=${p.to.take(8)} peer=${peer.take(8)} " +
                "ttl=${p.ttl} hops=${p.hops} peers=${peers.size} appeared=${present.size} " +
                "direct=${peer == p.to} linked=${peer in present}"
        )
        offersSent++
        transport.send(peer, ProtoBuf.encodeToByteArray(out.with(ttl = out.ttl - 1, hops = out.hops + 1, arrivedAtMs = 0)))
    }

    /** One minute, sliding. Full window = this offer is dropped, not queued. */
    private fun takeOfferSlot(now: Long): Boolean {
        val cap = congestion.maxOffersPerMinute
        if (cap <= 0) return true // 0 = no ceiling
        while (offerTimes.isNotEmpty() && now - offerTimes.first() > 60_000L) offerTimes.removeFirst()
        if (offerTimes.size >= cap) {
            offersBlockedByRate++
            return false
        }
        offerTimes.addLast(now)
        return true
    }

    private fun forget(id: String) {
        store.drop(id)
        handedTo.remove(id)
        retries.remove(id)
        budget.remove(id)
    }

    private fun receiptId(messageId: String) = "r:$messageId"
}
