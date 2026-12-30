package app.raff.site

import java.io.IOException
import java.time.Duration
import java.time.Instant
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
                else -> Upload.TryLater
            }
        }
    }

    private fun request(path: String) = Request.Builder().url(base.newBuilder().addPathSegments(path).build())

    /** The site refuses a signed-in write that lacks its own token (app/csrf.py). */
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
