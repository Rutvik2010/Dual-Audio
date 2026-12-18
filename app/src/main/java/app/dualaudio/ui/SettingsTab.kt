package app.dualaudio.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.dualaudio.audio.DeviceCapabilityReport
import app.dualaudio.audio.OutputTrackTelemetry
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.MirrorRoute
import app.dualaudio.ui.theme.TactileColors

private class RouteChoice(val route: MirrorRoute?, val title: String, val body: String)

/** Routes that can be forced by hand. Sharing with a second phone has its own tab. */
private val ROUTE_CHOICES = listOf(
    RouteChoice(null, "Automatic", "Picks the best way for what you have connected"),
    RouteChoice(MirrorRoute.BLUETOOTH_ONLY, "Wired + Bluetooth", "Copies the sound to the pair your music app isn't using"),
    RouteChoice(MirrorRoute.BOTH_OUTPUTS, "Wired + Bluetooth, direct", "Dual Audio plays to both itself. Try this if one side stays silent"),
    RouteChoice(MirrorRoute.DUAL_BLUETOOTH, "Two Bluetooth pairs", "Only on phones that can play to both"),
    RouteChoice(MirrorRoute.TRIPLE_OUTPUT, "Three headphones", "One wired and two Bluetooth pairs")
)

@Composable
internal fun SettingsTab(
    state: AudioCaptureState,
    capability: DeviceCapabilityReport,
    routeOverride: MirrorRoute?,
    missingPermissions: String,
    backgroundAllowed: Boolean,
    actions: DualAudioActions
) {
    var showRoutes by remember { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    val stopButton: @Composable ColumnScope.() -> Unit = {
        PrimaryButton("Stop", actions.stop, icon = AppIcons.Stop, stop = true)
    }

    TabLayout(bottom = if (state.isRunning) stopButton else null) {
        Headline("Settings", null)

        ActionRow(AppIcons.Headphones, capability.headline, capability.details)
        ActionRow(
            icon = AppIcons.Moon,
            title = "Keep playing with the screen off",
            body = if (backgroundAllowed) {
                "Allowed. Android won't stop the music to save battery."
            } else {
                "Android may stop the music to save battery."
            },
            action = if (backgroundAllowed) null else "Allow",
            onClick = if (backgroundAllowed) null else actions.allowBackground
        )
        ActionRow(
            icon = AppIcons.Settings,
            title = "Permissions",
            body = if (missingPermissions.isEmpty()) "All allowed." else "Still needed: $missingPermissions.",
            action = if (missingPermissions.isEmpty()) null else "Allow",
            onClick = if (missingPermissions.isEmpty()) null else actions.requestPermissions
        )
        ActionRow(
            icon = AppIcons.Volume,
            title = "Where the sound goes",
            body = if (state.isRunning) {
                "Stop playing to change this."
            } else {
                ROUTE_CHOICES.firstOrNull { it.route == routeOverride }?.title ?: "Automatic"
            },
            onClick = if (state.isRunning) null else ({ showRoutes = true })
        )
        ActionRow(AppIcons.Play, "How it works", "The quick start guide", onClick = actions.openGuide)
        ActionRow(
            icon = AppIcons.Phone,
            title = "Technical details",
            body = "Dual Audio $version",
            action = if (showDetails) "Hide" else "Show",
            onClick = { showDetails = !showDetails }
        )
        if (showDetails) TechnicalDetails(state, capability)
    }

    if (showRoutes) {
        Sheet(title = "Where the sound goes", onDismiss = { showRoutes = false }) {
            ROUTE_CHOICES.forEach { choice ->
                ActionRow(
                    icon = AppIcons.Volume,
                    title = choice.title,
                    body = choice.body,
                    action = if (choice.route == routeOverride) "Chosen" else null,
                    onClick = { actions.setRouteOverride(choice.route); showRoutes = false }
                )
            }
        }
    }
}

@Composable
private fun TechnicalDetails(state: AudioCaptureState, capability: DeviceCapabilityReport) {
    Panel {
        Detail("Bluetooth LE Audio: ${yesNo(capability.leAudioSupported)}. Auracast: ${yesNo(capability.auracastSupported)}.")
        if (state.isRunning) {
            Detail("${state.mirrorRoute.name}, ${state.wiredDelayMs} ms, ${state.totalBytesProcessed / 1024} KB at 48 kHz")
            listOfNotNull(state.wiredTelemetry, state.bluetoothTelemetry, state.thirdTelemetry).forEach { Detail(describe(it)) }
        } else {
            Detail("Start playing to see each output.")
        }
    }
}

private fun yesNo(value: Boolean) = if (value) "yes" else "no"

private fun describe(track: OutputTrackTelemetry): String =
    "${track.label}: ${track.routedName ?: track.targetName}, ${track.bytesWritten / 1024} KB, " +
        "${track.volumePercent}%, ${track.delayMs} ms, ${track.underruns} gaps" +
        track.lastError?.let { ", $it" }.orEmpty()

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = TactileColors.InkMuted)
}
