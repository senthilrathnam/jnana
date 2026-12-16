package app.convrec.mobile.ingest

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Exists only to keep the process alive (with a visible notification) while a stream is open. */
class ReceiverService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Receiving from watch", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(app.convrec.shared.R.drawable.ic_stat_jnana)
            .setContentTitle("Jnana: receiving from watch")
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CH = "receiving"
        private const val ACTION_STOP = "stop"

        fun ensure(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ReceiverService::class.java))
            } catch (e: Exception) {
                // Android 12+ may refuse an FGS start from the background. Ingest still runs;
                // the process is just easier to kill. Opening the app once fixes it, and a
                // CompanionDeviceManager association with the watch removes the restriction.
                Log.w("ReceiverService", "FGS start refused: ${e.message}")
            }
        }

        fun release(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, ReceiverService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
