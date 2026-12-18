package app.dualaudio.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.ui.theme.TactileColors

@Composable
internal fun ListenTab(
    state: AudioCaptureState,
    listeners: List<Listener>,
    useFile: Boolean,
    phoneSession: Boolean,
    waitingName: String?,
    timing: TimingTarget,
    savedTimingFor: String?,
    missingPermissions: String,
    actions: DualAudioActions,
    onStart: () -> Unit,
    onChangeSource: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenPhones: () -> Unit,
    onOpenSleep: () -> Unit,
    onDim: () -> Unit
) {
    if (phoneSession) {
        TabLayout(bottom = { PrimaryButton("Stop", actions.stop, icon = AppIcons.Stop, stop = true) }) {
            Headline("You're using two phones", "Stop that first if you want to listen together on this phone.")
            ActionRow(AppIcons.Phone, "Open Two phones", "See the code, volume and who is listening", onClick = onOpenPhones)
        }
        return
    }

    val ready = listeners.size >= 2
    TabLayout(
        bottom = {
            when {
                state.isRunning -> PrimaryButton("Stop", actions.stop, icon = AppIcons.Stop, stop = true)
                ready -> {
                    if (!useFile) ScreenSharingHint()
                    PrimaryButton(if (useFile) "Choose a file and start" else "Start listening", onStart, icon = AppIcons.Play)
                }
                else -> {
                    PrimaryButton("Connect headphones", actions.openBluetoothSettings, icon = AppIcons.Add)
                    TextButton(onClick = onStart) {
                        Text(
                            text = "Start with what's connected",
                            style = MaterialTheme.typography.labelLarge,
                            color = TactileColors.InkMuted
                        )
                    }
                }
            }
        }
    ) {
        Headline(title = headline(state, listeners.size), body = explanation(state, listeners.size))

        // One problem at a time, the most urgent first.
        when {
            state.errorMessage != null -> Notice(state.errorMessage)
            missingPermissions.isNotEmpty() && !state.isRunning ->
                Notice("Dual Audio needs your OK for: $missingPermissions.", "Allow", actions.requestPermissions)
            waitingName != null && !ready -> Notice(
                "$waitingName is connected, but this phone plays to one Bluetooth pair at a time. " +
                    "Connect that pair to a second phone instead.",
                "Use two phones",
                onOpenPhones
            )
        }

        Column {
            val flow = rememberFlow(state.isRunning && !state.isLocalPaused && state.peakAmplitude > 0.01f)
            val rows = maxOf(listeners.size, 2)
            WireRow(isSource = true, isLast = false, TactileColors.Ink, flow, state.peakAmplitude) {
                SourceCard(state, useFile, onChangeSource, actions.togglePause, actions.seekTo)
            }
            repeat(rows) { index ->
                val listener = listeners.getOrNull(index)
                val color = listenerColor(index)
                WireRow(false, index == rows - 1, color, flow, state.peakAmplitude, connected = listener != null) {
                    if (listener != null) {
                        ListenerCard(
                            listener = listener,
                            color = color,
                            percent = state.volumeOf(listener.channel),
                            canTest = !state.isRunning,
                            onVolumeChange = { actions.setVolume(listener.channel, it) }
                        )
                    } else {
                        EmptyListenerCard(
                            title = if (index == 0) "First headphones" else "Second headphones",
                            body = "Plug in, or connect with Bluetooth",
                            onClick = actions.openBluetoothSettings
                        )
                    }
                }
            }
        }

        if (ready) {
            ActionRow(
                icon = AppIcons.Settings,
                title = "Match the timing",
                body = when {
                    timing.blockedReason != null -> "Not available right now"
                    savedTimingFor != null -> "Remembered for $savedTimingFor"
                    else -> "Use this if one side sounds late"
                },
                onClick = onOpenSync
            )
        } else if (!state.isRunning) {
            ActionRow(
                icon = AppIcons.Phone,
                title = "Use a second phone instead",
                body = "A friend scans a code and listens on their own phone",
                onClick = onOpenPhones
            )
        }

        if (state.isRunning) SessionExtras(state.sleepAtMs, onOpenSleep, onDim)
    }
}

/** Without this, Android's screen-sharing question looks alarming for a music app. */
@Composable
internal fun ScreenSharingHint() {
    Text(
        text = "Android asks to share your screen. Only sound is used.",
        style = MaterialTheme.typography.bodyMedium,
        color = TactileColors.InkMuted,
        textAlign = TextAlign.Center
    )
}

private fun headline(state: AudioCaptureState, count: Int): String = when {
    state.isRunning && state.statusMessage == AudioCaptureState.STATUS_IN_CALL -> "Paused for your call"
    state.isRunning && state.isLocalPaused -> "Paused"
    state.isRunning -> when (count) {
        0 -> "Playing on this phone"
        1 -> "Playing to one pair"
        2 -> "Playing to both of you"
        else -> "Playing to all $count of you"
    }
    count == 0 -> "Listen together"
    count == 1 -> "One more pair to go"
    count == 2 -> "Both pairs are ready"
    else -> "All $count pairs are ready"
}

private fun explanation(state: AudioCaptureState, count: Int): String = when {
    state.isRunning && state.statusMessage == AudioCaptureState.STATUS_IN_CALL -> "The music comes back when you hang up."
    state.isRunning && state.statusMessage == AudioCaptureState.STATUS_SILENT -> state.statusMessage
    state.isRunning && state.isLocalPaused -> "Press play to carry on."
    state.isRunning && count < 2 -> "Connect another pair and it joins in."
    state.isRunning -> "Each slider changes one person's volume."
    count == 0 -> "Connect two headphones and both of you hear the same thing."
    count == 1 -> "Connect the second headphones, wired or Bluetooth."
    else -> "Press start, then play something in any app."
}
