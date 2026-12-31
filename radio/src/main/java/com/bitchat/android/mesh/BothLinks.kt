package com.bitchat.android.mesh

private const val TRIES = 5
private const val PAUSE_MS = 20L

/**
 * RAFF: two phones usually hold two links, one started by each. Upstream was content once Android accepted a
 * notification on the first, but Android also accepts notifications that never arrive, and then nothing reached
 * that phone. So a packet for one phone takes both links, as broadcasts always did; the receiver drops the copy.
 */
internal fun onBothLinks(notify: (() -> Boolean)?, write: (() -> Boolean)?): Boolean {
    val notified = notify?.invoke() == true
    if (write == null) return notified
    repeat(TRIES) { // Android refuses a write while the previous one is still going out.
        if (write()) return true
        Thread.sleep(PAUSE_MS)
    }
    return notified
}
