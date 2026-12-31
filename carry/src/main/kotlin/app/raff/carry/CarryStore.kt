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

class MemoryCarryStore : CarryStore {
    private val seqs = HashMap<String, Long>()
    private val seen = HashSet<String>()
    private val held = LinkedHashMap<String, Packet>()
    private val shown = HashMap<String, Long>()

    override fun nextSeq(to: String) = seqs.merge(to, 1L, Long::plus)!!
    override fun add(packet: Packet): Boolean {
        if (!seen.add(packet.id)) return false
        held[packet.id] = packet
        return true
    }
    override fun replace(packet: Packet) {
        if (packet.id in held) held[packet.id] = packet else add(packet)
    }

    override fun hasSeen(id: String) = id in seen
    override fun packets() = held.values.toList()
    override fun drop(id: String) { held.remove(id) }
    override fun lastShownSeq(from: String) = shown[from] ?: 0L
    override fun setLastShownSeq(from: String, seq: Long) { shown[from] = seq }
}
