package app.convrec.wear

import android.content.Context
import app.convrec.shared.Frame
import app.convrec.shared.FrameCodec
import kotlinx.coroutines.channels.Channel
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Append-only on-disk log of one session's frames, so nothing is lost while the
 * phone is out of reach. Record 0 is the SessionStart; the rest are data frames in
 * sequence order. The file is deleted once the phone has acknowledged everything.
 */
class Spool private constructor(val file: File) {

    private val out = DataOutputStream(BufferedOutputStream(FileOutputStream(file, true)))
    private val base = file.length()

    /** Bytes of complete frames on disk; readers never read past this. */
    @Volatile var bytes = base; private set
    @Volatile var finished = false; private set
    /** Signals that more data was appended (or the spool finished). */
    val grew = Channel<Unit>(Channel.CONFLATED)

    @Synchronized
    fun append(frame: Frame) {
        if (finished) return
        FrameCodec.write(out, frame)
        out.flush()
        bytes = base + out.size()
        if (frame is Frame.SessionEnd) { finished = true; out.close() }
        grew.trySend(Unit)
    }

    fun delete() { runCatching { out.close() }; file.delete() }

    companion object {
        fun dir(ctx: Context) = File(ctx.filesDir, "spool").apply { mkdirs() }

        fun create(ctx: Context, start: Frame.SessionStart): Spool =
            Spool(File(dir(ctx), "${start.sessionId}.spl")).also { it.append(start) }

        /**
         * Reopens a spool left by an earlier run. If that run died mid-session, the
         * torn tail is cut off and a SessionEnd is added so it can be delivered.
         * Returns null if the file is unusable.
         */
        fun reopen(file: File): Spool? {
            var good = 0L
            var header: Frame.SessionStart? = null
            var ended = false
            try {
                DataInputStream(file.inputStream().buffered()).use { inp ->
                    while (true) {
                        val f = FrameCodec.read(inp) ?: break
                        if (header == null) header = f as? Frame.SessionStart ?: return null
                        ended = f is Frame.SessionEnd
                        good = file.length() - inp.available().toLong()
                    }
                }
            } catch (_: IOException) { /* torn tail */ }
            val h = header ?: run { file.delete(); return null }
            if (good < file.length()) RandomAccessFile(file, "rw").use { it.setLength(good) }
            if (ended) return Spool(file).also { it.finished = true; it.out.close() }
            return Spool(file).also { it.append(Frame.SessionEnd(h.sessionId, file.lastModified())) }
        }
    }
}
