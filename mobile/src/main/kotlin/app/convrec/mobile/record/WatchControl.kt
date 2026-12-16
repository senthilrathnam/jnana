package app.convrec.mobile.record

import android.content.Context
import android.util.Log
import app.convrec.shared.Protocol
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await
import java.nio.ByteBuffer

/** Asks the watch app to start or stop. The watch opens its own screen so the user sees it start. */
object WatchControl {
    const val CAPABILITY = "convrec_watch"
    private const val TAG = "WatchControl"

    suspend fun watch(ctx: Context): Node? = runCatching {
        Wearable.getCapabilityClient(ctx).getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes.firstOrNull()
    }.getOrNull()

    suspend fun start(ctx: Context, features: Int): Boolean = send(ctx, Protocol.CMD_START, ByteBuffer.allocate(4).putInt(features).array())

    suspend fun stop(ctx: Context): Boolean = send(ctx, Protocol.CMD_STOP, ByteArray(0))

    private suspend fun send(ctx: Context, path: String, data: ByteArray): Boolean {
        val node = watch(ctx)
        if (node == null) { Log.w(TAG, "$path: no reachable watch with $CAPABILITY"); return false }
        return runCatching { Wearable.getMessageClient(ctx).sendMessage(node.id, path, data).await() }
            .onSuccess { Log.i(TAG, "$path sent to ${node.displayName} (${node.id}), request $it") }
            .onFailure { Log.w(TAG, "$path to ${node.displayName} failed", it) }
            .isSuccess
    }
}
