package app.convrec.mobile.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import app.convrec.mobile.data.RecDao
import app.convrec.mobile.data.TranscriptLine
import app.convrec.mobile.ingest.OpkReader
import app.convrec.mobile.transcribe.OpusDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Plays the original audio behind one transcript line: decodes its segment and plays
 * just that slice, with a little padding because whisper's timings are approximate.
 */
class LinePlayer(private val dao: RecDao, private val scope: CoroutineScope) {
    private val _playing = MutableStateFlow<Long?>(null)
    /** Transcript line id being played, or null. */
    val playing: StateFlow<Long?> = _playing

    private var job: Job? = null
    private var track: AudioTrack? = null
    // The last decoded segment, so playing neighbouring lines doesn't decode again.
    private var cached: Pair<Long, FloatArray>? = null

    fun toggle(line: TranscriptLine) {
        val same = _playing.value == line.id
        stop()
        if (!same) play(line)
    }

    fun stop() {
        job?.cancel(); job = null
        track?.let { runCatching { it.stop() }; it.release() }; track = null
        _playing.value = null
    }

    private fun play(line: TranscriptLine) {
        _playing.value = line.id
        job = scope.launch {
            try {
                val pcm = withContext(Dispatchers.IO) { slice(line) } ?: return@launch
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.size * 4)
                    .build()
                track = t
                t.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                t.play()
                delay(pcm.size * 1000L / RATE + 150)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // stopped by the user
            } catch (e: Exception) {
                Log.w("LinePlayer", "play failed", e)
            } finally {
                if (_playing.value == line.id) {
                    track?.let { runCatching { it.stop() }; it.release() }; track = null
                    _playing.value = null
                }
            }
        }
    }

    private suspend fun slice(line: TranscriptLine): FloatArray? {
        val seg = dao.segment(line.segmentRowId) ?: return null
        val pcm = cached?.takeIf { it.first == seg.rowId }?.second ?: run {
            val (rate, packets) = OpkReader.read(File(seg.path))
            OpusDecoder.decodeTo16k(rate, packets).also { cached = seg.rowId to it }
        }
        val from = (((line.startMs - seg.startMs) - PAD_BEFORE_MS) * RATE / 1000).toInt().coerceIn(0, pcm.size)
        val to = (((line.endMs - seg.startMs) + PAD_AFTER_MS) * RATE / 1000).toInt().coerceIn(from, pcm.size)
        if (to - from < RATE / 10) return null
        val out = pcm.copyOfRange(from, to)
        // Quiet recordings: bring the peak up to a comfortable level, and fade the edges.
        val peak = out.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-4f)
        val gain = (0.8f / peak).coerceIn(1f, 8f)
        val fade = minOf(RATE / 50, out.size / 2)
        for (i in out.indices) {
            val edge = minOf(i, out.size - 1 - i)
            out[i] *= gain * (if (edge < fade) edge.toFloat() / fade else 1f)
        }
        return out
    }

    private companion object {
        const val RATE = 16_000
        const val PAD_BEFORE_MS = 250L
        const val PAD_AFTER_MS = 400L
    }
}
