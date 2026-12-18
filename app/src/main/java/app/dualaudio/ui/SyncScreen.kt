package app.dualaudio.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.SpikePlayer
import app.dualaudio.data.GuidedSync
import app.dualaudio.data.MirrorRoute
import app.dualaudio.ui.theme.TactileColors
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MAX_DELAY_MS = 300

/** The two sides being lined up. A positive delay holds [second] back, a negative one [first]. */
internal data class TimingTarget(
    val firstName: String,
    val secondName: String,
    val first: OutputDevice?,
    val second: OutputDevice?,
    val minDelayMs: Int,
    val blockedReason: String?
) {
    fun startGuide() = GuidedSync(minDelayMs, MAX_DELAY_MS)

    companion object {
        private const val BLOCKED = "Your music app is playing straight to the wired pair, so that side can't wait. " +
            "Choose Bluetooth as the output in Android's volume panel to match the timing."

        fun of(
            route: MirrorRoute,
            wiredPlaysNatively: Boolean,
            wired: OutputDevice?,
            bluetooth1: OutputDevice?,
            bluetooth2: OutputDevice?
        ): TimingTarget = when (route) {
            MirrorRoute.WIFI_BRIDGE -> TimingTarget("This phone", "The other phone", null, null, 0, null)
            MirrorRoute.DUAL_BLUETOOTH -> TimingTarget(
                firstName = deviceName(bluetooth1, "First pair"),
                secondName = deviceName(bluetooth2, "Second pair"),
                first = bluetooth1,
                second = bluetooth2,
                minDelayMs = -MAX_DELAY_MS,
                blockedReason = null
            )
            else -> TimingTarget(
                firstName = deviceName(bluetooth1, "Bluetooth"),
                secondName = deviceName(wired, "Wired"),
                first = bluetooth1,
                second = wired,
                minDelayMs = 0,
                blockedReason = if (wiredPlaysNatively) BLOCKED else null
            )
        }
    }
}

@Composable
internal fun SyncScreen(
    target: TimingTarget,
    delayMs: Int,
    isRunning: Boolean,
    onDelayChanged: (Int) -> Unit,
    onBack: () -> Unit
) {
    var guided by remember { mutableStateOf<GuidedSync?>(null) }
    val player = remember { SpikePlayer() }
    val canGuide = !isRunning && target.first != null && target.second != null && target.blockedReason == null
    val step = guided.takeIf { canGuide }
    val clicking = step != null && !step.isDone

    DisposableEffect(player) { onDispose { player.stop() } }
    LaunchedEffect(clicking) {
        if (clicking) {
            player.startSyncPing(target.first?.info, target.second?.info, step.delayMs)
        } else {
            player.stop()
        }
    }
    LaunchedEffect(step) {
        if (step == null) return@LaunchedEffect
        if (step.isDone) onDelayChanged(step.delayMs) else player.updateSyncPingDelay(step.delayMs)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TactileColors.Background)
            // Keeps taps from reaching the tab underneath.
            .pointerInput(Unit) { detectTapGestures {} }
            .safeDrawingPadding()
    ) {
        IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 4.dp)) {
            Icon(AppIcons.Back, contentDescription = "Back", tint = TactileColors.Ink)
        }
        when {
            step == null -> TabLayout {
                Headline("Match the timing", "Wireless sound arrives a little late. Make the faster side wait until you hear both at once.")
                if (target.blockedReason != null) {
                    Notice(target.blockedReason)
                } else {
                    if (canGuide) GuideIntro(target) { guided = target.startGuide() }
                    ManualPanel(target, delayMs, onDelayChanged)
                }
            }
            step.isDone -> GuideResult(onFinish = onBack, onAgain = { guided = target.startGuide() })
            else -> GuideQuestion(target, step, onAnswer = { guided = it })
        }
    }
}

