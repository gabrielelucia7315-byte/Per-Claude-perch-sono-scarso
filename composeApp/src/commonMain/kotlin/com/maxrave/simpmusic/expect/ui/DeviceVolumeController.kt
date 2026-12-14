package com.maxrave.simpmusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.simpmusic.connect.ConnectPlaybackHandler
import com.maxrave.simpmusic.connect.UI_PLAYER_HANDLER
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.core.qualifier.named
import kotlin.time.Clock

/**
 * Handle onto the OS-level media volume (Android's `STREAM_MUSIC`). Distinct from the app's own
 * playback volume ([com.maxrave.domain.mediaservice.handler.ControlState.volume]) — this is the
 * device slider, used by the Apple Music Now Playing style's volume row.
 */
interface DeviceVolumeController {
    /** Current device volume as a 0f..1f fraction. Read during composition to observe changes. */
    val volumeFraction: Float

    fun setVolumeFraction(fraction: Float)
}

/**
 * This device's own volume control, or null where there is none to control (Desktop routes audio
 * through the OS mixer directly).
 */
@Composable
expect fun rememberLocalDeviceVolumeController(): DeviceVolumeController?

/** How long the slider keeps the value the finger set before trusting the playing device again. */
private const val REMOTE_HOLD_MS = 1500L

/** At most one volume command a this often while the finger drags; the last value always goes. */
private const val REMOTE_SEND_INTERVAL_MS = 120L

/**
 * The volume the player's slider should move: this device's, or — while another device of the
 * Connect group is the one playing — that device's, so the slider here turns it up or down and
 * follows a change made over there.
 */
@Composable
fun rememberDeviceVolumeController(): DeviceVolumeController? {
    val local = rememberLocalDeviceVolumeController()
    val handler = koinInject<MediaPlayerHandler>(named(UI_PLAYER_HANDLER))
    val connect = handler as? ConnectPlaybackHandler ?: return local
    val remote by connect.remoteDevice.collectAsState()
    if (remote == null) return local

    val controlState by connect.controlState.collectAsState()
    val scope = rememberCoroutineScope()
    var held by remember(remote?.id) { mutableStateOf<Float?>(null) }
    var heldAt by remember(remote?.id) { mutableLongStateOf(0L) }
    val sender = remember(remote?.id) { RemoteVolumeSender(connect) }

    val now = Clock.System.now().toEpochMilliseconds()
    val shown = held?.takeIf { now - heldAt < REMOTE_HOLD_MS } ?: controlState.volume

    return object : DeviceVolumeController {
        override val volumeFraction: Float get() = shown.coerceIn(0f, 1f)

        override fun setVolumeFraction(fraction: Float) {
            val clamped = fraction.coerceIn(0f, 1f)
            held = clamped
            heldAt = Clock.System.now().toEpochMilliseconds()
            sender.send(clamped, scope)
            // Recompose once the hold has run out, so the slider settles on the device's value.
            scope.launch {
                delay(REMOTE_HOLD_MS)
                if (Clock.System.now().toEpochMilliseconds() - heldAt >= REMOTE_HOLD_MS) held = null
            }
        }
    }
}

/** Sends the remote volume without flooding the relay while a slider is dragged. */
private class RemoteVolumeSender(
    private val handler: MediaPlayerHandler,
) {
    private var lastSentAt = 0L
    private var pending: Job? = null
    private var latest = 0f

    fun send(
        volume: Float,
        scope: kotlinx.coroutines.CoroutineScope,
    ) {
        latest = volume
        val now = Clock.System.now().toEpochMilliseconds()
        val wait = REMOTE_SEND_INTERVAL_MS - (now - lastSentAt)
        if (wait <= 0) {
            pending?.cancel()
            pending = null
            lastSentAt = now
            scope.launch { handler.onPlayerEvent(PlayerEvent.UpdateVolume(volume)) }
        } else if (pending?.isActive != true) {
            pending =
                scope.launch {
                    delay(wait)
                    lastSentAt = Clock.System.now().toEpochMilliseconds()
                    handler.onPlayerEvent(PlayerEvent.UpdateVolume(latest))
                }
        }
    }
}
