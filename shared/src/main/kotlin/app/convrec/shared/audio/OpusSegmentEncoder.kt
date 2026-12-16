package app.convrec.shared.audio

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteOrder

/**
 * Encodes one speech segment to raw Opus packets with the platform encoder
 * (Codec2 "c2.android.opus.encoder", present since Android 10).
 * A fresh encoder per segment means each segment decodes independently on the phone.
 */
class OpusSegmentEncoder(
    private val sampleRate: Int,
    bitrate: Int,
    private val onPacket: (ptsUs: Long, data: ByteArray) -> Unit,
) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var samplesIn = 0L

    init {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun encode(pcm: ShortArray) {
        var off = 0
        while (off < pcm.size) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val buf = codec.getInputBuffer(idx)!!
                buf.clear()
                val n = minOf(pcm.size - off, buf.remaining() / 2)
                buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, off, n)
                codec.queueInputBuffer(idx, 0, n * 2, samplesIn * 1_000_000 / sampleRate, 0)
                samplesIn += n
                off += n
            }
            drain(untilEos = false)
        }
    }

    fun finish() {
        try {
            val idx = codec.dequeueInputBuffer(50_000)
            if (idx >= 0) {
                codec.queueInputBuffer(idx, 0, 0, samplesIn * 1_000_000 / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(untilEos = true)
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun drain(untilEos: Boolean) {
        var idle = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx >= 0 -> {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0) {
                        val out = codec.getOutputBuffer(idx)!!
                        out.position(info.offset); out.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { out.get(it) }
                        onPacket(info.presentationTimeUs, bytes)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEos || ++idle > 50) return
                }
                else -> Unit // format changed etc.
            }
        }
    }
}
