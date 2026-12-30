package app.raff.mesh

import android.annotation.SuppressLint
import android.content.Context
import app.raff.carry.CarryNode
import app.raff.carry.Delivery
import app.raff.carry.Kind
import app.raff.carry.Transport
import app.raff.carry.TransportListener
import app.raff.radio.NoiseSealer
import app.raff.radio.RadioPeer
import app.raff.radio.RaffRadio
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Everything between the screens and the radio. All state changes run on one background thread. */
class RaffMesh private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("raff", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)
    val dao = RaffDb.open(context).dao()

    private val _peers = MutableStateFlow<List<RadioPeer>>(emptyList())
    val peers: StateFlow<List<RadioPeer>> = _peers
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    /** The conversation on screen, so it does not raise notifications. */
    @Volatile var openChat: String? = null

    var name: String
        get() = prefs.getString("name", "").orEmpty()
        set(value) = prefs.edit().putString("name", value.trim().take(15)).apply()
    val hall = MutableStateFlow(prefs.getString("hall", "").orEmpty())

    private val lifecycle = Mutex()
    private var node: CarryNode? = null
    private var radio: RaffRadio? = null
    @Volatile private var contactKeys = emptySet<String>()

    private inner class RadioTransport(override val localId: String) : Transport {
        override var listener: TransportListener? = null
        private var linked = emptySet<String>()

        override fun send(peerId: String, packet: ByteArray) {
            radio?.send(peerId, packet)
        }

        fun update(now: List<RadioPeer>) {
            val ready = now.filter { it.ready }.map { it.key }.toSet()
            (linked - ready).forEach { listener?.onPeerDisconnected(it) }
            (ready - linked).forEach { listener?.onPeerConnected(it) }
            linked = ready
        }
    }

    fun start() {
        scope.launch { lifecycle.withLock {
            if (node == null) {
                // bitchat's services observe the app lifecycle, which only the main thread may do.
                val (address, privateKey) = withContext(Dispatchers.Main) { RaffRadio.identity(context) }
                val transport = RadioTransport(address)
                contactKeys = dao.contactsNow().map { it.key }.toSet()
                node = CarryNode(
                    transport, RoomCarryStore(dao), NoiseSealer(privateKey), System::currentTimeMillis,
                    onMessage = ::received,
                    onReceipt = dao::markDelivered,
                )
                radio = RaffRadio(
                    context,
                    wanted = { contactKeys },
                    onPeers = { found ->
                        _peers.value = found
                        scope.launch {
                            found.forEach(::refreshName)
                            transport.update(found)
                        }
                    },
                    onPacket = { from, packet -> scope.launch { transport.listener?.onPacket(from, packet) } },
                )
                scope.launch {
                    while (true) {
                        delay(10_000)
                        node?.tick()
                    }
                }
            }
            withContext(Dispatchers.Main) { radio?.start(name) }
            _running.value = true
        } }
    }

    fun stop() {
        scope.launch { lifecycle.withLock {
            withContext(Dispatchers.Main) { radio?.stop() }
            _running.value = false
        } }
    }

    fun addFriend(peer: RadioPeer) {
        scope.launch {
            if (dao.contact(peer.key) == null) dao.saveContact(Contact(peer.key, peer.name))
            contactKeys = contactKeys + peer.key
            hall.value.takeIf { it.isNotEmpty() }?.let { node?.send(peer.key, it, Kind.HALL) }
        }
    }

    fun send(to: String, text: String) {
        val body = text.trim().take(MAX_TEXT)
        if (body.isEmpty()) return
        scope.launch {
            val id = node?.send(to, body) ?: return@launch
            dao.addMessage(ChatMessage(id = id, peer = to, mine = true, text = body, sentAt = System.currentTimeMillis(), read = true))
            SyncWorker.schedule(context)
        }
    }

    fun shareHall(value: String) {
        hall.value = value
        prefs.edit().putString("hall", value).apply()
        scope.launch { dao.contactsNow().forEach { node?.send(it.key, value, Kind.HALL) } }
    }

    fun markRead(peer: String) {
        scope.launch { dao.markRead(peer) }
    }

    private fun refreshName(peer: RadioPeer) {
        val known = dao.contact(peer.key) ?: return
        if (peer.name.isNotBlank() && peer.name != known.name) dao.saveContact(known.copy(name = peer.name))
    }

    private fun received(d: Delivery) {
        val contact = dao.contact(d.from) ?: Contact(
            d.from,
            _peers.value.find { it.key == d.from }?.name?.ifBlank { null } ?: "قارئ ${d.from.take(4)}",
        )
        contactKeys = contactKeys + d.from
        when (d.kind) {
            Kind.HALL -> if (d.sentAtMs >= contact.hallAt) dao.saveContact(contact.copy(hall = d.text.take(40), hallAt = d.sentAtMs))
            Kind.TEXT -> {
                dao.saveContact(contact)
                if (dao.hasMessage(d.id) > 0) return
                dao.addMessage(
                    ChatMessage(id = d.id, peer = d.from, mine = false, text = d.text, sentAt = d.sentAtMs, read = openChat == d.from)
                )
                if (openChat != d.from) Notices.message(context, contact, d.text)
                SyncWorker.schedule(context)
            }
        }
    }

    companion object {
        const val MAX_TEXT = 2_000

        @SuppressLint("StaticFieldLeak") // application context only
        @Volatile private var instance: RaffMesh? = null

        fun get(context: Context): RaffMesh = instance ?: synchronized(this) {
            instance ?: RaffMesh(context.applicationContext).also { instance = it }
        }
    }
}
