package app.convrec.mobile.ingest

import android.content.Context
import android.util.Log
import app.convrec.mobile.App
import app.convrec.mobile.data.EcgRow
import app.convrec.mobile.data.HrRow
import app.convrec.mobile.data.MotionRow
import app.convrec.mobile.data.IbiRow
import app.convrec.mobile.data.SegmentRow
import app.convrec.mobile.data.SessionRow
import app.convrec.mobile.data.SkinTempRow
import app.convrec.shared.Frame
import app.convrec.shared.FrameCodec
import app.convrec.shared.Protocol
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Reads the watch stream: Opus segments go to disk + transcription queue, sensors go to the DB. */
class StreamIngestor(private val app: App) {

    private val channels = Wearable.getChannelClient(app)
    private val dao = app.db.dao()
    private val active = AtomicInteger()
    private val _streaming = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = _streaming

    private class OpenSeg(val writer: OpkWriter, val startMs: Long) {
        @Volatile var touched = System.currentTimeMillis()
    }

    private class OpenEcg(val file: File, val startMs: Long) {
        val out = DataOutputStream(BufferedOutputStream(file.outputStream()))
        var samples = 0
        var lastMs = startMs
        @Volatile var touched = System.currentTimeMillis()

        fun write(c: Frame.EcgChunk) {
            val n = c.mv.size
            for (i in 0 until n) {
                // Batch points share one timestamp: count back from it at 500 Hz.
                val t = c.lastEpochMs - (n - 1 - i) * 1000L / Protocol.ECG_HZ
                out.writeLong(t); out.writeFloat(c.mv[i]); out.writeByte(c.leadOff)
            }
            samples += n
            lastMs = c.lastEpochMs
            touched = System.currentTimeMillis()
        }
    }

    private data class Key(val sessionId: Long, val id: Int)

    // Kept across channels: after a dropped link the watch resumes mid-segment.
    private val openSegs = ConcurrentHashMap<Key, OpenSeg>()
    private val openEcgs = ConcurrentHashMap<Key, OpenEcg>()
    private val seqStore = app.getSharedPreferences("ingest_seq", Context.MODE_PRIVATE)
    // Recordings the user deleted. If the watch still has unsent parts, we take and ack
    // them (so the watch can clear its copy) but store nothing.
    private val deleted = app.getSharedPreferences("deleted_sessions", Context.MODE_PRIVATE)

    fun markDeleted(sid: Long) {
        deleted.edit().putBoolean(sid.toString(), true).apply()
        openSegs.keys.filter { it.sessionId == sid }.forEach { k -> openSegs.remove(k)?.let { runCatching { it.writer.close() } } }
        openEcgs.keys.filter { it.sessionId == sid }.forEach { k -> openEcgs.remove(k)?.let { runCatching { it.out.close() } } }
    }

    private fun isDeleted(sid: Long) = deleted.getBoolean(sid.toString(), false)

    fun handle(channel: ChannelClient.Channel) {
        app.scope.launch(Dispatchers.IO) {
            if (active.incrementAndGet() == 1) ReceiverService.ensure(app)
            _streaming.value = true
            closeStale()
            var sessionId: Long? = null
            var sampleRate = 16_000
            var seq = 0L          // sequence number of the next frame on this channel
            var stored = 0L       // next sequence number not yet stored for this session
            var sinceAck = 0
            var ackOut: DataOutputStream? = null

            suspend fun ack() {
                val sid = sessionId ?: return
                openSegs.forEach { (k, s) -> if (k.sessionId == sid) s.writer.flush() }
                openEcgs.forEach { (k, e) -> if (k.sessionId == sid) e.out.flush() }
                seqStore.edit().putLong(sid.toString(), stored).apply()
                ackOut?.run { writeLong(stored); flush() }
                sinceAck = 0
            }

            try {
                val inp = DataInputStream(BufferedInputStream(channels.getInputStream(channel).await(), 16 * 1024))
                ackOut = DataOutputStream(channels.getOutputStream(channel).await())
                while (true) {
                    val f = FrameCodec.read(inp) ?: break
                    if (f is Frame.SessionStart) {
                        sessionId = f.sessionId; sampleRate = f.sampleRate; seq = f.firstSeq
                        stored = seqStore.getLong(f.sessionId.toString(), 0L)
                        if (!isDeleted(f.sessionId)) dao.insertSession(SessionRow(f.sessionId, f.sessionId, features = f.features))
                        ack() // tell the watch where to resume, straight away
                        continue
                    }
                    val sid = sessionId ?: continue
                    val thisSeq = seq++
                    if (thisSeq < stored) continue // already have it (resent after a drop)
                    if (!isDeleted(sid)) store(sid, sampleRate, f)
                    stored = thisSeq + 1
                    if (f is Frame.SessionEnd || ++sinceAck >= 50 || inp.available() == 0) ack()
                }
            } catch (e: Exception) {
                Log.w(TAG, "stream ended: ${e.message}")
            } finally {
                runCatching { ack() }
                runCatching { channels.close(channel) }
                if (active.decrementAndGet() == 0) {
                    _streaming.value = false
                    ReceiverService.release(app)
                }
            }
        }
    }

