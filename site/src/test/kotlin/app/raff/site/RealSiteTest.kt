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

    private fun <T> got(answer: Answer<T>): T = assertIs<Answer.Got<T>>(answer).value

    @Test fun `two accounts talk over the internet alone`() {
        val mona = assertIs<Login.Done>(site.login("mona@example.com", "mesh-test-password")).session
        val omar = assertIs<Login.Done>(site.login("omar@example.com", "mesh-test-password")).session
        val chat = got(site.open(mona, omar.accountId))
        assertEquals(omar.accountId, chat.peer)
        val text = "أهلًا & <مرحبًا> ${UUID.randomUUID()}"
        val sent = got(site.post(mona, chat.id, text))

        val seen = got(site.conversations(omar)).single { it.peer == mona.accountId }
        assertEquals(chat.id to sent.id, seen.id to seen.newest)
        val arrived = got(site.messages(omar, chat.id, sent.id - 1)).single()
        assertEquals(false, arrived.mine)
        assertEquals(arrived, got(site.latest(omar, chat.id)).last())
        assertEquals(true, seen.readByMe < sent.id)
        assertEquals(sent.text, arrived.text)
        assertEquals(true, kotlin.math.abs(arrived.sentAtMs - System.currentTimeMillis()) < 60_000)

        got(site.markRead(omar, chat.id, arrived.id))
        assertEquals(sent.id, got(site.conversations(mona)).single { it.id == chat.id }.readByPeer)
        assertEquals(Answer.Refused, site.open(mona, 999_999))
        assertEquals(Answer.SignedOut, site.conversations(mona.copy(cookie = "stale")))
    }

    @Test fun `an uploaded message keeps the time it was written`() {
        val mona = assertIs<Login.Done>(site.login("mona@example.com", "mesh-test-password")).session
        val omar = assertIs<Login.Done>(site.login("omar@example.com", "mesh-test-password")).session
        val out = Outgoing(UUID.randomUUID().toString(), omar.accountId, "وقتها", 1_798_000_123_456)
        site.upload(mona, listOf(out))
        val chat = got(site.open(omar, mona.accountId))
        assertEquals(out.sentAtMs, got(site.messages(omar, chat.id, chat.newest - 1)).last().sentAtMs)
    }
}
