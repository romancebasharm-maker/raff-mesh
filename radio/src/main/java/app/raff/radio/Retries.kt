package app.raff.radio

import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** When to try again to link with a phone. Waits are random, so two phones never keep trying in step. */
internal class Retries(private val now: () -> Long = System::currentTimeMillis) {
    private val next = ConcurrentHashMap<String, Long>()

    /** [starts]: this phone is the one that opens the handshake. The other first gives it time to. */
    fun due(id: String, starts: Boolean): Boolean {
        val at = next.getOrPut(id) { if (starts) now() else now() + Random.nextLong(4_000, 8_000) }
        if (now() < at) return false
        next[id] = now() + Random.nextLong(8_000, 20_000)
        return true
    }

    fun linked(id: String) {
        next.remove(id)
    }
}
