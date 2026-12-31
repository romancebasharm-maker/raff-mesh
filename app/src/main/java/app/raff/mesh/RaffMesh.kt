package app.raff.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import app.raff.carry.CarryNode
import app.raff.carry.Delivery
import app.raff.carry.Kind
import app.raff.carry.SocketLink
import app.raff.carry.Transport
import app.raff.carry.TransportListener
import app.raff.radio.NoiseSealer
import app.raff.radio.RadioPeer
import app.raff.radio.RaffRadio
import app.raff.site.Login
import app.raff.site.RaffSite
import app.raff.site.SiteSync
import app.raff.site.Sync
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Bluetooth { ON, OFF, NOT_ALLOWED, MISSING }
enum class Internet { ON, OFF, SIGNED_OUT, CHECKING, UNREACHABLE }

/** What is available now. [wifi] means on a Wi-Fi network or running a hotspot. */
data class Ways(val bluetooth: Bluetooth = Bluetooth.OFF, val wifi: Boolean = false, val internet: Internet = Internet.CHECKING)

/** How a message to someone would go now. */
enum class Way { WIFI, BLUETOOTH, INTERNET }

/**
 * Everything between the screens and the three ways out: Bluetooth finds people, Wi-Fi carries messages faster
 * when both are on the same network, and the site reaches those who are far. Each works without the others.
 * All changes to messages run on one background thread.
 */
