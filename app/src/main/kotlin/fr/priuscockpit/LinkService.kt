package fr.priuscockpit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Garde l'app active écran éteint pendant qu'elle lit la voiture. Aucune logique ici. */
class LinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            (application as PriusApp).model.useDemo()
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching {
            ServiceCompat.startForeground(this, 1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("link", "Lecture de la voiture", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, LinkService::class.java).setAction(STOP), flags)
        return NotificationCompat.Builder(this, "link")
            .setSmallIcon(R.drawable.ic_gauge)
            .setContentTitle("Prius connectée")
            .setContentText("Le trajet s'enregistre, même écran éteint.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Déconnecter", stop)
            .build()
    }

    companion object {
        private const val STOP = "stop"
        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, LinkService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, LinkService::class.java)) }
    }
}
