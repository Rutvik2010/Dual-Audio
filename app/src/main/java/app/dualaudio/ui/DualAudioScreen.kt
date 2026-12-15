package app.dualaudio.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.media.AudioDeviceInfo
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dualaudio.audio.DeviceCapabilityReport
import app.dualaudio.audio.DualBtSupportStatus
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.OutputDevices
import app.dualaudio.audio.SpikePlayer
import app.dualaudio.audio.WifiAudioBridgeClient
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.CaptureMode
import app.dualaudio.data.MirrorRoute
import app.dualaudio.ui.theme.Mono
import app.dualaudio.ui.theme.TactileColors
import kotlin.math.max
import kotlin.math.roundToInt

private enum class SourceTab {
    SYSTEM,
    LOCAL_FILE,
    WIFI_RECEIVER
}

private enum class OutputMode(val title: String, val hint: String) {
    WIRED_BT("Wired + BT", "Wired + wireless"),
    DUAL_BT("Dual BT", "2× wireless"),
    TRIPLE("3 Devices", "Wired + 2× BT"),
    WIFI_BRIDGE("Wi-Fi Bridge", "2nd phone → BT 2")
}

/**
 * Mode-centric Dual Audio control screen styled as a tactile field-gear mixer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DualAudioScreen(
    captureState: AudioCaptureState,
    connectedDevices: List<OutputDevice>,
    connectedA2dpNames: List<String> = emptyList(),
    initialMirrorRoute: MirrorRoute = MirrorRoute.BLUETOOTH_ONLY,
    onMirrorRouteChanged: (MirrorRoute) -> Unit = {},
    onStartSystemCaptureRequested: (MirrorRoute) -> Unit,
    onPickLocalFileRequested: () -> Unit,
    initialBridgeUrl: String = "",
    discoveredBridgeUrl: String? = null,
    capabilityReport: DeviceCapabilityReport? = null,
    showCapabilityScanCard: Boolean = false,
    onDismissCapabilityCard: () -> Unit = {},
    onRescanCapabilities: () -> Unit = {},
    onStartWifiReceiverRequested: (url: String, pin: String) -> Unit = { _, _ -> },
    onStopRequested: () -> Unit,
    onToggleLocalPause: () -> Unit = {},
    onSeekLocalTo: (Long) -> Unit = {},
    onLatencyDelayChanged: (Int) -> Unit,
    onWiredVolumeChanged: (Int) -> Unit,
    onBluetoothVolumeChanged: (Int) -> Unit,
    onThirdVolumeChanged: (Int) -> Unit = {},
    batteryOptimizationIgnored: Boolean = true,
    onRequestBatteryExemption: () -> Unit = {},
    missingPermissionsCount: Int = 0,
    missingPermissionSummary: String = "",
    onRequestPermissions: () -> Unit = {},
    showOnboardingGuide: Boolean = false,
    onOpenOnboardingGuide: () -> Unit = {},
    onDismissOnboardingGuide: () -> Unit = {},
    rememberedDeviceName: String? = null,
    modifier: Modifier = Modifier
) {
    val wiredDevice = OutputDevices.firstWired(connectedDevices)
    val bluetoothPair = OutputDevices.bluetoothPair(connectedDevices)
    val bluetoothDevice = bluetoothPair.first
    val secondBluetoothDevice = bluetoothPair.second
    val activeBluetoothNames = OutputDevices.allBluetooth(connectedDevices)
        .map { it.productName.trim().lowercase() }
        .toSet()
    val standbyBluetoothName = if (secondBluetoothDevice == null && bluetoothDevice != null) {
        connectedA2dpNames.firstOrNull { it.trim().lowercase() !in activeBluetoothNames }
            ?: connectedA2dpNames.getOrNull(1)
    } else {
        null
    }

    var selectedMirrorRoute by remember(initialMirrorRoute) { mutableStateOf(initialMirrorRoute) }
    var lastWiredBtRoute by remember(initialMirrorRoute) {
        mutableStateOf(
            when (initialMirrorRoute) {
                MirrorRoute.WIRED_ONLY, MirrorRoute.BOTH_OUTPUTS, MirrorRoute.BLUETOOTH_ONLY -> initialMirrorRoute
                else -> MirrorRoute.BLUETOOTH_ONLY
            }
        )
    }

    var activeSourceTab by remember {
        mutableStateOf(
            when (captureState.mode) {
                CaptureMode.LOCAL_FILE -> SourceTab.LOCAL_FILE
                CaptureMode.WIFI_RECEIVER -> SourceTab.WIFI_RECEIVER
                else -> SourceTab.SYSTEM
            }
        )
    }
    var receiverUrlInput by remember(initialBridgeUrl) { mutableStateOf(initialBridgeUrl) }
    var receiverPinInput by remember { mutableStateOf("") }

    LaunchedEffect(discoveredBridgeUrl) {
        if (!discoveredBridgeUrl.isNullOrBlank() && receiverUrlInput.isBlank()) {
            receiverUrlInput = discoveredBridgeUrl
        }
    }

    LaunchedEffect(captureState.mode) {
        when (captureState.mode) {
            CaptureMode.LOCAL_FILE -> activeSourceTab = SourceTab.LOCAL_FILE
            CaptureMode.WIFI_RECEIVER -> activeSourceTab = SourceTab.WIFI_RECEIVER
            CaptureMode.SYSTEM_CAPTURE -> activeSourceTab = SourceTab.SYSTEM
            CaptureMode.IDLE -> Unit
        }
    }

    var isDraggingWiredVolume by remember { mutableStateOf(false) }
    var localWiredVolume by remember { mutableFloatStateOf(captureState.wiredVolumePercent.toFloat()) }
    LaunchedEffect(captureState.wiredVolumePercent) {
        if (!isDraggingWiredVolume) {
            localWiredVolume = captureState.wiredVolumePercent.toFloat()
        }
    }

    var isDraggingBluetoothVolume by remember { mutableStateOf(false) }
    var localBluetoothVolume by remember { mutableFloatStateOf(captureState.bluetoothVolumePercent.toFloat()) }
    LaunchedEffect(captureState.bluetoothVolumePercent) {
        if (!isDraggingBluetoothVolume) {
            localBluetoothVolume = captureState.bluetoothVolumePercent.toFloat()
        }
    }

    var isDraggingThirdVolume by remember { mutableStateOf(false) }
    var localThirdVolume by remember { mutableFloatStateOf(captureState.thirdVolumePercent.toFloat()) }
    LaunchedEffect(captureState.thirdVolumePercent) {
        if (!isDraggingThirdVolume) {
            localThirdVolume = captureState.thirdVolumePercent.toFloat()
        }
    }

    val animatedMeter by animateFloatAsState(
        targetValue = captureState.peakAmplitude.coerceIn(0f, 1f),
        label = "AudioVUMeter"
    )

    var peakSegment by remember { mutableIntStateOf(0) }
    var peakHoldTicks by remember { mutableIntStateOf(0) }
    val currentLitSegments = (animatedMeter * 32).roundToInt().coerceIn(0, 32)
    LaunchedEffect(currentLitSegments, captureState.isRunning) {
        if (!captureState.isRunning) {
            peakSegment = 0
            peakHoldTicks = 0
        } else if (currentLitSegments >= peakSegment) {
            peakSegment = currentLitSegments
            peakHoldTicks = 6
        } else if (peakHoldTicks > 0) {
            peakHoldTicks -= 1
        } else if (peakSegment > 0) {
            peakSegment -= 1
        }
    }

    var showMenuSheet by remember { mutableStateOf(false) }
    var isPocketModeActive by remember { mutableStateOf(false) }

    val context = LocalContext.current
    DisposableEffect(isPocketModeActive) {
        val activity = context as? Activity
        val window = activity?.window
        if (isPocketModeActive && window != null) {
            val originalBrightness = window.attributes.screenBrightness
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val params = window.attributes
            params.screenBrightness = 0.01f
            window.attributes = params

            onDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                params.screenBrightness = originalBrightness
                window.attributes = params
            }
        } else {
            onDispose {}
        }
    }

    val activeRoute = if (captureState.isRunning) captureState.mirrorRoute else selectedMirrorRoute
    val activeMode = routeToMode(activeRoute)
    // The music app plays Wired itself and we only feed Bluetooth: the faders swap roles and Wired
    // cannot be delayed.
    val wiredPlaysNatively = activeMode == OutputMode.WIRED_BT &&
        activeRoute != MirrorRoute.BOTH_OUTPUTS &&
        activeSourceTab == SourceTab.SYSTEM &&
        wiredDevice != null && bluetoothDevice != null &&
        !captureState.isBluetoothMain

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(TactileColors.Background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TactileTopBar(
                isRunning = captureState.isRunning,
                activeSourceTab = activeSourceTab,
                selectedFileName = captureState.selectedLocalFileName,
                onPocketModeClicked = { isPocketModeActive = true },
                onMenuClicked = { showMenuSheet = true }
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (!batteryOptimizationIgnored) {
                    item {
                        BatteryExemptionBanner(onAllow = onRequestBatteryExemption)
                    }
                }

                if (missingPermissionsCount > 0 && !captureState.isRunning) {
                    item {
                        PermissionRecoveryBanner(
                            count = missingPermissionsCount,
                            summary = missingPermissionSummary,
                            onGrant = onRequestPermissions
                        )
                    }
                }

                if (showCapabilityScanCard && capabilityReport != null && !captureState.isRunning) {
                    item {
                        DeviceCapabilityScanCard(
                            report = capabilityReport,
                            onUseWifiBridge = {
                                selectedMirrorRoute = MirrorRoute.WIFI_BRIDGE
                                onMirrorRouteChanged(MirrorRoute.WIFI_BRIDGE)
                                onDismissCapabilityCard()
                            },
                            onUseWiredBt = {
                                selectedMirrorRoute = lastWiredBtRoute
                                onMirrorRouteChanged(lastWiredBtRoute)
                                onDismissCapabilityCard()
                            },
                            onDismiss = onDismissCapabilityCard
                        )
                    }
                }

                if (!captureState.isRunning && !discoveredBridgeUrl.isNullOrBlank()) {
                    item {
                        NearbyBridgeBanner(
                            bridgeUrl = discoveredBridgeUrl,
                            onConnect = {
                                receiverUrlInput = discoveredBridgeUrl
                                receiverPinInput = ""
                                activeSourceTab = SourceTab.WIFI_RECEIVER
                            }
                        )
                    }
                }

                if (!captureState.errorMessage.isNullOrBlank()) {
                    item {
                        ErrorBanner(message = captureState.errorMessage)
                    }
                }

                if (activeSourceTab == SourceTab.WIFI_RECEIVER) {
                    item {
                        WifiReceiverCard(
                            urlInput = receiverUrlInput,
                            onUrlChanged = { input ->
                                // A link copied on the host carries the PIN: move it to its own field.
                                val pin = WifiAudioBridgeClient.parsePin(input)
                                if (pin != null) receiverPinInput = pin
                                receiverUrlInput = if (pin != null) input.substringBefore('?') else input
                            },
                            pinInput = receiverPinInput,
                            onPinChanged = { input -> receiverPinInput = input.filter(Char::isDigit).take(6) },
                            isRunning = captureState.isRunning,
                            statusMessage = captureState.statusMessage,
                            totalBytesProcessed = captureState.totalBytesProcessed,
                            animatedMeter = animatedMeter,
                            peakSegment = peakSegment,
                            activeDevice = bluetoothDevice ?: wiredDevice,
                            onSwitchToHost = {
                                if (!captureState.isRunning) {
                                    activeSourceTab = SourceTab.SYSTEM
                                }
                            }
                        )
                    }
                } else {
                    item {
                        OutputModeStrip(
                            activeMode = activeMode,
                            enabled = !captureState.isRunning,
                            onSelectMode = { mode ->
                                val nextRoute = when (mode) {
                                    OutputMode.WIRED_BT -> lastWiredBtRoute
                                    OutputMode.DUAL_BT -> MirrorRoute.DUAL_BLUETOOTH
                                    OutputMode.TRIPLE -> MirrorRoute.TRIPLE_OUTPUT
                                    OutputMode.WIFI_BRIDGE -> MirrorRoute.WIFI_BRIDGE
                                }
                                selectedMirrorRoute = nextRoute
                                onMirrorRouteChanged(nextRoute)
                            }
                        )
                    }

                    item {
                        SignalSplitWell(
                            captureState = captureState,
                            activeSourceTab = activeSourceTab,
                            activeMode = activeMode,
                            activeRoute = activeRoute,
                            wiredDevice = wiredDevice,
                            bluetoothDevice = bluetoothDevice,
                            secondBluetoothDevice = secondBluetoothDevice,
                            standbyBluetoothName = standbyBluetoothName,
                            animatedMeter = animatedMeter,
                            peakSegment = peakSegment,
                            onSelectWiredBtRoute = { subRoute ->
                                if (!captureState.isRunning) {
                                    lastWiredBtRoute = subRoute
                                    selectedMirrorRoute = subRoute
                                    onMirrorRouteChanged(subRoute)
                                }
                            },
                            onSwitchToReceiver = {
                                if (!captureState.isRunning) {
                                    activeSourceTab = SourceTab.WIFI_RECEIVER
                                }
                            }
                        )
                    }

                    if (captureState.mode == CaptureMode.LOCAL_FILE && captureState.isRunning) {
                        item {
                            LocalPlaybackControlsCard(
                                fileName = captureState.selectedLocalFileName ?: "Local Audio File",
                                positionMs = captureState.localPositionMs,
                                durationMs = captureState.localDurationMs,
                                isPaused = captureState.isLocalPaused,
                                onTogglePause = onToggleLocalPause,
                                onSeekTo = onSeekLocalTo
                            )
                        }
                    }

                    item {
                        ChannelFadersCard(
                            activeMode = activeMode,
                            wiredPlaysNatively = wiredPlaysNatively,
                            wiredDevice = wiredDevice,
                            bluetoothDevice = bluetoothDevice,
                            secondBluetoothDevice = secondBluetoothDevice,
                            wiredDelayMs = captureState.wiredDelayMs,
                            wiredVolume = localWiredVolume,
                            bluetoothVolume = localBluetoothVolume,
                            thirdVolume = localThirdVolume,
                            onWiredDragStart = { isDraggingWiredVolume = true },
                            onWiredVolumeChange = { pct ->
                                localWiredVolume = pct.toFloat()
                                onWiredVolumeChanged(pct)
                            },
                            onWiredDragEnd = { isDraggingWiredVolume = false },
                            onBluetoothDragStart = { isDraggingBluetoothVolume = true },
                            onBluetoothVolumeChange = { pct ->
                                localBluetoothVolume = pct.toFloat()
                                onBluetoothVolumeChanged(pct)
                            },
                            onBluetoothDragEnd = { isDraggingBluetoothVolume = false },
                            onThirdDragStart = { isDraggingThirdVolume = true },
                            onThirdVolumeChange = { pct ->
                                localThirdVolume = pct.toFloat()
                                onThirdVolumeChanged(pct)
                            },
                            onThirdDragEnd = { isDraggingThirdVolume = false }
                        )
                    }

                    item {
                        VernierSyncCard(
                            delayMs = captureState.wiredDelayMs,
                            activeMode = activeMode,
                            wiredPlaysNatively = wiredPlaysNatively,
                            isRunning = captureState.isRunning,
                            wiredDevice = wiredDevice,
                            bluetoothDevice = bluetoothDevice,
                            secondBluetoothDevice = secondBluetoothDevice,
                            rememberedDeviceName = rememberedDeviceName,
                            onDelayChanged = onLatencyDelayChanged
                        )
                    }
                }
            }

            DockedTransportBar(
                isRunning = captureState.isRunning,
                activeSourceTab = activeSourceTab,
                activeMode = activeMode,
                onPrimaryAction = {
                    when {
                        captureState.isRunning -> onStopRequested()
                        activeSourceTab == SourceTab.LOCAL_FILE -> onPickLocalFileRequested()
                        activeSourceTab == SourceTab.WIFI_RECEIVER -> onStartWifiReceiverRequested(
                            receiverUrlInput.trim(),
                            receiverPinInput
                        )
                        else -> onStartSystemCaptureRequested(selectedMirrorRoute)
                    }
                },
                onSnapSync = {
                    onLatencyDelayChanged(0)
                }
            )
        }

        if (showMenuSheet) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showMenuSheet = false },
                sheetState = sheetState,
                containerColor = TactileColors.Background,
                contentColor = TactileColors.Ink
            ) {
                MenuAndToolsSheet(
                    captureState = captureState,
                    activeSourceTab = activeSourceTab,
                    wiredDevice = wiredDevice,
                    bluetoothDevice = bluetoothDevice,
                    secondBluetoothDevice = secondBluetoothDevice,
                    capabilityReport = capabilityReport,
                    localWiredVolume = localWiredVolume,
                    localBluetoothVolume = localBluetoothVolume,
                    localThirdVolume = localThirdVolume,
                    onSelectSourceTab = { activeSourceTab = it },
                    onPickLocalFile = {
                        showMenuSheet = false
                        onPickLocalFileRequested()
                    },
                    onRescanCapabilities = {
                        showMenuSheet = false
                        onRescanCapabilities()
                    },
                    onShowGuide = {
                        showMenuSheet = false
                        onOpenOnboardingGuide()
                    },
                    onDone = { showMenuSheet = false }
                )
            }
        }

        if (isPocketModeActive) {
            PocketModeOverlay(
                delayMs = captureState.wiredDelayMs,
                onWake = { isPocketModeActive = false }
            )
        }

        if (showOnboardingGuide) {
            OnboardingGuideDialog(
                onDismiss = onDismissOnboardingGuide
            )
        }
    }
}

@Composable
private fun TactileTopBar(
    isRunning: Boolean,
    activeSourceTab: SourceTab,
    selectedFileName: String?,
    onPocketModeClicked: () -> Unit,
    onMenuClicked: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Dual Audio",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp,
                        color = TactileColors.Ink
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (isRunning) TactileColors.GreenSoft else TactileColors.WellDeep
                    ) {
                        Text(
                            text = if (isRunning) "LIVE" else "READY",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = Mono,
                            color = if (isRunning) TactileColors.GreenInk else TactileColors.InkMuted,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                val sourceLabel = when (activeSourceTab) {
                    SourceTab.LOCAL_FILE -> selectedFileName ?: "Local File"
                    SourceTab.WIFI_RECEIVER -> "Wi-Fi Bridge Receiver"
                    SourceTab.SYSTEM -> "System Apps"
                }
                Text(
                    text = "Source: $sourceLabel · 48 kHz",
                    fontSize = 11.sp,
                    color = TactileColors.InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onPocketModeClicked,
                    shape = RoundedCornerShape(10.dp),
                    color = TactileColors.WellDeep,
                    border = BorderStroke(1.dp, TactileColors.BorderStrong)
                ) {
                    Box(
                        modifier = Modifier.size(36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        MoonIcon(color = TactileColors.Ink)
                    }
                }

                Surface(
                    onClick = onMenuClicked,
                    shape = RoundedCornerShape(10.dp),
                    color = TactileColors.WellDeep,
                    border = BorderStroke(1.dp, TactileColors.BorderStrong)
                ) {
                    Box(
                        modifier = Modifier.size(36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LinesIcon(color = TactileColors.Ink)
                    }
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(TactileColors.BorderStrong)
        )
    }
}

@Composable
private fun OutputModeStrip(
    activeMode: OutputMode,
    enabled: Boolean,
    onSelectMode: (OutputMode) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Output Mode",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = TactileColors.InkMuted
            )
            Text(
                text = activeMode.hint,
                fontSize = 11.sp,
                color = TactileColors.InkMuted
            )
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = TactileColors.WellDeep,
            border = BorderStroke(1.dp, TactileColors.BorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutputMode.entries.forEach { mode ->
                    val selected = activeMode == mode
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) TactileColors.SurfaceElevated else Color.Transparent,
                        shadowElevation = if (selected) 1.dp else 0.dp,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .clickable(enabled = enabled) { onSelectMode(mode) }
                    ) {
                        Text(
                            text = mode.title,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = when {
                                selected -> TactileColors.Ink
                                enabled -> TactileColors.InkMuted
                                else -> TactileColors.InkSubtle
                            },
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 9.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryExemptionBanner(onAllow: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.OrangeSoft,
        border = BorderStroke(1.dp, TactileColors.OrangeBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Battery optimization is on. Background audio may pause.",
                fontSize = 11.sp,
                color = TactileColors.OrangeInk,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp)
            )
            Surface(
                onClick = onAllow,
                shape = RoundedCornerShape(8.dp),
                color = TactileColors.Orange
            ) {
                Text(
                    text = "Allow",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun PermissionRecoveryBanner(
    count: Int,
    summary: String,
    onGrant: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.OrangeSoft,
        border = BorderStroke(1.dp, TactileColors.OrangeBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "$count Permission${if (count == 1) "" else "s"} Needed",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TactileColors.OrangeInk
                )
                Text(
                    text = "Grant $summary for capture & headset names.",
                    fontSize = 11.sp,
                    color = TactileColors.OrangeInk
                )
            }
            Surface(
                onClick = onGrant,
                shape = RoundedCornerShape(8.dp),
                color = TactileColors.Ink
            ) {
                Text(
                    text = "Grant",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun OnboardingGuideDialog(
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = TactileColors.SurfaceElevated,
        titleContentColor = TactileColors.Ink,
        textContentColor = TactileColors.InkMuted,
        title = {
            Text(
                text = "Welcome to Dual Audio",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OnboardingStepRow(
                    number = "1",
                    title = "Connect Your Outputs",
                    body = "Plug in wired/USB headphones or pair Bluetooth devices. For 2 Bluetooth sets on phones that only allow 1, pick Wi-Fi Bridge."
                )
                OnboardingStepRow(
                    number = "2",
                    title = "Pick Source & Press Start",
                    body = "Use System Apps for YouTube/Spotify, or Menu → Local Audio File for MP3/FLAC playback with Pause & Seek."
                )
                OnboardingStepRow(
                    number = "3",
                    title = "Lock In Sync",
                    body = "Tap a delay preset (120 ms for standard Bluetooth) or turn on Ear Sync Ping while idle to align both headphones to the millisecond."
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = TactileColors.Orange,
                    contentColor = Color.White
                )
            ) {
                Text("Get Started", fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

@Composable
private fun OnboardingStepRow(
    number: String,
    title: String,
    body: String
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(TactileColors.WellDeep)
                .border(1.dp, TactileColors.BorderStrong, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = Mono,
                color = TactileColors.Ink
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = TactileColors.Ink
            )
            Text(
                text = body,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = TactileColors.InkMuted
            )
        }
    }
}

@Composable
private fun DeviceCapabilityScanCard(
    report: DeviceCapabilityReport,
    onUseWifiBridge: () -> Unit,
    onUseWiredBt: () -> Unit,
    onDismiss: () -> Unit
) {
    val isDualSupported = report.dualBtStatus == DualBtSupportStatus.DUAL_BT_SUPPORTED
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, if (isDualSupported) TactileColors.Green else TactileColors.BorderStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (isDualSupported) TactileColors.GreenSoft else TactileColors.OrangeSoft
                ) {
                    Text(
                        text = "DEVICE AUDIO SCAN",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = Mono,
                        color = if (isDualSupported) TactileColors.GreenInk else TactileColors.OrangeInk,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = "Dismiss",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = TactileColors.InkMuted,
                    modifier = Modifier.clickable { onDismiss() }
                )
            }

            Text(
                text = report.headline,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = TactileColors.Ink
            )
            Text(
                text = report.details,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = TactileColors.InkMuted
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CapabilityPill(
                    label = if (report.hasWiredOrUsbSupport) "Wired + BT: Yes" else "Wired: Limited",
                    ok = report.hasWiredOrUsbSupport,
                    modifier = Modifier.weight(1f)
                )
                CapabilityPill(
                    label = if (isDualSupported) "2× BT: Ready" else "2× BT: Use Wi-Fi Bridge",
                    ok = isDualSupported,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isDualSupported) {
                    Surface(
                        onClick = onUseWifiBridge,
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.Ink,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "Use Wi-Fi Bridge",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                    Surface(
                        onClick = onUseWiredBt,
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.WellDeep,
                        border = BorderStroke(1.dp, TactileColors.BorderStrong),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "Use Wired + BT",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TactileColors.Ink,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                } else {
                    Surface(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.Green,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Got It",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityPill(
    label: String,
    ok: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (ok) TactileColors.GreenSoft else TactileColors.WellDeep,
        modifier = modifier
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = Mono,
            color = if (ok) TactileColors.GreenInk else TactileColors.InkMuted,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun NearbyBridgeBanner(
    bridgeUrl: String,
    onConnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.GreenSoft,
        border = BorderStroke(1.dp, TactileColors.Green),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp)
            ) {
                Text(
                    text = "Nearby Wi-Fi Bridge Found",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TactileColors.GreenInk
                )
                Text(
                    text = bridgeUrl,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    color = TactileColors.GreenInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                onClick = onConnect,
                shape = RoundedCornerShape(8.dp),
                color = TactileColors.Green
            ) {
                Text(
                    text = "Enter PIN",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.OrangeSoft,
        border = BorderStroke(1.dp, TactileColors.OrangeBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            fontSize = 12.sp,
            color = TactileColors.OrangeInk,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun SignalSplitWell(
    captureState: AudioCaptureState,
    activeSourceTab: SourceTab,
    activeMode: OutputMode,
    activeRoute: MirrorRoute,
    wiredDevice: OutputDevice?,
    bluetoothDevice: OutputDevice?,
    secondBluetoothDevice: OutputDevice?,
    standbyBluetoothName: String?,
    animatedMeter: Float,
    peakSegment: Int,
    onSelectWiredBtRoute: (MirrorRoute) -> Unit,
    onSwitchToReceiver: () -> Unit = {}
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TactileColors.Well,
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        captureState.isRunning && captureState.statusMessage.isNotBlank() -> captureState.statusMessage
                        activeSourceTab == SourceTab.LOCAL_FILE -> captureState.selectedLocalFileName ?: "Local Audio File"
                        else -> "System Apps · ${activeMode.title}"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = TactileColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                val dbText = if (!captureState.isRunning || animatedMeter <= 0.02f) {
                    "−∞ dB"
                } else {
                    "−${max(1, ((1f - animatedMeter) * 32f).roundToInt())} dB"
                }
                val kbText = if (captureState.isRunning) {
                    "${captureState.totalBytesProcessed / 1024} KB"
                } else {
                    "48 kHz"
                }
                Text(
                    text = "$kbText · $dbText",
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    color = TactileColors.InkMuted
                )
            }

            // 32-segment mechanical level ribbon with orange peak-hold cap
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(TactileColors.BorderStrong)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val litCount = if (captureState.isRunning) (animatedMeter * 32).roundToInt() else 0
                repeat(32) { i ->
                    val segColor = when {
                        captureState.isRunning && i == peakSegment && peakSegment > 0 -> TactileColors.Orange
                        i < litCount && i >= 27 -> TactileColors.Orange
                        i < litCount -> TactileColors.Ink
                        else -> TactileColors.MeterUnlit
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(segColor)
                    )
                }
            }

            // Inline sub-routing pills for Wired + BT mode; status strip for Dual BT / 3 Devices / Wi-Fi Bridge
            when (activeMode) {
                OutputMode.WIRED_BT -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val subRoutes = listOf(
                            MirrorRoute.BLUETOOTH_ONLY to "Mirror → BT",
                            MirrorRoute.WIRED_ONLY to "Mirror → Wired",
                            MirrorRoute.BOTH_OUTPUTS to "Both Direct"
                        )
                        subRoutes.forEach { (route, label) ->
                            val selected = activeRoute == route
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) TactileColors.Ink else TactileColors.Background,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) TactileColors.Ink else TactileColors.BorderStrong
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !captureState.isRunning) {
                                        onSelectWiredBtRoute(route)
                                    }
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (selected) Color.White else TactileColors.InkMuted,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                OutputMode.DUAL_BT -> {
                    ModeWellTagRow(
                        leftText = if (secondBluetoothDevice == null && standbyBluetoothName != null) {
                            "2 BT connected · phone limits A2DP to 1 active"
                        } else {
                            "Streams to 2 Bluetooth devices"
                        },
                        rightText = if (secondBluetoothDevice == null && standbyBluetoothName != null) {
                            "1 A2DP LIMIT"
                        } else {
                            "2× A2DP"
                        }
                    )
                }

                OutputMode.TRIPLE -> {
                    ModeWellTagRow(
                        leftText = if (secondBluetoothDevice == null && standbyBluetoothName != null) {
                            "2nd BT on standby · OS allows 1 A2DP stream"
                        } else {
                            "Wired + BT 1 + BT 2 simultaneously"
                        },
                        rightText = if (secondBluetoothDevice == null && standbyBluetoothName != null) {
                            "1 A2DP LIMIT"
                        } else {
                            "3× OUT"
                        }
                    )
                }

                OutputMode.WIFI_BRIDGE -> {
                    ModeWellTagRow(
                        leftText = "Stream live audio to a 2nd phone over Wi-Fi",
                        rightText = if (captureState.isRunning) {
                            "${captureState.bridgeClientCount} LIVE"
                        } else {
                            "HTTP + WS"
                        }
                    )
                }
            }

            // Output device tiles
            when (activeMode) {
                OutputMode.WIFI_BRIDGE -> {
                    val hostDevice = bluetoothDevice ?: wiredDevice
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutputNodeTile(
                            role = "THIS PHONE · OUT 1",
                            name = deviceTitle(hostDevice, "Phone / BT 1"),
                            subtitle = hostDevice?.typeName ?: "Active phone output",
                            connected = hostDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                        OutputNodeTile(
                            role = "2ND PHONE · OUT 2",
                            name = if (captureState.bridgeClientCount > 0) {
                                "${captureState.bridgeClientCount} Listener(s)"
                            } else {
                                "Browser / App"
                            },
                            subtitle = captureState.bridgeUrl?.substringBefore("/?pin=") ?: "Start to get link",
                            connected = captureState.bridgeClientCount > 0,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    WifiBridgeInstructionsCard(
                        bridgeUrl = captureState.bridgeUrl,
                        isRunning = captureState.isRunning,
                        onSwitchToReceiver = onSwitchToReceiver
                    )
                }

                OutputMode.TRIPLE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutputNodeTile(
                            role = "WIRED",
                            name = deviceTitle(wiredDevice, "Wired"),
                            subtitle = if (wiredDevice != null) "Connected" else "Unplugged",
                            connected = wiredDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                        OutputNodeTile(
                            role = "BT 1",
                            name = deviceTitle(bluetoothDevice, "Bluetooth 1"),
                            subtitle = if (bluetoothDevice != null) "Connected" else "Waiting",
                            connected = bluetoothDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                        OutputNodeTile(
                            role = "BT 2",
                            name = secondBluetoothDevice?.let { deviceTitle(it, "Bluetooth 2") }
                                ?: standbyBluetoothName
                                ?: "Bluetooth 2",
                            subtitle = when {
                                secondBluetoothDevice != null -> "Connected"
                                standbyBluetoothName != null -> "Standby (OS limit)"
                                else -> "Waiting"
                            },
                            connected = secondBluetoothDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                OutputMode.DUAL_BT -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutputNodeTile(
                            role = "BT 1 · MAIN",
                            name = deviceTitle(bluetoothDevice, "Bluetooth 1"),
                            subtitle = if (bluetoothDevice != null) "Bluetooth A2DP" else "Not connected",
                            connected = bluetoothDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                        OutputNodeTile(
                            role = "BT 2 · MIRROR",
                            name = secondBluetoothDevice?.let { deviceTitle(it, "Bluetooth 2") }
                                ?: standbyBluetoothName
                                ?: "Bluetooth 2",
                            subtitle = when {
                                secondBluetoothDevice != null -> "Bluetooth A2DP"
                                standbyBluetoothName != null -> "Standby (OS limit)"
                                else -> "Connect 2nd BT"
                            },
                            connected = secondBluetoothDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                OutputMode.WIRED_BT -> {
                    val out1Role = when (activeRoute) {
                        MirrorRoute.WIRED_ONLY -> "MIRROR · ACTIVE"
                        MirrorRoute.BOTH_OUTPUTS -> "DIRECT · DELAYED"
                        else -> "MAIN · DELAYED"
                    }
                    val out2Role = when (activeRoute) {
                        MirrorRoute.WIRED_ONLY -> "MAIN · SYSTEM"
                        MirrorRoute.BOTH_OUTPUTS -> "DIRECT · STREAM"
                        else -> "MIRROR · ACTIVE"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutputNodeTile(
                            role = out1Role,
                            name = deviceTitle(wiredDevice, "Wired Output"),
                            subtitle = wiredDevice?.typeName ?: "Plug in headphones",
                            connected = wiredDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                        OutputNodeTile(
                            role = out2Role,
                            name = deviceTitle(bluetoothDevice, "Bluetooth Out"),
                            subtitle = if (bluetoothDevice != null) "Bluetooth A2DP" else "Not connected",
                            connected = bluetoothDevice != null,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeWellTagRow(leftText: String, rightText: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = TactileColors.Background,
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = leftText,
                fontSize = 11.sp,
                color = TactileColors.InkMuted
            )
            Text(
                text = rightText,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = Mono,
                color = TactileColors.Green
            )
        }
    }
}

@Composable
private fun WifiBridgeInstructionsCard(
    bridgeUrl: String?,
    isRunning: Boolean,
    onSwitchToReceiver: () -> Unit
) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = TactileColors.Background,
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isRunning && bridgeUrl != null) "2nd Phone Link" else "2nd Phone Link (Inactive)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = Mono,
                        color = TactileColors.InkMuted
                    )
                    Text(
                        text = if (isRunning && bridgeUrl != null) {
                            bridgeUrl.substringBefore("/?pin=")
                        } else {
                            "Tap Start Wi-Fi Bridge below to generate URL"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = Mono,
                        color = if (isRunning && bridgeUrl != null) TactileColors.Orange else TactileColors.InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val pin = bridgeUrl?.let(WifiAudioBridgeClient::parsePin)
                    if (isRunning && pin != null) {
                        Text(
                            text = "PIN $pin",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = Mono,
                            color = TactileColors.Ink
                        )
                    }
                }
                if (isRunning && bridgeUrl != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        onClick = {
                            val cb = context.getSystemService(ClipboardManager::class.java)
                            cb?.setPrimaryClip(ClipData.newPlainText("Dual Audio Bridge URL", bridgeUrl))
                            Toast.makeText(context, "Link copied (includes the PIN)", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.Ink
                    ) {
                        Text(
                            text = "Copy",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Text(
                text = "How to use with 2 Bluetooth headsets:\n" +
                    "1. Connect both phones to the same Wi-Fi (or turn on this phone's Hotspot).\n" +
                    "2. Pair BT #1 to this phone, and BT #2 to the 2nd phone.\n" +
                    "3. Tap Start Wi-Fi Bridge below.\n" +
                    "4. On the 2nd phone, open the link above in Chrome/Safari OR open Dual Audio → Join Wi-Fi Bridge. Enter the PIN shown here.",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = TactileColors.InkMuted
            )

            if (!isRunning) {
                Surface(
                    onClick = onSwitchToReceiver,
                    shape = RoundedCornerShape(8.dp),
                    color = TactileColors.WellDeep,
                    border = BorderStroke(1.dp, TactileColors.BorderStrong)
                ) {
                    Text(
                        text = "Is this the 2nd phone? Switch to Receiver Mode →",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Ink,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun WifiReceiverCard(
    urlInput: String,
    onUrlChanged: (String) -> Unit,
    pinInput: String,
    onPinChanged: (String) -> Unit,
    isRunning: Boolean,
    statusMessage: String,
    totalBytesProcessed: Long,
    animatedMeter: Float,
    peakSegment: Int,
    activeDevice: OutputDevice?,
    onSwitchToHost: () -> Unit
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = TactileColors.Well,
            border = BorderStroke(1.dp, TactileColors.BorderStrong),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isRunning) statusMessage else "Wi-Fi Bridge Receiver",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = TactileColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isRunning) "${totalBytesProcessed / 1024} KB" else "48 kHz",
                        fontSize = 11.sp,
                        fontFamily = Mono,
                        color = TactileColors.InkMuted
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(TactileColors.BorderStrong)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val litCount = if (isRunning) (animatedMeter * 32).roundToInt() else 0
                    repeat(32) { i ->
                        val segColor = when {
                            isRunning && i == peakSegment && peakSegment > 0 -> TactileColors.Orange
                            i < litCount && i >= 27 -> TactileColors.Orange
                            i < litCount -> TactileColors.Ink
                            else -> TactileColors.MeterUnlit
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(segColor)
                        )
                    }
                }

                OutputNodeTile(
                    role = "THIS PHONE · RECEIVER OUTPUT",
                    name = deviceTitle(activeDevice, "Phone Speaker / Headset"),
                    subtitle = activeDevice?.typeName ?: "Pair BT #2 or plug headphones",
                    connected = activeDevice != null,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = TactileColors.Surface,
            border = BorderStroke(1.dp, TactileColors.Border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Host Phone Link",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Ink
                    )
                    if (!isRunning) {
                        Surface(
                            onClick = {
                                val cb = context.getSystemService(ClipboardManager::class.java)
                                val clipText = cb?.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                                if (clipText.isNotEmpty()) {
                                    onUrlChanged(clipText)
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = TactileColors.WellDeep,
                            border = BorderStroke(1.dp, TactileColors.BorderStrong)
                        ) {
                            Text(
                                text = "Paste",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TactileColors.Ink,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = onUrlChanged,
                    enabled = !isRunning,
                    singleLine = true,
                    placeholder = { Text("http://192.168.43.1:8765", fontFamily = Mono, fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = onPinChanged,
                    enabled = !isRunning,
                    singleLine = true,
                    label = { Text("PIN shown on the host phone") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "Receiver Instructions:\n" +
                        "1. Connect this phone to the Host phone's Wi-Fi or Hotspot — nearby hosts appear automatically at the top.\n" +
                        "2. Connect Bluetooth Headset #2 to this phone.\n" +
                        "3. Tap Enter PIN when a host is detected (or enter its http://... link), then type the PIN shown on the host.\n" +
                        "4. Tap Join Wi-Fi Bridge below (stays alive in the background, or use Chrome with the same link).",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = TactileColors.InkMuted
                )

                if (!isRunning) {
                    Surface(
                        onClick = onSwitchToHost,
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.WellDeep,
                        border = BorderStroke(1.dp, TactileColors.BorderStrong)
                    ) {
                        Text(
                            text = "← Back to Host Mode",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TactileColors.Ink,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutputNodeTile(
    role: String,
    name: String,
    subtitle: String,
    connected: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = TactileColors.Background,
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = role,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = Mono,
                    color = TactileColors.InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (connected) TactileColors.Green else TactileColors.Orange)
                )
            }
            Text(
                text = name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (connected) TactileColors.Ink else TactileColors.InkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 10.sp,
                color = TactileColors.InkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ChannelFadersCard(
    activeMode: OutputMode,
    wiredPlaysNatively: Boolean,
    wiredDevice: OutputDevice?,
    bluetoothDevice: OutputDevice?,
    secondBluetoothDevice: OutputDevice?,
    wiredDelayMs: Int,
    wiredVolume: Float,
    bluetoothVolume: Float,
    thirdVolume: Float,
    onWiredDragStart: () -> Unit,
    onWiredVolumeChange: (Int) -> Unit,
    onWiredDragEnd: () -> Unit,
    onBluetoothDragStart: () -> Unit,
    onBluetoothVolumeChange: (Int) -> Unit,
    onBluetoothDragEnd: () -> Unit,
    onThirdDragStart: () -> Unit,
    onThirdVolumeChange: (Int) -> Unit,
    onThirdDragEnd: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when (activeMode) {
                OutputMode.DUAL_BT -> {
                    TactileChannelFader(
                        title = deviceTitle(bluetoothDevice, "BT 1 Out"),
                        subtitle = "System media volume",
                        volumePercent = bluetoothVolume,
                        maxPercent = 100,
                        unityMarkerPercent = null,
                        accentColor = TactileColors.Orange,
                        valueColor = TactileColors.Orange,
                        scaleLabels = listOf("0", "25", "50", "75", "100"),
                        onDragStart = onBluetoothDragStart,
                        onVolumeChange = onBluetoothVolumeChange,
                        onDragEnd = onBluetoothDragEnd
                    )

                    FaderDivider()

                    TactileChannelFader(
                        title = deviceTitle(secondBluetoothDevice, "BT 2 Out"),
                        subtitle = "Offset ${wiredDelayMs} ms · Boost to 120%",
                        volumePercent = wiredVolume,
                        maxPercent = 120,
                        unityMarkerPercent = 100,
                        accentColor = TactileColors.Ink,
                        valueColor = if (wiredVolume > 100f) TactileColors.Orange else TactileColors.Ink,
                        scaleLabels = listOf("0", "30", "60", "90", "120"),
                        onDragStart = onWiredDragStart,
                        onVolumeChange = onWiredVolumeChange,
                        onDragEnd = onWiredDragEnd
                    )
                }

                OutputMode.TRIPLE -> {
                    TactileChannelFader(
                        title = deviceTitle(wiredDevice, "Wired Out"),
                        subtitle = if (wiredDelayMs == 0) "Direct (0 ms)" else "Delayed +${max(wiredDelayMs, 0)} ms · Boost to 120%",
                        volumePercent = wiredVolume,
                        maxPercent = 120,
                        unityMarkerPercent = 100,
                        accentColor = TactileColors.Ink,
                        valueColor = if (wiredVolume > 100f) TactileColors.Orange else TactileColors.Ink,
                        scaleLabels = listOf("0", "30", "60", "90", "120"),
                        onDragStart = onWiredDragStart,
                        onVolumeChange = onWiredVolumeChange,
                        onDragEnd = onWiredDragEnd
                    )

                    FaderDivider()

                    TactileChannelFader(
                        title = "BT 1 · ${deviceTitle(bluetoothDevice, "Bluetooth 1")}",
                        subtitle = "System media volume",
                        volumePercent = bluetoothVolume,
                        maxPercent = 100,
                        unityMarkerPercent = null,
                        accentColor = TactileColors.Orange,
                        valueColor = TactileColors.Orange,
                        scaleLabels = listOf("0", "25", "50", "75", "100"),
                        onDragStart = onBluetoothDragStart,
                        onVolumeChange = onBluetoothVolumeChange,
                        onDragEnd = onBluetoothDragEnd
                    )

                    FaderDivider()

                    TactileChannelFader(
                        title = "BT 2 · ${deviceTitle(secondBluetoothDevice, "Bluetooth 2")}",
                        subtitle = if (thirdVolume > 100f) "Boost active (+${(thirdVolume - 100f).roundToInt()}%)" else "Independent gain · Boost to 120%",
                        volumePercent = thirdVolume,
                        maxPercent = 120,
                        unityMarkerPercent = 100,
                        accentColor = TactileColors.Green,
                        valueColor = if (thirdVolume > 100f) TactileColors.Orange else TactileColors.Green,
                        scaleLabels = listOf("0", "30", "60", "90", "120"),
                        onDragStart = onThirdDragStart,
                        onVolumeChange = onThirdVolumeChange,
                        onDragEnd = onThirdDragEnd
                    )
                }

                OutputMode.WIFI_BRIDGE -> {
                    val bridgeSub = when {
                        wiredVolume > 100f -> "Boost active (+${(wiredVolume - 100f).roundToInt()}%)"
                        wiredDelayMs == 0 -> "Direct (0 ms delay)"
                        else -> "Delayed +$wiredDelayMs ms · Boost to 120%"
                    }
                    TactileChannelFader(
                        title = "Wi-Fi Bridge (2nd Phone)",
                        subtitle = bridgeSub,
                        volumePercent = wiredVolume,
                        maxPercent = 120,
                        unityMarkerPercent = 100,
                        accentColor = TactileColors.Ink,
                        valueColor = if (wiredVolume > 100f) TactileColors.Orange else TactileColors.Ink,
                        scaleLabels = listOf("0", "30", "60", "90", "120"),
                        onDragStart = onWiredDragStart,
                        onVolumeChange = onWiredVolumeChange,
                        onDragEnd = onWiredDragEnd
                    )

                    FaderDivider()

                    TactileChannelFader(
                        title = "Host Output (${deviceTitle(bluetoothDevice ?: wiredDevice, "Phone")})",
                        subtitle = "System media volume",
                        volumePercent = bluetoothVolume,
                        maxPercent = 100,
                        unityMarkerPercent = null,
                        accentColor = TactileColors.Orange,
                        valueColor = TactileColors.Orange,
                        scaleLabels = listOf("0", "25", "50", "75", "100"),
                        onDragStart = onBluetoothDragStart,
                        onVolumeChange = onBluetoothVolumeChange,
                        onDragEnd = onBluetoothDragEnd
                    )
                }

                OutputMode.WIRED_BT -> {
                    val wiredSub = when {
                        wiredVolume > 100f -> "Boost active (+${(wiredVolume - 100f).roundToInt()}%)"
                        wiredPlaysNatively -> "Mirrored copy · Boost to 120%"
                        wiredDelayMs == 0 -> "Direct (0 ms delay)"
                        else -> "Delayed +$wiredDelayMs ms · Boost to 120%"
                    }
                    TactileChannelFader(
                        title = if (wiredPlaysNatively) "Bluetooth Out" else "Wired Out",
                        subtitle = wiredSub,
                        volumePercent = wiredVolume,
                        maxPercent = 120,
                        unityMarkerPercent = 100,
                        accentColor = TactileColors.Ink,
                        valueColor = if (wiredVolume > 100f) TactileColors.Orange else TactileColors.Ink,
                        scaleLabels = listOf("0", "30", "60", "90", "120"),
                        onDragStart = onWiredDragStart,
                        onVolumeChange = onWiredVolumeChange,
                        onDragEnd = onWiredDragEnd
                    )

                    FaderDivider()

                    TactileChannelFader(
                        title = if (wiredPlaysNatively) "Wired Out" else "Bluetooth Out",
                        subtitle = if (bluetoothDevice != null && !wiredPlaysNatively) {
                            "${deviceTitle(bluetoothDevice, "A2DP")} · System media"
                        } else {
                            "System media volume"
                        },
                        volumePercent = bluetoothVolume,
                        maxPercent = 100,
                        unityMarkerPercent = null,
                        accentColor = TactileColors.Orange,
                        valueColor = TactileColors.Orange,
                        scaleLabels = listOf("0", "25", "50", "75", "100"),
                        onDragStart = onBluetoothDragStart,
                        onVolumeChange = onBluetoothVolumeChange,
                        onDragEnd = onBluetoothDragEnd
                    )
                }
            }
        }
    }
}

@Composable
private fun FaderDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(TactileColors.Divider)
    )
}

/**
 * Custom horizontal fader with a 36.dp touch target, tap-to-seek, drag support, and raised thumb cap.
 */
