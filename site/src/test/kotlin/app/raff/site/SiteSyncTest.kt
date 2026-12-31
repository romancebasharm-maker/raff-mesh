package app.raff.site

import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/** Accounts 1 and 2 share conversation 5. The session cookie is the account number. */
private class SmallRaff(var meshSync: Boolean) : Dispatcher() {
    class Row(val id: Int, val from: Int, val text: String, val created: String)
    val rows = ArrayList<Row>()
    val read = mutableMapOf(1 to 0, 2 to 0)
    private val uuids = HashSet<String>()
    /** The next post is stored, but its answer is lost. */
    var loseAnswer = false
    private var clock = 1_798_100_000_000

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).body(body).build()
    fun add(from: Int, text: String, at: Long = clock++) = Row(rows.size + 1, from, text, Instant.ofEpochMilli(at).toString()).also(rows::add)
    private fun out(r: Row, me: Int) = """{"id":${r.id},"mine":${r.from == me},"body":"${r.text}","created":"${r.created}"}"""
    private fun thread(me: Int) = (3 - me).let { """{"id":5,"peer":{"id":$it,"name":"صاحب"},"last":${rows.lastOrNull()?.let { r -> "{\"id\":${r.id}}" }},"peer_last_read_id":${read[it]},"last_read_id":${read[me]}}""" }

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        val me = Regex("raff_session=(\\d)").find(request.headers["Cookie"].orEmpty())?.groupValues?.get(1)?.toInt()
        val body = request.body?.utf8()?.ifEmpty { null }?.let { Json.parseToJsonElement(it).jsonObject }
        if (path == "/api/csrf") return json("""{"token":"t"}""")
        if (me == null) return json("{}", 401)
        return when {
            path.endsWith("mesh-sync") && !meshSync -> json("{}", 404)
            path.endsWith("mesh-sync") -> json("""{"results":[${body!!["messages"]!!.jsonArray.joinToString { item ->
                val m = item.jsonObject
                val uuid = m["client_uuid"]!!.jsonPrimitive.content
                if (uuids.add(uuid)) add(me, m["body"]!!.jsonPrimitive.content, Instant.parse(m["created_at"]!!.jsonPrimitive.content).toEpochMilli())
                """{"client_uuid":"$uuid","status":"created"}"""
            }}]}""")
            path.endsWith("threads") && request.method == "GET" -> json("""{"threads":[${if (rows.isEmpty()) "" else thread(me)}]}""")
            path.endsWith("threads") -> json("""{"thread":${thread(me)}}""")
            path.endsWith("messages") && request.method == "GET" -> json("""{"messages":[${rows.takeLast(60).joinToString { out(it, me) }}]}""")
            path.endsWith("sync") -> json("""{"messages":[${rows.filter { it.id > request.url.queryParameter("after_id")!!.toInt() }.take(100).joinToString { out(it, me) }}]}""")
            path.endsWith("read") -> json("{}").also { read[me] = body!!["message_id"]!!.jsonPrimitive.content.toInt() }
            else -> {
                val row = add(me, body!!["body"]!!.jsonPrimitive.content)
                if (loseAnswer) json("", 502).also { loseAnswer = false } else json("""{"message":${out(row, me)}}""", 201)
            }
        }
    }
}

private class MemoryStore : MessageStore {
    class M(var id: String, val mine: Boolean, val text: String, val at: Long, var site: Int = 0, var state: String = "waiting", var arrived: Boolean = false, var read: Boolean = false)
    val all = ArrayList<M>()
    private var upTo = 0
    fun write(id: String, text: String, at: Long = 1_798_000_000_000 + all.size) { all.add(M(id, true, text, at)) }
    fun overBluetooth(id: String, text: String, at: Long) { all.add(M(id, false, text, at)) }
    override fun waiting(owner: Int, limit: Int) = all.filter { it.mine && it.state == "waiting" }.take(limit).map { Outgoing(it.id, 3 - owner, it.text, it.at) }
    override fun saved(ids: Set<String>) = all.filter { it.id in ids }.forEach { it.state = "saved" }
    override fun refused(ids: Set<String>) = all.filter { it.id in ids }.forEach { it.state = "refused" }
    override fun link(id: String, siteId: Int) = all.single { it.id == id }.let { it.site = siteId; it.state = "saved" }
    override fun hasSite(siteId: Int) = all.any { it.site == siteId }
    override fun unlinked(account: Int, mine: Boolean, text: String) = all.filter { it.mine == mine && it.text == text && it.site == 0 }.map { MessageStore.Local(it.id, it.at) }
    override fun add(account: Int, name: String, message: SiteMessage, read: Boolean, old: Boolean) { all.add(M("site:${message.id}", message.mine, message.text, message.sentAtMs, message.id, "saved", read = read)) }
    override fun readHere(account: Int) = all.filter { !it.mine && it.read }.maxOfOrNull { it.site } ?: 0
    override fun <T> alone(block: () -> T) = block()
    override fun fetched(account: Int) = upTo
    override fun setFetched(account: Int, siteId: Int) { upTo = siteId }
    override fun arrived(account: Int, siteId: Int) = all.filter { it.mine && it.site in 1..siteId }.forEach { it.arrived = true }
}

