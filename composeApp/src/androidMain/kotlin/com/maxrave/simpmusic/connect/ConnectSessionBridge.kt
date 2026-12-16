package com.maxrave.simpmusic.connect

import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.maxrave.domain.data.model.connect.ConnectCommand
import com.maxrave.domain.data.model.connect.ConnectDevice
import com.maxrave.domain.repository.ConnectRepository
import com.maxrave.logger.Logger
import com.maxrave.media3.service.SessionPlayerOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.koin.mp.KoinPlatform.getKoin
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.connect_notification_on
import kotlin.time.Clock

private const val TAG = "ConnectSession"

/**
 * Puts the device of the Connect group that is playing into this phone's media session while the
 * phone itself plays nothing, so the notification and the lock screen show that device's track and
 * their buttons drive it, the way Spotify Connect does. The phone playing again gives the session
 * back to the local player.
 */
@OptIn(UnstableApi::class)
object ConnectSessionBridge {
    private var started = false

    /** Starts following the Connect state; once per process, from the main thread. */
    fun start() {
        if (started) return
        started = true
        val koin = getKoin()
        val handler = koin.get<ConnectPlaybackHandler>()
        val connect = koin.get<ConnectRepository>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val player = RemoteSessionPlayer(connect)
        scope.launch {
            // Only while the phone plays nothing itself: playing along in a group, the phone's own
            // player is what sounds here, and its session stays.
            combine(handler.remoteDevice, connect.state.map { it.followingId != null }.distinctUntilChanged()) { device, following ->
                device.takeUnless { following }
            }.collect { device ->
                if (device == null) {
                    if (SessionPlayerOverride.player.value != null) Logger.i(TAG, "Session back to the local player")
                    SessionPlayerOverride.set(null)
                } else {
                    val label = runCatching { getString(Res.string.connect_notification_on, device.name) }.getOrDefault(device.name)
                    player.show(device, label)
                    if (SessionPlayerOverride.player.value !== player) {
                        Logger.i(TAG, "Session shows ${device.name}")
                        SessionPlayerOverride.set(player)
                    }
                }
            }
        }
    }
}

/** The remote device as a Media3 player: its state comes from Connect, its commands go back there. */
@UnstableApi
private class RemoteSessionPlayer(
    private val connect: ConnectRepository,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var device: ConnectDevice? = null
    private var deviceLabel: String = ""

    fun show(
        device: ConnectDevice,
        label: String,
    ) {
        this.device = device
        deviceLabel = label
        invalidateState()
    }

    override fun getState(): State {
        val device = device
        val commands =
            Player.Commands
                .Builder()
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SHUFFLE_MODE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_METADATA,
                ).build()
        val track = device?.track
        if (device == null || track == null) {
            return State
                .Builder()
                .setAvailableCommands(commands)
                .setPlaybackState(Player.STATE_IDLE)
                .build()
        }
        val metadata =
            MediaMetadata
                .Builder()
                .setTitle(track.title)
                .setArtist(listOf(track.artist, deviceLabel).filter { it.isNotBlank() }.joinToString(" · "))
                .setAlbumTitle(deviceLabel)
                .setArtworkUri(track.thumbnail?.toUri())
                .build()
        val item =
            MediaItemData
                .Builder("connect:${device.id}:${track.videoId}")
                .setMediaItem(
                    MediaItem
                        .Builder()
                        .setMediaId(track.videoId)
                        .setMediaMetadata(metadata)
                        .build(),
                ).setMediaMetadata(metadata)
                .setDurationUs(if (device.durationMs > 0) device.durationMs * 1000 else androidx.media3.common.C.TIME_UNSET)
                .build()
        val reportedAt = Clock.System.now().toEpochMilliseconds()
        val position = device.positionNow(reportedAt)
        val moving = device.isPlaying && device.isAdvancing
        return State
            .Builder()
            .setAvailableCommands(commands)
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setPlayWhenReady(device.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackState(if (device.isPlaying && !device.isAdvancing) Player.STATE_BUFFERING else Player.STATE_READY)
            .setContentPositionMs(
                if (moving) PositionSupplier.getExtrapolating(position, 1f) else PositionSupplier.getConstant(position),
            ).setRepeatMode(
                when (device.repeat) {
                    1 -> Player.REPEAT_MODE_ALL
                    2 -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                },
            ).setShuffleModeEnabled(device.shuffle)
            .build()
    }

    private fun send(command: ConnectCommand): ListenableFuture<*> {
        device?.let { connect.sendCommand(it.id, command) }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = send(ConnectCommand.SetPlaying(playWhenReady))

    override fun handleStop(): ListenableFuture<*> = send(ConnectCommand.SetPlaying(false))

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> =
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> send(ConnectCommand.Next)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> send(ConnectCommand.Previous)
            else -> send(ConnectCommand.Seek(positionMs.coerceAtLeast(0L)))
        }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> = send(ConnectCommand.ToggleRepeat)

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> = send(ConnectCommand.ToggleShuffle)
}