@Composable
private fun TactileChannelFader(
    title: String,
    subtitle: String,
    volumePercent: Float,
    maxPercent: Int,
    unityMarkerPercent: Int?,
    accentColor: Color,
    valueColor: Color,
    scaleLabels: List<String>,
    onDragStart: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onDragEnd: () -> Unit
) {
    val clamped = volumePercent.coerceIn(0f, maxPercent.toFloat())
    val fraction = (clamped / maxPercent.toFloat()).coerceIn(0f, 1f)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TactileColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = TactileColors.InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${clamped.roundToInt()}%",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = Mono,
                color = valueColor
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            val density = LocalDensity.current
            val thumbWidth = 24.dp
            val thumbHalf = thumbWidth / 2
            val thumbWidthPx = with(density) { thumbWidth.toPx() }
            val usablePx = (constraints.maxWidth.toFloat() - thumbWidthPx).coerceAtLeast(1f)
            val thumbOffsetPx = (fraction * usablePx).roundToInt()

            fun xToPercent(xPx: Float): Int {
                val ratio = ((xPx - thumbWidthPx / 2f) / usablePx).coerceIn(0f, 1f)
                return (ratio * maxPercent).roundToInt().coerceIn(0, maxPercent)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(maxPercent) {
                        detectTapGestures { offset ->
                            onDragStart()
                            onVolumeChange(xToPercent(offset.x))
                            onDragEnd()
                        }
                    }
                    .pointerInput(maxPercent) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                onDragStart()
                                onVolumeChange(xToPercent(offset.x))
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                onVolumeChange(xToPercent(change.position.x))
                            },
                            onDragEnd = onDragEnd,
                            onDragCancel = onDragEnd
                        )
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                // Track is inset by thumbHalf on both sides so fill end == thumb center at all values
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = thumbHalf)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(TactileColors.TrackInactive)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(accentColor)
                    )
                    if (unityMarkerPercent != null && unityMarkerPercent < maxPercent) {
                        val markerFraction = unityMarkerPercent.toFloat() / maxPercent.toFloat()
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(markerFraction)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(TactileColors.InkSubtle)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .offset { IntOffset(thumbOffsetPx, 0) }
                        .size(width = thumbWidth, height = 28.dp)
                        .shadow(2.dp, RoundedCornerShape(6.dp))
                        .clip(RoundedCornerShape(6.dp))
                        .background(TactileColors.SurfaceElevated)
                        .border(1.5.dp, TactileColors.Ink, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(12.dp)
                            .background(TactileColors.BorderStrong)
                    )
                }
            }
        }

        // Center each scale label under its exact position along the 12.dp-inset track
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 1.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            scaleLabels.forEachIndexed { idx, label ->
                Text(
                    text = label,
                    fontSize = 9.sp,
                    fontFamily = Mono,
                    fontWeight = if (maxPercent > 100 && idx == scaleLabels.lastIndex) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (maxPercent > 100 && idx == scaleLabels.lastIndex) TactileColors.Orange else TactileColors.InkSubtle,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(22.dp)
                )
            }
        }
    }
}

