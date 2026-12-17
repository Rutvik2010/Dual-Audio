package app.dualaudio.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.SpikePlayer
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.MirrorRoute
import app.dualaudio.ui.theme.TactileColors
import kotlinx.coroutines.delay

/** Which volume control of the audio engine belongs to a listener. */
internal enum class Channel(val max: Int) {
    /** The phone's own media volume. */
    PHONE(100),
    SECOND(120),
    THIRD(120)
}

internal data class Listener(val name: String, val kind: String, val device: OutputDevice?, val channel: Channel)

/** The people listening on [route], in the order they are drawn. Missing headphones are left out. */
internal fun listenersFor(
    route: MirrorRoute,
    wiredPlaysNatively: Boolean,
    wired: OutputDevice?,
    bluetooth1: OutputDevice?,
    bluetooth2: OutputDevice?
): List<Listener> {
    fun bluetooth(device: OutputDevice?, channel: Channel) =
        device?.let { Listener(deviceName(it, "Bluetooth headphones"), "Bluetooth", it, channel) }

    fun plugged(channel: Channel) =
        wired?.let { Listener(deviceName(it, "Wired headphones"), "Plugged in", it, channel) }

    return when (route) {
        MirrorRoute.DUAL_BLUETOOTH -> listOfNotNull(
            bluetooth(bluetooth1, Channel.PHONE),
            bluetooth(bluetooth2, Channel.SECOND)
        )
        MirrorRoute.TRIPLE_OUTPUT -> listOfNotNull(
            bluetooth(bluetooth1, Channel.PHONE),
            plugged(Channel.SECOND),
            bluetooth(bluetooth2, Channel.THIRD)
        )
        else -> listOfNotNull(
            bluetooth(bluetooth1, if (wiredPlaysNatively) Channel.SECOND else Channel.PHONE),
            plugged(if (wiredPlaysNatively) Channel.PHONE else Channel.SECOND)
        )
    }
}

internal fun deviceName(device: OutputDevice?, fallback: String): String =
    device?.productName?.trim()?.takeIf { it.isNotEmpty() && it != "Default Audio Device" } ?: fallback

internal fun AudioCaptureState.volumeOf(channel: Channel): Int = when (channel) {
    Channel.PHONE -> bluetoothVolumePercent
    Channel.SECOND -> wiredVolumePercent
    Channel.THIRD -> thirdVolumePercent
}

@Composable
internal fun listenerColor(index: Int): Color =
    listOf(TactileColors.Orange, TactileColors.Ink, TactileColors.Green)[index % 3]

/** Moves from 0 to 1 over and over while sound is flowing, and stands still otherwise. */
@Composable
internal fun rememberFlow(flowing: Boolean): State<Float>? {
    if (!flowing) return null
    return rememberInfiniteTransition(label = "flow").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
        label = "flow"
    )
}

/**
 * The launcher icon as a layout: a wire leaves the sound source and branches to every listener.
 * Sound visibly travels along it while playing, and thickens with the music.
 */
@Composable
internal fun WireRow(
    isSource: Boolean,
    isLast: Boolean,
    color: Color,
    flow: State<Float>?,
    level: Float,
    connected: Boolean = true,
    content: @Composable () -> Unit
) {
    val animatedLevel by animateFloatAsState(level.coerceIn(0f, 1f), label = "level")
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawWire(isSource, isLast, color, flow?.value, animatedLevel, connected)
            }
            .padding(start = WIRE_WIDTH, bottom = if (isLast) 0.dp else 12.dp)
    ) {
        content()
    }
}

private val WIRE_WIDTH = 34.dp

private fun DrawScope.drawWire(
    isSource: Boolean,
    isLast: Boolean,
    color: Color,
    flow: Float?,
    level: Float,
    connected: Boolean
) {
    val x = 10.dp.toPx()
    val y = 36.dp.toPx()
    val bend = 14.dp.toPx()
    val trunk = Path()
    val branch = Path()
    if (isSource) {
        if (!isLast) {
            trunk.moveTo(x, y)
            trunk.lineTo(x, size.height)
        }
    } else {
        trunk.moveTo(x, 0f)
        trunk.lineTo(x, if (isLast) y - bend else size.height)
        branch.moveTo(x, y - bend)
        branch.quadraticTo(x, y, x + bend, y)
        branch.lineTo(WIRE_WIDTH.toPx(), y)
    }

    val width = 4.dp.toPx()
    val dash = if (connected) null else PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 7.dp.toPx()))
    val idleAlpha = if (flow == null) 1f else 0.28f
    drawPath(trunk, TactileColors.BorderStrong.copy(alpha = idleAlpha), style = Stroke(width, cap = StrokeCap.Round))
    drawPath(
        branch,
        (if (connected) color else TactileColors.BorderStrong).copy(alpha = if (connected) idleAlpha else 1f),
        style = Stroke(width, cap = StrokeCap.Round, pathEffect = dash)
    )
    if (flow != null) {
        val period = 22.dp.toPx()
        val pulse = Stroke(
            width = width * (1f + level),
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 14.dp.toPx()), -flow * period)
        )
        if (connected || !isLast) drawPath(trunk, TactileColors.Ink, style = pulse)
        if (connected) drawPath(branch, color, style = pulse)
    }
    if (isSource) {
        drawCircle(TactileColors.Ink, radius = 10.dp.toPx(), center = Offset(x, y))
        drawCircle(TactileColors.Background, radius = 6.dp.toPx(), center = Offset(x, y))
        drawCircle(TactileColors.Orange, radius = (3.dp.toPx()) * (1f + level * 0.6f), center = Offset(x, y))
    }
}

