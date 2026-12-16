package app.convrec.mobile.ingest

import app.convrec.mobile.App
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.WearableListenerService

/** Woken by Play Services when the watch opens a channel on /convrec/... */
class WatchListenerService : WearableListenerService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        (application as App).ingestor.handle(channel)
    }
}
