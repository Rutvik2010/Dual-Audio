package app.dualaudio.ui

import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.dualaudio.audio.DeviceCapabilityReport
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.OutputDevices
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.CaptureMode
import app.dualaudio.data.MirrorRoute
import app.dualaudio.ui.theme.TactileColors
import kotlinx.coroutines.delay

private enum class Tab(val label: String, val icon: ImageVector) {
    LISTEN("Listen", AppIcons.Headphones),
    PHONES("Two phones", AppIcons.Phone),
    SETTINGS("Settings", AppIcons.Settings)
}

/** Everything the screens can ask the app to do. */
class DualAudioActions(
    val start: (useFile: Boolean, route: MirrorRoute) -> Unit,
    val join: (url: String, pin: String) -> Unit,
    val stop: () -> Unit,
    val togglePause: () -> Unit,
    val seekTo: (Long) -> Unit,
    val setDelay: (Int) -> Unit,
    val setPhoneVolume: (Int) -> Unit,
    val setSecondVolume: (Int) -> Unit,
    val setThirdVolume: (Int) -> Unit,
    val setSleepTimer: (minutes: Int) -> Unit,
    val setRouteOverride: (MirrorRoute?) -> Unit,
    val openBluetoothSettings: () -> Unit,
    val requestPermissions: () -> Unit,
    val allowBackground: () -> Unit,
    val openGuide: () -> Unit,
    val closeGuide: () -> Unit
) {
    internal fun setVolume(channel: Channel, percent: Int) = when (channel) {
        Channel.PHONE -> setPhoneVolume(percent)
        Channel.SECOND -> setSecondVolume(percent)
        Channel.THIRD -> setThirdVolume(percent)
    }
}

