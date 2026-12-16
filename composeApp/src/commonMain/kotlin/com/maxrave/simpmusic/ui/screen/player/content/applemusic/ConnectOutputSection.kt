package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.model.connect.ConnectDevice
import com.maxrave.domain.repository.ConnectRepository
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.connect.ConnectPlaybackHandler
import com.maxrave.simpmusic.expect.ui.CalibrationOutcome
import com.maxrave.simpmusic.expect.ui.rememberDelayCalibration
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.SurfaceDarkColors
import com.maxrave.simpmusic.ui.icon.Add
import com.maxrave.simpmusic.ui.icon.Computer
import com.maxrave.simpmusic.ui.icon.GraphicEq
import com.maxrave.simpmusic.ui.icon.Remove
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.connect_calibrate
import simpmusic.composeapp.generated.resources.connect_calibrate_done
import simpmusic.composeapp.generated.resources.connect_calibrate_hint
import simpmusic.composeapp.generated.resources.connect_calibrate_no_permission
import simpmusic.composeapp.generated.resources.connect_calibrate_not_playing
import simpmusic.composeapp.generated.resources.connect_calibrate_unsure
import simpmusic.composeapp.generated.resources.connect_calibrating
import simpmusic.composeapp.generated.resources.connect_delay
import simpmusic.composeapp.generated.resources.connect_group_leader
import simpmusic.composeapp.generated.resources.connect_group_member
import simpmusic.composeapp.generated.resources.connect_mode_multi
import simpmusic.composeapp.generated.resources.connect_mode_transfer
import simpmusic.composeapp.generated.resources.connect_output_playing
import simpmusic.composeapp.generated.resources.connect_this_device

private const val DELAY_STEP_MS = 10L
private const val DELAY_LIMIT_MS = 2_000L

/**
 * The SimpMusic Connect part of the output sheet: a choice between moving playback to one device
 * (Spotify's way) and playing on several at once, each with its own delay to line the rooms up.
 */
@Composable
internal fun ColumnConnectOutputs(
    colors: SurfaceDarkColors,
    beforePick: () -> Unit,
    closeSheet: () -> Unit,
) {
    val connect = koinInject<ConnectRepository>()
    val connectPlayback = koinInject<ConnectPlaybackHandler>()
    val state by connect.state.collectAsStateWithLifecycle()
    val remoteDevice by connectPlayback.remoteDevice.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    ModeSelector(
        multi = state.multiMode,
        colors = colors,
        onChange = { multi -> scope.launch { connect.setMultiMode(multi) } },
    )
    if (!state.multiMode) {
        state.devices.forEach { device ->
            val selected = remoteDevice?.id == device.id
            ConnectRow(
                icon = device.icon(),
                name = device.name,
                status =
                    when {
                        selected -> stringResource(Res.string.connect_output_playing)
                        device.track != null -> device.track?.let { "${it.title} · ${it.artist}" }
                        else -> null
                    },
                colors = colors,
                checked = if (selected) true else null,
                onClick = {
                    beforePick()
                    connectPlayback.playOn(device.id)
                    closeSheet()
                },
            )
        }
        return
    }

    // The device everyone plays along with: the one playing, which may be this one.
    val leaderId = state.followingId ?: remoteDevice?.id ?: state.selfId
    val leaderDevice = state.devices.firstOrNull { it.id == leaderId }
    val members: List<String> = if (leaderId == state.selfId) state.followers else leaderDevice?.followers.orEmpty()
    val selfInGroup = leaderId == state.selfId || state.selfId in members

    val entries =
        buildList {
            add(Entry(state.selfId, state.selfName.ifBlank { "SimpMusic" }, selfIcon(), state.selfDelayMs))
            state.devices.filter { it.followingId == null || it.followingId == leaderId }.forEach {
                add(Entry(it.id, it.name, it.icon(), it.delayMs))
            }
        }.sortedByDescending { it.id == leaderId }

    entries.forEach { entry ->
        val isLeader = entry.id == leaderId
        val inGroup = isLeader || entry.id in members
        Column {
            ConnectRow(
                icon = entry.icon,
                name = if (entry.id == state.selfId) "${entry.name} · ${stringResource(Res.string.connect_this_device)}" else entry.name,
                status =
                    when {
                        isLeader -> stringResource(Res.string.connect_group_leader)
                        inGroup -> stringResource(Res.string.connect_group_member)
                        else -> null
                    },
                colors = colors,
                checked = inGroup,
                enabled = !isLeader,
                onClick = { connect.setGroupMember(leaderId, entry.id, !inGroup) },
            )
            AnimatedVisibility(visible = inGroup && members.isNotEmpty()) {
                DelayStepper(
                    valueMs = entry.delayMs,
                    colors = colors,
                    onChange = { connect.setDelay(entry.id, it) },
                )
            }
        }
    }
    if (selfInGroup && members.isNotEmpty()) {
        CalibrationRow(colors = colors, selfDelayMs = state.selfDelayMs, onDelay = { connect.setDelay(state.selfId, it) })
    }
}

@Composable
private fun ModeSelector(
    multi: Boolean,
    colors: SurfaceDarkColors,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.content.copy(alpha = 0.08f))
                .padding(3.dp),
    ) {
        listOf(false to Res.string.connect_mode_transfer, true to Res.string.connect_mode_multi).forEach { (value, label) ->
            val selected = value == multi
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(32.dp)
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) colors.content.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { if (!selected) onChange(value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(label),
                    style = typo().labelSmall,
                    color = if (selected) colors.content else colors.subtitle,
                    maxLines = 1,
                )
            }
        }
    }
}

