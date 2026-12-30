package com.bitchat.android.features.file

import android.content.Context
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType

/** RAFF carries text only: a file sent by a stranger's phone is never written to storage. */
@Suppress("UNUSED_PARAMETER")
object FileUtils {
    fun saveIncomingFile(context: Context, file: BitchatFilePacket): String = ""
    fun messageTypeForMime(mime: String): BitchatMessageType = BitchatMessageType.File
}
