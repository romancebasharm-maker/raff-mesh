package app.raff.mesh

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy

/**
 * النقل: Nearby Connections بوضع P2P_CLUSTER.
 *
 * إحنا مش بنبني شبكة من الصفر: جوجل بتشغّل البلوتوث والواي فاي (Direct وAware)
 * مع بعض وبتختار الأسرع. اللي علينا: نوصّل، نبعت، ونعيد البث لقفزتين كمان
 * (gossip) عشان الرسالة تعدّي اللي مش في المدى المباشر.
 *
 * ملاحظة: Nearby Connections محتاج Google Play Services — مكتوب في README.
 */
class MeshManager(
    context: Context,
    private val onEvent: (String) -> Unit,
    private val onEnvelope: (Envelope, String) -> Unit,
) {
    companion object {
        const val SERVICE_ID = "app.raff.mesh"
        const val MAX_TTL = 3
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val connected = LinkedHashMap<String, String>()
    private val seen = HashSet<String>()
    private val requested = HashSet<String>()

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            val env = Envelope.fromJson(String(bytes, Charsets.UTF_8)) ?: return
            if (!seen.add(env.id)) return
            onEnvelope(env, endpointId)
            if (env.ttl > 0) relay(env.copy(ttl = env.ttl - 1), except = endpointId)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            client.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                connected[endpointId] = endpointId.takeLast(4)
            } else {
                requested.remove(endpointId)
            }
            onEvent("متصل: ${connected.size}")
        }

        override fun onDisconnected(endpointId: String) {
            connected.remove(endpointId)
            requested.remove(endpointId)
            onEvent("متصل: ${connected.size}")
        }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (connected.containsKey(endpointId) || !requested.add(endpointId)) return
            client.requestConnection(name, endpointId, lifecycle)
        }

        override fun onEndpointLost(endpointId: String) {
            requested.remove(endpointId)
        }
    }

    var name: String = "raff-" + (1000..9999).random()

    fun start() {
        val advertising = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(name, SERVICE_ID, lifecycle, advertising)
        val discoveryOptions = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(SERVICE_ID, discovery, discoveryOptions)
        onEvent("بندوّر على موبايلات حوالينك…")
    }

    fun stop() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        connected.clear()
        requested.clear()
    }

    fun peerCount(): Int = connected.size

    /** بث لقطة محلية لكل المتصلين. */
    fun broadcast(env: Envelope) {
        seen.add(env.id)
        relay(env, except = null)
    }

    private fun relay(env: Envelope, except: String?) {
        val payload = Payload.fromBytes(env.toJson().toByteArray(Charsets.UTF_8))
        for (endpointId in connected.keys) {
            if (endpointId == except) continue
            client.sendPayload(endpointId, payload)
        }
    }
}
