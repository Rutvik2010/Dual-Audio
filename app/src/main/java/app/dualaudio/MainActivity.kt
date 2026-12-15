package app.dualaudio

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.dualaudio.audio.DeviceCapabilityReport
import app.dualaudio.audio.DeviceCapabilityScanner
import app.dualaudio.audio.DualBtSupportStatus
import app.dualaudio.audio.OutputDevices
import app.dualaudio.audio.WifiBridgeDiscovery
import app.dualaudio.data.AppUpdate
import app.dualaudio.data.AppUpdater
import app.dualaudio.data.MirrorRoute
import app.dualaudio.data.SettingsPreferences
import app.dualaudio.data.UpdateState
import app.dualaudio.service.DualAudioService
import app.dualaudio.ui.DualAudioScreen
import app.dualaudio.ui.UpdateDialog
import app.dualaudio.ui.theme.DualAudioTheme

class MainActivity : ComponentActivity() {

    /** Mirrors PowerManager.isIgnoringBatteryOptimizations so Compose can react to it. */
    private var batteryOptimizationIgnored by mutableStateOf(false)
    private var permissionRefreshTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        setShowWhenLocked(true)
        setTurnScreenOn(true)

        batteryOptimizationIgnored = isIgnoringBatteryOptimizations()

        // Restore saved preferences on app launch
        val savedDelay = SettingsPreferences.getWiredDelayMs(this)
        DualAudioService.setWiredDelay(this, savedDelay)

        val savedWiredVolume = SettingsPreferences.getWiredVolumePercent(this)
        DualAudioService.setWiredVolume(this, savedWiredVolume)

