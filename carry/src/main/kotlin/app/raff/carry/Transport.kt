package app.raff.carry

/**
 * The only thing the network code knows about the radio.
 * The app implements it over bitchat core/mesh; tests implement it in memory.
 */
interface Transport {
    val localId: String
    var listener: TransportListener?

    /** Best effort: a packet sent to a peer that is gone is silently lost. */
    fun send(peerId: String, packet: ByteArray)

    /**
     * The neighbour to hand a packet for [to] to, when the radio knows a route across the mesh — the
     * source-routing graph bitchat keeps. One send down a known route beats four into the dark.
     *
     * null means no route is known: the graph has not settled yet, [to] is a stranger to it, or the
     * radio has no routing at all. The caller then falls back to its own relay.
     */
    fun nextHop(to: String): String? = null
}

interface TransportListener {
    fun onPeerConnected(peerId: String)
    fun onPeerDisconnected(peerId: String)
    fun onPacket(fromPeerId: String, packet: ByteArray)
}