@Composable
fun DualAudioScreen(
    state: AudioCaptureState,
    connectedDevices: List<OutputDevice>,
    connectedA2dpNames: List<String>,
    routeOverride: MirrorRoute?,
    lastBridgeUrl: String,
    discoveredBridgeUrl: String?,
    capability: DeviceCapabilityReport,
    missingPermissions: String,
    backgroundAllowed: Boolean,
    savedTimingFor: String?,
    showGuide: Boolean,
    actions: DualAudioActions
) {
    val wired = OutputDevices.firstWired(connectedDevices)
    val (bluetooth1, bluetooth2) = OutputDevices.bluetoothPair(connectedDevices)

    val sharing = state.isRunning && state.mirrorRoute == MirrorRoute.WIFI_BRIDGE &&
        state.mode != CaptureMode.WIFI_RECEIVER
    val joined = state.mode == CaptureMode.WIFI_RECEIVER
    var tab by rememberSaveable { mutableStateOf(if (sharing || joined) Tab.PHONES else Tab.LISTEN) }
    var pickedFile by rememberSaveable { mutableStateOf(false) }
    val useFile = if (state.isRunning) state.mode == CaptureMode.LOCAL_FILE else pickedFile
    var showSource by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showSync by rememberSaveable { mutableStateOf(false) }
    var dimmed by remember { mutableStateOf(false) }

    val route = when {
        state.isRunning -> state.mirrorRoute
        tab == Tab.PHONES -> MirrorRoute.WIFI_BRIDGE
        else -> routeOverride
            ?: OutputDevices.automaticRoute(wired != null, OutputDevices.allBluetooth(connectedDevices).size)
    }
    // The music app plays Wired itself and we only feed Bluetooth: the volumes swap roles and Wired
    // cannot be held back.
    val wiredPlaysNatively = (route == MirrorRoute.BLUETOOTH_ONLY || route == MirrorRoute.WIRED_ONLY) &&
        !useFile && wired != null && bluetooth1 != null && !state.isBluetoothMain
    val listeners = listenersFor(route, wiredPlaysNatively, wired, bluetooth1, bluetooth2)
    val timing = TimingTarget.of(route, wiredPlaysNatively, wired, bluetooth1, bluetooth2)

    Box(modifier = Modifier.fillMaxSize().background(TactileColors.Background)) {
        Scaffold(
            // Screen readers must not reach the page that is covered up.
            modifier = if (showSync || dimmed) Modifier.clearAndSetSemantics {} else Modifier,
            containerColor = TactileColors.Background,
            bottomBar = { TabBar(tab, onSelect = { tab = it }) }
        ) { insets ->
            Box(modifier = Modifier.padding(insets).consumeWindowInsets(insets).imePadding()) {
                when (tab) {
                    Tab.LISTEN -> ListenTab(
                        state = state,
                        listeners = listeners,
                        useFile = useFile,
                        phoneSession = sharing || joined,
                        waitingName = waitingBluetoothName(connectedDevices, connectedA2dpNames),
                        timing = timing,
                        savedTimingFor = savedTimingFor,
                        missingPermissions = missingPermissions,
                        actions = actions,
                        onStart = { actions.start(useFile, route) },
                        onChangeSource = { showSource = true },
                        onOpenSync = { showSync = true },
                        onOpenPhones = { tab = Tab.PHONES },
                        onOpenSleep = { showSleep = true },
                        onDim = { dimmed = true }
                    )
                    Tab.PHONES -> PhonesTab(
                        state = state,
                        hostDevice = bluetooth1 ?: wired,
                        useFile = useFile,
                        sharing = sharing,
                        joined = joined,
                        lastBridgeUrl = lastBridgeUrl,
                        discoveredBridgeUrl = discoveredBridgeUrl,
                        actions = actions,
                        onStart = { actions.start(useFile, MirrorRoute.WIFI_BRIDGE) },
                        onChangeSource = { showSource = true },
                        onOpenSync = { showSync = true },
                        onOpenSleep = { showSleep = true },
                        onDim = { dimmed = true }
                    )
                    Tab.SETTINGS -> SettingsTab(
                        state = state,
                        capability = capability,
                        routeOverride = routeOverride,
                        missingPermissions = missingPermissions,
                        backgroundAllowed = backgroundAllowed,
                        actions = actions
                    )
                }
            }
        }

        if (showSync) {
            BackHandler { showSync = false }
            SyncScreen(
                target = timing,
                delayMs = state.wiredDelayMs,
                isRunning = state.isRunning,
                onDelayChanged = actions.setDelay,
                onBack = { showSync = false }
            )
        }
        if (showSource) {
            SourceSheet(
                useFile = pickedFile,
                onPick = { pickedFile = it; showSource = false },
                onDismiss = { showSource = false }
            )
        }
        if (showSleep) {
            SleepSheet(
                isSet = state.sleepAtMs != null,
                onPick = { actions.setSleepTimer(it); showSleep = false },
                onDismiss = { showSleep = false }
            )
        }
        if (dimmed) DimOverlay(onWake = { dimmed = false })
        if (showGuide) GuideDialog(onDismiss = actions.closeGuide)
    }
}

/** A Bluetooth headset that is connected but not playable, because the phone allows only one. */
private fun waitingBluetoothName(devices: List<OutputDevice>, connectedNames: List<String>): String? {
    val playable = OutputDevices.allBluetooth(devices)
    if (playable.size != 1 || connectedNames.size < 2) return null
    val active = playable.first().productName.trim().lowercase()
    return connectedNames.firstOrNull { it.trim().lowercase() != active } ?: connectedNames[1]
}

@Composable
private fun TabBar(current: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = TactileColors.Surface) {
        Tab.entries.forEach { item ->
            NavigationBarItem(
                selected = current == item,
                onClick = { onSelect(item) },
                icon = { Icon(item.icon, contentDescription = null) },
                label = { Text(item.label, style = MaterialTheme.typography.labelMedium) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = TactileColors.OrangeInk,
                    selectedTextColor = TactileColors.Ink,
                    indicatorColor = TactileColors.OrangeSoft,
                    unselectedIconColor = TactileColors.InkMuted,
                    unselectedTextColor = TactileColors.InkMuted
                )
            )
        }
    }
}

