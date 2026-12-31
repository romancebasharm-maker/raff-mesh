package app.raff.site

/** The phone's messages, as [SiteSync] needs them. Accounts are the other person's. */
interface MessageStore {
    /** Written here by [owner] for someone with an account, not yet on the site, oldest first. */
    fun waiting(owner: Int, limit: Int): List<Outgoing>
    fun saved(ids: Set<String>)
    fun refused(ids: Set<String>)
    /** This message is number [siteId] on the site. */
    fun link(id: String, siteId: Int)
    fun hasSite(siteId: Int): Boolean
    /** Messages with this text that have no site number yet, oldest first. */
    fun unlinked(account: Int, mine: Boolean, text: String): List<Local>
    /** [read] on the web or another phone already. [old] is from before this phone first signed in. */
    fun add(account: Int, name: String, message: SiteMessage, read: Boolean, old: Boolean)
    /** The highest number of theirs that was read on this phone. */
    fun readHere(account: Int): Int
    /** How far this conversation has been fetched. */
    fun fetched(account: Int): Int
    fun setFetched(account: Int, siteId: Int)
    /** They have read everything of ours up to [siteId], so it arrived. */
    fun arrived(account: Int, siteId: Int)

    /** Runs [block] with nothing else changing the messages meanwhile. */
    fun <T> alone(block: () -> T): T

    data class Local(val id: String, val sentAtMs: Long)
}

enum class Sync {
    DONE,
    OFFLINE,
    SIGNED_OUT,

    /**
     * Everything waiting went out, but this site does not offer the batch endpoint
     * (`/api/messages/mesh-sync` answered 404/405), so each message was posted on its own.
     * Nothing is wrong with the account or the connection — the site is simply older than the app.
     */
    PARTIAL,
}

/**
 * Sends what is waiting and fetches what is new. A message may also have come over Bluetooth or Wi-Fi:
 * the site's copy is matched to it, so it shows once.
 */
class SiteSync(private val site: RaffSite, private val store: MessageStore) {
    private class Stop(val why: Sync) : Exception(null, null, false, false)

    private var uploads = true

    /** True when this run found the site without the batch endpoint. */
    var notOffered: Boolean = false
        private set

    /** One at a time: two runs side by side could send a message twice. */
    @Synchronized
    fun run(session: Session): Sync = try {
        for (chat in site.conversations(session).orStop()) {
            fetch(session, chat)
            if (chat.readByPeer > 0) store.arrived(chat.peer, chat.readByPeer)
            val read = store.readHere(chat.peer)
            if (read > chat.readByMe) site.markRead(session, chat.id, read).orStop()
        }
        send(session)
        if (notOffered) Sync.PARTIAL else Sync.DONE
    } catch (stop: Stop) {
        stop.why
    }

    private fun fetch(session: Session, chat: Conversation) {
        var from = store.fetched(chat.peer)
        while (from < chat.newest) {
            val first = from == 0
            val page = (if (first) site.latest(session, chat.id) else site.messages(session, chat.id, from)).orStop()
            from = page.lastOrNull()?.id ?: chat.newest
            store.alone {
                for (m in page) if (m.text.isNotEmpty() && !store.hasSite(m.id)) {
                    val same = store.unlinked(chat.peer, m.mine, m.text)
                    val local = same.find { it.sentAtMs == m.sentAtMs } ?: same.firstOrNull()
                    if (local != null) store.link(local.id, m.id)
                    else store.add(chat.peer, chat.peerName, m, read = m.mine || m.id <= chat.readByMe, old = first)
                }
                store.setFetched(chat.peer, from)
            }
        }
    }

    private fun send(session: Session) {
        while (uploads) {
            val batch = store.waiting(session.accountId, RaffSite.BATCH)
            if (batch.isEmpty()) return
            when (val answer = site.upload(session, batch)) {
                is Upload.Done -> {
                    store.saved(answer.saved)
                    store.refused(answer.refused)
                    if (batch.none { it.id in answer.saved || it.id in answer.refused }) return
                }
                Upload.NotOffered -> {
                    // The site is older than the app. Stop asking for the batch endpoint for the rest
                    // of this run (and of this process: the flag is not reset), and carry on through
                    // the plain per-message path below so nothing is lost.
                    uploads = false
                    notOffered = true
                }
                Upload.SignedOut -> throw Stop(Sync.SIGNED_OUT)
                Upload.TryLater -> throw Stop(Sync.OFFLINE)
            }
        }
        // The plain way has no message id of ours, so look first whether an earlier try got through.
        for (person in store.waiting(session.accountId, RaffSite.BATCH).groupBy { it.to }) {
            val chat = when (val answer = site.open(session, person.key)) {
                Answer.Refused -> { store.refused(person.value.map { it.id }.toSet()); continue }
                else -> answer.orStop()
            }
            fetch(session, chat)
            val still = store.waiting(session.accountId, RaffSite.BATCH).map { it.id }
            for (message in person.value.filter { it.id in still }) when (val answer = site.post(session, chat.id, message.text)) {
                Answer.Refused -> store.refused(setOf(message.id))
                else -> store.link(message.id, answer.orStop().id)
            }
        }
    }

    private fun <T> Answer<T>.orStop(): T = when (this) {
        is Answer.Got -> value
        Answer.SignedOut -> throw Stop(Sync.SIGNED_OUT)
        Answer.Refused, Answer.TryLater -> throw Stop(Sync.OFFLINE)
    }
}
