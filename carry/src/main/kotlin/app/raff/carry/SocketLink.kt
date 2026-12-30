package app.raff.carry

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Faster path between two phones on the same Wi-Fi or hotspot. The phone with the higher key listens and
 * sends its address and a one-time key over the already encrypted Bluetooth link ([offer]); the other dials ([accept]).
 * Only a phone that read that offer can link. [idleMs] is how long a silent link is still believed.
 */
class SocketLink(
    private val me: String,
    private val idleMs: Int = 20_000,
    private val onPacket: (from: String, packet: ByteArray) -> Unit,
) : Closeable {
    private class Line(val socket: Socket, val key: SecretKeySpec, val dialled: Boolean) {
        val output = DataOutputStream(socket.getOutputStream().buffered())
    }

    private val lines = ConcurrentHashMap<String, Line>()
    private val offered = ConcurrentHashMap<String, SecretKeySpec>()
    private val dialling = ConcurrentHashMap.newKeySet<String>()
    private val random = SecureRandom()
    private val server = ServerSocket(0)
    @Volatile private var open = true

    init {
        background("accept") {
            while (open) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                background("answer") { answer(socket) }
            }
        }
        background("ping") {
            while (open) {
                Thread.sleep(idleMs / 4L)
                lines.keys.forEach { send(it, PING) }
            }
        }
    }

    fun linked(): Set<String> = lines.keys.toSet()

    /** What to tell [peer] over Bluetooth, or null when it is the one that listens. */
    fun offer(peer: String, address: String): String? {
        if (me < peer) return null
        val key = ByteArray(32).also(random::nextBytes)
        offered[peer] = SecretKeySpec(key, "AES")
        return "$address|${server.localPort}|${Base64.getEncoder().encodeToString(key)}"
    }

    /** [dial] makes the unconnected socket; the app ties it to the Wi-Fi network. */
    fun accept(peer: String, offer: String, dial: () -> Socket = ::Socket) {
        val (address, port, key) = offer.split('|').takeIf { it.size == 3 } ?: return
        val number = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return
        val secret = try { SecretKeySpec(Base64.getDecoder().decode(key), "AES") } catch (_: IllegalArgumentException) { return }
        if (secret.encoded.size != 32 || !dialling.add(peer)) return
        background("dial") {
            try {
                val socket = dial()
                socket.connect(InetSocketAddress(address, number), 5_000)
                val line = Line(socket, secret, dialled = true)
                line.output.writeUTF(me)
                write(line, PING)
                read(peer, line)
            } catch (_: IOException) {
                // Another network, or a hotspot that keeps its guests apart: Bluetooth carries on.
            } finally {
                dialling.remove(peer)
            }
        }
    }

    /** False means nothing was sent and Bluetooth has to do it. */
    fun send(peer: String, packet: ByteArray): Boolean {
        val line = lines[peer] ?: return false
        return try {
            write(line, packet)
            true
        } catch (_: IOException) {
            drop(peer, line)
            false
        }
    }

    override fun close() {
        open = false
        server.close()
        lines.forEach { (peer, line) -> drop(peer, line) }
    }

    private fun answer(socket: Socket) {
        try {
            socket.soTimeout = idleMs
            val peer = DataInputStream(socket.getInputStream()).readUTF()
            val key = offered[peer] ?: return socket.close()
            read(peer, Line(socket, key, dialled = false))
        } catch (_: IOException) {
            socket.close()
        }
    }

    /** The link counts from the first packet that opens with the offered key. */
    private fun read(peer: String, line: Line) {
        try {
            line.socket.soTimeout = idleMs
            line.socket.tcpNoDelay = true
            val input = DataInputStream(line.socket.getInputStream())
            while (open) {
                val size = input.readInt()
                if (size !in NONCE + 16..MAX_FRAME) break
                val packet = open(line, ByteArray(size).also(input::readFully))
                if (lines[peer] !== line) {
                    lines.put(peer, line)?.socket?.close()
                    write(line, PING) // so the caller learns that it was accepted
                }
                if (packet.isNotEmpty()) onPacket(peer, packet)
            }
        } catch (_: IOException) {
        } catch (_: GeneralSecurityException) {
        } finally {
            drop(peer, line)
        }
    }

    private fun drop(peer: String, line: Line) {
        lines.remove(peer, line)
        line.socket.close()
    }

    private fun write(line: Line, packet: ByteArray) {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val sealed = cipher(Cipher.ENCRYPT_MODE, line.key, nonce, line.dialled).doFinal(packet)
        synchronized(line.output) {
            line.output.writeInt(nonce.size + sealed.size)
            line.output.write(nonce)
            line.output.write(sealed)
            line.output.flush()
        }
    }

    private fun open(line: Line, frame: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, line.key, frame.copyOf(NONCE), !line.dialled).doFinal(frame, NONCE, frame.size - NONCE)

    /** The direction is part of the seal, so a packet cannot be bounced back to its sender. */
    private fun cipher(mode: Int, key: SecretKeySpec, nonce: ByteArray, byDialler: Boolean) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(byteArrayOf(if (byDialler) 1 else 0))
        }

    private fun background(name: String, block: () -> Unit) = thread(isDaemon = true, name = "raff-wifi-$name") { block() }

    private companion object {
        const val NONCE = 12
        const val MAX_FRAME = 256 * 1024
        val PING = ByteArray(0)
    }
}