class RaffMesh private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("raff", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)
    val dao = RaffDb.open(context).dao()
    val account = AccountStore(context)
    private val site = RaffSite(BuildConfig.SITE_URL)
    private val networks = Networks(context)
    private val siteSync = ConcurrentHashMap<Int, SiteSync>()

    private val _peers = MutableStateFlow<List<RadioPeer>>(emptyList())
    val peers: StateFlow<List<RadioPeer>> = _peers
    private val near = MutableStateFlow(Ways())
    private val lastSync = MutableStateFlow<Sync?>(null)
    val ways: Flow<Ways> = combine(near, networks.online, account.current, lastSync) { ways, online, linked, last ->
        ways.copy(
            internet = when {
                !online -> Internet.OFF
                linked?.session == null -> Internet.SIGNED_OUT
                last == null -> Internet.CHECKING
                last == Sync.DONE || last == Sync.PARTIAL -> Internet.ON
                else -> Internet.UNREACHABLE
            }
        )
    }

    /** The conversation on screen, so it does not raise notifications. */
    @Volatile var openChat: String? = null
        set(value) { field = value; hurry.trySend(Unit) }
    @Volatile var onScreen = false
        set(value) { field = value; if (value) hurry.trySend(Unit) }
    private val hurry = Channel<Unit>(Channel.CONFLATED)

    var name: String
        get() = prefs.getString("name", "").orEmpty()
        set(value) = prefs.edit().putString("name", value.trim().take(15)).apply()
    val hall = MutableStateFlow(prefs.getString("hall", "").orEmpty())

    private val identity by lazy { RaffRadio.identity(context) }
    /** This phone's address, as others know it. */
    val me: String get() = identity.first

    private val lifecycle = Mutex()
    private var node: CarryNode? = null
    private var radio: RaffRadio? = null
    private var wifi: SocketLink? = null
    private var transport: NearbyTransport? = null
    private val names = ConcurrentHashMap<String, String>()
    private val offeredAt = ConcurrentHashMap<String, Long>()
    @Volatile private var offeredAddress: String? = null
    @Volatile private var contactKeys = emptySet<String>()

    /** Wi-Fi when the two phones are linked over it, Bluetooth otherwise. */
    private inner class NearbyTransport(override val localId: String) : Transport {
        override var listener: TransportListener? = null
        private var linked = emptySet<String>()

        override fun send(peerId: String, packet: ByteArray) {
            if (wifi?.send(peerId, packet) != true) radio?.send(peerId, packet)
        }

        /** bitchat knows the mesh topology, so it can name the one neighbour a packet should go through. */
        override fun nextHop(to: String): String? = radio?.nextHop(to)

        fun update(now: List<RadioPeer>) {
            val ready = now.filter { it.ready }.map { it.key }.toSet()
            val appeared = ready - linked
            (linked - ready).forEach { listener?.onPeerDisconnected(it) }
            appeared.forEach { listener?.onPeerConnected(it) }
            linked = ready
            // A phone that just appeared has mail waiting: send it now, not at the next tick.
            if (appeared.isNotEmpty()) node?.tick()
        }
    }

    fun start() {
        scope.launch { lifecycle.withLock {
            if (node == null) {
                val (address, privateKey) = identity
                val nearby = NearbyTransport(address)
                transport = nearby
                contactKeys = dao.contactsNow().map { it.key }.toSet()
                node = CarryNode(
                    nearby, RoomCarryStore(dao), NoiseSealer(privateKey), System::currentTimeMillis,
                    onMessage = ::received,
                    onReceipt = dao::markDelivered,
                    log = { android.util.Log.d("RaffCarry", it) },
                )
                val heard = { from: String, packet: ByteArray -> scope.launch { nearby.listener?.onPacket(from, packet) }; Unit }
                wifi = SocketLink(address, onPacket = heard)
                radio = RaffRadio(
                    context,
                    allowed = { Permissions.radioGranted(context) },
                    // A carrier must reach the recipient of the mail it holds, friend or not.
                    wanted = { contactKeys + (node?.destinations().orEmpty()) },
                    onPeers = ::found,
                    onPacket = heard,
                    onWifiOffer = { from, offer -> if (Permissions.wifiGranted(context)) wifi?.accept(from, offer, networks::dial) },
                )
                scope.launch {
                    while (true) {
                        delay(2_000)
                        node?.tick()
                    }
                }
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { followSite() }
            }
            withContext(Dispatchers.Main) { radio?.start(name) }
            SyncWorker.schedule(context)
        } }
    }

    /** Every two seconds, whether Bluetooth is on or not. */
    private fun found(overBluetooth: List<RadioPeer>) {
        val linked = wifi?.linked().orEmpty()
        overBluetooth.forEach { if (it.name.isNotBlank()) names[it.key] = it.name }
        val shown = overBluetooth.map { if (it.key in linked) it.copy(ready = true, wifi = true) else it } +
            (linked - overBluetooth.map { it.key }.toSet()).map { RadioPeer(it, names[it].orEmpty(), direct = true, ready = true, wifi = true) }
        _peers.value = shown

        val address = if (Permissions.wifiGranted(context)) networks.wifiAddress() else null
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        near.value = Ways(
            when {
                adapter == null -> Bluetooth.MISSING
                !Permissions.radioGranted(context) -> Bluetooth.NOT_ALLOWED
                !adapter.isEnabled -> Bluetooth.OFF
                else -> Bluetooth.ON
            },
            wifi = address != null,
        )
        scope.launch {
            shown.forEach(::refreshName)
            transport?.update(shown)
            if (address != null) offerWifi(overBluetooth.filter { it.ready && it.key !in linked }, address)
        }
    }

    private fun offerWifi(to: List<RadioPeer>, address: String) {
        if (address != offeredAddress) offeredAt.clear()
        offeredAddress = address
        val now = System.currentTimeMillis()
        for (peer in to) {
            if (now - (offeredAt[peer.key] ?: 0) < OFFER_EVERY) continue
            offeredAt[peer.key] = now
            wifi?.offer(peer.key, address)?.let { radio?.offerWifi(peer.key, it) }
        }
    }

    /** Sends and fetches while the app runs: often when someone is looking, seldom otherwise. */
    private suspend fun followSite() {
        CoroutineScope(Dispatchers.IO).launch { networks.online.collect { if (it) hurry.trySend(Unit) } }
        while (true) {
            if (networks.online.value) syncNow()
            withTimeoutOrNull(if (!onScreen) 60_000L else if (openChat == null) 15_000L else 5_000L) { hurry.receive() }
        }
    }

    /** Null when nobody is signed in. */
    fun syncNow(): Sync? {
        val session = account.current.value?.session ?: return null
        val sync = siteSync.getOrPut(session.accountId) {
            SiteSync(site, RoomMessageStore(
                dao, session.accountId,
                runAlone = { block -> runBlocking(worker) { block() } },
                openChat = { openChat },
                onNew = { contact, text -> Notices.message(context, contact, text) },
            ))
        }
        val result = sync.run(session)
        if (result == Sync.SIGNED_OUT) account.expire(session)
        lastSync.value = result
        return result
    }

    fun wayTo(contact: Contact, peers: List<RadioPeer>, ways: Ways): Way? {
        val peer = peers.find { it.key == contact.key }
        return when {
            peer?.wifi == true -> Way.WIFI
            peer != null -> Way.BLUETOOTH
            contact.account > 0 && ways.internet == Internet.ON -> Way.INTERNET
            else -> null
        }
    }

    fun addFriend(peer: RadioPeer) {
        scope.launch {
            if (dao.contact(peer.key) == null) dao.saveContact(Contact(peer.key, peer.name))
            contactKeys = contactKeys + peer.key
            hall.value.takeIf { it.isNotEmpty() }?.let { node?.send(peer.key, it, Kind.HALL) }
            tellAccount(peer.key)
        }
    }

    /** Works without internet too, except for the sign-in itself. */
    suspend fun signIn(email: String, password: String, code: String?): Login {
        val answer = withContext(Dispatchers.IO) { site.login(email, password, code) }
        if (answer is Login.Done) withContext(worker) {
            account.save(answer.session)
            lastSync.value = null
            dao.claim(answer.session.accountId)
            dao.writtenTo().forEach { tellAccount(it.key) }
            SyncWorker.schedule(context)
            hurry.trySend(Unit)
        }
        return answer
    }

    fun signOut() {
        val session = account.current.value?.session
        account.clear()
        if (session != null) scope.launch(Dispatchers.IO) { site.logout(session) }
    }

    /** Friends need our account number to reach us over the internet. Only those we chose to talk to get it. */
    private fun tellAccount(to: String) {
        val mine = account.current.value ?: return
        val contact = dao.contact(to) ?: return
        if (contact.told == mine.id || contact.onlyOnline) return
        if (node?.send(to, "${mine.id}\n${mine.name}", Kind.ACCOUNT) != null) dao.saveContact(contact.copy(told = mine.id))
    }

    /**
     * A phone nearby can claim any account, so what that account writes joins this conversation
     * only once the owner of this phone says it is the same person.
     */
    fun confirmAccount(key: String) {
        scope.launch {
            val contact = dao.contact(key)?.takeIf { it.account > 0 } ?: return@launch
            dao.saveContact(contact.copy(confirmed = true))
            dao.move(Contact.ONLINE + contact.account, key)
            dao.dropContact(Contact.ONLINE + contact.account)
        }
    }

    fun send(to: String, text: String) {
        val body = text.trim().take(MAX_TEXT)
        if (body.isEmpty()) return
        scope.launch {
            val contact = dao.contact(to) ?: return@launch
            val id = (if (contact.onlyOnline) UUID.randomUUID().toString() else node?.send(to, body)) ?: return@launch
            dao.addMessage(ChatMessage(id = id, peer = to, mine = true, text = body, sentAt = System.currentTimeMillis(), read = true, owner = account.current.value?.id ?: 0))
            tellAccount(to)
            SyncWorker.schedule(context)
            hurry.trySend(Unit)
        }
    }

    fun shareHall(value: String) {
        hall.value = value
        prefs.edit().putString("hall", value).apply()
        scope.launch { dao.contactsNow().filter { !it.onlyOnline }.forEach { node?.send(it.key, value, Kind.HALL) } }
    }

    fun markRead(peer: String) {
        scope.launch { dao.markRead(peer) }
    }

    private fun refreshName(peer: RadioPeer) {
        val known = dao.contact(peer.key) ?: return
        if (peer.name.isNotBlank() && peer.name != known.name) dao.saveContact(known.copy(name = peer.name))
    }

    private fun received(d: Delivery) {
        val contact = dao.contact(d.from) ?: Contact(d.from, names[d.from] ?: context.getString(R.string.unknown_reader, code(d.from)))
        contactKeys = contactKeys + d.from
        when (d.kind) {
            Kind.HALL -> if (d.sentAtMs >= contact.hallAt) dao.saveContact(contact.copy(hall = d.text.take(40), hallAt = d.sentAtMs))
            Kind.ACCOUNT -> {
                val id = d.text.substringBefore('\n').toIntOrNull()?.takeIf { it > 0 } ?: return
                val same = id == contact.account
                dao.saveContact(contact.copy(account = id, accountName = d.text.substringAfter('\n', "").take(60), confirmed = same && contact.confirmed))
                hurry.trySend(Unit)
            }
            Kind.TEXT -> {
                dao.saveContact(contact)
                if (dao.hasMessage(d.id) > 0) return
                // The internet may have been faster. The site's time is when it was sent there, never before it was written.
                val copy = if (contact.account > 0) dao.siteCopy(contact.account, d.text, d.sentAtMs - CLOCKS_APART) else null
                if (copy != null) return dao.rename(copy.row, d.id)
                dao.addMessage(ChatMessage(id = d.id, peer = d.from, mine = false, text = d.text, sentAt = d.sentAtMs, read = openChat == d.from))
                if (openChat != d.from) Notices.message(context, contact, d.text)
            }
        }
    }

    companion object {
        const val MAX_TEXT = 2_000
        private const val OFFER_EVERY = 30_000L
        private const val CLOCKS_APART = 5 * 60_000L

        /** Four digits two people can compare to tell which phone is whose. */
        fun code(key: String): String = (key.take(8).toLongOrNull(16) ?: 0).mod(10_000L).toString().padStart(4, '0').arabicDigits()

        @SuppressLint("StaticFieldLeak") // application context only
        @Volatile private var instance: RaffMesh? = null

        fun get(context: Context): RaffMesh = instance ?: synchronized(this) {
            instance ?: RaffMesh(context.applicationContext).also { instance = it }
        }
    }
}

fun String.arabicDigits(): String = map { if (it in '0'..'9') '٠' + (it - '0') else it }.joinToString("")
