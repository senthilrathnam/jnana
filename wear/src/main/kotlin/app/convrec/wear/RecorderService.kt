package app.convrec.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.convrec.shared.Features
import app.convrec.shared.Frame
import app.convrec.shared.Protocol
import app.convrec.shared.audio.SpeechPipeline
import app.convrec.wear.sensors.MotionMeter
import app.convrec.wear.sensors.SensorSource
import app.convrec.wear.sensors.SensorSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Records only while the user has explicitly started it. The system mic privacy
 * indicator, an ongoing notification and the watch-face ongoing-activity chip are
 * all visible for the whole time it runs.
 */
class RecorderService : LifecycleService() {

    data class UiState(
        val recording: Boolean = false,
        val connected: Boolean = false,
        val speaking: Boolean = false,
        val bpm: Int = 0,
        val sensorStatus: String = "",
        val segments: Int = 0,
        val framesSent: Long = 0,
        /** Features this session is monitoring. */
        val features: Int = 0,
        val ecgActive: Boolean = false,
        val ecgStatus: String = "",
        /** Finished sessions still on the watch, waiting for the phone. */
        val waitingSessions: Int = 0,
    )

    companion object {
        private const val TAG = "RecorderService"
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_ECG = "ecg"
        private const val EXTRA_FEATURES = "features"
        private const val NOTIF_ID = 1
        private const val CHANNEL_ID = "recording"

        private val _state = MutableStateFlow(UiState())
        val state: StateFlow<UiState> = _state

        fun start(ctx: Context, features: Int) = ContextCompat.startForegroundService(
            ctx, Intent(ctx, RecorderService::class.java).setAction(ACTION_START).putExtra(EXTRA_FEATURES, features))

        fun stop(ctx: Context) = ctx.startService(Intent(ctx, RecorderService::class.java).setAction(ACTION_STOP))

        fun ecg(ctx: Context) = ctx.startService(Intent(ctx, RecorderService::class.java).setAction(ACTION_ECG))
    }

    @Volatile private var running = false
    private var audioJob: Job? = null
    private var linkJob: Job? = null
    private var link: PhoneLink? = null
    private var sensors: SensorSource? = null
    private var motion: MotionMeter? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sessionId = 0L
    private var ecgCount = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> if (!running) startRecording(intent.getIntExtra(EXTRA_FEATURES, Features.DEFAULT) and Features.AVAILABLE)
            ACTION_STOP -> stopRecording()
            ACTION_ECG -> startEcg()
        }
        return START_NOT_STICKY // never resume recording without a fresh user tap
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun startRecording(requested: Int) {
        if (!granted(Manifest.permission.RECORD_AUDIO)) { stopSelf(); return }
        // Only what the wearer switched on for this conversation is monitored.
        val wantsHealth = Features.has(requested, Features.HEALTH)
        val haveSensors = wantsHealth && granted(Manifest.permission.BODY_SENSORS)
        val features = if (haveSensors) requested else requested and Features.HEALTH.inv()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (haveSensors) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)

        running = true
        sessionId = System.currentTimeMillis()
        _state.value = UiState(
            recording = true, features = features,
            sensorStatus = if (wantsHealth && !haveSensors) "No sensor permission" else "",
        )

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "convrec:rec").apply { acquire(12 * 3600_000L) }

        // Earlier sessions the phone never fully received go first, on their own channels.
        sendLeftovers()
        val spool = Spool.create(this, Frame.SessionStart(sessionId, Protocol.SAMPLE_RATE, Protocol.OPUS_BITRATE, features = features))
        val l = PhoneLink(this, lifecycleScope, spool) { c -> _state.update { it.copy(connected = c) } }
        link = l
        linkJob = l.start()

        if (haveSensors) {
            sensors = SensorSources.create(this, features, { f ->
                l.send(f)
                if (f is Frame.HeartRate && f.bpm > 0) _state.update { it.copy(bpm = f.bpm) }
            }, { s -> _state.update { it.copy(sensorStatus = s) } }).also { it.start() }
        }

        if (Features.has(features, Features.MOTION)) motion = MotionMeter(this) { l.send(it) }.also { it.start() }
        audioJob = lifecycleScope.launch(Dispatchers.IO) { audioLoop(l) }
        RecordTile.refresh(this)
    }

    @SuppressLint("MissingPermission")
    private fun audioLoop(link: PhoneLink) {
        val sr = Protocol.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, sr * 2 / 2), // >= 500 ms of buffer
        )
        // Sensor DataPoints carry watch wall time too, so audio and sensors share one clock.
        val pipeline = SpeechPipeline(link::send) { speaking, segs ->
            _state.update { it.copy(speaking = speaking, segments = segs, framesSent = link.sent.get()) }
        }
        try {
            pipeline.run(rec) { running }
        } catch (e: Exception) {
            Log.e(TAG, "audio loop failed", e)
        }
    }

    /** ECG only runs inside a recording session so it lands on the same timeline. */
    private fun startEcg() {
        val s = sensors
        val l = link
        if (!running || s == null || l == null || _state.value.ecgActive) return
        if (!Features.has(_state.value.features, Features.ECG)) return
        val started = s.startEcg(++ecgCount, object : SensorSource.EcgListener {
            override fun onFrame(frame: Frame) = l.send(frame)
            override fun onStatus(text: String) = _state.update { it.copy(ecgStatus = text) }
            override fun onFinished() = _state.update { it.copy(ecgActive = false) }
        })
        _state.update { if (started) it.copy(ecgActive = true) else it.copy(ecgStatus = "ECG not available") }
    }

    private fun stopRecording() {
        if (!running) { stopSelf(); return }
        running = false
        lifecycleScope.launch {
            audioJob?.join()
            // Pull out what the batching trackers still hold before ending the session.
            motion?.stop(); motion = null
            sensors?.let { it.flush(); delay(2_000); it.stop() }
            sensors = null
            link?.finish(Frame.SessionEnd(sessionId, System.currentTimeMillis()))
            // Give the link a moment to drain what's queued before we tear down.
            withTimeoutOrNull(15_000) { linkJob?.join() }
            linkJob?.cancel()
            wakeLock?.let { if (it.isHeld) it.release() }
            // Anything undelivered stays in the spool and goes with the next recording.
            val waiting = Spool.dir(this@RecorderService).listFiles()?.size ?: 0
            _state.update { it.copy(recording = false, speaking = false, connected = false, waitingSessions = waiting) }
            RecordTile.refresh(this@RecorderService)
            ServiceCompat.stopForeground(this@RecorderService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun sendLeftovers() {
        val current = "$sessionId.spl"
        Spool.dir(this).listFiles()?.filter { it.name != current }?.forEach { f ->
            Spool.reopen(f)?.let { PhoneLink(this, lifecycleScope, it).start() }
        }
    }

    override fun onDestroy() {
        running = false
        motion?.stop()
        sensors?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        _state.update { it.copy(recording = false, speaking = false, connected = false) }
        super.onDestroy()
    }

    private fun buildNotification(): android.app.Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jnana is recording")
            .setContentText("Tap to open • mic is on")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stop)
        OngoingActivity.Builder(this, NOTIF_ID, builder)
            .setStaticIcon(android.R.drawable.ic_btn_speak_now)
            .setTouchIntent(open)
            .setStatus(Status.Builder().addTemplate("REC").build())
            .build()
            .apply(this)
        return builder.build()
    }
}