class SiteSyncTest {
    private val server = MockWebServer()
    private val raff = SmallRaff(meshSync = false)
    private val site by lazy { RaffSite(server.url("/").toString()) }
    private val a = MemoryStore()
    private val b = MemoryStore()
    private val syncA by lazy { SiteSync(site, a) }
    private val syncB by lazy { SiteSync(site, b) }

    @BeforeTest fun start() { server.dispatcher = raff; server.start() }
    @AfterTest fun stop() = server.close()
    private fun session(id: Int) = Session("$id", id, "x")
    /** A run is fine when everything went out — with or without the batch endpoint. */
    private fun ok(what: Sync) = assertEquals(true, what == Sync.DONE || what == Sync.PARTIAL, "run returned $what")
    private fun both() { ok(syncA.run(session(1))); ok(syncB.run(session(2))) }
    private fun eachWay(test: () -> Unit) = listOf(false, true).forEach { way ->
        raff.meshSync = way; test()
    }

    @Test fun `a far friend gets it over the internet, once`() {
        a.write("m1", "أهلاً"); a.write("m2", "أهلاً")
        both(); both()
        assertEquals(listOf("أهلاً", "أهلاً"), b.all.map { it.text })
        assertEquals(2, raff.rows.size)
        assertEquals(listOf("saved", "saved"), a.all.map { it.state })
    }

    @Test fun `a site without the batch endpoint still gets the message, and says so`() {
        // The live server answers 404 for /api/messages/mesh-sync today (measured 1 Jan 2027).
        raff.meshSync = false
        a.write("m1", "من غير مزامنة جماعية")
        assertEquals(Sync.PARTIAL, syncA.run(session(1)), "a missing batch endpoint must not look like success")
        assertEquals(true, syncA.notOffered)
        ok(syncB.run(session(2)))
        assertEquals(listOf("من غير مزامنة جماعية"), b.all.map { it.text }, "the plain path must still deliver")
        // And it must not keep asking: a second run is PARTIAL again, with nothing re-sent.
        val rowsAfterFirst = raff.rows.size
        assertEquals(Sync.PARTIAL, syncA.run(session(1)))
        assertEquals(rowsAfterFirst, raff.rows.size)
    }

    @Test fun `the same through mesh-sync`() {
        raff.meshSync = true
        `a far friend gets it over the internet, once`()
    }

    @Test fun `what came over Bluetooth is not shown again`() = eachWay {
        val n = raff.rows.size
        a.write("m$n", "نعم", 1_798_000_000_000 + n)
        b.overBluetooth("m$n", "نعم", 1_798_000_000_000 + n)
        both()
        assertEquals(n + 1, raff.rows.size)
        assertEquals(n + 1, b.all.size)
    }

    @Test fun `a lost answer does not send it twice`() {
        a.write("m1", "مرة واحدة")
        raff.loseAnswer = true
        assertEquals(Sync.OFFLINE, syncA.run(session(1)))
        both()
        assertEquals(1, raff.rows.size)
        assertEquals(listOf("saved"), a.all.map { it.state })
    }

    @Test fun `it counts as arrived only when the other has read it`() {
        a.write("m1", "x")
        both(); both()
        assertEquals(false, a.all.single().arrived)
        b.all.single().read = true
        ok(syncB.run(session(2)))
        ok(syncA.run(session(1)))
        assertEquals(true, a.all.single().arrived)
    }

    @Test fun `the first time brings the latest, then everything new in order`() {
        repeat(250) { raff.add(1, "t$it") }
        both()
        assertEquals(List(60) { "t${it + 190}" }, b.all.map { it.text })
        repeat(250) { raff.add(1, "n$it") }
        both()
        assertEquals(List(250) { "n$it" }, b.all.drop(60).map { it.text })
    }

    @Test fun `what was read on the web is not new here`() {
        raff.add(1, "old"); raff.read[2] = 1; raff.add(1, "new")
        both()
        assertEquals(listOf(true, false), b.all.map { it.read })
    }

    @Test fun `nothing is lost without internet or after the session ends`() {
        a.write("m1", "x")
        assertEquals(Sync.SIGNED_OUT, syncA.run(Session("", 1, "x")))
        server.close()
        assertEquals(Sync.OFFLINE, syncA.run(session(1)))
        assertEquals("waiting", a.all.single().state)
    }
}
