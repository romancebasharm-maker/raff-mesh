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
 * مع بعض وبتختار الأسرع. اللي علينا: نوصّل، نبعت، ونعيد البث (gossip) عشان
 * الرسالة توصل لواحد مش في المدى المباشر.
 *
 * الرسالة اللي مش لصاحبها بتتعاد بثها زي ما هي — المستقبل بس هو اللي بيعرضها.
 */
class MeshManager(
    context: Context,
    private val onEvent: (String) -> Unit,
    private val onPeers: (List<Pair<String, String>>) -> Unit,
    private val onEnvelope: (Envelope, String) -> Unit,
) {
    companion object {
        const val SERVICE_ID = "app.raff.mesh.dm"

        /**
         * عدد القفزات. ٣ هو السقف العملي: كل قفزة بتضيف زمن (كل جهاز بيعيد
         * البث لما يستقبل)، و٤+ بتزود الازدحام على نفس القناة من غير فايدة
         * حقيقية، لأن الـ`seen` بيمنع التكرار بس مش بيمنع الازدحام.
         * القيمة قابلة للضبط من هنا بس — مكان واحد.
         */
        @Volatile
        var maxTtl: Int = 3

        /** أقصى قيمة آمنة: ٥. فوقها الحمل على القناة بيتضاعف مع كل قفزة. */
        const val MAX_TTL_SAFE = 5
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val connected = LinkedHashMap<String, String>()
    private val seen = HashSet<String>()
    private val requested = HashSet<String>()

    var name: String = "raff"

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
                connected[endpointId] = endpointId
            } else {
                requested.remove(endpointId)
            }
            publishPeers()
        }

        override fun onDisconnected(endpointId: String) {
            connected.remove(endpointId)
            requested.remove(endpointId)
            publishPeers()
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

    fun broadcast(env: Envelope) {
        seen.add(env.id)
        relay(env, except = null)
    }

    private fun publishPeers() {
        onPeers(connected.values.map { it to it.takeLast(4) })
        onEvent("متصل: ${connected.size}")
    }

    private fun relay(env: Envelope, except: String?) {
        val payload = Payload.fromBytes(env.toJson().toByteArray(Charsets.UTF_8))
        for (endpointId in connected.keys) {
            if (endpointId == except) continue
            client.sendPayload(endpointId, payload)
        }
    }
}
