package app.raff.mesh

import app.raff.site.MessageStore
import app.raff.site.Outgoing
import app.raff.site.SiteMessage

/** [me] is the signed-in account. [onNew] hears of unread messages that came over the internet. */
class RoomMessageStore(
    private val dao: RaffDao,
    private val me: Int,
    private val runAlone: (() -> Any?) -> Any?,
    private val openChat: () -> String?,
    private val onNew: (Contact, String) -> Unit,
) : MessageStore {
    override fun waiting(owner: Int, limit: Int): List<Outgoing> = dao.toUpload(owner, limit).map { it.outgoing() }
    override fun saved(ids: Set<String>) = dao.setSynced(ids.toList(), ChatMessage.SAVED)
    override fun refused(ids: Set<String>) = dao.setSynced(ids.toList(), ChatMessage.REFUSED)
    override fun link(id: String, siteId: Int) = dao.link(id, siteId)
    override fun hasSite(siteId: Int) = dao.hasSite(siteId) > 0
    override fun unlinked(account: Int, mine: Boolean, text: String) =
        dao.unlinked(account, mine, text).map { MessageStore.Local(it.id, it.sentAt) }

    override fun add(account: Int, name: String, message: SiteMessage, read: Boolean, old: Boolean) {
        val key = Contact.ONLINE + account
        val contact = dao.contactOf(account, key) ?: Contact(key, name, account = account, accountName = name).also(dao::saveContact)
        val seen = read || openChat() == contact.key
        dao.addMessage(
            ChatMessage(
                id = "site:${message.id}", peer = contact.key, mine = message.mine, text = message.text, sentAt = message.sentAtMs,
                read = seen, synced = ChatMessage.SAVED, owner = if (message.mine) me else 0, siteId = message.id,
                shownAt = if (old) message.sentAtMs else System.currentTimeMillis(),
            )
        )
        if (!seen && !old) onNew(contact, message.text)
    }

    override fun readHere(account: Int) = dao.readHere(account)
    override fun fetched(account: Int) = dao.counter("site:$me:$account")?.toInt() ?: 0
    override fun setFetched(account: Int, siteId: Int) = dao.setCounter(CounterRow("site:$me:$account", siteId.toLong()))
    override fun arrived(account: Int, siteId: Int) = dao.arrived(account, siteId)

    @Suppress("UNCHECKED_CAST")
    override fun <T> alone(block: () -> T): T = runAlone(block) as T
}
