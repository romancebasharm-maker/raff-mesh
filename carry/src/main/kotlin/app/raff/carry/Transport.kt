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
}

interface TransportListener {
    fun onPeerConnected(peerId: String)
    fun onPeerDisconnected(peerId: String)
    fun onPacket(fromPeerId: String, packet: ByteArray)
}