        setContent {
            DualAudioTheme {
                MainAppContent()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DualAudioService.bindClient(this)
        AppUpdater.check(this)
    }

    override fun onResume() {
        super.onResume()
        // The user may have changed settings/permissions while we were in the background.
        batteryOptimizationIgnored = isIgnoringBatteryOptimizations()
        permissionRefreshTick++
    }

    override fun onStop() {
        DualAudioService.unbindClient(this)
        super.onStop()
    }

    @Composable
    private fun MainAppContent() {
        val audioManager = remember { getSystemService(AudioManager::class.java) }
        val projectionManager = remember { getSystemService(MediaProjectionManager::class.java) }

        var connectedDevices by remember { mutableStateOf(OutputDevices.list(audioManager)) }
        var connectedA2dpNames by remember { mutableStateOf<List<String>>(emptyList()) }
        val captureState by DualAudioService.captureState.collectAsState()

        fun refreshA2dpNames() {
            OutputDevices.queryConnectedA2dpNames(this@MainActivity) { names ->
                connectedA2dpNames = names
            }
        }

        fun readSystemMusicVolume(): Int {
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            return ((current.toFloat() / max) * 100).toInt()
        }

        // Initialize system volume and main route status
        DisposableEffect(Unit) {
            DualAudioService.updateBluetoothVolume(readSystemMusicVolume())
            DualAudioService.updateBluetoothMainStatus(OutputDevices.isBluetoothMainOutput(audioManager))
            onDispose {}
        }

        // 1. Dynamic audio device watcher (wired plug/unplug, Bluetooth connect/disconnect)
        DisposableEffect(audioManager) {
            refreshA2dpNames()
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    connectedDevices = OutputDevices.list(audioManager)
                    DualAudioService.updateBluetoothMainStatus(OutputDevices.isBluetoothMainOutput(audioManager))
                    refreshA2dpNames()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    connectedDevices = OutputDevices.list(audioManager)
                    DualAudioService.updateBluetoothMainStatus(OutputDevices.isBluetoothMainOutput(audioManager))
                    refreshA2dpNames()
                }
            }
            audioManager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))

            val a2dpFilter = IntentFilter(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            val a2dpReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    refreshA2dpNames()
                }
            }
            ContextCompat.registerReceiver(
                this@MainActivity,
                a2dpReceiver,
                a2dpFilter,
                ContextCompat.RECEIVER_EXPORTED
            )

            onDispose {
                audioManager.unregisterAudioDeviceCallback(callback)
                try {
                    unregisterReceiver(a2dpReceiver)
                } catch (_: IllegalArgumentException) {
                }
            }
        }

        // 2. Hardware volume rocker listener (syncs system volume changes to UI)
        DisposableEffect(audioManager) {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val streamType = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
                    if (streamType == AudioManager.STREAM_MUSIC) {
                        DualAudioService.updateBluetoothVolume(readSystemMusicVolume())
                    }
                }
            }
            ContextCompat.registerReceiver(
                this@MainActivity,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            onDispose {
                try {
                    unregisterReceiver(receiver)
                } catch (_: IllegalArgumentException) {
                    // Already unregistered.
                }
            }
        }

        // 3. Audio playback route watcher (detects when Apple Music, Spotify, YouTube routes change)
        DisposableEffect(audioManager) {
            val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) {
                    DualAudioService.updateBluetoothMainStatus(OutputDevices.isBluetoothMainOutput(audioManager))
                }
            }
            audioManager.registerAudioPlaybackCallback(playbackCallback, Handler(Looper.getMainLooper()))
            onDispose {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            }
        }

        var pendingMirrorRoute by remember { mutableStateOf(SettingsPreferences.getMirrorRoute(this)) }
        var savedBridgeUrl by remember { mutableStateOf(SettingsPreferences.getLastBridgeUrl(this)) }
        var discoveredBridgeUrl by remember { mutableStateOf<String?>(null) }
        var showCapabilityScanCard by remember { mutableStateOf(!SettingsPreferences.isInitialScanDone(this)) }
        var showOnboardingGuide by remember { mutableStateOf(!SettingsPreferences.isOnboardingDone(this)) }
        var lastAppliedBtDevice by remember { mutableStateOf<String?>(null) }
        var permissionsPrompted by remember { mutableStateOf(SettingsPreferences.hasPromptedPermissions(this)) }
        val refreshKey = permissionRefreshTick

        val missingPermissions = remember(refreshKey) {
            buildList {
                if (ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.RECORD_AUDIO)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }

        val missingSummary = remember(missingPermissions) {
            missingPermissions.joinToString(", ") { perm ->
                when (perm) {
                    Manifest.permission.RECORD_AUDIO -> "Audio Capture"
                    Manifest.permission.BLUETOOTH_CONNECT -> "Bluetooth Devices"
                    Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
                    else -> perm.substringAfterLast('.')
                }
            }
        }

        val primaryBtName = OutputDevices.firstBluetooth(connectedDevices)?.productName
            ?.takeIf { it.isNotBlank() && it != "Default Audio Device" }
        val rememberedDeviceName = remember(primaryBtName, captureState.wiredDelayMs) {
            if (primaryBtName != null && SettingsPreferences.getDelayForDevice(this, primaryBtName) != null) {
                primaryBtName
            } else {
                null
            }
        }

        androidx.compose.runtime.LaunchedEffect(primaryBtName, captureState.isRunning) {
            if (primaryBtName != null && !captureState.isRunning && primaryBtName != lastAppliedBtDevice) {
                lastAppliedBtDevice = primaryBtName
                SettingsPreferences.getDelayForDevice(this@MainActivity, primaryBtName)?.let { saved ->
                    SettingsPreferences.setWiredDelayMs(this@MainActivity, saved)
                    DualAudioService.setWiredDelay(this@MainActivity, saved)
                }
            }
        }

        var capabilityReport by remember {
            mutableStateOf(
                DeviceCapabilityScanner.scan(
                    context = this,
                    audioManager = audioManager,
                    connectedDevices = connectedDevices,
                    connectedA2dpNames = connectedA2dpNames
                )
            )
        }

        androidx.compose.runtime.LaunchedEffect(connectedDevices, connectedA2dpNames) {
            val report = DeviceCapabilityScanner.scan(
                context = this@MainActivity,
                audioManager = audioManager,
                connectedDevices = connectedDevices,
                connectedA2dpNames = connectedA2dpNames
            )
            capabilityReport = report
            if (report.dualBtStatus == DualBtSupportStatus.DUAL_BT_SUPPORTED) {
                SettingsPreferences.setConfirmedDualBt(this@MainActivity, true)
            }
        }

        // 4. Passive LAN/Hotspot discovery so a 2nd phone detects an active Wi-Fi Bridge automatically
        DisposableEffect(captureState.isRunning) {
            if (captureState.isRunning) {
                discoveredBridgeUrl = null
                onDispose {}
            } else {
                val discovery = WifiBridgeDiscovery { url ->
                    discoveredBridgeUrl = url
                }
                discovery.start()
                onDispose {
                    discovery.stop()
                }
            }
        }

        // 3. MediaProjection Intent Launcher
        val projectionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
        ) { result ->
            android.util.Log.i("DualAudio", "projectionLauncher result: resultCode=${result.resultCode}, data=${result.data}")
            if (result.resultCode == RESULT_OK && result.data != null) {
                DualAudioService.startSystemCapture(this, result.resultCode, result.data!!, pendingMirrorRoute)
            } else {
                Toast.makeText(this, "Capture permission cancelled", Toast.LENGTH_SHORT).show()
            }
        }

        // 4. Local Audio File Picker Launcher
        val filePickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri: Uri? ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Some document providers only grant a temporary read permission.
                }
                val fileName = queryFileName(uri) ?: "Audio File"
                val localRoute = when (pendingMirrorRoute) {
                    MirrorRoute.DUAL_BLUETOOTH,
                    MirrorRoute.TRIPLE_OUTPUT,
                    MirrorRoute.WIFI_BRIDGE -> pendingMirrorRoute
                    else -> MirrorRoute.BOTH_OUTPUTS
                }
                DualAudioService.startLocalFile(this, uri, fileName, localRoute)
            }
        }

        // 5. Screen Capture Intent Helper (Android 14 & 15 entire display support)
        fun getScreenCaptureIntent(): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val config = android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()
                projectionManager.createScreenCaptureIntent(config)
            } else {
                projectionManager.createScreenCaptureIntent()
            }
        }

        var pendingCaptureOnGrant by remember { mutableStateOf(false) }

        // 6. Runtime Permissions Launcher
        val permissionsLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestMultiplePermissions()
        ) { grants ->
            permissionRefreshTick++
            refreshA2dpNames()
            if (pendingCaptureOnGrant) {
                pendingCaptureOnGrant = false
                val recordAudioGranted = grants[Manifest.permission.RECORD_AUDIO]
                    ?: (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED)
                if (recordAudioGranted) {
                    projectionLauncher.launch(getScreenCaptureIntent())
                } else {
                    Toast.makeText(this, "Audio capture permission is required", Toast.LENGTH_LONG).show()
                }
            }
        }

        fun requestMissingPermissions(startCaptureAfterGrant: Boolean = false) {
            if (missingPermissions.isEmpty()) {
                if (startCaptureAfterGrant) {
                    projectionLauncher.launch(getScreenCaptureIntent())
                }
                return
            }
            val shouldOpenSettings = permissionsPrompted &&
                missingPermissions.none {
                    ActivityCompat.shouldShowRequestPermissionRationale(this@MainActivity, it)
                }
            if (shouldOpenSettings) {
                val settingsIntent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
                try {
                    startActivity(settingsIntent)
                    Toast.makeText(
                        this,
                        "Enable Permissions in Settings, then return to DualAudio",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                }
                return
            }
            permissionsPrompted = true
            SettingsPreferences.setPromptedPermissions(this, true)
            pendingCaptureOnGrant = startCaptureAfterGrant
            permissionsLauncher.launch(missingPermissions.toTypedArray())
        }

        fun launchSystemCaptureFlow(route: MirrorRoute) {
            if (captureState.isRunning) {
                Toast.makeText(this, "DualAudio is already running", Toast.LENGTH_SHORT).show()
                return
            }
            pendingMirrorRoute = route
            SettingsPreferences.setMirrorRoute(this, route)

            if (missingPermissions.isEmpty()) {
                projectionLauncher.launch(getScreenCaptureIntent())
            } else {
                requestMissingPermissions(startCaptureAfterGrant = true)
            }
        }

        // Effects only run while the app is on screen, so a download that finishes in the background
        // opens Android's install screen when the user comes back.
        val updateState = AppUpdater.state
        androidx.compose.runtime.LaunchedEffect(updateState) {
            if (updateState is UpdateState.ReadyToInstall) startActivity(updateState.confirm)
        }
        // Asked before the download: if Android's installer has to ask instead, it cancels the install.
        var updateAwaitingPermission by remember { mutableStateOf<AppUpdate?>(null) }
        val installPermissionLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult()
        ) {
            val update = updateAwaitingPermission
            updateAwaitingPermission = null
            if (update != null && packageManager.canRequestPackageInstalls()) AppUpdater.download(this, update)
        }
        // Installing restarts the app, so never interrupt playback with the offer.
        if (!showOnboardingGuide && !captureState.isRunning) {
            UpdateDialog(
                state = updateState,
                onUpdate = { update ->
                    if (packageManager.canRequestPackageInstalls()) {
                        AppUpdater.download(this, update)
                    } else {
                        updateAwaitingPermission = update
                        Toast.makeText(
                            this,
                            "Turn on \"Allow from this source\", then go back to start the update",
                            Toast.LENGTH_LONG
                        ).show()
                        installPermissionLauncher.launch(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        )
                    }
                },
                onLater = { AppUpdater.state = UpdateState.None }
            )
        }

        Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
            DualAudioScreen(
                captureState = captureState,
                connectedDevices = connectedDevices,
                connectedA2dpNames = connectedA2dpNames,
                initialMirrorRoute = pendingMirrorRoute,
                onMirrorRouteChanged = { route ->
                    pendingMirrorRoute = route
                    SettingsPreferences.setMirrorRoute(this, route)
                },
                onStartSystemCaptureRequested = { route -> launchSystemCaptureFlow(route) },
                onPickLocalFileRequested = { filePickerLauncher.launch(arrayOf("audio/*")) },
                initialBridgeUrl = savedBridgeUrl,
                discoveredBridgeUrl = discoveredBridgeUrl,
                capabilityReport = capabilityReport,
                showCapabilityScanCard = showCapabilityScanCard,
                onDismissCapabilityCard = {
                    showCapabilityScanCard = false
                    SettingsPreferences.setInitialScanDone(this, true)
                },
                onRescanCapabilities = {
                    connectedDevices = OutputDevices.list(audioManager)
                    refreshA2dpNames()
                    val fresh = DeviceCapabilityScanner.scan(
                        context = this,
                        audioManager = audioManager,
                        connectedDevices = connectedDevices,
                        connectedA2dpNames = connectedA2dpNames
                    )
                    capabilityReport = fresh
                    showCapabilityScanCard = true
                },
                onStartWifiReceiverRequested = { url, pin ->
                    val cleaned = url.trimEnd('/')
                    if (cleaned.isEmpty()) {
                        Toast.makeText(this, "Enter the Host phone's link first", Toast.LENGTH_SHORT).show()
                    } else if (pin.length != 6) {
                        Toast.makeText(this, "Enter the 6-digit PIN shown on the host phone", Toast.LENGTH_SHORT).show()
                    } else {
                        savedBridgeUrl = cleaned
                        SettingsPreferences.setLastBridgeUrl(this, cleaned)
                        DualAudioService.startWifiReceiver(this, "$cleaned/?pin=$pin")
                    }
                },
                onStopRequested = { DualAudioService.stop(this) },
                onToggleLocalPause = { DualAudioService.toggleLocalPause(this) },
                onSeekLocalTo = { positionMs -> DualAudioService.seekLocalTo(this, positionMs) },
                onLatencyDelayChanged = { delayMs ->
                    SettingsPreferences.setWiredDelayMs(this, delayMs)
                    OutputDevices.firstBluetooth(connectedDevices)?.productName?.let { btName ->
                        SettingsPreferences.setDelayForDevice(this, btName, delayMs)
                    }
                    DualAudioService.setWiredDelay(this, delayMs)
                },
                onWiredVolumeChanged = { percent ->
                    SettingsPreferences.setWiredVolumePercent(this, percent)
                    DualAudioService.setWiredVolume(this, percent)
                },
                onThirdVolumeChanged = { percent ->
                    DualAudioService.setThirdVolume(this, percent)
                },
                onBluetoothVolumeChanged = { percent ->
                    val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val newIndex = ((percent.toFloat() / 100f) * max).roundToInt().coerceIn(0, max)
                    val currentIndex = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    if (newIndex != currentIndex) {
                        try {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newIndex, 0)
                        } catch (_: Exception) {}
                    }
                    DualAudioService.updateBluetoothVolume(percent)
                },
                batteryOptimizationIgnored = batteryOptimizationIgnored,
                onRequestBatteryExemption = { requestIgnoreBatteryOptimizations() },
                missingPermissionsCount = if (permissionsPrompted || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) missingPermissions.size else 0,
                missingPermissionSummary = missingSummary,
                onRequestPermissions = { requestMissingPermissions(startCaptureAfterGrant = false) },
                showOnboardingGuide = showOnboardingGuide,
                onOpenOnboardingGuide = { showOnboardingGuide = true },
                onDismissOnboardingGuide = {
                    showOnboardingGuide = false
                    SettingsPreferences.setOnboardingDone(this, true)
                },
                rememberedDeviceName = rememberedDeviceName,
                modifier = Modifier.padding(innerPadding)
            )
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        return try {
            val pm = getSystemService(PowerManager::class.java) ?: return false
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Asks Android to stop battery-optimising DualAudio. Without this, aggressive OEM battery
     * managers (common on Motorola, Xiaomi, Samsung, OnePlus...) kill background audio the moment
     * the screen turns off, even though the app runs a foreground service.
     */
    private fun requestIgnoreBatteryOptimizations() {
        if (isIgnoringBatteryOptimizations()) {
            batteryOptimizationIgnored = true
            Toast.makeText(this, "Battery optimisation is already disabled for DualAudio", Toast.LENGTH_SHORT).show()
            return
        }

        val directIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(directIntent)
            return
        } catch (_: Exception) {
            // Some OEMs remove this activity; fall back to the settings list.
        }

        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Open Settings → Apps → DualAudio → Battery → Unrestricted",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun queryFileName(uri: Uri): String? {
        var name: String? = null
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                name = cursor.getString(nameIndex)
            }
        }
        return name
    }
}
