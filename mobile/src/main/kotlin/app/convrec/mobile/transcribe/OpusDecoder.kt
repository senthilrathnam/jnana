package app.convrec.mobile.transcribe

import android.media.MediaCodec
import android.media.MediaFormat
import app.convrec.mobile.ingest.OpkPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes raw Opus packets to 16 kHz mono float PCM (what whisper wants). */
object OpusDecoder {

    fun decodeTo16k(inputRate: Int, packets: List<OpkPacket>): FloatArray {
        if (packets.isEmpty()) return FloatArray(0)
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
            // The platform decoder needs the Ogg-style headers; the encoder's own CSD is
            // in a different (MP4) layout, so we build them instead of shipping them.
            setByteBuffer("csd-0", opusHead(inputRate))
            setByteBuffer("csd-1", longLe(PRE_SKIP * 1_000_000_000L / 48_000))
            setByteBuffer("csd-2", longLe(80_000_000L))
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val out = ShortArrayBuilder()
        var outRate = 48_000
        var outChannels = 1
        val info = MediaCodec.BufferInfo()
        var next = 0
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        buf.clear()
                        if (next < packets.size) {
                            val p = packets[next++]
                            buf.put(p.data)
                            codec.queueInputBuffer(idx, 0, p.data.size, p.ptsUs, 0)
                        } else {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outRate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    outChannels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val sb = b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val tmp = ShortArray(sb.remaining()).also { sb.get(it) }
                    out.add(tmp, outChannels)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return resampleTo16k(out.toFloat(), outRate)
    }

    private const val PRE_SKIP = 312

    private fun opusHead(inputRate: Int): ByteBuffer = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("OpusHead".toByteArray()); put(1); put(1)      // version, channels
        putShort(PRE_SKIP.toShort()); putInt(inputRate)  // pre-skip @48k, original rate
        putShort(0); put(0)                               // gain, mapping family
        flip()
    }

    private fun longLe(v: Long): ByteBuffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).apply { flip() }

    private fun resampleTo16k(x: FloatArray, rate: Int): FloatArray {
        if (rate == 16_000) return x
        if (rate % 16_000 == 0) {
            // Content was encoded from 16 kHz, so it is already band-limited: averaging is enough.
            val k = rate / 16_000
            return FloatArray(x.size / k) { i -> var s = 0f; for (j in 0 until k) s += x[i * k + j]; s / k }
        }
        val n = (x.size.toLong() * 16_000 / rate).toInt()
        return FloatArray(n) { i ->
            val pos = i.toDouble() * rate / 16_000
            val a = pos.toInt().coerceAtMost(x.size - 1)
            val b = (a + 1).coerceAtMost(x.size - 1)
            val f = (pos - a).toFloat()
            x[a] * (1 - f) + x[b] * f
        }
    }

    private class ShortArrayBuilder {
        private var data = FloatArray(16_000 * 10)
        private var size = 0
        fun add(s: ShortArray, channels: Int) {
            val frames = s.size / channels
            if (size + frames > data.size) data = data.copyOf(maxOf(data.size * 2, size + frames))
            for (i in 0 until frames) data[size++] = s[i * channels] / 32768f // first channel
        }
        fun toFloat() = data.copyOf(size)
    }
}
