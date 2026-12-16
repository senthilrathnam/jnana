package app.convrec.mobile.transcribe

import android.util.Log
import app.convrec.mobile.App
import app.convrec.mobile.data.SegStatus
import app.convrec.mobile.data.SegmentRow
import app.convrec.mobile.data.TranscriptLine
import app.convrec.mobile.ingest.OpkReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Single-worker queue: PENDING segments in the DB *are* the queue, so nothing is
 * lost if the app dies; work resumes on next launch.
 */
class Transcriber(private val app: App) {

    private val dao get() = app.db.dao()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var ctx = 0L
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    /**
     * Models live in the app's private files/models/. (A file adb pushes into
     * Android/data/app.convrec is owned by the shell user and reads as 0 bytes to the app.)
     * Install with: adb push model /data/local/tmp/ then run-as app.convrec cp it in.
     */
    val modelDir: File get() = File(app.filesDir, "models").apply { mkdirs() }

    fun kick() { wake.trySend(Unit) }

    fun start() {
        app.scope.launch(Dispatchers.Default) {
            dao.requeueNoModel()
            wake.trySend(Unit)
            for (w in wake) {
                while (true) {
                    val seg = dao.nextPending() ?: break
                    process(seg)
                }
                _status.value = if (ctx != 0L) "Model ready" else _status.value
            }
        }
    }

    /** Call after copying a model in, to retry segments that were waiting for one. */
    fun retryWaiting() {
        app.scope.launch { dao.requeueNoModel(); kick() }
    }

    private suspend fun process(seg: SegmentRow) {
        if (!ensureModel()) {
            Log.w(TAG, "segment ${seg.segId} waiting: ${_status.value}")
            dao.setStatus(seg.rowId, SegStatus.NO_MODEL)
            return
        }
        try {
            _status.value = "Transcribing segment ${seg.segId}…"
            val (rate, packets) = OpkReader.read(File(seg.path))
            val pcm = OpusDecoder.decodeTo16k(rate, packets)
            if (pcm.size < 16_000 / 2) { dao.setStatus(seg.rowId, SegStatus.DONE); return }

            val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
            val t = System.currentTimeMillis()
            val raw = WhisperNative.transcribe(ctx, pcm, threads)
            Log.i(TAG, "seg ${seg.segId}: ${pcm.size / 16} ms audio in ${System.currentTimeMillis() - t} ms, ${threads} threads")
            val lines = raw.lineSequence().mapNotNull { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size < 3) return@mapNotNull null
                val text = parts[2].trim()
                if (text.isEmpty() || isNonSpeech(text)) return@mapNotNull null
                TranscriptLine(
                    sessionId = seg.sessionId, segmentRowId = seg.rowId,
                    startMs = seg.startMs + parts[0].toLong() * 10,
                    endMs = seg.startMs + parts[1].toLong() * 10,
                    text = text,
                )
            }.toList()
            if (lines.isNotEmpty()) dao.insertLines(lines)
            dao.setStatus(seg.rowId, SegStatus.DONE)
        } catch (e: Exception) {
            Log.e(TAG, "segment ${seg.rowId} failed", e)
            dao.setStatus(seg.rowId, SegStatus.FAILED, e.message)
        }
    }

    // whisper's usual non-speech outputs: [BLANK_AUDIO], (music), [ Silence ] ...
    private fun isNonSpeech(t: String) =
        (t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")"))

    private fun ensureModel(): Boolean {
        if (ctx != 0L) return true
        if (!WhisperNative.available) { _status.value = "whisper.cpp not built into this APK"; return false }
        val model = modelDir.listFiles { f -> f.name.endsWith(".bin") }
            ?.filter { it.canRead() && it.length() > 1_000_000 }
            ?.sortedByDescending { it.name.contains("small.en") }
            ?.firstOrNull()
        if (model == null) { _status.value = "No model in ${modelDir.absolutePath}"; return false }
        _status.value = "Loading ${model.name}…"
        val t = System.currentTimeMillis()
        ctx = WhisperNative.init(model.absolutePath)
        _status.value = if (ctx != 0L) "Model: ${model.name}" else "Failed to load ${model.name}"
        Log.i(TAG, "${_status.value} in ${System.currentTimeMillis() - t} ms")
        return ctx != 0L
    }

    companion object { private const val TAG = "Transcriber" }
}
