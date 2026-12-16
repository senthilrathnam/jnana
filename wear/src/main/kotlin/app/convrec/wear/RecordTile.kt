package app.convrec.wear

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** One-tap Start/Stop. It opens the app to do it, so starting is always visible. */
class RecordTile : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val recording = RecorderService.state.value.recording
        val open = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(MainActivity::class.java.name)
                    .addKeyToExtraMapping(EXTRA_TOGGLE, ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build())
                    .build()
            ).build()

        val button = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(92f)).setHeight(dp(92f))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(ModifiersBuilders.Clickable.Builder().setId("toggle").setOnClick(open).build())
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(if (recording) 0xFFB00020.toInt() else 0xFFF5A623.toInt()))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(46f)).build())
                            .build()
                    ).build()
            )
            .addContent(text(if (recording) "Stop" else "Start", 20f, if (recording) 0xFFFFFFFF.toInt() else 0xFF1A1446.toInt()))
            .build()

        val root = LayoutElementBuilders.Column.Builder()
            .addContent(text("Jnana", 16f, 0xFFF5A623.toInt()))
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(8f)).build())
            .addContent(button)
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(8f)).build())
            .addContent(text(if (recording) "● recording" else "not recording", 12f, if (recording) 0xFFFF6666.toInt() else 0xFFAAAAAA.toInt()))
            .build()

        return Futures.immediateFuture(
            TileBuilders.Tile.Builder()
                .setResourcesVersion(RES_VERSION)
                .setFreshnessIntervalMillis(0)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                .build()
        )
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    private fun text(s: String, size: Float, color: Int) = LayoutElementBuilders.Text.Builder()
        .setText(s)
        .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(color)).build())
        .build()

    companion object {
        const val EXTRA_TOGGLE = "jnana.toggle"
        private const val RES_VERSION = "1"

        // App context: the recording service may be stopping, and a binding to it would leak.
        fun refresh(ctx: Context) = getUpdater(ctx.applicationContext).requestUpdate(RecordTile::class.java)
    }
}
