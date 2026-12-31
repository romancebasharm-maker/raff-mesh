package app.raff.radio

import com.bitchat.android.mesh.onBothLinks
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Two phones usually hold two links, one started by each. Android can accept a notification on one and never
 * deliver it (runs 7, 9 and 10 on the emulators), so its yes must not stop the copy on the other.
 */
class BothLinksTest {
    private fun send(notified: Boolean?, written: List<Boolean>?): Pair<Boolean, Int> {
        var writes = 0
        val sent = onBothLinks(notified?.let { { it } }, written?.let { { it[minOf(writes++, it.lastIndex)] } })
        return sent to writes
    }

    @Test fun `an accepted notification does not replace the write`() = assertEquals(true to 1, send(true, listOf(true)))
    @Test fun `a busy link is tried again`() = assertEquals(true to 3, send(true, listOf(false, false, true)))
    @Test fun `one link is enough`() {
        assertEquals(true to 0, send(true, null))
        assertEquals(true to 1, send(null, listOf(true)))
    }
    @Test fun `no link means not sent`() {
        assertEquals(false to 0, send(null, null))
        assertEquals(false, send(false, listOf(false)).first)
    }
}
