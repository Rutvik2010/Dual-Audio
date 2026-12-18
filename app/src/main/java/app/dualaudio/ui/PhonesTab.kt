package app.dualaudio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.WifiAudioBridgeClient
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.ui.theme.Mono
import app.dualaudio.ui.theme.TactileColors
import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter

@Composable
internal fun PhonesTab(
    state: AudioCaptureState,
    hostDevice: OutputDevice?,
    useFile: Boolean,
    sharing: Boolean,
    joined: Boolean,
    lastBridgeUrl: String,
    discoveredBridgeUrl: String?,
    actions: DualAudioActions,
    onStart: () -> Unit,
    onChangeSource: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenSleep: () -> Unit,
    onDim: () -> Unit
) {
    var wantsToJoin by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf(lastBridgeUrl) }
    var pin by rememberSaveable { mutableStateOf("") }

    when {
        sharing -> TabLayout(bottom = { PrimaryButton("Stop sharing", actions.stop, icon = AppIcons.Stop, stop = true) }) {
            SharingContent(state, hostDevice, useFile, actions, onOpenSync)
            SessionExtras(state.sleepAtMs, onOpenSleep, onDim)
        }

        joined -> TabLayout(bottom = { PrimaryButton("Leave", actions.stop, icon = AppIcons.Stop, stop = true) }) {
            Headline("Listening to another phone", state.statusMessage)
            Panel {
                TitleAndBody(deviceName(hostDevice, "This phone"), "Your volume")
                VolumeRow("Your", state.bluetoothVolumePercent, 100, TactileColors.Orange, actions.setPhoneVolume)
            }
            SessionExtras(state.sleepAtMs, onOpenSleep, onDim)
        }

        state.isRunning -> TabLayout(bottom = { PrimaryButton("Stop", actions.stop, icon = AppIcons.Stop, stop = true) }) {
            Headline("You're listening on this phone", "Stop that first to share with a second phone or join one.")
        }

        wantsToJoin -> TabLayout(
            bottom = {
                PrimaryButton(
                    text = "Join",
                    onClick = { actions.join(discoveredBridgeUrl ?: address.trim(), pin) },
                    icon = AppIcons.Headphones
                )
            }
        ) {
            ShareOrJoin(wantsToJoin = true, onChange = { wantsToJoin = it })
            if (state.errorMessage != null) Notice(state.errorMessage)
            JoinContent(
                discovered = discoveredBridgeUrl != null,
                address = address,
                onAddressChange = { input ->
                    // A pasted link carries the code: move it to its own field.
                    val linkPin = WifiAudioBridgeClient.parsePin(input)
                    if (linkPin != null) pin = linkPin
                    address = if (linkPin != null) input.substringBefore('?') else input
                },
                pin = pin,
                onPinChange = { input -> pin = input.filter(Char::isDigit).take(6) }
            )
        }

        else -> TabLayout(
            bottom = {
                if (!useFile) ScreenSharingHint()
                PrimaryButton(if (useFile) "Choose a file and share" else "Start sharing", onStart, icon = AppIcons.Play)
            }
        ) {
            ShareOrJoin(wantsToJoin = false, onChange = { wantsToJoin = it })
            if (state.errorMessage != null) Notice(state.errorMessage)
            Headline("Share with a second phone", "Good for two Bluetooth pairs. Your friend doesn't need this app.")
            Panel {
                TitleAndBody("1. Get on the same Wi-Fi", "No Wi-Fi? Turn on this phone's hotspot and connect the other phone to it.")
                TitleAndBody("2. Press start sharing", "A code appears on this screen.")
                TitleAndBody("3. Scan it with the other phone", "Its camera opens a page that plays your sound.")
            }
            SourceCard(state, useFile, onChangeSource, actions.togglePause, actions.seekTo)
        }
    }
}

@Composable
private fun ShareOrJoin(wantsToJoin: Boolean, onChange: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        listOf(false to "Share", true to "Join").forEachIndexed { index, (join, label) ->
            SegmentedButton(
                selected = wantsToJoin == join,
                onClick = { onChange(join) },
                shape = SegmentedButtonDefaults.itemShape(index, 2),
                icon = {},
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = TactileColors.Ink,
                    activeContentColor = TactileColors.OnInk,
                    activeBorderColor = TactileColors.Ink,
                    inactiveContainerColor = TactileColors.Surface,
                    inactiveContentColor = TactileColors.Ink,
                    inactiveBorderColor = TactileColors.BorderStrong
                ),
                label = { Text(label, style = MaterialTheme.typography.labelLarge) }
            )
        }
    }
}

