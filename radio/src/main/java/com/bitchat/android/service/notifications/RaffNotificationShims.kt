package com.bitchat.android.service.notifications

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.model.BitchatMessage

class NotificationManager(context: Context, manager: NotificationManagerCompat) {
    fun setAppBackgroundState(inBackground: Boolean) = Unit
    fun showPrivateMessageNotification(senderPeerID: String, senderNickname: String, messageContent: String) = Unit
}

object MeshBackgroundNotificationHelper {
    fun notifyPublicMeshAttentionIfNeeded(
        context: Context, message: BitchatMessage, myPeerID: String, notificationManager: NotificationManager,
        peerNicknameLookup: (String) -> String?, peerFingerprintLookup: (String) -> String?,
    ) = Unit

    fun notifyFavoriteIfAllowed(
        context: Context, conversationID: String, senderNickname: String, isMutual: Boolean,
        notificationManager: NotificationManager, peerFingerprintLookup: (String) -> String?,
    ) = Unit
}

fun Context.messagePreviewLabels() = NotificationTextUtils.Labels.ENGLISH
