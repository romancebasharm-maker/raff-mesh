package app.raff.site

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

class RaffSiteTest {
    private val server = MockWebServer()
    private val requests = ArrayList<RecordedRequest>()
    private var answer: (RecordedRequest) -> MockResponse = { MockResponse(code = 500) }
    private lateinit var site: RaffSite
    private val me = Session("signed.cookie", 7, "منى")
    private val hello = Outgoing("11111111-aaaa", 9, "أهلاً \"يا\" صاحبي", 1_800_000_000_123)

    @BeforeTest fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                return if (request.url.encodedPath == "/api/csrf") {
                    json("""{"token":"tok"}""").newBuilder().addHeader("Set-Cookie", "csrftoken=tok; Path=/; HttpOnly").build()
                } else answer(request)
            }
        }
        server.start()
        site = RaffSite(server.url("/").toString())
    }

    @AfterTest fun stop() = server.close()

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private fun uploadGets(response: MockResponse): Upload {
        answer = { response }
        return site.upload(me, listOf(hello))
    }

    @Test fun `login keeps the session cookie, the account number and the name`() {
        answer = {
            json("""{"id":7,"email":"m@example.com","role":"reader","display_name":"منى","email_verified":true}""")
                .newBuilder().addHeader("Set-Cookie", "raff_session=signed.cookie; Path=/; HttpOnly").build()
        }
        assertEquals(Login.Done(me), site.login("m@example.com", "secret"))
        assertEquals("""{"email":"m@example.com","password":"secret"}""", requests.single().body?.utf8())
    }

    @Test fun `login asks for the second factor only when the site does`() {
        answer = { json("""{"detail":"اكتب الكود"}""", 401).newBuilder().addHeader("X-RAFF-2FA", "required").build() }
        assertEquals(Login.NeedsCode, site.login("m@example.com", "secret"))
        answer = { json("""{"detail":"كلمة المرور غير صحيحة"}""", 401) }
        assertEquals(Login.Refused("كلمة المرور غير صحيحة"), site.login("m@example.com", "secret", "123456"))
        assertContains(requests.last().body!!.utf8(), "\"code\":\"123456\"")
    }

    @Test fun `login survives an answer it cannot read`() {
        answer = { json("""{"detail":[{"msg":"bad email"}]}""", 422) }
        assertEquals(Login.Refused(""), site.login("m", "secret"))
        answer = { MockResponse(code = 502, body = "<html>") }
        assertEquals(Login.Unreachable, site.login("m@example.com", "secret"))
        answer = { MockResponse(body = "<html>") }
        assertEquals(Login.Unreachable, site.login("m@example.com", "secret"))
        server.close()
        assertEquals(Login.Unreachable, site.login("m@example.com", "secret"))
    }

    @Test fun `upload sends the session and the site's write token`() {
        uploadGets(json("""{"accepted":1,"duplicates":0,"rejected":0,"results":[]}"""))
        val sent = requests.last()
        assertEquals("/api/messages/mesh-sync", sent.url.encodedPath)
        assertEquals("tok", sent.headers["x-csrftoken"])
        assertContains(sent.headers["Cookie"]!!, "raff_session=signed.cookie")
        assertContains(sent.headers["Cookie"]!!, "csrftoken=tok")
        assertNull(sent.headers["Origin"])
        assertEquals(
            """{"messages":[{"client_uuid":"11111111-aaaa","peer_id":9,"body":"أهلاً \"يا\" صاحبي","kind":"text","created_at":"2027-01-15T08:00:00.123Z"}]}""",
            sent.body?.utf8(),
        )
    }

    @Test fun `a duplicate counts as saved, a refusal does not, a missing answer is neither`() {
        val done = uploadGets(json(
            """{"accepted":1,"duplicates":1,"rejected":1,"results":[
               {"client_uuid":"a","status":"created","message_id":1,"thread_id":1},
               {"client_uuid":"b","status":"duplicate","message_id":2,"thread_id":1},
               {"client_uuid":"c","status":"rejected","reason":"الحساب غير موجود"},
               {"client_uuid":"d","status":"something new"}]}"""
        ))
        assertEquals(Upload.Done(saved = setOf("a", "b"), refused = setOf("c")), done)
    }

    @Test fun `an expired session asks to sign in again`() {
        assertEquals(Upload.SignedOut, uploadGets(json("""{"detail":"انتهت الجلسة"}""", 401)))
    }

    @Test fun `messages stay queued while the site cannot take them`() {
        for (code in listOf(403, 422, 429, 500, 503)) assertEquals(Upload.TryLater, uploadGets(json("{}", code)), "$code")
        assertEquals(Upload.TryLater, uploadGets(MockResponse(body = "<html>")))
        server.close()
        assertEquals(Upload.TryLater, site.upload(me, listOf(hello)))
    }

    @Test fun `the session is never sent to another address`() {
        MockWebServer().use { other ->
            other.start()
            assertEquals(Upload.TryLater, uploadGets(MockResponse.Builder().code(307).addHeader("Location", other.url("/x")).build()))
            assertEquals(0, other.requestCount)
        }
    }

    @Test fun `logout ends the session on the site and never fails`() {
        answer = { json("""{"ok":true}""") }
        site.logout(me)
        assertEquals("/api/logout", requests.last().url.encodedPath)
        assertContains(requests.last().headers["Cookie"]!!, "raff_session=signed.cookie")
        server.close()
        site.logout(me)
    }

    @Test fun `a site without mesh-sync is told apart from a broken one`() {
        assertEquals(Upload.NotOffered, uploadGets(json("""{"detail":"Not Found"}""", 404)))
        assertEquals(Upload.TryLater, uploadGets(json("oops", 502)))
    }

    @Test fun `a busy or broken site is asked again later`() {
        for (reply in listOf(json("{}", 429), json("<html>", 200), json("", 500))) {
            answer = { reply }
            assertEquals(Answer.TryLater, site.conversations(me))
        }
    }
}
