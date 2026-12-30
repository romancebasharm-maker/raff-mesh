package com.bitchat.android.ui

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.util.NotificationIntervalManager

/** RAFF shows its own notifications after it has opened the message. */
@Suppress("UNUSED_PARAMETER")
class NotificationManager(context: Context, notifications: NotificationManagerCompat, intervals: NotificationIntervalManager) {
    fun setAppBackgroundState(inBackground: Boolean) = Unit
    fun showPrivateMessageNotification(senderPeerID: String, senderNickname: String, messageContent: String) = Unit
}
