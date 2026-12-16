package app.convrec.wear.sensors

import app.convrec.shared.Frame

interface SensorSource {
    interface EcgListener {
        fun onFrame(frame: Frame)
        fun onStatus(text: String)
        fun onFinished()
    }

    fun start()
    /** Starts an on-demand ECG that ends itself after 30 s of finger contact. False if unavailable. */
    fun startEcg(recId: Int, listener: EcgListener): Boolean = false
    /** Ask batching trackers to deliver what they hold now. */
    fun flush() {}
    fun stop()
}

typealias FrameSink = (Frame) -> Unit
typealias StatusSink = (String) -> Unit
