package com.linkedplayer.app.wear

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonDefaults
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The Linked Player Tile (swipe from the watch face): what's playing on the watch, play/pause and next
 * (they work without opening the app), and Shuffle favorites. The player keeps [TileState] up to
 * date and asks for a refresh when it changes.
 */
class LinkedTile : TileService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        // A button was tapped: act on the player (on its own thread), then the tile refreshes.
        when (requestParams.currentState.lastClickableId) {
            ID_TOGGLE -> main.post { WatchPlayerService.player?.let { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } } }
            ID_NEXT -> main.post { WatchPlayerService.player?.seekToNext() }
        }
        val device = requestParams.deviceConfiguration
        val s = TileState.snapshot
        val playing = if (requestParams.currentState.lastClickableId == ID_TOGGLE) !s.playing else s.playing

        val title = Text.Builder(this, if (s.hasSong) s.title else "Nothing playing")
            .setTypography(Typography.TYPOGRAPHY_TITLE3)
            .setColor(argb(0xFFFFFFFF.toInt()))
            .setMaxLines(1)
            .build()
        val artist = Text.Builder(this, if (s.hasSong) s.artist else "Shuffle your favorites")
            .setTypography(Typography.TYPOGRAPHY_CAPTION1)
            .setColor(argb(0xB3FFFFFF.toInt()))
            .setMaxLines(1)
            .build()
        val content = LayoutElementBuilders.Column.Builder()
            .addContent(title)
            .addContent(artist)
        if (s.hasSong) {
            content.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(8f)).build())
            content.addContent(
                LayoutElementBuilders.Row.Builder()
                    .addContent(
                        Button.Builder(this, load(ID_TOGGLE))
                            .setIconContent(if (playing) RES_PAUSE else RES_PLAY)
                            .setContentDescription(if (playing) "Pause" else "Play")
                            .setButtonColors(ButtonDefaults.PRIMARY_COLORS)
                            .build()
                    )
                    .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(8f)).build())
                    .addContent(
                        Button.Builder(this, load(ID_NEXT))
                            .setIconContent(RES_NEXT)
                            .setContentDescription("Next")
                            .setButtonColors(ButtonDefaults.SECONDARY_COLORS)
                            .build()
                    )
                    .build()
            )
        }
        val layout = PrimaryLayout.Builder(device)
            .setPrimaryLabelTextContent(
                Text.Builder(this, "Linked").setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(argb(WEAR_ACCENT)).build()
            )
            .setContent(content.build())
            .setPrimaryChipContent(CompactChip.Builder(this, "Shuffle favorites", open("shuffleFavorites"), device).build())
            .build()

        // Show the result of a tap a moment later, once the player has acted.
        if (requestParams.currentState.lastClickableId.isNotEmpty()) main.postDelayed({ requestRefresh(this) }, 800)

        return Futures.immediateFuture(
            TileBuilders.Tile.Builder()
                .setResourcesVersion(RES_VERSION)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
                .build()
        )
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> {
        fun image(res: Int) = ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build())
            .build()
        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion(RES_VERSION)
                .addIdToImageMapping(RES_PLAY, image(R.drawable.ic_t_play))
                .addIdToImageMapping(RES_PAUSE, image(R.drawable.ic_t_pause))
                .addIdToImageMapping(RES_NEXT, image(R.drawable.ic_t_next))
                .build()
        )
    }

    /** A tap that reloads the tile, telling [onTileRequest] which button it was. */
    private fun load(id: String) = ModifiersBuilders.Clickable.Builder()
        .setId(id)
        .setOnClick(ActionBuilders.LoadAction.Builder().build())
        .build()

    /** A tap that opens the app on [screen] (see WearActivity.EXTRA_OPEN). */
    private fun open(screen: String) = ModifiersBuilders.Clickable.Builder()
        .setId("open_$screen")
        .setOnClick(
            ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(
                    ActionBuilders.AndroidActivity.Builder()
                        .setPackageName(packageName)
                        .setClassName(WearActivity::class.java.name)
                        .addKeyToExtraMapping(WearActivity.EXTRA_OPEN, ActionBuilders.AndroidStringExtra.Builder().setValue(screen).build())
                        .build()
                )
                .build()
        )
        .build()

    companion object {
        private const val RES_VERSION = "1"
        private const val RES_PLAY = "play"
        private const val RES_PAUSE = "pause"
        private const val RES_NEXT = "next"
        private const val ID_TOGGLE = "toggle"
        private const val ID_NEXT = "next"
        private const val WEAR_ACCENT = 0xFFB48CFF.toInt()

        fun requestRefresh(context: Context) {
            runCatching { getUpdater(context).requestUpdate(LinkedTile::class.java) }
        }
    }
}

/** What the tile shows, kept by the watch player (read from the tile's own thread). */
object TileState {
    class Snapshot(val hasSong: Boolean, val title: String, val artist: String, val playing: Boolean)

    @Volatile var snapshot = Snapshot(false, "", "", false)
        private set

    fun update(context: Context, player: Player?) {
        val item = player?.currentMediaItem
        val next = Snapshot(
            item != null,
            item?.mediaMetadata?.title?.toString().orEmpty(),
            item?.mediaMetadata?.artist?.toString().orEmpty(),
            player?.isPlaying == true,
        )
        val old = snapshot
        snapshot = next
        if (old.hasSong != next.hasSong || old.title != next.title || old.playing != next.playing) LinkedTile.requestRefresh(context)
    }
}
