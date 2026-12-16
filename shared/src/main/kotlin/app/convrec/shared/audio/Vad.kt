package app.convrec.shared.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Cheap energy VAD with an adaptive noise floor. Good enough to skip silence and
 * save radio/battery; whisper on the phone does the real work. Swap for WebRTC VAD
 * or Silero later if it lets too much noise through.
 */
class EnergyVad(
    private val marginDb: Double = 9.0,
    private val absFloorDb: Double = -55.0,
) {
    private var noiseDb = -60.0

    fun isSpeech(frame: ShortArray): Boolean {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val rms = sqrt(sum / frame.size) / 32768.0
        val db = 20 * log10(rms.coerceAtLeast(1e-9))
        // Track the floor quickly downward, slowly upward.
        noiseDb = if (db < noiseDb) 0.9 * noiseDb + 0.1 * db else noiseDb + 0.02
        return db > noiseDb + marginDb && db > absFloorDb
    }
}

/**
 * Turns per-frame VAD decisions into speech segments with pre-roll, hangover and a
 * max length (whisper works on <=30 s windows anyway).
 */
class Segmenter(
    private val frameSamples: Int,
    private val listener: Listener,
    private val preRollFrames: Int = 15,      // 300 ms at 20 ms frames
    private val onsetFrames: Int = 3,         // 60 ms of speech to open
    private val hangoverFrames: Int = 40,     // 800 ms of silence to close
    private val maxFrames: Int = 1400,        // 28 s
) {
    interface Listener {
        fun onSegmentStart(startSample: Long)
        fun onAudio(frame: ShortArray)
        fun onSegmentEnd(endSample: Long)
    }

    private val ring = ArrayDeque<ShortArray>()
    private var inSpeech = false
    private var speechRun = 0
    private var silenceRun = 0
    private var segFrames = 0

    /** @param frameStartSample sample index (since session start) of frame[0]. */
    fun push(frame: ShortArray, speech: Boolean, frameStartSample: Long) {
        if (!inSpeech) {
            ring.addLast(frame)
            if (ring.size > preRollFrames) ring.removeFirst()
            speechRun = if (speech) speechRun + 1 else 0
            if (speechRun >= onsetFrames) {
                inSpeech = true
                silenceRun = 0
                segFrames = ring.size
                val start = frameStartSample - (ring.size - 1).toLong() * frameSamples
                listener.onSegmentStart(start)
                ring.forEach(listener::onAudio)
                ring.clear()
            }
            return
        }
        listener.onAudio(frame)
        segFrames++
        silenceRun = if (speech) 0 else silenceRun + 1
        val end = frameStartSample + frameSamples
        if (silenceRun >= hangoverFrames || segFrames >= maxFrames) {
            listener.onSegmentEnd(end)
            inSpeech = false
            speechRun = 0
        }
    }

    fun flush(endSample: Long) {
        if (inSpeech) listener.onSegmentEnd(endSample)
        inSpeech = false
        ring.clear()
    }
}
