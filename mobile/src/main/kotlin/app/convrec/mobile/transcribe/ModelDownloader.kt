package app.convrec.mobile.transcribe

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import app.convrec.mobile.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Fetches the Whisper model once, through Android's DownloadManager (which needs the
 * INTERNET permission; the model is the only thing Jnana downloads), checks it against a pinned SHA-256, then moves it
 * into private storage where the transcriber looks for it.
 */
class ModelDownloader(private val app: App) {

    sealed interface State {
        data object Missing : State
        data class Downloading(val percent: Int) : State
        data object Verifying : State
        data object Ready : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(if (present()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state
    private val prefs = app.getSharedPreferences("model_download", Context.MODE_PRIVATE)

    fun present(): Boolean = File(app.transcriber.modelDir, FILE).let { it.exists() && it.length() == SIZE } ||
        app.transcriber.modelDir.listFiles { f -> f.name.endsWith(".bin") && f.length() > 1_000_000 }?.isNotEmpty() == true

    /** Picks up a download that was running when the app was closed. */
    fun resume() {
        if (present()) { _state.value = State.Ready; return }
        val id = prefs.getLong("id", -1)
        if (id >= 0) watch(id)
    }

    fun start(wifiOnly: Boolean) {
        if (present() || _state.value is State.Downloading) return
        val dm = app.getSystemService(DownloadManager::class.java)
        val tmp = tempFile().apply { delete() }
        val req = DownloadManager.Request(Uri.parse(URL))
            .setTitle("Jnana speech model")
            .setDescription("Whisper small.en, 190 MB, downloaded once")
            .setDestinationUri(Uri.fromFile(tmp))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(!wifiOnly)
            .setAllowedOverRoaming(false)
        val id = try {
            dm.enqueue(req)
        } catch (e: Exception) {
            _state.value = State.Failed(e.message ?: "download could not start")
            return
        }
        prefs.edit().putLong("id", id).apply()
        watch(id)
    }

    fun cancel() {
        val id = prefs.getLong("id", -1)
        if (id >= 0) app.getSystemService(DownloadManager::class.java).remove(id)
        prefs.edit().remove("id").apply()
        _state.value = State.Missing
    }

    private fun watch(id: Long) = app.scope.launch(Dispatchers.IO) {
        val dm = app.getSystemService(DownloadManager::class.java)
        _state.value = State.Downloading(0)
        while (true) {
            val c = dm.query(DownloadManager.Query().setFilterById(id))
            if (c == null || !c.moveToFirst()) { c?.close(); _state.value = State.Missing; prefs.edit().remove("id").apply(); return@launch }
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            c.close()
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> break
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove("id").apply()
                    _state.value = State.Failed("download failed (code $reason)")
                    return@launch
                }
                else -> _state.value = State.Downloading((done * 100 / SIZE).toInt().coerceIn(0, 99))
            }
            delay(1000)
        }
        prefs.edit().remove("id").apply()
        _state.value = State.Verifying
        val ok = withContext(Dispatchers.IO) { install() }
        _state.value = if (ok) State.Ready else State.Failed("the downloaded file didn't match the expected model")
        if (ok) app.transcriber.retryWaiting()
    }

    private fun install(): Boolean {
        val tmp = tempFile()
        try {
            if (tmp.length() != SIZE) return false
            val md = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { inp ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (hex != SHA256) { Log.w(TAG, "hash mismatch $hex"); return false }
            val dest = File(app.transcriber.modelDir, FILE)
            val part = File(dest.path + ".part")
            tmp.copyTo(part, overwrite = true)
            return part.renameTo(dest)
        } finally {
            tmp.delete()
        }
    }

    // DownloadManager can only write to shared/app-external storage; we copy it inside afterwards.
    private fun tempFile() = File(app.getExternalFilesDir(null), "$FILE.download")

    companion object {
        private const val TAG = "ModelDownloader"
        const val FILE = "ggml-small.en-q5_1.bin"
        const val URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin"
        const val SIZE = 190_098_681L
        const val SHA256 = "bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30"
    }
}
