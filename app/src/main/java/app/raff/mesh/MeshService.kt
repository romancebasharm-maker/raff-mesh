package app.raff.mesh

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps receiving and carrying messages while the screen is off, over whichever ways are there. */
class MeshService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, 1, Notices.ongoing(this), type)
        RaffMesh.get(this).start()
        return START_STICKY
    }

    companion object {
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
    }
}

object Permissions {
    /** What Bluetooth cannot run without. */
    private val radio: List<String> = if (Build.VERSION.SDK_INT >= 31) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    /** The app also works if notifications are refused. */
    val all: Array<String> = buildList {
        addAll(radio)
        if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    fun radioGranted(context: Context) = radio.all { granted(context, it) }

    /** Android 17 asks before an app may talk to other devices on the same Wi-Fi. */
    fun wifiGranted(context: Context) = Build.VERSION.SDK_INT < 37 || granted(context, Manifest.permission.ACCESS_LOCAL_NETWORK)

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

object Notices {
    private fun channel(context: Context, id: String, name: Int, importance: Int) =
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, context.inArabic().getString(name), importance))

    private fun open(context: Context, peer: String?): PendingIntent = PendingIntent.getActivity(
        context, peer.hashCode(),
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_PEER, peer),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun ongoing(context: Context): Notification {
        channel(context, "mesh", R.string.channel_mesh, NotificationManager.IMPORTANCE_LOW)
        return NotificationCompat.Builder(context, "mesh")
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(context.inArabic().getString(R.string.mesh_on))
            .setContentText(context.inArabic().getString(R.string.mesh_on_detail))
            .setContentIntent(open(context, null))
            .setOngoing(true)
            .build()
    }

    fun message(context: Context, from: Contact, text: String) {
        val allowed = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!allowed) return
        channel(context, "messages", R.string.channel_messages, NotificationManager.IMPORTANCE_HIGH)
        val notice = NotificationCompat.Builder(context, "messages")
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(from.name)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(open(context, from.key))
            .build()
        NotificationManagerCompat.from(context).notify(from.key.hashCode(), notice)
    }
}
