package app.convrec.wear.sensors

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DataTypeAvailability
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.HeartRateAccuracy
import app.convrec.shared.Frame
import java.time.Instant

/**
 * Heart rate through Google's Wear OS Health Services. Works on any Wear OS 3+ watch
 * (Pixel Watch, Galaxy Watch without Health Platform developer mode, …) but gives
 * beats per minute only, no beat-to-beat intervals, so there's no HRV.
 */
class HealthServicesHeartRate(
    ctx: Context,
    private val sink: FrameSink,
    private val status: StatusSink,
) : SensorSource {

    private val client = HealthServices.getClient(ctx.applicationContext).measureClient
    private var lastSentMs = 0L
    private var registered = false

    private val callback = object : MeasureCallback {
        override fun onRegistered() { Log.i(TAG, "registered"); status("HR (Wear OS)") }

        override fun onRegistrationFailed(throwable: Throwable) {
            Log.w(TAG, "registration failed", throwable)
            status("Heart rate not available on this watch")
        }

        override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {
            if (availability is DataTypeAvailability) status(
                when (availability) {
                    DataTypeAvailability.AVAILABLE -> "HR (Wear OS)"
                    DataTypeAvailability.ACQUIRING -> "Finding heart rate…"
                    DataTypeAvailability.UNAVAILABLE_DEVICE_OFF_BODY -> "Watch not on wrist"
                    else -> "Heart rate unavailable"
                }
            )
        }

        override fun onDataReceived(data: DataPointContainer) {
            // Points carry time since boot; turn that into wall-clock ms like the audio.
            val boot = Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())
            for (p in data.getData(DataType.HEART_RATE_BPM)) {
                val acc = (p.accuracy as? HeartRateAccuracy)?.sensorStatus
                if (acc == HeartRateAccuracy.SensorStatus.UNRELIABLE || acc == HeartRateAccuracy.SensorStatus.NO_CONTACT) continue
                val bpm = p.value.toInt()
                if (bpm !in 30..230) continue
                val t = p.getTimeInstant(boot).toEpochMilli()
                if (t - lastSentMs < 900) continue // about 1 Hz, like the Samsung tracker
                lastSentMs = t
                // status 1 = valid reading (same meaning as Samsung's HEART_RATE_STATUS).
                sink(Frame.HeartRate(epochMs = t, bpm = bpm, status = 1, ibiMs = IntArray(0), ibiStatus = IntArray(0)))
            }
        }
    }

    override fun start() {
        if (registered) return
        status("Starting heart rate (Wear OS)…")
        runCatching { client.registerMeasureCallback(DataType.HEART_RATE_BPM, callback); registered = true }
            .onFailure { Log.w(TAG, "register threw", it); status("Heart rate not available on this watch") }
    }

    override fun stop() {
        if (!registered) return
        registered = false
        runCatching { client.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, callback) }
    }

    companion object { private const val TAG = "HealthServicesHR" }
}
