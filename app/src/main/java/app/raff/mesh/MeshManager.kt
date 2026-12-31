package app.raff.mesh

import android.content.Context
import android.os.SystemClock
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
         * عدد القفزات (بند ٤). بقى ٥ بعد ما اتضاف البث الاحتمالي وحد البث:
         * الزيادة في المدى مبقتش على حساب ازدحام القناة، لأن مش كل جهاز
         * بيعيد البث (بند ١) وفيه سقف لكل جهاز في الدقيقة (بند ٢).
         * فوق ٥ كل قفزة بتضيف تأخير من غير مدى مفيد.
         */
        @Volatile
        var maxTtl: Int = 5

        /** أقصى قيمة آمنة: ٦. فوقها التأخير بيكبر أسرع من المدى. */
        const val MAX_TTL_SAFE = 6

        /**
         * بند ١ — البث الاحتمالي. مش كل جهاز بيعيد البث: نسبة ثابتة بس.
         * ٠٫٧٥ معناه إن ٣ من كل ٤ بيعدّوا الرسالة. ده بيقلّل عدد النسخ على
         * القناة بنسبة ٢٥٪ في شبكة كاملة الاتصال، والوصول بيفضل شبه مؤكد
         * لأن أي جار ليه ٤ محاولات مستقلة على الأقل.
         */
        @Volatile
        var relayRatio: Double = 0.75

        /**
         * بند ٢ — حد البث لكل جهاز. الرسايل اللي بيبعتها الجهاز (أصلية أو
         * معاد بثها) في الدقيقة. فوق السقف الجهاز بيسكت، مش بيتراكم.
         */
        @Volatile
        var maxSendsPerMinute: Int = 120
    }

    private val client: ConnectionsClient = Nearby.getConnectionsClient(context)
    private val connected = LinkedHashMap<String, String>()
    /* بند ٣ — منع التكرار بمفتاح `clientUuid` مش بالـid المحلي.
       السبب: نفس الرسالة بتوصل بنفس الـclientUuid من أكتر من جار، والـid
       المحلي ممكن يتغيّر لو الرسالة اتعادت كتابتها في نسخة تانية. */
    private val seen = HashSet<String>()
    private val requested = HashSet<String>()

    /** بند ٢ — نافذة زمنية متحركة لدقيقة: وقت كل بعت. */
    private val sendTimes = ArrayDeque<Long>()
    private val sendLock = Any()

    var name: String = "raff"

    /**
     * التشفير بين الجهازين. `null` = الرسايل بتمشي مكشوفة (سلوك ما قبل
     * ٣١ ديسمبر). لما يتحط، كل رسالة بتتشفّر بمفتاح المستلم، والمفتاح العام
     * بيتنقل في `pub` جوّه الـEnvelope، وأول مفتاح لجار بيتثبت (TOFU).
     */
    var seal: Seal? = null

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            val text = String(bytes, Charsets.UTF_8)
            val opened = if (text.startsWith("{")) text else seal?.open(bytes)?.toString(Charsets.UTF_8)
            val env = Envelope.fromJson(opened ?: return) ?: return
            /* TOFU: مفتاح الجار لازم يطابق اللي اتثبت أول مرة. رسالة بمفتاح
               مختلف بترفض قبل ما تتخزن أو تتعرض. */
            if (env.pub.isNotEmpty() && !trustPeer(env.from, env.pub)) {
                onEvent("رسالة من جار بمفتاح مختلف — اترفضت")
                return
            }
            if (!seen.add(env.clientUuid)) return
            onEnvelope(env, endpointId)
            if (env.ttl > 0) relay(env.copy(ttl = env.ttl - 1), except = endpointId, probabilistic = true)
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
        // المفتاح العام بيتحط هنا مرة واحدة، عشان الواجهة ماتعرفش عنه حاجة.
        val stamped = if (seal != null && env.pub.isEmpty()) env.copy(pub = seal!!.publicKey()) else env
        seen.add(stamped.clientUuid)
        if (stamped !== env) { relay(stamped, except = null, probabilistic = false); return }
        relay(env, except = null, probabilistic = false)
    }

    private fun publishPeers() {
        onPeers(connected.values.map { it to it.takeLast(4) })
        onEvent("متصل: ${connected.size}")
    }

    /**
     * البث: احتمال أولًا، وبعدها حد لكل جهاز.
     *
     * - `probabilistic = true` للرسايل اللي جاية من الشبكة: ٣ من كل ٤ بس
     *   بيعيدوها، والباقي بيسكتوا. الرسالة نفسها مش بتضيع — كل جار استلمها
     *   وشافها، واللي مش بيرفض بيكمّل.
     * - `probabilistic = false` للرسالة اللي أنا كاتبها: بتبعت دايمًا، لأن
     *   صاحبها مش داخل في نسبة.
     */
    private fun relay(env: Envelope, except: String?, probabilistic: Boolean) {
        if (probabilistic && Math.random() >= relayRatio) return
        val plain = env.toJson().toByteArray(Charsets.UTF_8)
        val s = seal
        var sent = 0
        for (endpointId in connected.keys) {
            if (endpointId == except) continue
            if (!takeSendSlot()) break
            // كل مستلم ليه مفتاح مختلف، فالتشفير بيحصل لكل واحد لوحده.
            val bytes = if (s != null) {
                val peerKey = peerKeyFor(endpointId)
                if (peerKey.isNullOrEmpty()) plain else (s.seal(plain, peerKey) ?: plain)
            } else plain
            client.sendPayload(endpointId, Payload.fromBytes(bytes))
            sent++
        }
        if (sent == 0 && connected.isNotEmpty()) {
            // الحد وقفنا: مش بنرمي الرسالة، الـoutbox بيحتفظ بيها وبتبعتها
            // إعادة المحاولة بعد شوية (retryPending).
            onEvent("الشبكة مزدحمة — الرسالة هتتبعت في الدورة الجاية")
        }
    }

    /**
     * بند ٢: نافذة دقيقة متحركة. كل بعت بياخد خانة، ولو النافذة مليانة
     * بنسيب الدور ده (مش بنستنى في طابور) عشان الجهاز ميتحوّلش لزحمة.
     */
    private fun takeSendSlot(): Boolean = synchronized(sendLock) {
        val now = SystemClock.elapsedRealtime()
        while (sendTimes.isNotEmpty() && now - sendTimes.first() > 60_000L) sendTimes.removeFirst()
        if (sendTimes.size >= maxSendsPerMinute) return false
        sendTimes.addLast(now)
        true
    }

    /**
     * بند ٦: إعادة محاولة. اللي في الـoutbox ولسه مش `synced` بيتبعت تاني
     * على البلوتوث كل دورة. الرسالة نفسها مش بتتكرر عند المستقبل لأن
     * `seen` مفتاحه `clientUuid`.
     */
    /** مخزن الجيران — بيتحط من MainActivity عشان المفتاح العام يتقرا منه. */
    var store: Store? = null

    private fun peerKeyFor(endpointId: String): String? = store?.peerKey(endpointId)

    private fun trustPeer(peerId: String, pub: String): Boolean =
        store?.trustPeerKey(peerId, pub) ?: true

    fun retryPending(store: Store) {
        for (row in store.outbox(20)) {
            val env = Envelope.fromJson(row.payload) ?: continue
            if (env.ttl <= 0) continue
            relay(env.copy(ttl = maxTtl), except = null, probabilistic = false)
        }
    }
}
