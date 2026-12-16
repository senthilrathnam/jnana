package app.convrec.wear.sensors

import android.content.Context
import app.convrec.shared.Features

/** Used when the Samsung Health Sensor SDK AAR is not in wear/libs: heart rate via Wear OS Health Services only. */
object SensorSources {
    fun create(context: Context, features: Int, sink: FrameSink, status: StatusSink): SensorSource =
        if (Features.has(features, Features.HEART)) HealthServicesHeartRate(context, sink, status)
        else object : SensorSource {
            override fun start() = status("")
            override fun stop() = Unit
        }
}
