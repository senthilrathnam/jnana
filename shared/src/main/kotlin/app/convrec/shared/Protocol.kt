package app.convrec.shared

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/**
 * Wire protocol between watch and phone over a single Wearable ChannelClient stream.
 *
 * Every frame is: [type: u8][payloadLength: i32][payload].
 * Unknown types are skipped using the length, so either side can be upgraded first.
 *
 * All timestamps are epoch milliseconds from the WATCH clock, so audio and sensor
 * data share one time base no matter how far the phone's clock drifts.
 *
 * Reliability: every frame except SessionStart has an implicit sequence number,
 * counting from SessionStart.firstSeq. The phone writes back (as raw big-endian
 * longs on the same channel) the next sequence number it has stored, so the watch
 * can resume from there after a drop and the phone skips anything it already has.
 */
/** What the wearer chose to monitor for a session (bit flags). The mic is always on. */
object Features {
    const val HEART = 1        // heart rate + beat-to-beat intervals (HRV)
    const val SKIN_TEMP = 2
    const val MOTION = 4       // movement level, used to discount exercise-like arousal
    const val ECG = 8          // on-demand ECG button available during the session
    const val HEALTH = HEART or SKIN_TEMP or ECG // need the Samsung Health service
    const val DEFAULT = HEART or MOTION

    /** ECG is hidden from the UI for now; the code stays in place for later. */
    const val ECG_ENABLED = false

    /** What the user can actually turn on in this build. */
    val AVAILABLE get() = HEART or SKIN_TEMP or MOTION or (if (ECG_ENABLED) ECG else 0)

    fun has(set: Int, f: Int) = set and f != 0
}

object Protocol {
    /** Phone → watch commands (MessageClient). Start carries the [Features] int. */
    const val CMD_START = "/convrec/cmd/start"
    const val CMD_STOP = "/convrec/cmd/stop"

    const val VERSION = 2
    const val CHANNEL_PATH = "/convrec/stream"
    const val PHONE_CAPABILITY = "convrec_phone"

    const val SAMPLE_RATE = 16_000
    const val OPUS_BITRATE = 20_000

    internal const val T_SESSION_START: Int = 1
    internal const val T_SEGMENT_START: Int = 2
    internal const val T_OPUS: Int = 3
    internal const val T_SEGMENT_END: Int = 4
    internal const val T_HEART_RATE: Int = 5
    internal const val T_SKIN_TEMP: Int = 6
    internal const val T_SESSION_END: Int = 7
    internal const val T_ECG_CHUNK: Int = 8
    internal const val T_ECG_END: Int = 9
    internal const val T_MOTION: Int = 10

    /** Samsung ECG_ON_DEMAND sample rate. */
    const val ECG_HZ = 500
    /** LEAD_OFF value meaning the finger is on the electrode. */
    const val ECG_CONTACT = 0
}

sealed interface Frame {
    /** Sent first on every (re)connection so the phone always knows the session. */
    data class SessionStart(
        val sessionId: Long,
        val sampleRate: Int,
        val bitrate: Int,
        val version: Int = Protocol.VERSION,
        /** Sequence number of the next frame on this connection. */
        val firstSeq: Long = 0,
        /** [Features] chosen for this session. */
        val features: Int = Features.DEFAULT,
    ) : Frame

    /** A run of speech found by the watch's VAD. segId is unique within a session. */
    data class SegmentStart(val segId: Int, val startEpochMs: Long) : Frame

    /** One Opus packet. ptsUs is relative to the segment's startEpochMs. */
    class OpusPacket(val segId: Int, val ptsUs: Long, val data: ByteArray) : Frame

    data class SegmentEnd(val segId: Int, val endEpochMs: Long) : Frame

    /**
     * One heart-rate reading (~1 Hz). ibiMs are the inter-beat intervals that ended
     * in this reading, oldest first; ibiStatus is the SDK's per-IBI quality flag (0 = ok).
     */
    class HeartRate(
        val epochMs: Long,
        val bpm: Int,
        val status: Int,
        val ibiMs: IntArray,
        val ibiStatus: IntArray,
    ) : Frame

    data class SkinTemp(val epochMs: Long, val objectC: Float, val ambientC: Float, val status: Int) : Frame

    data class SessionEnd(val sessionId: Long, val endEpochMs: Long) : Frame

    /**
     * One batch of ECG samples (one SDK callback). The SDK stamps every point in a batch
     * with the same time, so treat lastEpochMs as the time of the last sample (500 Hz before it). leadOff is Protocol.ECG_CONTACT when the finger is on.
     */
    class EcgChunk(val recId: Int, val firstEpochMs: Long, val lastEpochMs: Long, val leadOff: Int, val mv: FloatArray) : Frame

    /** contactMs: how long the finger was actually on the electrode. */
    data class EcgEnd(val recId: Int, val endEpochMs: Long, val contactMs: Int) : Frame

    /** Movement over the last second: RMS of acceleration change, in m/s². ~0 = still. */
    data class Motion(val epochMs: Long, val level: Float) : Frame
}

object FrameCodec {