@Composable
private fun VernierSyncCard(
    delayMs: Int,
    activeMode: OutputMode,
    wiredPlaysNatively: Boolean,
    isRunning: Boolean,
    wiredDevice: OutputDevice?,
    bluetoothDevice: OutputDevice?,
    secondBluetoothDevice: OutputDevice?,
    rememberedDeviceName: String?,
    onDelayChanged: (Int) -> Unit
) {
    val isDualBt = activeMode == OutputMode.DUAL_BT
    val minDelay = if (isDualBt) -300 else 0
    val maxDelay = 300
    val span = (maxDelay - minDelay).toFloat()
    val clamped = delayMs.coerceIn(minDelay, maxDelay)
    val fraction = ((clamped - minDelay) / span).coerceIn(0f, 1f)

    // Same order as the live engine: a positive delay holds back the second device.
    val pingDev1 = bluetoothDevice?.info
    val pingDev2 = if (isDualBt) secondBluetoothDevice?.info else wiredDevice?.info
    val canSyncPing = !isRunning && pingDev1 != null && pingDev2 != null
    val syncPingPlayer = remember { SpikePlayer() }
    var pingActive by remember { mutableStateOf(false) }

    LaunchedEffect(isRunning, canSyncPing) {
        if (isRunning || !canSyncPing) {
            if (pingActive) {
                syncPingPlayer.stop()
                pingActive = false
            }
        }
    }

    LaunchedEffect(clamped, pingActive) {
        if (pingActive) {
            syncPingPlayer.updateSyncPingDelay(clamped)
        }
    }

    DisposableEffect(syncPingPlayer) {
        onDispose { syncPingPlayer.stop() }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            isDualBt -> "Dual BT Balance Sync"
                            activeMode == OutputMode.WIFI_BRIDGE -> "Wi-Fi Bridge Sync"
                            else -> "Wired Sync Delay"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Ink
                    )
                    Text(
                        text = when {
                            wiredPlaysNatively -> "Not used: music plays on Wired directly"
                            rememberedDeviceName != null -> "Saved profile · $rememberedDeviceName"
                            isDualBt -> "Left delays BT 1 · Right delays BT 2"
                            activeMode == OutputMode.WIFI_BRIDGE -> "Delays 2nd phone stream to match host"
                            else -> "Holds wired audio to match wireless"
                        },
                        fontSize = 11.sp,
                        color = if (rememberedDeviceName != null && !wiredPlaysNatively) TactileColors.GreenInk else TactileColors.InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "$clamped ms",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = Mono,
                    color = TactileColors.Ink
                )
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(TactileColors.Well)
                    .border(1.dp, TactileColors.BorderStrong, RoundedCornerShape(10.dp))
            ) {
                val density = LocalDensity.current
                val horizontalPadPx = with(density) { 12.dp.toPx() }
                val usableWidthPx = (constraints.maxWidth.toFloat() - horizontalPadPx * 2f).coerceAtLeast(1f)

                fun xToDelay(xPx: Float): Int {
                    val ratio = ((xPx - horizontalPadPx) / usableWidthPx).coerceIn(0f, 1f)
                    return (minDelay + ratio * span).roundToInt().coerceIn(minDelay, maxDelay)
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(minDelay, maxDelay) {
                            detectTapGestures { offset ->
                                onDelayChanged(xToDelay(offset.x))
                            }
                        }
                        .pointerInput(minDelay, maxDelay) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset -> onDelayChanged(xToDelay(offset.x)) },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    onDelayChanged(xToDelay(change.position.x))
                                }
                            )
                        }
                ) {
                    val pad = 12.dp.toPx()
                    val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
                    val totalTicks = 20

                    for (i in 0..totalTicks) {
                        val x = pad + (i.toFloat() / totalTicks) * trackW
                        val isMajor = i % 5 == 0
                        val tickH = if (isMajor) 14.dp.toPx() else 7.dp.toPx()
                        val tickColor = if (isMajor) TactileColors.InkMuted else TactileColors.InkSubtle.copy(alpha = 0.6f)
                        drawLine(
                            color = tickColor,
                            start = Offset(x, size.height - 16.dp.toPx() - tickH),
                            end = Offset(x, size.height - 16.dp.toPx()),
                            strokeWidth = if (isMajor) 1.5.dp.toPx() else 1.dp.toPx()
                        )
                    }

                    val needleX = pad + fraction * trackW
                    drawLine(
                        color = TactileColors.Orange,
                        start = Offset(needleX, 4.dp.toPx()),
                        end = Offset(needleX, size.height),
                        strokeWidth = 2.dp.toPx()
                    )
                    drawCircle(
                        color = TactileColors.Orange,
                        radius = 4.5.dp.toPx(),
                        center = Offset(needleX, 6.dp.toPx())
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val labels = if (isDualBt) {
                        listOf("-300", "-150", "0", "+150", "+300")
                    } else {
                        listOf("0", "75", "150", "225", "300")
                    }
                    labels.forEach { label ->
                        Text(
                            text = label,
                            fontSize = 8.sp,
                            fontFamily = Mono,
                            color = TactileColors.InkMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.width(24.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(-10 to "−10", -1 to "−1", 1 to "+1", 10 to "+10").forEach { (delta, label) ->
                    Surface(
                        onClick = { onDelayChanged((clamped + delta).coerceIn(minDelay, maxDelay)) },
                        shape = RoundedCornerShape(8.dp),
                        color = TactileColors.Well,
                        border = BorderStroke(1.dp, TactileColors.BorderStrong),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = Mono,
                            color = TactileColors.Ink,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    0 to "0 ms",
                    40 to "40 LL",
                    120 to "120 AAC",
                    180 to "180 Hi"
                ).forEach { (presetMs, presetLabel) ->
                    val selected = clamped == presetMs
                    Surface(
                        onClick = { onDelayChanged(presetMs) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) TactileColors.Ink else TactileColors.WellDeep,
                        border = BorderStroke(
                            1.dp,
                            if (selected) TactileColors.Ink else TactileColors.BorderStrong
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = presetLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = Mono,
                            color = if (selected) Color.White else TactileColors.Ink,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
                        )
                    }
                }
            }

            if (canSyncPing) {
                Surface(
                    onClick = {
                        if (pingActive) {
                            syncPingPlayer.stop()
                            pingActive = false
                        } else {
                            syncPingPlayer.startSyncPing(pingDev1, pingDev2, clamped)
                            pingActive = true
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (pingActive) TactileColors.Orange else TactileColors.WellDeep,
                    border = BorderStroke(
                        1.dp,
                        if (pingActive) TactileColors.Orange else TactileColors.BorderStrong
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (pingActive) {
                            "■ Stop Ear Sync Ping · Align clicks into 1 beat"
                        } else {
                            "♪ Ear Sync Ping · Test alignment live"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (pingActive) Color.White else TactileColors.Ink,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DockedTransportBar(
    isRunning: Boolean,
    activeSourceTab: SourceTab,
    activeMode: OutputMode,
    onPrimaryAction: () -> Unit,
    onSnapSync: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(TactileColors.Dock)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(TactileColors.BorderStrong)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onPrimaryAction,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRunning) TactileColors.Ink else TactileColors.Orange,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                val label = when {
                    isRunning && activeSourceTab == SourceTab.WIFI_RECEIVER -> "■  Leave Wi-Fi Bridge"
                    isRunning -> "■  Stop ${activeMode.title}"
                    activeSourceTab == SourceTab.LOCAL_FILE -> "▶  Pick File & Start ${activeMode.title}"
                    activeSourceTab == SourceTab.WIFI_RECEIVER -> "▶  Join Wi-Fi Bridge"
                    else -> "▶  Start ${activeMode.title}"
                }
                Text(
                    text = label,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (activeSourceTab != SourceTab.WIFI_RECEIVER) {
                Surface(
                    onClick = onSnapSync,
                    shape = RoundedCornerShape(12.dp),
                    color = TactileColors.WellDeep,
                    border = BorderStroke(1.dp, TactileColors.BorderStrong),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "0 ms",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = Mono,
                            color = TactileColors.Ink
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuAndToolsSheet(
    captureState: AudioCaptureState,
    activeSourceTab: SourceTab,
    wiredDevice: OutputDevice?,
    bluetoothDevice: OutputDevice?,
    secondBluetoothDevice: OutputDevice?,
    capabilityReport: DeviceCapabilityReport?,
    localWiredVolume: Float,
    localBluetoothVolume: Float,
    localThirdVolume: Float,
    onSelectSourceTab: (SourceTab) -> Unit,
    onPickLocalFile: () -> Unit,
    onRescanCapabilities: () -> Unit,
    onShowGuide: () -> Unit = {},
    onDone: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Audio Source & Tools",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Ink
                    )
                    Text(
                        text = if (captureState.isRunning) {
                            "Stop stream to switch audio source"
                        } else {
                            "Choose what feeds your active output mode"
                        },
                        fontSize = 11.sp,
                        color = TactileColors.InkMuted
                    )
                }
                Surface(
                    onClick = onDone,
                    shape = RoundedCornerShape(8.dp),
                    color = TactileColors.WellDeep,
                    border = BorderStroke(1.dp, TactileColors.BorderStrong)
                ) {
                    Text(
                        text = "Done",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = TactileColors.Ink,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Source cards (System Apps vs Local Audio File)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Audio Source",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TactileColors.InkMuted
                )

                val sysSelected = activeSourceTab == SourceTab.SYSTEM
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (sysSelected) TactileColors.SurfaceElevated else TactileColors.Well,
                    border = BorderStroke(
                        width = if (sysSelected) 1.5.dp else 1.dp,
                        color = if (sysSelected) TactileColors.Ink else TactileColors.BorderStrong
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !captureState.isRunning) {
                            onSelectSourceTab(SourceTab.SYSTEM)
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "System Apps",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TactileColors.Ink
                        )
                        Text(
                            text = "Capture live audio from YouTube, Spotify, Apple Music, etc.",
                            fontSize = 11.sp,
                            color = TactileColors.InkMuted
                        )
                    }
                }

                val fileSelected = activeSourceTab == SourceTab.LOCAL_FILE
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (fileSelected) TactileColors.SurfaceElevated else TactileColors.Well,
                    border = BorderStroke(
                        width = if (fileSelected) 1.5.dp else 1.dp,
                        color = if (fileSelected) TactileColors.Ink else TactileColors.BorderStrong
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !captureState.isRunning) {
                            onSelectSourceTab(SourceTab.LOCAL_FILE)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "Local Audio File",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TactileColors.Ink
                            )
                            Text(
                                text = captureState.selectedLocalFileName
                                    ?: "MP3, WAV, or FLAC from phone storage",
                                fontSize = 11.sp,
                                color = TactileColors.InkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            onClick = onPickLocalFile,
                            enabled = !captureState.isRunning,
                            shape = RoundedCornerShape(8.dp),
                            color = TactileColors.Ink
                        ) {
                            Text(
                                text = "Pick File",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                val receiverSelected = activeSourceTab == SourceTab.WIFI_RECEIVER
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (receiverSelected) TactileColors.SurfaceElevated else TactileColors.Well,
                    border = BorderStroke(
                        width = if (receiverSelected) 1.5.dp else 1.dp,
                        color = if (receiverSelected) TactileColors.Ink else TactileColors.BorderStrong
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !captureState.isRunning) {
                            onSelectSourceTab(SourceTab.WIFI_RECEIVER)
                            onDone()
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Join Wi-Fi Bridge (Receiver)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TactileColors.Ink
                        )
                        Text(
                            text = "Listen to another phone's Dual Audio stream on this device.",
                            fontSize = 11.sp,
                            color = TactileColors.InkMuted
                        )
                    }
                }
            }
        }

        if (captureState.isRunning) {
            item {
                LiveDispatcherSection(
                    captureState = captureState,
                    wiredDevice = wiredDevice,
                    bluetoothDevice = bluetoothDevice,
                    secondBluetoothDevice = secondBluetoothDevice,
                    localWiredVolume = localWiredVolume,
                    localBluetoothVolume = localBluetoothVolume,
                    localThirdVolume = localThirdVolume
                )
            }
        }

        item {
            SpikeScreenSection(
                wired = wiredDevice?.info,
                bluetooth = bluetoothDevice?.info
            )
        }

        if (capabilityReport != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = TactileColors.Surface,
                    border = BorderStroke(1.dp, TactileColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = capabilityReport.headline,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TactileColors.Ink
                            )
                            Text(
                                text = "LE Audio: ${if (capabilityReport.leAudioSupported) "Yes" else "No"} · Auracast: ${if (capabilityReport.auracastSupported) "Yes" else "No"}",
                                fontSize = 10.sp,
                                fontFamily = Mono,
                                color = TactileColors.InkMuted
                            )
                        }
                        Surface(
                            onClick = onRescanCapabilities,
                            shape = RoundedCornerShape(8.dp),
                            color = TactileColors.WellDeep,
                            border = BorderStroke(1.dp, TactileColors.BorderStrong)
                        ) {
                            Text(
                                text = "Re-scan",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TactileColors.Ink,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        item {
            Surface(
                onClick = onShowGuide,
                shape = RoundedCornerShape(12.dp),
                color = TactileColors.Surface,
                border = BorderStroke(1.dp, TactileColors.Border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Quick-Start Guide",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TactileColors.Ink
                        )
                        Text(
                            text = "View the 3-step setup & sync walkthrough",
                            fontSize = 10.sp,
                            color = TactileColors.InkMuted
                        )
                    }
                    Text(
                        text = "Open →",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Orange
                    )
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = TactileColors.Well,
                border = BorderStroke(1.dp, TactileColors.BorderStrong),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Tip: Plug in wired headphones or USB audio first, then connect Bluetooth devices so Android keeps all outputs active.",
                    fontSize = 11.sp,
                    color = TactileColors.InkMuted,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveDispatcherSection(
    captureState: AudioCaptureState,
    wiredDevice: OutputDevice?,
    bluetoothDevice: OutputDevice?,
    secondBluetoothDevice: OutputDevice?,
    localWiredVolume: Float,
    localBluetoothVolume: Float,
    localThirdVolume: Float
) {
    val wired = captureState.wiredTelemetry
    val bt = captureState.bluetoothTelemetry
    val third = captureState.thirdTelemetry

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Live Dispatcher Telemetry",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = TactileColors.Ink
            )
            Text(
                text = "CH 1 (${deviceTitle(wiredDevice, "Wired")}): ${wired?.routedName ?: "Direct"} · ${(wired?.bytesWritten ?: 0L) / 1024} KB · ${localWiredVolume.roundToInt()}% · ${wired?.delayMs ?: captureState.wiredDelayMs} ms",
                fontSize = 10.sp,
                fontFamily = Mono,
                color = TactileColors.InkMuted
            )
            Text(
                text = "CH 2 (${deviceTitle(bluetoothDevice, "BT 1")}): ${bt?.routedName ?: "Direct"} · ${(bt?.bytesWritten ?: 0L) / 1024} KB · ${localBluetoothVolume.roundToInt()}% · ${bt?.delayMs ?: 0} ms",
                fontSize = 10.sp,
                fontFamily = Mono,
                color = TactileColors.InkMuted
            )
            if (captureState.mirrorRoute == MirrorRoute.TRIPLE_OUTPUT || third != null) {
                Text(
                    text = "CH 3 (${deviceTitle(secondBluetoothDevice, "BT 2")}): ${third?.routedName ?: "Direct"} · ${(third?.bytesWritten ?: 0L) / 1024} KB · ${localThirdVolume.roundToInt()}% · ${third?.delayMs ?: 0} ms",
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    color = TactileColors.InkMuted
                )
            }
        }
    }
}

@Composable
private fun SpikeScreenSection(
    wired: AudioDeviceInfo?,
    bluetooth: AudioDeviceInfo?
) {
    val player = remember { SpikePlayer() }
    var activeTest by remember { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        onDispose { player.stop() }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = TactileColors.Surface,
        border = BorderStroke(1.dp, TactileColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Phase 0 Tone Tester",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = TactileColors.Ink
            )
            Text(
                text = "Send synthesized test tones to verify physical routes.",
                fontSize = 11.sp,
                color = TactileColors.InkMuted
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = {
                        player.start(wired, null)
                        activeTest = "Wired 440Hz"
                    },
                    enabled = wired != null,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Wired 440Hz", fontSize = 11.sp)
                }

                OutlinedButton(
                    onClick = {
                        player.start(null, bluetooth)
                        activeTest = "BT 880Hz"
                    },
                    enabled = bluetooth != null,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("BT 880Hz", fontSize = 11.sp)
                }
            }

            Button(
                onClick = {
                    player.start(wired, bluetooth)
                    activeTest = "Both Active"
                },
                enabled = wired != null && bluetooth != null,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TactileColors.Ink,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Test Both at Once", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            if (activeTest != null) {
                OutlinedButton(
                    onClick = {
                        player.stop()
                        activeTest = null
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop Tone ($activeTest)", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun PocketModeOverlay(
    delayMs: Int,
    onWake: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF050505))
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onWake() })
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(24.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(TactileColors.Orange)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Pocket Mode Active",
                color = Color(0xFFB8B3A7),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "$delayMs ms sync · Double-tap anywhere to wake",
                color = Color(0xFF66625A),
                fontSize = 12.sp,
                fontFamily = Mono,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun MoonIcon(color: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.68f, h * 0.14f)
            cubicTo(
                w * 0.30f, h * 0.14f,
                w * 0.14f, h * 0.42f,
                w * 0.22f, h * 0.68f
            )
            cubicTo(
                w * 0.30f, h * 0.90f,
                w * 0.60f, h * 0.94f,
                w * 0.84f, h * 0.74f
            )
            cubicTo(
                w * 0.58f, h * 0.78f,
                w * 0.42f, h * 0.56f,
                w * 0.48f, h * 0.34f
            )
            cubicTo(
                w * 0.52f, h * 0.22f,
                w * 0.58f, h * 0.17f,
                w * 0.68f, h * 0.14f
            )
            close()
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun LinesIcon(color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val stroke = 1.6.dp.toPx()
        val ys = listOf(0.22f, 0.5f, 0.78f)
        ys.forEach { yf ->
            val y = size.height * yf
            drawLine(
                color = color,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun LocalPlaybackControlsCard(
    fileName: String,
    positionMs: Long,
    durationMs: Long,
    isPaused: Boolean,
    onTogglePause: () -> Unit,
    onSeekTo: (Long) -> Unit
) {
    val safeDuration = max(durationMs, 1L)
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(positionMs.toFloat()) }

    LaunchedEffect(positionMs, isScrubbing) {
        if (!isScrubbing) {
            scrubPositionMs = positionMs.coerceIn(0L, safeDuration).toFloat()
        }
    }

    val displayedPosMs = if (isScrubbing) {
        scrubPositionMs.roundToInt().toLong().coerceIn(0L, safeDuration)
    } else {
        positionMs.coerceIn(0L, safeDuration)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = TactileColors.SurfaceElevated,
        border = BorderStroke(1.dp, TactileColors.BorderStrong),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = onTogglePause,
                    shape = RoundedCornerShape(10.dp),
                    color = if (isPaused) TactileColors.Green else TactileColors.Ink
                ) {
                    Text(
                        text = if (isPaused) "▶ Resume" else "❚❚ Pause",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TactileColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (durationMs > 0L) {
                            "${formatPlaybackTimeMs(displayedPosMs)} / ${formatPlaybackTimeMs(durationMs)}"
                        } else {
                            formatPlaybackTimeMs(displayedPosMs)
                        },
                        fontSize = 11.sp,
                        fontFamily = Mono,
                        color = TactileColors.InkMuted
                    )
                }
            }

            if (durationMs > 0L) {
                Slider(
                    value = scrubPositionMs.coerceIn(0f, safeDuration.toFloat()),
                    onValueChange = { newValue ->
                        isScrubbing = true
                        scrubPositionMs = newValue
                    },
                    onValueChangeFinished = {
                        val targetMs = scrubPositionMs.roundToInt().toLong().coerceIn(0L, durationMs)
                        isScrubbing = false
                        onSeekTo(targetMs)
                    },
                    valueRange = 0f..safeDuration.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = TactileColors.Orange,
                        activeTrackColor = TactileColors.Orange,
                        inactiveTrackColor = TactileColors.WellDeep
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private fun formatPlaybackTimeMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%02d:%02d".format(minutes, seconds)
}

private fun deviceTitle(device: OutputDevice?, fallback: String): String {
    if (device == null) return fallback
    return device.productName.takeIf { it.isNotBlank() && it != "Default Audio Device" }
        ?: device.typeName
}

private fun routeToMode(route: MirrorRoute): OutputMode = when (route) {
    MirrorRoute.DUAL_BLUETOOTH -> OutputMode.DUAL_BT
    MirrorRoute.TRIPLE_OUTPUT -> OutputMode.TRIPLE
    MirrorRoute.WIFI_BRIDGE -> OutputMode.WIFI_BRIDGE
    else -> OutputMode.WIRED_BT
}
