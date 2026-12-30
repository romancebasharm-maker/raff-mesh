/*
 * Small stand-ins for the parts of bitchat's app that its two transports call.
 * RAFF has its own storage, screens and notifications, so most of them do nothing.
 */
package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ReadReceipt

object NicknameProvider {
    @Volatile var nickname: String = ""
    fun getNickname(@Suppress("UNUSED_PARAMETER") context: Context, myPeerID: String): String =
        nickname.ifBlank { myPeerID }
}

/** Lets each private message through once; public chat is not part of RAFF. */
internal object IncomingMessageAdmission {
    private val seen = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Unit>) = size > 5_000
    }

    @Synchronized
    fun admitToAppState(message: BitchatMessage): Boolean =
        message.isPrivate && seen.put("${message.senderPeerID}:${message.id}", Unit) == null
}

/** bitchat's internet routing. Never present here. */
class MessageRouter private constructor() {
    fun onSessionEstablished(peerID: String) = Unit
    fun onPeersUpdated(peers: List<String>) = Unit
    fun onMessageAcknowledged(messageID: String, peerID: String) = Unit
    fun sendReadReceipt(receipt: ReadReceipt, toPeerID: String) = Unit

    companion object {
        fun tryGetInstance(): MessageRouter? = null
    }
}
