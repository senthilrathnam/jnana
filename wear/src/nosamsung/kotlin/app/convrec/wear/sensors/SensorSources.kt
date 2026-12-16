package app.convrec.wear.sensors

import android.content.Context

/** Used when the Samsung Health Sensor SDK AAR is not in wear/libs. */
object SensorSources {
    fun create(context: Context, features: Int, sink: FrameSink, status: StatusSink): SensorSource = object : SensorSource {
        override fun start() = status("No Samsung SDK in build")
        override fun stop() = Unit
    }
}
