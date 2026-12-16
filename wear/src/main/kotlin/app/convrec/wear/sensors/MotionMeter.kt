package app.convrec.wear.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import app.convrec.shared.Frame
import kotlin.math.sqrt

/**
 * Once a second, how much the wrist moved: the standard deviation of acceleration
 * magnitude over that second. Still ≈ 0.05, gesturing ≈ 0.5–1, walking ≈ 1.5+ m/s².
 * Lets the phone tell "heart rate up because of nerves" from "because I'm walking".
 */
class MotionMeter(context: Context, private val sink: FrameSink) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private var n = 0
    private var sum = 0.0
    private var sumSq = 0.0
    private var windowStart = 0L

    fun start() {
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(this, acc, 40_000) // 25 Hz is plenty
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val m = sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
        val now = System.currentTimeMillis()
        if (windowStart == 0L) windowStart = now
        n++; sum += m; sumSq += m * m
        if (now - windowStart >= 1000 && n > 1) {
            val mean = sum / n
            val sd = sqrt((sumSq / n - mean * mean).coerceAtLeast(0.0))
            sink(Frame.Motion(now, sd.toFloat()))
            n = 0; sum = 0.0; sumSq = 0.0; windowStart = now
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
