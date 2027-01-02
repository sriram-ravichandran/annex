package app.annex.wear.tiles

import androidx.wear.tiles.TileService
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.protolayout.*
import app.annex.wear.AnnexApplication
import app.annex.wear.MainActivity
import app.annex.core.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.flow.first

abstract class AnnexTile : TileService() {
    protected val app get() = application as AnnexApplication
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected abstract val screen: String
    protected abstract suspend fun content(): List<String>
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> = scope.future {
        val open = ActionBuilders.LaunchAction.Builder().setAndroidActivity(ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName).setClassName(MainActivity::class.java.name)
            .addKeyToExtraMapping("screen",ActionBuilders.AndroidStringExtra.Builder().setValue(screen).build()).build()).build()
        val click = ModifiersBuilders.Modifiers.Builder().setClickable(ModifiersBuilders.Clickable.Builder().setId("annex-$screen").setOnClick(open).build()).build()
        val column = LayoutElementBuilders.Column.Builder()
        for(line in content().take(5)) column.addContent(LayoutElementBuilders.Text.Builder().setText(line.take(72))
            .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(DimensionBuilders.sp(14f)).setColor(ColorBuilders.argb(0xFFB8F268.toInt())).build()).build())
        val box = LayoutElementBuilders.Box.Builder().setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(click).addContent(column.build()).build()
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(box).build()
        TileBuilders.Tile.Builder().setResourcesVersion("1").setFreshnessIntervalMillis(300000)
            .setTileTimeline(TimelineBuilders.Timeline.Builder().addTimelineEntry(TimelineBuilders.TimelineEntry.Builder().setLayout(layout).build()).build()).build()
    }
    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> = Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion("1").build())
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
class MusicTile : AnnexTile() {
    override val screen = "music"
    override suspend fun content(): List<String> {
        val media = app.media.value
        return if(media.stale) listOf("ANNEX MUSIC","Player disconnected","Open music controls")
        else listOf("ANNEX MUSIC",media.player,media.title,media.artist,"Open music controls")
    }
}
class HealthTile : AnnexTile() {
    override val screen = "health"
    override suspend fun content(): List<String> {
        val latest = app.db.dao().latestMetric("heart_rate")?.let { WireJson.decodeFromString<Measurement>(it.json) }
        return if(latest == null) listOf("ANNEX HEALTH","No heart reading yet","Open health")
        else listOf("ANNEX HEALTH","Last heart rate: ${latest.value} bpm",java.time.Instant.parse(latest.endUtc).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d · HH:mm")),"Open health")
    }
}
