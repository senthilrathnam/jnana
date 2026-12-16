package app.convrec.mobile.ui

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import java.util.regex.Pattern

/**
 * Links the watch through CompanionDeviceManager. The association is what lets
 * Android start our receiver service in the background when the watch connects.
 */
object WatchLink {
    private fun cdm(ctx: Context) = ctx.getSystemService(CompanionDeviceManager::class.java)

    fun linkedName(ctx: Context): String? =
        cdm(ctx)?.myAssociations?.firstOrNull()?.let { it.displayName?.toString() ?: it.deviceMacAddress?.toString() ?: "watch" }

    fun request(ctx: Context, onPending: (IntentSender) -> Unit, onDone: (String) -> Unit, onError: (String) -> Unit) {
        val req = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setNamePattern(Pattern.compile(".*(Watch|watch).*")).build())
            .setSingleDevice(false)
            .build()
        cdm(ctx)?.associate(req, ctx.mainExecutor, object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) = onPending(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) =
                onDone(associationInfo.displayName?.toString() ?: "watch")
            override fun onFailure(error: CharSequence?) = onError(error?.toString() ?: "failed")
        }) ?: onError("Companion device service not available")
    }
}
