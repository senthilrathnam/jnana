package app.convrec.mobile

import android.app.Application
import app.convrec.mobile.data.AppDb
import app.convrec.mobile.ingest.StreamIngestor
import app.convrec.mobile.transcribe.ModelDownloader
import app.convrec.mobile.transcribe.Transcriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    val scope = CoroutineScope(SupervisorJob())
    lateinit var db: AppDb; private set
    lateinit var ingestor: StreamIngestor; private set
    lateinit var transcriber: Transcriber; private set
    lateinit var models: ModelDownloader; private set

    override fun onCreate() {
        super.onCreate()
        db = AppDb.open(this)
        transcriber = Transcriber(this)
        ingestor = StreamIngestor(this)
        transcriber.start()
        models = ModelDownloader(this).also { it.resume() }
    }
}
