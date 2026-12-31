package app.raff.carry

/**
 * The ids this phone has already handled, kept for [ttlMs] so a packet that comes back around the
 * crowd is dropped instead of being offered again.
 *
 * The old set was permanent: every id the phone ever saw stayed in memory and in the store for the
 * life of the install. In a dense crowd a phone handles thousands of ids an hour, so the set only
 * grew. Here an id is forgotten once it is older than [ttlMs], and the cache is capped at
 * [maxEntries] so a phone left running for weeks cannot grow it without end.
 *
 * [ttlMs] of 0 means an id is never forgotten by age — only the [maxEntries] cap applies.
 * [clock] is this phone's own clock, the same one [CarryNode] uses.
 */
class SeenCache(
    private val ttlMs: Long = 2 * 60_000L,
    private val maxEntries: Int = 20_000,
    private val clock: () -> Long = { 0L },
) {
    /** Insertion order is age order: a re-remembered id is moved to the end. */
    private val at = LinkedHashMap<String, Long>()

    fun hasSeen(id: String): Boolean {
        val seenAt = at[id] ?: return false
        if (expired(seenAt, clock())) {
            at.remove(id)
            return false
        }
        return true
    }

    /** True when the id is new (and now remembered), false when it was already inside the window. */
    fun markSeen(id: String): Boolean {
        val now = clock()
        val seenAt = at[id]
        if (seenAt != null && !expired(seenAt, now)) return false
        at.remove(id)
        at[id] = now
        prune(now)
        return true
    }

    /** Puts an id in with the time it was seen, for a cache rebuilt from storage at start-up. */
    fun remember(id: String, seenAt: Long) {
        at.remove(id)
        at[id] = seenAt
        prune(clock())
    }

    fun size(): Int = at.size

    /** Drops the ids that were remembered from before [now] backwards past [ttlMs]. */
    fun prune(now: Long = clock()) {
        val entries = at.entries.iterator()
        while (entries.hasNext()) {
            if (expired(entries.next().value, now)) entries.remove() else break
        }
        while (at.size > maxEntries) {
            val oldest = at.keys.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }

    private fun expired(seenAt: Long, now: Long) = ttlMs > 0 && now - seenAt > ttlMs
}