@Composable
private fun SharingContent(
    state: AudioCaptureState,
    hostDevice: OutputDevice?,
    useFile: Boolean,
    actions: DualAudioActions,
    onOpenSync: () -> Unit
) {
    val link = state.bridgeUrl
    if (link == null) {
        Headline("No Wi-Fi found", null)
        Notice("Connect to Wi-Fi or turn on this phone's hotspot. Then stop, and start sharing again.")
        return
    }
    val count = state.bridgeClientCount
    Headline(
        title = when (count) {
            0 -> "Scan to listen"
            1 -> "1 phone is listening"
            else -> "$count phones are listening"
        },
        body = if (count == 0) "Point the other phone's camera at this code." else "Anyone else can scan the code to join."
    )
    if (state.errorMessage != null) Notice(state.errorMessage)

    val context = LocalContext.current
    Panel {
        QrCode(link, Modifier.align(Alignment.CenterHorizontally))
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WifiAudioBridgeClient.parsePin(link)?.let { pin ->
                Text("Code", style = MaterialTheme.typography.bodyMedium, color = TactileColors.InkMuted)
                Text(
                    text = "${pin.take(3)} ${pin.drop(3)}",
                    fontFamily = Mono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 30.sp,
                    color = TactileColors.Ink
                )
            }
            Text(
                text = link.substringBefore("/?pin=").removePrefix("http://"),
                style = MaterialTheme.typography.bodyMedium,
                color = TactileColors.InkMuted
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("Send link", { sendLink(context, link) }, Modifier.weight(1f))
            SecondaryButton("Copy link", { copyLink(context, link) }, Modifier.weight(1f))
        }
    }

    Column {
        val flow = rememberFlow(!state.isLocalPaused && state.peakAmplitude > 0.01f)
        WireRow(isSource = true, isLast = false, TactileColors.Ink, flow, state.peakAmplitude) {
            SourceCard(state, useFile, onChange = {}, actions.togglePause, actions.seekTo)
        }
        listOf(
            Listener(deviceName(hostDevice, "This phone"), "Playing here", null, Channel.PHONE),
            Listener("Other phone", if (count == 0) "Waiting for a scan" else "Connected", null, Channel.SECOND)
        ).forEachIndexed { index, listener ->
            val color = listenerColor(index)
            WireRow(false, index == 1, color, flow, state.peakAmplitude, connected = index == 0 || count > 0) {
                ListenerCard(listener, color, state.volumeOf(listener.channel), canTest = false) {
                    actions.setVolume(listener.channel, it)
                }
            }
        }
    }
    ActionRow(AppIcons.Settings, "Match the timing", "Use this if the other phone plays too early", onClick = onOpenSync)
}

private fun sendLink(context: Context, link: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
    context.startActivity(Intent.createChooser(send, "Send the link"))
}

private fun copyLink(context: Context, link: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText("Dual Audio link", link))
    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
}

@Composable
private fun JoinContent(
    discovered: Boolean,
    address: String,
    onAddressChange: (String) -> Unit,
    pin: String,
    onPinChange: (String) -> Unit
) {
    var typeAddress by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    Headline(
        title = if (discovered) "Found a phone nearby" else "Looking for a phone…",
        body = if (discovered) {
            "Type the 6-digit code shown on its screen."
        } else {
            "Press Start sharing on the other phone, and put both phones on the same Wi-Fi."
        }
    )
    Panel {
        OutlinedTextField(
            value = pin,
            onValueChange = onPinChange,
            singleLine = true,
            label = { Text("6-digit code") },
            textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = Mono, letterSpacing = 6.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth()
        )
        if (!discovered && typeAddress) {
            OutlinedTextField(
                value = address,
                onValueChange = onAddressChange,
                singleLine = true,
                label = { Text("Link from the other phone") },
                placeholder = { Text("http://192.168.1.5:8765") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            SecondaryButton(
                text = "Paste link",
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.primaryClip?.getItemAt(0)?.text?.let { onAddressChange(it.toString().trim()) }
                }
            )
        } else if (!discovered) {
            TextButton(onClick = { typeAddress = true }) {
                Text("Not found? Enter its link", style = MaterialTheme.typography.labelLarge, color = TactileColors.Orange)
            }
        }
    }
}

internal fun qrMatrix(text: String): BitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)

/** Always dark on white, also in dark mode, because many cameras can't read inverted codes. */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { qrMatrix(text) }
    Canvas(
        modifier = modifier
            .widthIn(max = 260.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .semantics { contentDescription = "QR code that opens the listening page" }
    ) {
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                // Slightly oversized squares, so no hairline gaps appear between them.
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}