    fun write(out: DataOutputStream, frame: Frame) {
        val buf = ByteArrayOutputStream(64)
        val p = DataOutputStream(buf)
        val type = when (frame) {
            is Frame.SessionStart -> {
                p.writeLong(frame.sessionId); p.writeInt(frame.sampleRate)
                p.writeInt(frame.bitrate); p.writeInt(frame.version); p.writeLong(frame.firstSeq)
                p.writeInt(frame.features)
                Protocol.T_SESSION_START
            }
            is Frame.SegmentStart -> {
                p.writeInt(frame.segId); p.writeLong(frame.startEpochMs)
                Protocol.T_SEGMENT_START
            }
            is Frame.OpusPacket -> {
                p.writeInt(frame.segId); p.writeLong(frame.ptsUs); p.write(frame.data)
                Protocol.T_OPUS
            }
            is Frame.SegmentEnd -> {
                p.writeInt(frame.segId); p.writeLong(frame.endEpochMs)
                Protocol.T_SEGMENT_END
            }
            is Frame.HeartRate -> {
                p.writeLong(frame.epochMs); p.writeInt(frame.bpm); p.writeInt(frame.status)
                p.writeShort(frame.ibiMs.size)
                for (i in frame.ibiMs.indices) {
                    p.writeShort(frame.ibiMs[i])
                    p.writeByte(frame.ibiStatus.getOrElse(i) { 0 })
                }
                Protocol.T_HEART_RATE
            }
            is Frame.SkinTemp -> {
                p.writeLong(frame.epochMs); p.writeFloat(frame.objectC)
                p.writeFloat(frame.ambientC); p.writeInt(frame.status)
                Protocol.T_SKIN_TEMP
            }
            is Frame.SessionEnd -> {
                p.writeLong(frame.sessionId); p.writeLong(frame.endEpochMs)
                Protocol.T_SESSION_END
            }
            is Frame.EcgChunk -> {
                p.writeInt(frame.recId); p.writeLong(frame.firstEpochMs); p.writeLong(frame.lastEpochMs)
                p.writeInt(frame.leadOff); p.writeShort(frame.mv.size)
                for (v in frame.mv) p.writeFloat(v)
                Protocol.T_ECG_CHUNK
            }
            is Frame.EcgEnd -> {
                p.writeInt(frame.recId); p.writeLong(frame.endEpochMs); p.writeInt(frame.contactMs)
                Protocol.T_ECG_END
            }
            is Frame.Motion -> {
                p.writeLong(frame.epochMs); p.writeFloat(frame.level)
                Protocol.T_MOTION
            }
        }
        p.flush()
        out.writeByte(type)
        out.writeInt(buf.size())
        buf.writeTo(out)
    }

    /** Returns null on clean end of stream. Unknown frame types are skipped. */
    fun read(inp: DataInputStream): Frame? {
        while (true) {
            val type = inp.read()
            if (type < 0) return null
            val len = inp.readInt()
            if (len < 0 || len > 1_000_000) throw java.io.IOException("Bad frame length $len")
            val payload = ByteArray(len)
            inp.readFully(payload)
            val p = DataInputStream(payload.inputStream())
            try {
                return when (type) {
                    Protocol.T_SESSION_START -> Frame.SessionStart(
                        p.readLong(), p.readInt(), p.readInt(), p.readInt(),
                        if (len >= 28) p.readLong() else 0,
                        if (len >= 32) p.readInt() else Features.HEART or Features.SKIN_TEMP or Features.ECG,
                    )
                    Protocol.T_SEGMENT_START -> Frame.SegmentStart(p.readInt(), p.readLong())
                    Protocol.T_OPUS -> {
                        val seg = p.readInt(); val pts = p.readLong()
                        Frame.OpusPacket(seg, pts, payload.copyOfRange(12, len))
                    }
                    Protocol.T_SEGMENT_END -> Frame.SegmentEnd(p.readInt(), p.readLong())
                    Protocol.T_HEART_RATE -> {
                        val t = p.readLong(); val bpm = p.readInt(); val st = p.readInt()
                        val n = p.readUnsignedShort()
                        val ibi = IntArray(n); val ist = IntArray(n)
                        for (i in 0 until n) { ibi[i] = p.readUnsignedShort(); ist[i] = p.readByte().toInt() }
                        Frame.HeartRate(t, bpm, st, ibi, ist)
                    }
                    Protocol.T_SKIN_TEMP -> Frame.SkinTemp(p.readLong(), p.readFloat(), p.readFloat(), p.readInt())
                    Protocol.T_SESSION_END -> Frame.SessionEnd(p.readLong(), p.readLong())
                    Protocol.T_ECG_CHUNK -> {
                        val id = p.readInt(); val first = p.readLong(); val last = p.readLong()
                        val lead = p.readInt(); val n = p.readUnsignedShort()
                        Frame.EcgChunk(id, first, last, lead, FloatArray(n) { p.readFloat() })
                    }
                    Protocol.T_ECG_END -> Frame.EcgEnd(p.readInt(), p.readLong(), p.readInt())
                    Protocol.T_MOTION -> Frame.Motion(p.readLong(), p.readFloat())
                    else -> continue // unknown type from a newer peer: skip
                }
            } catch (e: EOFException) {
                throw java.io.IOException("Truncated frame type=$type len=$len", e)
            }
        }
    }
}
