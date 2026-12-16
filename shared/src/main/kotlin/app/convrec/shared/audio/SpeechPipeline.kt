package app.convrec.shared.audio

import android.media.AudioRecord
import app.convrec.shared.Frame
import app.convrec.shared.Protocol

/**
 * Mic → VAD → speech segments → Opus frames, shared by the watch and the phone.
 * Timestamps are wall time at the first sample plus the sample counter (one clock).
 */
class SpeechPipeline(
    private val sink: (Frame) -> Unit,
    private val onSegment: (speaking: Boolean, segments: Int) -> Unit = { _, _ -> },
) {
    /** Reads [rec] until [running] returns false. Blocking: call on a background thread. */
    fun run(rec: AudioRecord, running: () -> Boolean) {
        val sr = Protocol.SAMPLE_RATE
        val vad = EnergyVad()
        var encoder: OpusSegmentEncoder? = null
        var segId = 0
        var t0 = 0L
        fun epochOf(sample: Long) = t0 + sample * 1000 / sr

        val segmenter = Segmenter(FRAME_SAMPLES, object : Segmenter.Listener {
            override fun onSegmentStart(startSample: Long) {
                segId++
                sink(Frame.SegmentStart(segId, epochOf(startSample)))
                val id = segId
                encoder = OpusSegmentEncoder(sr, Protocol.OPUS_BITRATE) { pts, data -> sink(Frame.OpusPacket(id, pts, data)) }
                onSegment(true, segId)
            }
            override fun onAudio(frame: ShortArray) { encoder?.encode(frame) }
            override fun onSegmentEnd(endSample: Long) {
                encoder?.finish(); encoder = null
                sink(Frame.SegmentEnd(segId, epochOf(endSample)))
                onSegment(false, segId)
            }
        })

        try {
            rec.startRecording()
            t0 = System.currentTimeMillis()
            var samples = 0L
            while (running()) {
                val frame = ShortArray(FRAME_SAMPLES)
                var got = 0
                while (got < FRAME_SAMPLES && running()) {
                    val n = rec.read(frame, got, FRAME_SAMPLES - got)
                    if (n < 0) throw IllegalStateException("AudioRecord.read=$n")
                    got += n
                }
                if (got < FRAME_SAMPLES) break
                segmenter.push(frame, vad.isSpeech(frame), samples)
                samples += FRAME_SAMPLES
            }
            segmenter.flush(samples)
        } finally {
            runCatching { encoder?.finish() }
            runCatching { rec.stop() }
            rec.release()
        }
    }

    companion object { const val FRAME_SAMPLES = 320 } // 20 ms at 16 kHz
}