/** One listener: who they are, their own volume, and a test sound to tell the headphones apart. */
@Composable
internal fun ListenerCard(
    listener: Listener,
    color: Color,
    percent: Int,
    canTest: Boolean,
    onVolumeChange: (Int) -> Unit
) {
    Panel {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconBadge(AppIcons.Headphones, color)
            TitleAndBody(listener.name, listener.kind, Modifier.weight(1f))
            if (canTest && listener.device != null) TestSoundButton(listener.device)
        }
        VolumeRow(listener.name, percent, listener.channel.max, color, onVolumeChange)
    }
}

@Composable
private fun TestSoundButton(device: OutputDevice) {
    val player = remember { SpikePlayer() }
    var plays by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(player) { onDispose { player.stop() } }
    LaunchedEffect(plays) {
        if (plays == 0) return@LaunchedEffect
        playing = true
        player.start(null, device.info)
        delay(1_500)
        player.stop()
        playing = false
    }
    TextButton(onClick = { plays++ }) {
        Text(
            text = if (playing) "Beeping…" else "Test",
            style = MaterialTheme.typography.labelLarge,
            color = TactileColors.Orange
        )
    }
}

/** An empty place for a listener, drawn as an outline that is waiting to be filled. */
@Composable
internal fun EmptyListenerCard(title: String, body: String, onClick: () -> Unit) {
    val outline = TactileColors.BorderStrong
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = outline,
                    cornerRadius = CornerRadius(20.dp.toPx()),
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
                    )
                )
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconBadge(AppIcons.Add, TactileColors.InkMuted)
            TitleAndBody(title, body, Modifier.weight(1f))
        }
    }
}

/** What feeds the wire: other apps, or a file with its own player controls. */
@Composable
internal fun SourceCard(
    state: AudioCaptureState,
    useFile: Boolean,
    onChange: () -> Unit,
    onTogglePause: () -> Unit,
    onSeekTo: (Long) -> Unit
) {
    val playingFile = state.isRunning && useFile
    Panel {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TitleAndBody(
                title = when {
                    playingFile -> state.selectedLocalFileName ?: "Audio file"
                    useFile -> "A file on this phone"
                    else -> "Any app on this phone"
                },
                body = when {
                    playingFile -> null
                    useFile -> "You choose it when you press start"
                    else -> "Music, videos, podcasts"
                },
                modifier = Modifier.weight(1f)
            )
            when {
                playingFile -> PauseButton(state.isLocalPaused, onTogglePause)
                !state.isRunning -> TextButton(onClick = onChange) {
                    Text("Change", style = MaterialTheme.typography.labelLarge, color = TactileColors.Orange)
                }
            }
        }
        if (playingFile && state.localDurationMs > 0) {
            SeekRow(state.localPositionMs, state.localDurationMs, onSeekTo)
        }
    }
}

@Composable
private fun PauseButton(isPaused: Boolean, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = TactileColors.Orange,
            contentColor = TactileColors.OnOrange
        )
    ) {
        Icon(
            imageVector = if (isPaused) AppIcons.Play else AppIcons.Pause,
            contentDescription = if (isPaused) "Play" else "Pause"
        )
    }
}

@Composable
private fun SeekRow(positionMs: Long, durationMs: Long, onSeekTo: (Long) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val value = dragged ?: positionMs.coerceIn(0, durationMs).toFloat()
    Column {
        Slider(
            value = value,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                dragged?.let { onSeekTo(it.toLong()) }
                dragged = null
            },
            valueRange = 0f..durationMs.toFloat(),
            colors = sliderColors(TactileColors.Orange)
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(value.toLong(), durationMs).forEach { time ->
                Text(
                    text = formatTime(time),
                    style = MaterialTheme.typography.labelMedium,
                    color = TactileColors.InkMuted
                )
            }
        }
    }
}

internal fun formatTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
