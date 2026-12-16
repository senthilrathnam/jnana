package app.convrec.mobile.record

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.convrec.mobile.App
import app.convrec.mobile.ui.MainActivity
import app.convrec.shared.Frame
import app.convrec.shared.Protocol
import app.convrec.shared.audio.SpeechPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Records with the phone's own mic or a Bluetooth headset, always as a visible
 * foreground service (status-bar mic indicator + notification with Stop).
 * No health data: that needs the watch.
 */
class PhoneRecorderService : Service() {

    data class State(
        val recording: Boolean = false,
        val source: String = "",
        val startMs: Long = 0,
        val segments: Int = 0,
        val speaking: Boolean = false,
    )

    companion object {
        private const val TAG = "PhoneRecorder"
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_DEVICE = "device"
        private const val CHANNEL = "phone_rec"
        private const val NOTIF_ID = 21

        private val _state = MutableStateFlow(State())
        val state: StateFlow<State> = _state

        /** @param headsetId an [AudioDeviceInfo.getId] from [AudioInputs.headsets], or null for the phone mic. */
        fun start(ctx: Context, headsetId: Int?) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, PhoneRecorderService::class.java).setAction(ACTION_START).putExtra(EXTRA_DEVICE, headsetId ?: -1))

        fun stop(ctx: Context) = ctx.startService(Intent(ctx, PhoneRecorderService::class.java).setAction(ACTION_STOP))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false
    private var routed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!running) begin(intent.getIntExtra(EXTRA_DEVICE, -1))
            ACTION_STOP -> running = false
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun begin(deviceId: Int) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return
        }
        val am = getSystemService(AudioManager::class.java)
        val headset = AudioInputs.headsets(this).firstOrNull { it.id == deviceId }
        // A headset mic is only reachable through the call-audio route.
        routed = headset != null && Build.VERSION.SDK_INT >= 31 && am.setCommunicationDevice(headset)
        val source = if (routed) AudioInputs.name(headset!!) else "Phone mic"

        ServiceCompat.startForeground(this, NOTIF_ID, notification(source), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        running = true
        val sid = System.currentTimeMillis()
        _state.value = State(recording = true, source = source, startMs = sid)

        val app = application as App
        val frames = Channel<Frame>(Channel.UNLIMITED)
        // Store frames in order on one coroutine, exactly as if they came from the watch.
        val writer = scope.launch {
            app.ingestor.startLocal(Frame.SessionStart(sid, Protocol.SAMPLE_RATE, Protocol.OPUS_BITRATE, features = 0), source)
            for (f in frames) runCatching { app.ingestor.storeLocal(sid, f) }.onFailure { Log.w(TAG, "store failed", it) }
        }

        scope.launch {
            try {
                val sr = Protocol.SAMPLE_RATE
                val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(
                    if (routed) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr),
                )
                if (routed) inputFor(am, headset!!)?.let { rec.setPreferredDevice(it) }
                SpeechPipeline({ frames.trySend(it) }) { speaking, segs ->
                    _state.update { it.copy(speaking = speaking, segments = segs) }
                }.run(rec) { running }
            } catch (e: Exception) {
                Log.e(TAG, "recording failed", e)
            } finally {
                frames.trySend(Frame.SessionEnd(sid, System.currentTimeMillis()))
                frames.close()
                writer.join()
                if (routed && Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
                _state.value = State()
                ServiceCompat.stopForeground(this@PhoneRecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun inputFor(am: AudioManager, out: AudioDeviceInfo): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == out.type && it.address == out.address }

    private fun notification(source: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, PhoneRecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now) // a mic: recording is never hidden
            .setContentTitle("Jnana is recording")
            .setContentText("$source · no health data (watch not used)")
            .setOngoing(true)
            .setUsesChronometer(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }
}
