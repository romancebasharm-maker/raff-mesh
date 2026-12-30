package app.raff.site

import java.io.IOException
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A signed-in RAFF account. [cookie] is as secret as a password. */
data class Session(val cookie: String, val accountId: Int, val name: String)

/** A message written on this phone. [to] is the recipient's RAFF account number. */
data class Outgoing(val id: String, val to: Int, val text: String, val sentAtMs: Long)

sealed interface Login {
    data class Done(val session: Session) : Login
    data object NeedsCode : Login
    /** [reason] is the site's own Arabic text, or empty. */
    data class Refused(val reason: String) : Login
    data object Unreachable : Login
}

sealed interface Upload {
    /** The site answered for each of these ids. Anything not listed must be sent again. */
    data class Done(val saved: Set<String>, val refused: Set<String>) : Upload
    data object SignedOut : Upload
    data object TryLater : Upload
    /** This site has no mesh-sync yet; use [RaffSite.post]. */
    data object NotOffered : Upload
}

/** [newest] is the highest message id in it; [readByPeer] and [readByMe] are how far each has read. */
data class Conversation(val id: Int, val peer: Int, val peerName: String, val newest: Int, val readByPeer: Int, val readByMe: Int)

data class SiteMessage(val id: Int, val mine: Boolean, val text: String, val sentAtMs: Long)

/** An answer from the site, or why there is none. */
sealed interface Answer<out T> {
    data class Got<T>(val value: T) : Answer<T>
    data object SignedOut : Answer<Nothing>
    data object Refused : Answer<Nothing>
    data object TryLater : Answer<Nothing>
}

/** RAFF's site, as its web pages use it. Calls block; use a background thread. */
class RaffSite(baseUrl: String) {
    private val base = baseUrl.toHttpUrl()
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .callTimeout(Duration.ofSeconds(40))
        .followRedirects(false) // the session must not follow a redirect elsewhere
        .build()

    fun login(email: String, password: String, code: String? = null): Login = attempt(Login.Unreachable) {
        val body = json.encodeToString(LoginBody(email.trim(), password, code))
        call(request("api/login").post(body.toRequestBody(JSON))) { answer ->
            val text = answer.body.string()
            when {
                answer.isSuccessful -> {
                    val account = json.decodeFromString<Account>(text)
                    val cookie = answer.cookie(SESSION) ?: return@call Login.Unreachable
                    Login.Done(Session(cookie, account.id, account.displayName))
                }
                answer.header("X-RAFF-2FA") == "required" -> Login.NeedsCode
                answer.code in 400..499 -> Login.Refused(reason(text))
                else -> Login.Unreachable
            }
        }
    }

    fun logout(session: Session) = attempt(Unit) {
        call(write("api/logout", session).post("{}".toRequestBody(JSON))) { }
    }

    fun upload(session: Session, messages: List<Outgoing>): Upload = attempt(Upload.TryLater) {
        val items = messages.map { Item(it.id, it.to, it.text, "text", Instant.ofEpochMilli(it.sentAtMs).toString()) }
        call(write("api/messages/mesh-sync", session).post(json.encodeToString(Batch(items)).toRequestBody(JSON))) { answer ->
            when {
                answer.isSuccessful -> {
                    val results = json.decodeFromString<Results>(answer.body.string()).results
                    fun with(vararg status: String) = results.filter { it.status in status }.map { it.id }.toSet()
                    Upload.Done(saved = with("created", "duplicate"), refused = with("rejected"))
                }
                answer.code == 401 -> Upload.SignedOut
                answer.code == 404 || answer.code == 405 -> Upload.NotOffered
                else -> Upload.TryLater
            }
        }
    }

    /** The latest conversations of this account, the web's included. */
    fun conversations(session: Session): Answer<List<Conversation>> = ask({ read("api/messages/threads", session) }) { body ->
        json.decodeFromString<Threads>(body).threads.mapNotNull(ThreadOut::conversation)
    }

    /** Opens the conversation with [account], new or old. */
    fun open(session: Session, account: Int): Answer<Conversation> =
        ask({ write("api/messages/threads", session).post(json.encodeToString(Open(account)).toRequestBody(JSON)) }) { body ->
            requireNotNull(json.decodeFromString<Opened>(body).thread.conversation())
        }

    /** The last 60 messages, oldest first. */
    fun latest(session: Session, conversation: Int): Answer<List<SiteMessage>> =
        ask({ read("api/messages/thread/$conversation/messages?limit=60", session) }) { body ->
            json.decodeFromString<Messages>(body).messages.map(MessageOut::message).sortedBy { it.id }
        }

    /** Up to 100 messages after [after], oldest first. */
    fun messages(session: Session, conversation: Int, after: Int): Answer<List<SiteMessage>> =
        ask({ read("api/messages/sync?thread_id=$conversation&after_id=$after", session) }) { body ->
            json.decodeFromString<Messages>(body).messages.map(MessageOut::message)
        }

