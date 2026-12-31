package app.raff.carry

/** What must survive an app restart. The app backs it with Room. */
interface CarryStore {
    fun nextSeq(to: String): Long

    /** Saves a packet. Returns false when its id was already seen, even if since dropped. */
    fun add(packet: Packet): Boolean
    fun hasSeen(id: String): Boolean

    /** Rewrites a packet already held (its remaining spray budget). Must not mark the id as new. */
    fun replace(packet: Packet)
    fun packets(): List<Packet>

    /** Forgets the content but remembers the id. */
    fun drop(id: String)
    fun lastShownSeq(from: String): Long
    fun setLastShownSeq(from: String, seq: Long)
}

/**
 * [seenTtlMs] is how long a handled id is remembered for duplicate rejection, and [clock] is the
 * phone's own clock. Both are for [SeenCache]: a crowd hands the same packet around many times, and
 * a set that never forgets only grows. 0 keeps an id until the cache is full.
 */
class MemoryCarryStore(
    clock: () -> Long = { 0L },
    seenTtlMs: Long = 2 * 60_000L,
    maxSeen: Int = 20_000,
) : CarryStore {
    private val seqs = HashMap<String, Long>()
    private val seen = SeenCache(seenTtlMs, maxSeen, clock)
    private val held = LinkedHashMap<String, Packet>()
    private val shown = HashMap<String, Long>()

    override fun nextSeq(to: String) = seqs.merge(to, 1L, Long::plus)!!
    override fun add(packet: Packet): Boolean {
        if (!seen.markSeen(packet.id)) return false
        held[packet.id] = packet
        return true
    }
    override fun replace(packet: Packet) {
        if (packet.id in held) held[packet.id] = packet else add(packet)
    }

    override fun hasSeen(id: String) = seen.hasSeen(id)
    override fun packets() = held.values.toList()
    override fun drop(id: String) { held.remove(id) }
    override fun lastShownSeq(from: String) = shown[from] ?: 0L
    override fun setLastShownSeq(from: String, seq: Long) { shown[from] = seq }
}
