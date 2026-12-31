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
     * Spray budget: copies handed out in total, halved at every new courier.
     *
     * 32 copies reach five couriers, and five is deep enough for a hall where a phone hears only part
     * of the room. 16 copies reaching four was measured on 200 phones hearing ten others each: four of
     * five messages arrived, and the fifth died because the spray ran out of copies four hops from the
     * writer. With 32 it is five of five across eight different network seeds, at 45–59 offers per
     * message instead of 43. A hall where every phone hears every other one is untouched by this: the
     * recipient is a neighbour there, so the copies are never spent.
     */
    private val sprayCopies: Int = 32,
    private val maxHandovers: Int = 5,
    /** Congestion knobs. Readable on purpose: nobody should hunt for a buried number. */
    private val congestion: Congestion = Congestion(),
    /** Randomness for picking neighbours. Injected so a test can run the same network twice. */
    private val random: Random = Random(System.nanoTime()),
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

    private var present = emptySet<String>()

    /**
     * The neighbours this phone is working right now: at most [Congestion.degree] of [peers], re-picked
     * every tick. Kept separate from [peers] because a phone still needs every link for delivery and
     * for its own mail, but does not have to offer to every one of them.
     */
    private var active: Set<String> = emptySet()

    /** Neighbours kept active, for tests and the debug screen. */
    val activePeers: Int get() = active.size

    /** Recent offer timestamps, for [Congestion.maxOffersPerMinute]. */
    private val offerTimes = ArrayDeque<Long>()

    /** Offers made per packet id, for [Congestion.maxOffersPerPacket]. */
    private val offersPerPacket = HashMap<String, Int>()

    /** The neighbour the radio routed each packet through, so it is asked once per packet, not per offer. */
    private val routedHop = HashMap<String, String>()

    /** How this node behaved, for tests and the debug screen. */
    var offersSent: Int = 0
        private set
    var offersBlockedByRate: Int = 0
        private set
    var offersSkippedByChance: Int = 0
        private set

    /** Offers that went down a route the radio knew, one send per hop. */
    var routedSends: Int = 0
        private set
    /** Offers picked by our own fanout, because the radio knew no route. */
    var fanoutSends: Int = 0
        private set
    /** Offers straight to the recipient, which are delivery, not relaying. */
    var directSends: Int = 0
        private set

    init {
        // Received before a restart but still held back for an earlier message.
        store.packets().filter { it.to == me && it.acks.isEmpty() }
            .forEach { waiting.getOrPut(it.from) { TreeMap() }[it.seq] = it }
        transport.listener = this
    }

    /**
     * Returns the message id, or null when it cannot be sealed for [to].
     *
     * [ttl] is the maximum number of hops. The default of 7 is sized for a hall: the message goes
     * straight to the person in front of the writer, so a handful of hops is already generous. A
     * linear network — one phone in range of only the phone before and after it — needs one hop per
     * phone, so a line of twenty needs a ttl of twenty or more. Raise it for that shape; do not
     * assume 7 covers it.
     */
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
        resample()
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
        resample()
        store.packets().forEach {
            if (it.to == peerId || it.from == me) retries.remove(it.id)
            // A neighbour outside the active set is not offered to: the next tick re-picks the set and
            // offers again, so nothing is lost, and a crowded room stops turning every arrival into
            // one offer per held packet.
            if (peerId in active || it.to == peerId) offer(it, peerId)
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
        // Whoever holds the packet may clear it: the writer, or a phone carrying it for the writer. Only
        // the writer used to match, so a carrier never cleared its copy and kept offering the same packet
        // on every retry, which is what a duplicated radio delivery turned into a burst.
        val sent = store.packets().find { it.id == p.acks }
        if (confirmed != p.acks || sent?.to != p.from) return
        store.add(p)
        forget(p.id)
        forget(p.acks)
        if (sent.from == me) onReceipt(p.acks)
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

    /** Picks which neighbours are worked this cycle. Cheap, and only changes the set when it must. */
    private fun resample() {
        val degree = congestion.degree
        active = if (degree <= 0 || peers.size <= degree) peers.toSet()
        else peers.shuffled(random).take(degree).toSet()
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
        // A route the radio already knows wins: one send to the next hop, and the phones along the way
        // pass it on. Only when there is none do we pick neighbours ourselves.
        if (p.to != me) {
            val hop = transport.nextHop(p.to)
            if (hop != null && hop != except && hop != p.from && hop != me) {
                routedHop[p.id] = hop
                return listOf(hop)
            }
        }
        val all = active.filter { it != except && it != p.from }.toMutableList()
        // Delivery is never subject to the active set: if the recipient is a neighbour, it is offered to.
        if (p.to in peers && p.to != except && p.to != p.from && p.to !in all) all.add(p.to)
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
        val cap = congestion.maxOffersPerPacket
        val made = offersPerPacket.getOrPut(p.id) { 0 }
        if (cap > 0 && made >= cap) return
        offersPerPacket[p.id] = made + 1
        var out = p
        if (peer != p.to) {
            if (trustRadio && p.to in peers) return
            val handed = handedTo.getOrPut(p.id) { HashSet() }
            val first = peer !in handed
            // A sparse neighbourhood is a chain, not a crowd: two neighbours mean the packet has to travel
            // on whole, because halving it every hop runs out of copies after four and the rest of the line
            // never hears the message. Spraying only starts where there are enough neighbours to spray to.
            val sparse = peers.size < congestion.fanoutWhenFewerThan
            if (first && sparse) {
                handed.add(peer)
                out = p
            } else if (first) {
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
        when {
            peer == p.to -> directSends++
            peer == routedHop[p.id] -> routedSends++
            else -> fanoutSends++
        }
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
        offersPerPacket.remove(id)
        routedHop.remove(id)
    }

    private fun receiptId(messageId: String) = "r:$messageId"
}