    /** Recording made on the phone itself: same storage and transcription path, no network. */
    suspend fun startLocal(start: Frame.SessionStart, source: String) {
        dao.insertSession(SessionRow(start.sessionId, start.sessionId, features = start.features, source = source))
    }

    suspend fun storeLocal(sid: Long, f: Frame) = store(sid, Protocol.SAMPLE_RATE, f)

    private suspend fun store(sid: Long, sampleRate: Int, f: Frame) {
        when (f) {
            is Frame.SessionStart -> Unit
            is Frame.SegmentStart -> {
                val dir = File(app.filesDir, "sessions/$sid").apply { mkdirs() }
                openSegs[Key(sid, f.segId)] = OpenSeg(OpkWriter(File(dir, "seg_%05d.opk".format(f.segId)), sampleRate), f.startEpochMs)
            }
            is Frame.OpusPacket -> openSegs[Key(sid, f.segId)]?.let { it.writer.write(f.ptsUs, f.data); it.touched = System.currentTimeMillis() }
            is Frame.SegmentEnd -> openSegs.remove(Key(sid, f.segId))?.let { closeSegment(sid, f.segId, it, f.endEpochMs) }
            is Frame.HeartRate -> storeHr(sid, f)
            is Frame.Motion -> dao.insertMotion(MotionRow(0, sid, f.epochMs, f.level))
            is Frame.SkinTemp -> dao.insertSkinTemp(SkinTempRow(0, sid, f.epochMs, f.objectC, f.ambientC, f.status))
            is Frame.EcgChunk -> openEcgs.getOrPut(Key(sid, f.recId)) {
                val dir = File(app.filesDir, "sessions/$sid").apply { mkdirs() }
                OpenEcg(File(dir, "ecg_%03d.bin".format(f.recId)), f.firstEpochMs)
            }.write(f)
            is Frame.EcgEnd -> openEcgs.remove(Key(sid, f.recId))?.let { closeEcg(sid, f.recId, it, f.contactMs) }
            is Frame.SessionEnd -> {
                // Close anything the watch never finished (e.g. it crashed mid-segment).
                openSegs.keys.filter { it.sessionId == sid }.forEach { k ->
                    openSegs.remove(k)?.let { closeSegment(sid, k.id, it, it.startMs + it.writer.lastPtsUs / 1000 + 20) }
                }
                openEcgs.keys.filter { it.sessionId == sid }.forEach { k -> openEcgs.remove(k)?.let { closeEcg(sid, k.id, it, -1) } }
                dao.endSession(f.sessionId, f.endEpochMs)
                // Keep the stored position: if our final ack is lost the watch resends the tail.
            }
        }
    }

    /** Finalise segments/ECGs whose watch never came back (10 min without data). */
    private suspend fun closeStale() {
        val cutoff = System.currentTimeMillis() - 10 * 60_000
        openSegs.entries.filter { it.value.touched < cutoff }.forEach { (k, s) ->
            if (openSegs.remove(k) != null) closeSegment(k.sessionId, k.id, s, s.startMs + s.writer.lastPtsUs / 1000 + 20)
        }
        openEcgs.entries.filter { it.value.touched < cutoff }.forEach { (k, e) ->
            if (openEcgs.remove(k) != null) closeEcg(k.sessionId, k.id, e, -1)
        }
    }

    private suspend fun closeSegment(sessionId: Long, segId: Int, s: OpenSeg, endMs: Long) {
        s.writer.close()
        dao.insertSegment(SegmentRow(sessionId = sessionId, segId = segId, startMs = s.startMs, endMs = endMs, path = s.writer.file.absolutePath))
        app.transcriber.kick()
    }

    private suspend fun closeEcg(sessionId: Long, recId: Int, e: OpenEcg, contactMs: Int) {
        e.out.close()
        if (e.samples == 0) { e.file.delete(); return }
        dao.insertEcg(EcgRow(0, sessionId, recId, e.startMs, e.lastMs, contactMs, e.samples, e.file.absolutePath))
    }

    private suspend fun storeHr(sid: Long, f: Frame.HeartRate) {
        dao.insertHr(HrRow(0, sid, f.epochMs, f.bpm, f.status))
        if (f.ibiMs.isEmpty()) return
        // IBIs arrive oldest-first and end at (about) the reading's timestamp: walk back.
        var t = f.epochMs
        val rows = ArrayList<IbiRow>(f.ibiMs.size)
        for (i in f.ibiMs.indices.reversed()) {
            rows += IbiRow(0, sid, t, f.ibiMs[i], f.ibiStatus[i])
            t -= f.ibiMs[i]
        }
        dao.insertIbi(rows.asReversed())
    }

    companion object { private const val TAG = "StreamIngestor" }
}
