package app.raff.radio

import com.bitchat.android.model.PrivateMessagePacket
import org.junit.Assert.assertEquals
import org.junit.Test

class LongMessageTest {
    /** The longest text RAFF accepts, in Arabic, sealed and in Base64. */
    @Test fun `a long message survives the radio's encoding`() {
        val content = "raff1:" + "x".repeat(5_800)
        val packet = PrivateMessagePacket("id-1", content)
        assertEquals(packet, packet.encode()?.let(PrivateMessagePacket::decode))
        val short = PrivateMessagePacket("id-2", "raff1:x")
        assertEquals(short, short.encode()?.let(PrivateMessagePacket::decode))
    }
}