@Composable
private fun GuideIntro(target: TimingTarget, onStart: () -> Unit) {
    Panel {
        TitleAndBody(
            title = "Let your ears decide",
            body = "Put one earbud from each pair in your ears. You'll hear clicks. " +
                "Say which side clicks first, about ${target.startGuide().answersLeft} times."
        )
        PrimaryButton("Find it for me", onStart)
    }
}

@Composable
private fun GuideQuestion(target: TimingTarget, step: GuidedSync, onAnswer: (GuidedSync) -> Unit) {
    TabLayout(
        bottom = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(target.firstName, { onAnswer(step.heardFirst(secondDevice = false)) }, Modifier.weight(1f))
                PrimaryButton(target.secondName, { onAnswer(step.heardFirst(secondDevice = true)) }, Modifier.weight(1f), stop = true)
            }
            SecondaryButton(
                text = "They click together",
                onClick = { onAnswer(GuidedSync(step.delayMs, step.delayMs)) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        val left = step.answersLeft
        Headline("Which clicks first?", if (left == 1) "Last one." else "About $left more answers.")
        TwoBeats(apart = (step.high - step.low).toFloat() / (MAX_DELAY_MS - target.minDelayMs))
    }
}

@Composable
private fun GuideResult(onFinish: () -> Unit, onAgain: () -> Unit) {
    TabLayout(
        bottom = {
            PrimaryButton("Done", onFinish)
            SecondaryButton("Start again", onAgain, Modifier.fillMaxWidth())
        }
    ) {
        Headline("In step", "Saved. Now play some music. If one side still sounds late, come back and adjust it while you listen.")
        TwoBeats(apart = 0f)
    }
}

/** Two circles, one per listener, that slide together as the answers close in. */
@Composable
private fun TwoBeats(apart: Float) {
    val shown by animateFloatAsState(apart, spring(dampingRatio = 0.7f, stiffness = 120f), label = "apart")
    Canvas(modifier = Modifier.fillMaxWidth().height(240.dp)) {
        val radius = size.height * 0.3f
        val shift = shown * minOf(size.width / 2 - radius, radius * 1.4f)
        drawCircle(TactileColors.Ink, radius, Offset(center.x + shift, center.y))
        drawCircle(TactileColors.Orange.copy(alpha = 1f - shown.coerceIn(0f, 0.15f)), radius, Offset(center.x - shift, center.y))
    }
}

@Composable
private fun ManualPanel(target: TimingTarget, delayMs: Int, onDelayChanged: (Int) -> Unit) {
    val delay = delayMs.coerceIn(target.minDelayMs, MAX_DELAY_MS)
    val change = { value: Int -> onDelayChanged(value.coerceIn(target.minDelayMs, MAX_DELAY_MS)) }
    Panel {
        TitleAndBody(
            title = "Set it yourself",
            body = if (delay == 0) {
                "Nobody waits."
            } else {
                "${if (delay > 0) target.secondName else target.firstName} waits ${abs(delay)} ms."
            }
        )
        Slider(
            value = delay.toFloat(),
            onValueChange = { change(it.roundToInt()) },
            valueRange = target.minDelayMs.toFloat()..MAX_DELAY_MS.toFloat(),
            colors = sliderColors(TactileColors.Orange),
            modifier = Modifier.semantics { contentDescription = "Waiting time" }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(-10 to "−10", -1 to "−1", 1 to "+1", 10 to "+10").forEach { (step, label) ->
                SecondaryButton(label, { change(delay + step) }, Modifier.weight(1f))
            }
        }
        Text("Quick starts", style = MaterialTheme.typography.labelMedium, color = TactileColors.InkMuted)
        listOf(
            listOf(0 to "No wait", 40 to "Gaming buds"),
            listOf(120 to "Most Bluetooth", 180 to "Hi-res Bluetooth")
        ).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { (value, label) -> SecondaryButton(label, { change(value) }, Modifier.weight(1f)) }
            }
        }
    }
}
