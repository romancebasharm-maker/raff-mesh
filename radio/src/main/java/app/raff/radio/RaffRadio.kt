package app.raff.radio

import android.content.Context
import android.util.Base64
import android.util.Log
import com.bitchat.android.diagnostics.DebugPreferenceManager
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.mesh.BluetoothMeshDelegate
import com.bitchat.android.mesh.PeerInfo
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.NicknameProvider
import com.bitchat.android.wifiaware.WifiAwareController
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [key] is the phone's Noise public key in hex. [ready] means an encrypted link is up. */
data class RadioPeer(val key: String, val name: String, val direct: Boolean, val ready: Boolean)

/** bitchat's Bluetooth and Wi-Fi Aware meshes behind one door. Bluetooth is the base; Wi-Fi Aware joins if the phone has it. */
class RaffRadio(
    context: Context,
    private val wanted: () -> Set<String>,
    private val onPeers: (List<RadioPeer>) -> Unit,
    private val onPacket: (fromKey: String, packet: ByteArray) -> Unit,
) {
    private val app = context.applicationContext
    private val lastHandshake = ConcurrentHashMap<String, Long>()
    private var scope: CoroutineScope? = null

    private class Link(
        val name: String,
        val ids: () -> Set<String>,
        val info: (String) -> PeerInfo?,
        val ready: (String) -> Boolean,
        val handshake: (String) -> Unit,
        val send: (String, String, String) -> Unit,
    )

    private fun links(): List<Link> = listOfNotNull(
        MeshServiceHolder.meshService?.let { s ->
            Link("ble", { s.getPeerNicknames().keys }, s::getPeerInfo, s::hasEstablishedSession, s::initiateNoiseHandshake) { id, nick, text ->
                s.sendPrivateMessage(text, id, nick)
            }
        },
        WifiAwareController.getService()?.let { s ->
            Link("wifi", { s.getPeerNicknames().keys }, s::getPeerInfo, s::hasEstablishedSession, s::initiateNoiseHandshake) { id, nick, text ->
                s.sendPrivateMessage(text, id, nick, null)
            }
        },
    )

    private val delegate = object : BluetoothMeshDelegate {
        override fun didReceiveMessage(message: BitchatMessage) {
            if (!message.isPrivate || !message.content.startsWith(PREFIX)) return
            val id = message.senderPeerID ?: return
            val key = links().firstNotNullOfOrNull { it.info(id)?.noisePublicKey }?.hex() ?: return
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
        override fun getNickname(): String = NicknameProvider.nickname
        override fun isFavorite(peerID: String) = false
    }

    @Synchronized
    fun start(nickname: String) {
        if (scope != null) return
        NicknameProvider.nickname = nickname
        MeshServiceHolder.getOrCreate(app)
        MeshServiceHolder.unifiedMeshService = MeshServiceHolder.DelegateHost(::attach)
        attach()
        MeshServiceHolder.meshService?.startServices()
        WifiAwareController.initialize(app, enabledByDefault = true)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { s ->
            s.launch {
                var round = 0
                while (true) {
                    try {
                        // Bluetooth, Wi-Fi or Location may have been switched on since the last try.
                        if (round++ % 10 == 0) {
                            // A Bluetooth mesh that was stopped cannot be restarted, only replaced.
                            withContext(Dispatchers.Main) { MeshServiceHolder.getOrCreate(app) }.startServices()
                            WifiAwareController.startIfPossible()
                            attach()
                        }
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

    @Synchronized
    fun stop() {
        scope?.coroutineContext?.get(Job)?.cancel()
        scope = null
        MeshServiceHolder.meshService?.stopServices()
        MeshServiceHolder.clear()
        onPeers(emptyList())
    }

    fun send(key: String, packet: ByteArray) {
        for (link in links()) {
            val id = link.ids().find { link.info(it)?.noisePublicKey?.hex() == key && link.ready(it) } ?: continue
            link.send(id, link.info(id)?.nickname.orEmpty(), PREFIX + Base64.encodeToString(packet, Base64.NO_WRAP))
            return
        }
    }

    private fun attach() {
        MeshServiceHolder.meshService?.delegate = delegate
        WifiAwareController.getService()?.delegate = delegate
    }

    private fun scan() {
        val found = LinkedHashMap<String, RadioPeer>()
        val wantedKeys = wanted()
        for (link in links()) for (id in link.ids()) {
            val info = link.info(id) ?: continue
            val key = info.noisePublicKey?.hex() ?: continue
            if (!info.isConnected) continue
            val ready = link.ready(id)
            if (!ready && (info.isDirectConnection || key in wantedKeys)) handshake(link, id)
            val old = found[key]
            found[key] = RadioPeer(key, info.nickname, info.isDirectConnection || old?.direct == true, ready || old?.ready == true)
        }
        onPeers(found.values.toList())
    }

    private fun handshake(link: Link, id: String) {
        val now = System.currentTimeMillis()
        val slot = "${link.name}:$id"
        if (now - (lastHandshake[slot] ?: 0) < 15_000) return
        lastHandshake[slot] = now
        link.handshake(id)
    }

    companion object {
        private const val TAG = "RaffRadio"
        private const val PREFIX = "raff1:"

        /** This phone's address and the key that opens its mail. Created on first use. */
        fun identity(context: Context): Pair<String, ByteArray> {
            DebugPreferenceManager.init(context.applicationContext)
            MeshServiceHolder.getOrCreate(context) // creates the key on first run
            val (private, public) = checkNotNull(SecureIdentityStateManager(context.applicationContext).loadStaticKey()) {
                "no identity key"
            }
            return public.hex() to private
        }
    }
}