    fun post(session: Session, conversation: Int, text: String): Answer<SiteMessage> =
        ask({ write("api/messages/thread/$conversation/messages", session).post(json.encodeToString(Text(text)).toRequestBody(JSON)) }) { body ->
            json.decodeFromString<Posted>(body).message.message()
        }

    fun markRead(session: Session, conversation: Int, upTo: Int): Answer<Unit> =
        ask({ write("api/messages/thread/$conversation/read", session).post(json.encodeToString(Read(upTo)).toRequestBody(JSON)) }) { }

    private fun <T> ask(request: () -> Request.Builder, read: (String) -> T): Answer<T> = attempt(Answer.TryLater) {
        call(request()) { answer ->
            when {
                answer.isSuccessful -> Answer.Got(read(answer.body.string()))
                answer.code == 401 -> Answer.SignedOut
                answer.code == 403 || answer.code == 404 || answer.code == 422 -> Answer.Refused
                else -> Answer.TryLater
            }
        }
    }

    private fun read(path: String, session: Session) =
        Request.Builder().url(base.resolve(path)!!).header("Cookie", "$SESSION=${session.cookie}")

    private fun request(path: String) = Request.Builder().url(base.newBuilder().addPathSegments(path).build())

    /** The site refuses a signed-in write that lacks its own token. */
    private fun write(path: String, session: Session): Request.Builder = call(request("api/csrf")) { answer ->
        val token = json.decodeFromString<Token>(answer.body.string()).token
        request(path)
            .header("x-csrftoken", token)
            .header("Cookie", "$SESSION=${session.cookie}; $CSRF=${answer.cookie(CSRF) ?: token}")
    }

    private fun <T> call(request: Request.Builder, read: (Response) -> T): T = http.newCall(request.build()).execute().use(read)

    private fun Response.cookie(name: String) = Cookie.parseAll(request.url, headers).find { it.name == name }?.value

    private fun reason(body: String) = try {
        json.decodeFromString<Problem>(body).detail
    } catch (_: IllegalArgumentException) {
        ""
    }

    private fun <T> attempt(failed: T, block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        failed
    } catch (_: IllegalArgumentException) { // an answer that is not the site's JSON
        failed
    } catch (_: DateTimeException) {
        failed
    }

    companion object {
        /** The most messages the site takes in one request. */
        const val BATCH = 100
        private const val SESSION = "raff_session"
        private const val CSRF = "csrftoken"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable private class LoginBody(val email: String, val password: String, val code: String? = null)
@Serializable private class Account(val id: Int, @SerialName("display_name") val displayName: String)
@Serializable private class Problem(val detail: String)
@Serializable private class Token(val token: String)
@Serializable private class Batch(val messages: List<Item>)
@Serializable private class Item(
    @SerialName("client_uuid") val id: String,
    @SerialName("peer_id") val peer: Int,
    val body: String,
    val kind: String,
    @SerialName("created_at") val createdAt: String,
)
@Serializable private class Results(val results: List<Result>)
@Serializable private class Result(@SerialName("client_uuid") val id: String, val status: String)

@Serializable private class Open(@SerialName("account_id") val account: Int)
@Serializable private class Opened(val thread: ThreadOut)
@Serializable private class Threads(val threads: List<ThreadOut>)
@Serializable private class ThreadOut(
    val id: Int,
    val peer: PeerOut? = null,
    val last: LastOut? = null,
    @SerialName("peer_last_read_id") val readByPeer: Int = 0,
    @SerialName("last_read_id") val readByMe: Int = 0,
) {
    fun conversation() = peer?.let { Conversation(id, it.id, it.name, last?.id ?: 0, readByPeer, readByMe) }
}
@Serializable private class PeerOut(val id: Int, val name: String)
@Serializable private class LastOut(val id: Int)
@Serializable private class Messages(val messages: List<MessageOut>)
@Serializable private class Posted(val message: MessageOut)
@Serializable private class MessageOut(
    val id: Int,
    val mine: Boolean,
    val body: String = "",
    val created: String,
    val deleted: Boolean = false,
) {
    /** The site stores text as HTML. Its times are UTC, with or without saying so. */
    fun message() = SiteMessage(
        id, mine, if (deleted) "" else body.replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", "\u00a0").replace("&amp;", "&"),
        (if (created.endsWith("Z") || created.drop(10).contains('+')) OffsetDateTime.parse(created).toInstant()
        else LocalDateTime.parse(created).toInstant(ZoneOffset.UTC)).toEpochMilli(),
    )
}
@Serializable private class Text(val body: String, val kind: String = "text")
@Serializable private class Read(@SerialName("message_id") val upTo: Int)
