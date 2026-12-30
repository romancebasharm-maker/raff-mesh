package app.raff.site

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/** Against RAFF's own server code run on the developer's machine, not a stand-in. Skipped when RAFF_TEST_SITE is not set. */
@EnabledIfEnvironmentVariable(named = "RAFF_TEST_SITE", matches = "http.+")
class RealSiteTest {
    private val site = RaffSite(System.getenv("RAFF_TEST_SITE").orEmpty().ifEmpty { "http://localhost" })

    @Test fun `sign in, upload twice, sign out`() {
        assertIs<Login.Refused>(site.login("mona@example.com", "wrong"))
        val mona = assertIs<Login.Done>(site.login("mona@example.com", "mesh-test-password")).session
        assertEquals("منى", mona.name)
        val peer = assertIs<Login.Done>(site.login("omar@example.com", "mesh-test-password")).session.accountId

        val batch = List(RaffSite.BATCH) { Outgoing(UUID.randomUUID().toString(), peer, "رسالة $it", 1_798_000_000_000 + it) }
        val ids = batch.map { it.id }.toSet()
        assertEquals(Upload.Done(ids, emptySet()), site.upload(mona, batch))
        assertEquals(Upload.Done(ids, emptySet()), site.upload(mona, batch))
        val nobody = Outgoing(UUID.randomUUID().toString(), 999_999, "x", 1_798_000_000_000)
        assertEquals(Upload.Done(emptySet(), setOf(nobody.id)), site.upload(mona, listOf(nobody)))

        site.logout(mona)
        assertEquals(Upload.SignedOut, site.upload(mona, batch))
    }
}