/** Scrolling content with the one main button always in reach at the bottom. */
@Composable
internal fun TabLayout(
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            content = content
        )
        if (bottom != null) {
            HorizontalDivider(color = TactileColors.Border)
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = bottom
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = TactileColors.Background,
        contentColor = TactileColors.Ink
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = TactileColors.Ink)
            content()
        }
    }
}

@Composable
private fun SourceSheet(useFile: Boolean, onPick: (useFile: Boolean) -> Unit, onDismiss: () -> Unit) {
    Sheet(title = "What do you want to hear?", onDismiss = onDismiss) {
        ActionRow(
            icon = AppIcons.Music,
            title = "Any app on this phone",
            body = "Spotify, YouTube, games. Some apps, such as Netflix, may block sharing.",
            action = if (useFile) null else "Chosen",
            onClick = { onPick(false) }
        )
        ActionRow(
            icon = AppIcons.Play,
            title = "A file on this phone",
            body = "Play an MP3, FLAC or other audio file, with pause and skip.",
            action = if (useFile) "Chosen" else null,
            onClick = { onPick(true) }
        )
    }
}

@Composable
private fun SleepSheet(isSet: Boolean, onPick: (minutes: Int) -> Unit, onDismiss: () -> Unit) {
    Sheet(title = "Stop playing after", onDismiss = onDismiss) {
        listOf(15, 30, 45, 60, 90).forEach { minutes ->
            SecondaryButton("$minutes minutes", { onPick(minutes) }, Modifier.fillMaxWidth())
        }
        if (isSet) PrimaryButton("Turn off the timer", { onPick(0) }, stop = true)
    }
}

/** Sleep timer and dim screen, shown while something is playing. */
@Composable
internal fun SessionExtras(sleepAtMs: Long?, onOpenSleep: () -> Unit, onDim: () -> Unit) {
    val minutesLeft by produceState<Long?>(null, sleepAtMs) {
        value = null
        while (sleepAtMs != null) {
            value = ((sleepAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 59_999) / 60_000
            delay(5_000)
        }
    }
    ActionRow(
        icon = AppIcons.Timer,
        title = "Sleep timer",
        body = minutesLeft?.let { "Stops in $it min" } ?: "Stops the music for you",
        action = if (sleepAtMs != null) "Change" else "Set",
        onClick = onOpenSleep
    )
    ActionRow(
        icon = AppIcons.Moon,
        title = "Dim the screen",
        body = "Black screen that ignores single taps. The music keeps playing.",
        onClick = onDim
    )
}

@Composable
private fun DimOverlay(onWake: () -> Unit) {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        fun setBrightness(value: Float) {
            window?.attributes = window.attributes.apply { screenBrightness = value }
        }
        val original = window?.attributes?.screenBrightness ?: -1f
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setBrightness(0.01f)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setBrightness(original)
        }
    }
    BackHandler(onBack = onWake)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .semantics { onClick(label = "Wake the screen") { onWake(); true } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onWake() }) },
        contentAlignment = Alignment.Center
    ) {
        Text("Double-tap to wake", style = MaterialTheme.typography.bodyLarge, color = Color(0xFF8A929C))
    }
}

@Composable
private fun GuideDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TactileColors.SurfaceElevated,
        titleContentColor = TactileColors.Ink,
        textContentColor = TactileColors.InkMuted,
        title = { Text("One phone, two listeners", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TitleAndBody("1. Connect both headphones", "One wired and one Bluetooth pair is the easiest. Two Bluetooth pairs work on some phones.")
                TitleAndBody("2. Press start", "Android asks about sharing your screen. Dual Audio only uses the sound, never the picture.")
                TitleAndBody("3. Play anything", "Each person gets their own volume. If one side sounds late, use Match the timing.")
                TitleAndBody("Only one pair connects?", "Open Two phones. A friend scans a code and listens on their own phone.")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it", style = MaterialTheme.typography.labelLarge, color = TactileColors.Orange)
            }
        }
    )
}
