package app.convrec.mobile.ingest

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File

/**
 * Minimal container for one segment's raw Opus packets:
 * "OPK1" [sampleRate i32] then repeated [ptsUs i64][len u16][bytes].
 * Kept on disk so the original audio survives for re-transcription later (GB10 / large-v3).
 */
class OpkWriter(val file: File, sampleRate: Int) {
    private val out = DataOutputStream(BufferedOutputStream(file.outputStream()))
    var lastPtsUs = 0L; private set

    init { out.writeBytes("OPK1"); out.writeInt(sampleRate) }

    fun write(ptsUs: Long, data: ByteArray) {
        out.writeLong(ptsUs); out.writeShort(data.size); out.write(data)
        lastPtsUs = ptsUs
    }

    fun flush() = out.flush()

    fun close() = out.close()
}

class OpkPacket(val ptsUs: Long, val data: ByteArray)

object OpkReader {
    fun read(file: File): Pair<Int, List<OpkPacket>> = DataInputStream(BufferedInputStream(file.inputStream())).use { inp ->
        val magic = ByteArray(4).also { inp.readFully(it) }
        require(String(magic) == "OPK1") { "not an OPK file" }
        val sr = inp.readInt()
        val packets = ArrayList<OpkPacket>()
        try {
            while (true) {
                val pts = inp.readLong()
                val len = inp.readUnsignedShort()
                packets += OpkPacket(pts, ByteArray(len).also { inp.readFully(it) })
            }
        } catch (_: EOFException) { /* end, or a truncated tail from a dropped link */ }
        sr to packets
    }
}
