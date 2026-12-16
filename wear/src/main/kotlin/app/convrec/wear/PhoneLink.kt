package app.convrec.wear

import android.content.Context
import android.util.Log
import app.convrec.shared.Frame
import app.convrec.shared.FrameCodec
import app.convrec.shared.Protocol
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

/**
 * Delivers one [Spool] to the phone over a ChannelClient channel. Reconnects on
 * failure and resumes from the last frame the phone acknowledged; deletes the
 * spool once the phone has confirmed the final frame.
 */
class PhoneLink(
    context: Context,
    private val scope: CoroutineScope,
    private val spool: Spool,
    private val onConnected: (Boolean) -> Unit = {},
) {
    private val ctx = context.applicationContext
    private val channels = Wearable.getChannelClient(ctx)
    val sent = AtomicLong()

    @Volatile private var acked = 0L
    private val ackSignal = Channel<Unit>(Channel.CONFLATED)
    /** checkpoints[k] = file offset of data frame number k * CHECKPOINT. */
    private val checkpoints = ArrayList<Long>()

    fun send(frame: Frame) = spool.append(frame)

    fun finish(end: Frame.SessionEnd) = spool.append(end)

    fun start(): Job = scope.launch(Dispatchers.IO) { run() }

    private suspend fun run() {
        val (header, headerEnd) = readHeader() ?: return
        if (checkpoints.isEmpty()) checkpoints += headerEnd
        while (scope.isActive) {
            var channel: ChannelClient.Channel? = null
            var ackJob: Job? = null
            try {
                val node = findPhone() ?: run { onConnected(false); delay(3_000); null } ?: continue
                channel = channels.openChannel(node, Protocol.CHANNEL_PATH).await()
                val out = DataOutputStream(BufferedOutputStream(channels.getOutputStream(channel).await(), 8192))
                val ackIn = DataInputStream(channels.getInputStream(channel).await())
                ackJob = scope.launch(Dispatchers.IO) {
                    try {
                        while (true) { acked = maxOf(acked, ackIn.readLong()); ackSignal.trySend(Unit) }
                    } catch (_: IOException) { }
                }
                // Resume at the checkpoint at or before what the phone has stored.
                var seq = minOf(acked / CHECKPOINT, (checkpoints.size - 1).toLong()) * CHECKPOINT
                var pos = checkpoints[(seq / CHECKPOINT).toInt()]
                onConnected(true)
                FrameCodec.write(out, header.copy(firstSeq = seq))
                RandomAccessFile(spool.file, "r").use { raf ->
                    while (true) {
                        while (pos < spool.bytes) {
                            raf.seek(pos)
                            val type = raf.read()
                            val len = raf.readInt()
                            val payload = ByteArray(len).also { raf.readFully(it) }
                            out.writeByte(type); out.writeInt(len); out.write(payload)
                            pos += 5 + len
                            seq++
                            if (seq % CHECKPOINT == 0L && checkpoints.size.toLong() == seq / CHECKPOINT) checkpoints += pos
                            sent.incrementAndGet()
                        }
                        out.flush()
                        if (spool.finished && pos >= spool.bytes) {
                            // Everything is on the wire: wait for the phone to confirm it all.
                            val total = seq
                            val ok = withTimeoutOrNull(20_000) { while (acked < total) ackSignal.receive(); true }
                            if (ok == true) {
                                runCatching { out.close() }
                                spool.delete()
                                Log.i(TAG, "${spool.file.name}: delivered $total frames")
                                return
                            }
                            throw IOException("no final ack (acked $acked of $total)")
                        }
                        withTimeoutOrNull(1_000) { spool.grew.receive() }
                    }
                }
            } catch (e: Exception) {
                if (!scope.isActive) return
                Log.w(TAG, "${spool.file.name}: link down: ${e.message}")
                onConnected(false)
                delay(2_000)
            } finally {
                ackJob?.cancel()
                channel?.let { runCatching { channels.close(it) } }
            }
        }
    }

    private fun readHeader(): Pair<Frame.SessionStart, Long>? = try {
        DataInputStream(spool.file.inputStream().buffered()).use { inp ->
            val h = FrameCodec.read(inp) as? Frame.SessionStart ?: return null
            h to (spool.file.length() - inp.available().toLong())
        }
    } catch (e: IOException) { Log.e(TAG, "bad spool ${spool.file}", e); null }

    private suspend fun findPhone(): String? {
        val nodes = Wearable.getCapabilityClient(ctx)
            .getCapability(Protocol.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .await().nodes
        return (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
    }

    companion object {
        private const val TAG = "PhoneLink"
        private const val CHECKPOINT = 64L
    }
}
