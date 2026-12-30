package app.raff.carry

import kotlinx.serialization.Serializable

/** Sent as numbers, so new kinds go at the end. */
enum class Kind { TEXT, HALL, ACCOUNT }

/**
 * One unit on the air. Phones that carry it see the addresses, never the [body].
 * [acks] is the id of the message a receipt confirms, or empty for a message.
 */
@Serializable
class Packet(
    val id: String,
    val from: String,
    val to: String,
    val seq: Long,
    val ttl: Int,
    val hops: Int,
    val sentAtMs: Long,
    val body: ByteArray,
    val acks: String = "",
    /** Local bookkeeping: when this phone got it. Phone clocks differ, so the sender's is not used to expire. */
    val arrivedAtMs: Long = 0,
) {
    fun with(ttl: Int = this.ttl, hops: Int = this.hops, arrivedAtMs: Long = this.arrivedAtMs) =
        Packet(id, from, to, seq, ttl, hops, sentAtMs, body, acks, arrivedAtMs)
}

@Serializable
internal class Content(val kind: Kind, val text: String)

data class Delivery(
    val id: String,
    val from: String,
    val text: String,
    val hops: Int,
    val sentAtMs: Long,
    val kind: Kind = Kind.TEXT,
)

/** End-to-end protection between two addresses. [open] returns null unless [Packet.from] really sealed it. */
interface Sealer {
    fun seal(to: String, packetId: String, plain: ByteArray): ByteArray?
    fun open(from: String, packetId: String, sealed: ByteArray): ByteArray?
}
