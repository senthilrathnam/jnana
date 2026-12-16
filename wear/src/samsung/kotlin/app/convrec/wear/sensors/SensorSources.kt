package app.convrec.wear.sensors

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.convrec.shared.Features
import app.convrec.shared.Frame
import app.convrec.shared.Protocol
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.ValueKey

object SensorSources {
    fun create(context: Context, features: Int, sink: FrameSink, status: StatusSink): SensorSource =
        SamsungSensorSource(context.applicationContext, features, sink, status)
}

/**
 * Continuous HR + IBI (~1 Hz batches) and skin temperature via the Samsung Health
 * Sensor SDK. The _CONTINUOUS trackers batch on the sensor hub and only deliver when
 * their buffer fills or flush() is called, so we flush every few seconds.
 * DataPoint timestamps are epoch ms on the watch clock, the same base
 * as the audio timestamps.
 */
private class SamsungSensorSource(
    private val ctx: Context,
    private val features: Int,
    private val sink: FrameSink,
    private val status: StatusSink,
) : SensorSource {

    private var service: HealthTrackingService? = null
    private val trackers = mutableListOf<HealthTracker>()
    private val handler = Handler(Looper.getMainLooper())
    private val flusher = object : Runnable {
        override fun run() { flush(); handler.postDelayed(this, FLUSH_MS) }
    }
    private var points = 0
    private var hrPoints = 0

    // If Samsung's SDK can't give heart rate (not a Galaxy Watch, or Health Platform
    // developer mode is off), fall back to Wear OS Health Services: HR without HRV.
    private var fallback: HealthServicesHeartRate? = null
    private val wantsHr = Features.has(features, Features.HEART)
    private val hrWatchdog = Runnable { if (wantsHr && hrPoints == 0) useFallback("no data from Samsung Health") }

    private fun useFallback(reason: String) {
        if (!wantsHr || fallback != null) return
        Log.i(TAG, "heart rate via Health Services: $reason")
        handler.removeCallbacks(hrWatchdog)
        trackers.firstOrNull { it === hrTracker }?.let { runCatching { it.unsetEventListener() }; trackers.remove(it) }
        hrTracker = null
        fallback = HealthServicesHeartRate(ctx, sink, status).also { it.start() }
    }
    private var hrTracker: HealthTracker? = null

    // On-demand ECG state (main thread only).
    private var ecg: HealthTracker? = null
    private var ecgListener: SensorSource.EcgListener? = null
    private var ecgRec = 0
    private var ecgContactMs = 0L
    private var ecgLead = -1
    private val ecgTimeout = Runnable { finishEcg("No finger contact, ECG cancelled") }

    override fun start() {
        // Development builds only: a files/force_hs marker tests the Wear OS fallback on a Galaxy Watch.
        val debuggable = ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable && java.io.File(ctx.filesDir, "force_hs").exists()) { useFallback("forced for testing"); return }
        status("Connecting to Samsung Health…")
        val svcResult = runCatching { HealthTrackingService(object : ConnectionListener {
            override fun onConnectionSuccess() = startTrackers()
            override fun onConnectionEnded() = status("Health service disconnected")
            override fun onConnectionFailed(e: HealthTrackerException) {
                // Error codes: OLD_PLATFORM_VERSION / PACKAGE_NOT_INSTALLED usually mean
                // Health Platform needs an update or developer mode isn't on.
                Log.w(TAG, "connect failed", e)
                handler.post { status("Samsung Health unavailable (${e.errorCode})"); useFallback("connect failed ${e.errorCode}") }
            }
        }, ctx).also { it.connectService() } }
        service = svcResult.getOrNull()
        // Not a Galaxy Watch at all: the Samsung service isn't there.
        svcResult.exceptionOrNull()?.let { Log.w(TAG, "no Samsung Health", it); useFallback("no Samsung Health service") }
        if (wantsHr) handler.postDelayed(hrWatchdog, HR_WATCHDOG_MS)
    }

    private fun startTrackers() {
        val svc = service ?: return
        val supported = svc.trackingCapability.supportHealthTrackerTypes
        if (!Features.has(features, Features.HEART)) {
            status(if (Features.has(features, Features.ECG)) "ECG ready" else "")
        } else if (HealthTrackerType.HEART_RATE_CONTINUOUS in supported) {
            svc.getHealthTracker(HealthTrackerType.HEART_RATE_CONTINUOUS).also {
                it.setEventListener(listener("HR") { dp -> hrPoints++; sink(hrFrame(dp)) })
                trackers += it
                hrTracker = it
            }
            status("HR tracking")
        } else {
            useFallback("HR continuous not supported")
        }
        if (Features.has(features, Features.SKIN_TEMP) && HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS in supported) {
            runCatching {
                svc.getHealthTracker(HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS).also {
                    it.setEventListener(listener("Temp") { dp ->
                        sink(
                            Frame.SkinTemp(
                                dp.timestamp,
                                dp.getValue(ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE) ?: Float.NaN,
                                dp.getValue(ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE) ?: Float.NaN,
                                dp.getValue(ValueKey.SkinTemperatureSet.STATUS) ?: -1,
                            )
                        )
                    })
                    trackers += it
                }
            }.onFailure { Log.w(TAG, "skin temp unavailable", it) }
        }
        if (trackers.isNotEmpty()) handler.postDelayed(flusher, FLUSH_MS)
    }

    private fun hrFrame(dp: DataPoint): Frame.HeartRate {
        val ibi: List<Int> = dp.getValue(ValueKey.HeartRateSet.IBI_LIST) ?: emptyList()
        val ibiStatus: List<Int> = dp.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST) ?: emptyList()
        return Frame.HeartRate(
            epochMs = dp.timestamp,
            bpm = dp.getValue(ValueKey.HeartRateSet.HEART_RATE) ?: 0,
            status = dp.getValue(ValueKey.HeartRateSet.HEART_RATE_STATUS) ?: -1,
            ibiMs = ibi.toIntArray(),
            ibiStatus = IntArray(ibi.size) { ibiStatus.getOrElse(it) { 0 } },
        )
    }

    private fun listener(name: String, onPoint: (DataPoint) -> Unit) = object : HealthTracker.TrackerEventListener {
        override fun onDataReceived(list: List<DataPoint>) {
            points += list.size
            Log.d(TAG, "$name: ${list.size} points (total $points)")
            list.forEach(onPoint)
        }
        override fun onFlushCompleted() = Unit
        override fun onError(error: HealthTracker.TrackerError) {
            // PERMISSION_ERROR → BODY_SENSORS not granted; SDK_POLICY_ERROR → Health Platform dev mode off.
            Log.w(TAG, "$name tracker error: $error")
            if (name == "HR") handler.post { useFallback("tracker error $error") }
            else status("$name error: $error")
        }
    }

    override fun startEcg(recId: Int, listener: SensorSource.EcgListener): Boolean {
        val svc = service ?: return false
        if (ecg != null) return false
        if (HealthTrackerType.ECG_ON_DEMAND !in svc.trackingCapability.supportHealthTrackerTypes) return false
        ecgRec = recId; ecgListener = listener; ecgContactMs = 0; ecgLead = -1
        listener.onStatus("Rest a fingertip on the top button")
        ecg = svc.getHealthTracker(HealthTrackerType.ECG_ON_DEMAND).also {
            it.setEventListener(object : HealthTracker.TrackerEventListener {
                override fun onDataReceived(list: List<DataPoint>) { handler.post { onEcg(list) } }
                override fun onFlushCompleted() = Unit
                override fun onError(error: HealthTracker.TrackerError) {
                    Log.w(TAG, "ECG tracker error: $error")
                    handler.post { finishEcg("ECG error: $error") }
                }
            })
        }
        handler.postDelayed(ecgTimeout, ECG_GIVE_UP_MS)
        return true
    }

    private fun onEcg(list: List<DataPoint>) {
        val l = ecgListener ?: return
        if (list.isEmpty()) return
        // LEAD_OFF is only set on some points of a batch: carry the last value forward.
        val lead = list.firstNotNullOfOrNull { it.getValue(ValueKey.EcgSet.LEAD_OFF) } ?: ecgLead
        val first = list.first().timestamp
        val last = list.last().timestamp
        l.onFrame(Frame.EcgChunk(ecgRec, first, last, lead,
            FloatArray(list.size) { list[it].getValue(ValueKey.EcgSet.ECG_MV) ?: Float.NaN }))
        if (lead == Protocol.ECG_CONTACT) {
            // All points in a batch share one timestamp, so count samples (500 Hz), not time.
            ecgContactMs += list.size * 1000L / Protocol.ECG_HZ
            l.onStatus("ECG ${ecgContactMs / 1000} / ${ECG_TARGET_MS / 1000} s, hold still")
            if (ecgContactMs >= ECG_TARGET_MS) finishEcg(null)
        } else if (lead != ecgLead) {
            l.onStatus(if (ecgContactMs > 0) "Finger lifted, put it back" else "Rest a fingertip on the top button")
        }
        ecgLead = lead
    }

    private fun finishEcg(message: String?) {
        handler.removeCallbacks(ecgTimeout)
        ecg?.let { runCatching { it.unsetEventListener() } }
        ecg = null
        val l = ecgListener ?: return
        ecgListener = null
        Log.i(TAG, "ECG $ecgRec done: ${ecgContactMs} ms contact")
        l.onFrame(Frame.EcgEnd(ecgRec, System.currentTimeMillis(), ecgContactMs.toInt()))
        l.onStatus(message ?: "ECG done (${ecgContactMs / 1000} s)")
        l.onFinished()
    }

    override fun flush() {
        trackers.forEach { runCatching { it.flush() } }
    }

    override fun stop() {
        handler.removeCallbacks(flusher)
        handler.removeCallbacks(hrWatchdog)
        fallback?.stop(); fallback = null
        if (ecg != null) finishEcg("ECG stopped")
        trackers.forEach { runCatching { it.unsetEventListener() } }
        trackers.clear()
        runCatching { service?.disconnectService() }
        service = null
    }

    companion object {
        private const val TAG = "SamsungSensors"
        private const val FLUSH_MS = 5_000L
        // Samsung's continuous HR batches, so allow a few flushes before giving up on it.
        private const val HR_WATCHDOG_MS = 25_000L
        private const val ECG_TARGET_MS = 30_000L
        private const val ECG_GIVE_UP_MS = 90_000L
    }
}
