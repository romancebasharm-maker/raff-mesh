/*
 * RAFF's own stand-ins for the parts of bitchat's app that its Bluetooth mesh calls.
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

object AppStateStore {
    fun setPeers(ids: List<String>) = Unit
    fun addPublicMessage(msg: BitchatMessage) = Unit
    fun addPrivateMessage(peerID: String, msg: BitchatMessage) = Unit
    fun addChannelMessage(channel: String, msg: BitchatMessage) = Unit
}

/** Internet routing. Never present here. */
class MessageRouter private constructor() {
    fun sendReadReceipt(receipt: ReadReceipt, toPeerID: String) = Unit

    companion object {
        fun tryGetInstance(): MessageRouter? = null
    }
}
