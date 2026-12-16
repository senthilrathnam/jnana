package app.convrec.mobile.record

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Where a phone-side recording can come from. */
object AudioInputs {
    private val HEADSET_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)

    /** Bluetooth headsets that can act as a mic right now (the watch itself is offered separately). */
    fun headsets(ctx: Context): List<AudioDeviceInfo> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.availableCommunicationDevices
            .filter { it.type in HEADSET_TYPES }
            .filterNot { it.productName?.toString()?.contains("watch", ignoreCase = true) == true }
            .distinctBy { it.productName?.toString() ?: it.id.toString() }
    }

    fun name(d: AudioDeviceInfo): String = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth headset"
}
