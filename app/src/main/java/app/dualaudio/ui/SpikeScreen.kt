package app.dualaudio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.OutputDevices
import app.dualaudio.audio.OutputKind
import app.dualaudio.audio.SpikePlayer
import app.dualaudio.audio.TrackStatus
import kotlinx.coroutines.delay

private enum class TestMode(val displayName: String) {
    NONE("None"),
    WIRED("Wired Only"),
    BLUETOOTH("Bluetooth Only"),
    BOTH("Both Concurrently")
}

@Composable
fun SpikeScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
    val player = remember { SpikePlayer() }

    var devices by remember { mutableStateOf(OutputDevices.list(audioManager)) }
    var currentMode by remember { mutableStateOf(TestMode.NONE) }
    var lastExecutedTest by remember { mutableStateOf(TestMode.NONE) }
    var trackStatuses by remember { mutableStateOf(emptyList<TrackStatus>()) }
    var earSelection by remember { mutableStateOf<EarResult?>(null) }

    // Dynamically listen for audio jack plug/unplug or Bluetooth connect/disconnect events
    DisposableEffect(audioManager) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                devices = OutputDevices.list(audioManager)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                devices = OutputDevices.list(audioManager)
            }
        }

        audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

        onDispose {
            audioManager.unregisterAudioDeviceCallback(callback)
            player.stop()
        }
    }

    // Periodically poll AudioTrack routing while playing
    LaunchedEffect(currentMode) {
        while (currentMode != TestMode.NONE) {
            trackStatuses = player.getStatuses()
            delay(400)
        }
    }

    val wiredDevice = OutputDevices.firstWired(devices)
    val bluetoothDevice = OutputDevices.firstBluetooth(devices)

    fun executeTest(mode: TestMode) {
        player.stop()
        when (mode) {
            TestMode.WIRED -> player.start(wiredDevice?.info, null)
            TestMode.BLUETOOTH -> player.start(null, bluetoothDevice?.info)
            TestMode.BOTH -> player.start(wiredDevice?.info, bluetoothDevice?.info)
            TestMode.NONE -> Unit
        }
        currentMode = mode
        if (mode != TestMode.NONE) {
            lastExecutedTest = mode
            earSelection = null
            trackStatuses = emptyList()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Column {
                Text(
                    text = "DualAudio · Feasibility Spike",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Verify dual simultaneous audio routing across wired and Bluetooth outputs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "⚠️ Ear Safety: Start with low media volume and do not place earbuds directly in your ear during first start.",
                        modifier = Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        // Section 1: Detected Devices
        item {
            SectionHeader(title = "1. Connected Audio Outputs (${devices.size})")
        }

        items(devices, key = { it.id }) { dev ->
            DeviceItemCard(device = dev)
        }

        // Section 2: Selected Test Targets
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "2. Selected Endpoints for Spike",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "🎧 Wired: " + (wiredDevice?.label ?: "❌ None detected (Plug in 3.5mm headphones)"),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "📶 Bluetooth: " + (bluetoothDevice?.label ?: "❌ None detected (Pair Bluetooth speaker/earbuds)"),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // Section 3: Playback Controls
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "3. Run Audio Routing Tests",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { executeTest(TestMode.WIRED) },
                        enabled = wiredDevice != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("1. Test Wired\n(440Hz Hum)", fontSize = 12.sp, lineHeight = 14.sp)
                    }

                    Button(
                        onClick = { executeTest(TestMode.BLUETOOTH) },
                        enabled = bluetoothDevice != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("2. Test BT\n(880Hz Beep)", fontSize = 12.sp, lineHeight = 14.sp)
                    }
                }

                Button(
                    onClick = { executeTest(TestMode.BOTH) },
                    enabled = wiredDevice != null && bluetoothDevice != null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("3. Test BOTH Concurrently (Crucial)", fontWeight = FontWeight.Bold)
                }

                if (currentMode != TestMode.NONE) {
                    OutlinedButton(
                        onClick = { executeTest(TestMode.NONE) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("⏹ Stop Playback (Active: ${currentMode.displayName})")
                    }
                }
            }
        }

        // Section 4: Live HAL Routing Report
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(title = "4. Driver Routing Telemetry (Last: ${lastExecutedTest.displayName})")
                if (trackStatuses.isEmpty()) {
                    Text(
                        text = "No track currently playing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    trackStatuses.forEach { st ->
                        StatusTelemetryCard(status = st)
                    }
                }
            }
        }

        // Section 5: User Perception Verification
        if (lastExecutedTest == TestMode.BOTH) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "5. Ear Verification: What did you hear?",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Hold one earbud to your ear with the speaker nearby.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        EarResult.entries.forEach { option ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { earSelection = option }
                                    .padding(vertical = 4.dp)
                            ) {
                                RadioButton(
                                    selected = earSelection == option,
                                    onClick = { earSelection = option }
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = option.label, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }

        // Section 6: Evaluated Verdict
        item {
            val verdict = spikeVerdict(
                bothTestRan = lastExecutedTest == TestMode.BOTH,
                statuses = trackStatuses,
                earResult = earSelection
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when {
                        verdict.title.startsWith("✅") -> MaterialTheme.colorScheme.primaryContainer
                        verdict.title.startsWith("❌") -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    }
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = verdict.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = verdict.explanation,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // Section 7: Shareable Diagnostic Report
        item {
            Button(
                onClick = {
                    val reportText = buildReport(
                        devices = devices,
                        statuses = trackStatuses,
                        lastTest = lastExecutedTest.displayName,
                        earResult = earSelection
                    )
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("DualAudio Spike Report", reportText))
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(context, "Diagnostic report copied to clipboard!", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("📋 Copy Diagnostic Report to Clipboard")
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
}

@Composable
private fun DeviceItemCard(device: OutputDevice) {
    val (typeTag, containerColor) = when (device.kind) {
        OutputKind.WIRED -> "🎧 WIRED" to MaterialTheme.colorScheme.tertiaryContainer
        OutputKind.BLUETOOTH -> "📶 BLUETOOTH" to MaterialTheme.colorScheme.primaryContainer
        OutputKind.OTHER -> "• OTHER" to MaterialTheme.colorScheme.surfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = typeTag,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ID: ${device.id}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = device.typeName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Product: ${device.productName}",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun StatusTelemetryCard(status: TrackStatus) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = status.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Target requested: ${status.requested} (ID ${status.requestedId})",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "setPreferredDevice accepted: ${if (status.preferredAccepted) "YES" else "NO"}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Active routedDevice: ${status.routed ?: "Pending..."} (ID ${status.routedId ?: "N/A"})",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = if (status.routedMatches) "✅ Driver routing matches requested device" else "❌ Driver routed to different device",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Underrun count (buffer starvation): ${status.underruns}",
                style = MaterialTheme.typography.bodySmall
            )
            status.error?.let { err ->
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Error: $err",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