// The output rows' metrics (48dp icon box, labelSmall over bodySmall), with a checkbox where the
// other rows have their tick.
@Composable
private fun ConnectRow(
    icon: ImageVector,
    name: String,
    status: String?,
    colors: SurfaceDarkColors,
    checked: Boolean?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(imageVector = icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
            Text(text = name, style = typo().labelSmall, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (status != null) {
                Text(text = status, style = typo().bodySmall, color = colors.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (checked != null) {
            Checkbox(
                checked = checked,
                // The whole row takes the tap.
                onCheckedChange = null,
                enabled = enabled,
                colors =
                    CheckboxDefaults.colors(
                        checkedColor = colors.content,
                        uncheckedColor = colors.subtitle,
                        checkmarkColor = Color.Black,
                        disabledCheckedColor = colors.content.copy(alpha = 0.5f),
                    ),
            )
        }
    }
}

/** "− 120 ms +": ten milliseconds a tap, faster the longer a button is held. */
@Composable
private fun DelayStepper(
    valueMs: Long,
    colors: SurfaceDarkColors,
    onChange: (Long) -> Unit,
) {
    // The value shown runs ahead of the device's own report while a button is held.
    var shown by remember { mutableStateOf<Long?>(null) }
    val current = shown ?: valueMs
    val latest by rememberUpdatedState(current)
    val change by rememberUpdatedState(onChange)
    val scope = rememberCoroutineScope()
    var repeat by remember { mutableStateOf<Job?>(null) }

    fun step(sign: Int) {
        val next = (latest + sign * DELAY_STEP_MS).coerceIn(-DELAY_LIMIT_MS, DELAY_LIMIT_MS)
        shown = next
        change(next)
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 78.dp, end = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = stringResource(Res.string.connect_delay), style = typo().bodySmall, color = colors.subtitle)
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(-1 to SimpIcons.Remove, 1 to SimpIcons.Add).forEachIndexed { index, (sign, icon) ->
                if (index == 1) {
                    Text(
                        text = "${if (current > 0) "+" else ""}$current ms",
                        style = typo().labelSmall,
                        color = colors.content,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(84.dp),
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(colors.content.copy(alpha = 0.10f))
                            .pointerInput(sign) {
                                detectTapGestures(
                                    onPress = {
                                        step(sign)
                                        repeat =
                                            scope.launch {
                                                delay(400)
                                                var gap = 120L
                                                var steps = 0
                                                while (true) {
                                                    step(sign)
                                                    steps++
                                                    if (steps % 8 == 0 && gap > 30) gap -= 30
                                                    delay(gap)
                                                }
                                            }
                                        tryAwaitRelease()
                                        repeat?.cancel()
                                        repeat = null
                                        // Let the device's report take over again once it has caught up.
                                        scope.launch {
                                            delay(1_500)
                                            if (repeat == null) shown = null
                                        }
                                    },
                                )
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(imageVector = icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** Android only: the phone listens to the other device and sets its own delay from what it hears. */
@Composable
private fun CalibrationRow(
    colors: SurfaceDarkColors,
    selfDelayMs: Long,
    onDelay: (Long) -> Unit,
) {
    val calibration = rememberDelayCalibration() ?: return
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<CalibrationOutcome?>(null) }
    var applied by remember { mutableStateOf<Long?>(null) }
    val delayNow by rememberUpdatedState(selfDelayMs)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clickable(enabled = !running) {
                    running = true
                    outcome = null
                    scope.launch {
                        val result = runCatching { calibration.measure() }.getOrDefault(CalibrationOutcome.Unsure)
                        if (result is CalibrationOutcome.Lag) {
                            val next =
                                ((delayNow + result.ms) / DELAY_STEP_MS * DELAY_STEP_MS).coerceIn(-DELAY_LIMIT_MS, DELAY_LIMIT_MS)
                            onDelay(next)
                            applied = next
                        }
                        outcome = result
                        running = false
                    }
                }.padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (running) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), color = colors.content, strokeWidth = 2.dp)
            } else {
                Icon(imageVector = SimpIcons.GraphicEq, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
            }
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp).alpha(if (running) 0.7f else 1f)) {
            Text(
                text = stringResource(if (running) Res.string.connect_calibrating else Res.string.connect_calibrate),
                style = typo().labelSmall,
                color = colors.content,
                maxLines = 1,
            )
            Text(
                text =
                    when (val o = outcome) {
                        is CalibrationOutcome.Lag -> stringResource(Res.string.connect_calibrate_done, (applied ?: 0L).toString())
                        CalibrationOutcome.NoPermission -> stringResource(Res.string.connect_calibrate_no_permission)
                        CalibrationOutcome.NotPlaying -> stringResource(Res.string.connect_calibrate_not_playing)
                        CalibrationOutcome.Unsure -> stringResource(Res.string.connect_calibrate_unsure)
                        null -> stringResource(Res.string.connect_calibrate_hint)
                    },
                style = typo().bodySmall,
                color = colors.subtitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private class Entry(
    val id: String,
    val name: String,
    val icon: ImageVector,
    val delayMs: Long,
)

private fun ConnectDevice.icon(): ImageVector = if (platform == "android" || platform == "ios") SimpIcons.Smartphone else SimpIcons.Computer

private fun selfIcon(): ImageVector =
    if (getPlatform() == Platform.Android || getPlatform() == Platform.iOS) SimpIcons.Smartphone else SimpIcons.Computer
