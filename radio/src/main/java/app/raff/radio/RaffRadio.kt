package app.raff.radio

import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Base64
import android.util.Log
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshDelegate
import com.bitchat.android.mesh.BluetoothMeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.NicknameProvider
import com.bitchat.android.ui.debug.DebugPreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [key] is the phone's Noise public key in hex. [ready] means an encrypted link is up, [wifi] that it is over Wi-Fi. */
data class RadioPeer(val key: String, val name: String, val direct: Boolean, val ready: Boolean, val wifi: Boolean = false)

/** bitchat's Bluetooth mesh behind one door. */
class RaffRadio(
    context: Context,
    private val allowed: () -> Boolean,
    private val wanted: () -> Set<String>,
    /** Called every two seconds, with nobody in it while Bluetooth is off or not allowed. */
    private val onPeers: (List<RadioPeer>) -> Unit,
    private val onPacket: (fromKey: String, packet: ByteArray) -> Unit,
    private val onWifiOffer: (fromKey: String, offer: String) -> Unit,
) {
    private val app = context.applicationContext
    private val retries = Retries()
    private var scope: CoroutineScope? = null
    @Volatile private var mesh: BluetoothMeshService? = null

    private val delegate = object : BluetoothMeshDelegate {
        override fun didReceiveMessage(message: BitchatMessage) {
            if (!message.isPrivate || !message.content.startsWith("raff")) return
            val id = message.senderPeerID ?: return
            val key = mesh?.getPeerInfo(id)?.noisePublicKey?.hex() ?: return
            if (message.content.startsWith(OFFER)) return onWifiOffer(key, message.content.substring(OFFER.length))
            if (!message.content.startsWith(PREFIX)) return
            val packet = try {
                Base64.decode(message.content.substring(PREFIX.length), Base64.NO_WRAP)
            } catch (_: IllegalArgumentException) {
                return
            }
            onPacket(key, packet)
        }
        override fun didUpdatePeerList(peers: List<String>) = Unit
        override fun didReceiveChannelLeave(channel: String, fromPeer: String) = Unit
        override fun didReceiveDeliveryAck(messageID: String, recipientPeerID: String) = Unit
        override fun didReceiveReadReceipt(messageID: String, recipientPeerID: String) = Unit
        override fun didReceiveVerifyChallenge(peerID: String, payload: ByteArray, timestampMs: Long) = Unit
        override fun didReceiveVerifyResponse(peerID: String, payload: ByteArray, timestampMs: Long) = Unit
        override fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String? = null
        override fun getNickname(): String? = NicknameProvider.nickname
        override fun isFavorite(peerID: String) = false
    }

    fun start(name: String) {
        NicknameProvider.nickname = name
        if (scope != null) return
        DebugPreferenceManager.init(app)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { s ->
            s.launch {
                while (true) {
                    try {
                        followBluetooth()
                        scan()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "scan failed", e)
                    }
                    delay(2_000)
                }
            }
        }
    }

    fun send(key: String, packet: ByteArray) = say(key, PREFIX + Base64.encodeToString(packet, Base64.NO_WRAP))

    /**
     * The neighbour to hand a packet for [key] to, from bitchat's own source-routing graph
     * (`RoutePlanner` over the gossip topology). null when the graph does not know the way yet, and
     * then carry relays as it always did.
     */
    fun nextHop(key: String): String? {
        val service = mesh ?: return null
        val target = service.getPeerNicknames().keys
            .find { service.getPeerInfo(it)?.noisePublicKey?.hex() == key } ?: return null
        val path = com.bitchat.android.services.meshgraph.RoutePlanner.shortestPath(service.myPeerID, target)
        if (path == null || path.size < 2) return null
        val hop = path[1]
        // Straight to the recipient: the key we were given is already the next hop.
        if (hop == target) return key
        return service.getPeerInfo(hop)?.noisePublicKey?.hex()
    }

    /** How to reach this phone over Wi-Fi. */
    fun offerWifi(key: String, offer: String) = say(key, OFFER + offer)

    private fun say(key: String, text: String) {
        val service = mesh ?: return
        val id = service.getPeerNicknames().keys
            .find { service.getPeerInfo(it)?.noisePublicKey?.hex() == key && service.hasEstablishedSession(it) } ?: return
        val name = service.getPeerInfo(id)?.nickname.orEmpty().ifEmpty { id }
        service.sendPrivateMessage(text, id, name)
    }

    /** bitchat's service does not survive Bluetooth being switched off, and once stopped it can only be replaced. */
    private suspend fun followBluetooth() {
        val on = allowed() && app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        val current = mesh
        if (!on || current?.isReusable() == false) {
            current?.stopServices()
            mesh = null
        }
        if (on && mesh == null) {
            // It observes the app lifecycle, which only the main thread may do.
            mesh = withContext(Dispatchers.Main) { BluetoothMeshService(app) }.also {
                it.delegate = delegate
                it.startServices()
            }
        }
    }

    private fun scan() {
        val service = mesh
        val wantedKeys = wanted()
        val found = service?.getPeerNicknames()?.keys.orEmpty().mapNotNull { id ->
            val info = service?.getPeerInfo(id)?.takeIf { it.isConnected } ?: return@mapNotNull null
            val key = info.noisePublicKey?.hex() ?: return@mapNotNull null
            val ready = service.hasEstablishedSession(id)
            if (ready) retries.linked(id)
            else if ((info.isDirectConnection || key in wantedKeys) && retries.due(id, service.myPeerID < id)) service.initiateNoiseHandshake(id)
            RadioPeer(key, info.nickname, info.isDirectConnection, ready)
        }
        onPeers(found.distinctBy { it.key })
    }

    companion object {
        private const val TAG = "RaffRadio"
        private const val PREFIX = "raff1:"
        private const val OFFER = "raffw:"

        /** This phone's address and the key that opens its mail. Created on first use. */
        fun identity(context: Context): Pair<String, ByteArray> {
            val app = context.applicationContext
            val saved = SecureIdentityStateManager(app).loadStaticKey() ?: run {
                com.bitchat.android.crypto.EncryptionService(app) // creates and saves the key
                SecureIdentityStateManager(app).loadStaticKey()
            }
            val (private, public) = checkNotNull(saved) { "no identity key" }
            return public.hex() to private
        }
    }
}
