package app.convrec.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import app.convrec.shared.Protocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import java.nio.ByteBuffer

/**
 * Start/Stop requests from the phone app. Starting always goes through the watch's
 * own screen (opened directly, or by tapping a notification if the system won't
 * open it from the background), so recording never begins out of the wearer's sight.
 */
class PhoneCommandService : WearableListenerService() {

    override fun onMessageReceived(e: MessageEvent) {
        Log.i(TAG, "message ${e.path} (${e.data.size} bytes) from ${e.sourceNodeId}")
        when (e.path) {
            Protocol.CMD_START -> {
                if (RecorderService.state.value.recording) return
                val features = runCatching { ByteBuffer.wrap(e.data).int }.getOrDefault(-1)
                val open = Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(MainActivity.EXTRA_REMOTE_FEATURES, features)
                runCatching { startActivity(open) }.onFailure { Log.w(TAG, "can't open app from background", it) }
                notifyStart(open)
            }
            Protocol.CMD_STOP -> if (RecorderService.state.value.recording) RecorderService.stop(this)
        }
    }

    private fun notifyStart(open: Intent) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Requests from phone", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(this, 7, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTIF_ID, NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Record with Jnana?")
            .setContentText("Your phone asked to record. Tap to start.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build())
    }

    companion object {
        private const val TAG = "PhoneCommand"
        private const val CHANNEL = "phone_requests"
        const val NOTIF_ID = 31
    }
}
