package app.raff.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetriesTest {
    private var now = 0L
    private fun times(retries: Retries, starts: Boolean, until: Long) = buildList {
        now = 0
        while (now < until) {
            if (retries.due("x", starts)) add(now)
            now += 100
        }
    }

    @Test fun `the phone that starts does so at once, the other gives it time`() = repeat(50) {
        assertEquals(0L, times(Retries { now }, true, 60_000).first())
        assertTrue(times(Retries { now }, false, 60_000).first() >= 4_000)
    }

    @Test fun `waits between tries are random, never a beat two phones can share`() {
        val times = times(Retries { now }, true, 3_600_000)
        val waits = times.zipWithNext { a, b -> b - a }
        assertTrue("$waits", waits.all { it in 8_000..20_100 })
        assertTrue("$waits", waits.toSet().size > waits.size / 3)
    }

    @Test fun `a phone met again is tried at once`() {
        val retries = Retries { now }
        assertTrue(retries.due("x", true))
        retries.linked("x")
        assertTrue(retries.due("x", true))
    }
}
