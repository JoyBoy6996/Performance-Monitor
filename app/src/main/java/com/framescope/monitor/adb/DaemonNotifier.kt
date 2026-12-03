package com.framescope.monitor.adb

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.framescope.monitor.R

/** The ongoing notification that carries the pairing reply box. */
internal object DaemonNotifier {
    private const val CHANNEL = "qstats_pairing"
    private const val NOTIFICATION_ID = 7311

    fun showPairing(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    "Wireless Debugging pairing",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = "Enter the 6-digit pairing code from Wireless Debugging" }
            )
        }
        val reply = Intent(context, PairReplyReceiver::class.java).setAction(PairReplyReceiver.ACTION)
        val pending = PendingIntent.getBroadcast(
            context,
            1,
            reply,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        )
        val remoteInput = RemoteInput.Builder(PairReplyReceiver.KEY_CODE)
            .setLabel("Enter 6-digit pairing code")
            .build()
        val action = NotificationCompat.Action.Builder(
            R.drawable.ic_tile,
            "Pair code",
            pending
        ).addRemoteInput(remoteInput).build()

        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("Qstats is waiting to pair")
            .setContentText("Type the 6-digit code from Wireless Debugging here, then tap Send.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(action)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    fun showStarted(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("UID 2000 Daemon active")
                .setContentText("You can now turn off Wireless Debugging and Wi-Fi.")
                .setAutoCancel(true)
                .build()
        )
    }

    fun clear(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}
