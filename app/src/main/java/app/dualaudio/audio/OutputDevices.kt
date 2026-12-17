package app.dualaudio.audio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.dualaudio.data.MirrorRoute

/** Simple category for an audio output device. */
enum class OutputKind {
    WIRED,
    BLUETOOTH,
    OTHER
}

/**
 * Clean data model representing an audio output device discovered by AudioManager.
 */
data class OutputDevice(
    val info: AudioDeviceInfo, // Reference to underlying Android device
    val id: Int,
    val type: Int,
    val typeName: String,
    val productName: String,
    val kind: OutputKind,
) {
    val label: String
        get() = "$typeName – $productName (ID: $id)"
}

/** Snapshot of physical outputs used for 3-device mode (Wired + BT 1 + BT 2). */
data class TripleOutputDevices(
    val wired: OutputDevice?,
    val bluetooth1: OutputDevice?,
    val bluetooth2: OutputDevice?,
    val activeSystemDevice: OutputDevice?
)

/**
 * Utility functions for scanning and classifying system audio output devices.
 */
object OutputDevices {

    private val WIRED_TYPES = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET
    )

    /** Returns all available output devices detected by AudioManager. */
    fun list(audioManager: AudioManager): List<OutputDevice> {
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { info ->
            OutputDevice(
                info = info,
                id = info.id,
                type = info.type,
                typeName = typeName(info.type),
                productName = info.productName.toString().ifEmpty { "Default Audio Device" },
                kind = kindOf(info.type)
            )
        }
    }

    /** Picks the route for what is connected, so nobody has to choose a mode by hand. */
    fun automaticRoute(hasWired: Boolean, bluetoothCount: Int): MirrorRoute = when {
        bluetoothCount < 2 -> MirrorRoute.BLUETOOTH_ONLY
        hasWired -> MirrorRoute.TRIPLE_OUTPUT
        else -> MirrorRoute.DUAL_BLUETOOTH
    }

    /** Returns the first available wired headphone or headset device. */
    fun firstWired(devices: List<OutputDevice>): OutputDevice? =
        devices.firstOrNull { it.kind == OutputKind.WIRED }

    /** Returns the first available Bluetooth A2DP music device. */
    fun firstBluetooth(devices: List<OutputDevice>): OutputDevice? =
        devices.firstOrNull { it.kind == OutputKind.BLUETOOTH }

    /** Returns all available Bluetooth audio devices. */
    fun allBluetooth(devices: List<OutputDevice>): List<OutputDevice> =
        devices.filter { it.kind == OutputKind.BLUETOOTH }

    /** Returns the second connected Bluetooth device if available. */
    fun secondBluetooth(devices: List<OutputDevice>): OutputDevice? =
        allBluetooth(devices).getOrNull(1)

    /** Returns a pair of (first, second) connected Bluetooth devices. */
    fun bluetoothPair(devices: List<OutputDevice>): Pair<OutputDevice?, OutputDevice?> {
        val bt = allBluetooth(devices)
        return Pair(bt.getOrNull(0), bt.getOrNull(1))
    }

    /** Detects whether system media is currently streaming to Bluetooth A2DP by default. */
    @Suppress("DEPRECATION")
    fun isBluetoothMainOutput(audioManager: AudioManager): Boolean {
        // 1. On Android 13+ (API 33+), query system's resolved media routing directly using official public API!
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            try {
                val mediaAttrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .build()
                val devicesList = audioManager.getAudioDevicesForAttributes(mediaAttrs)
                if (devicesList.isNotEmpty()) {
                    for (dev in devicesList) {
                        val devType = dev.type
                        if (devType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                            (devType == AudioDeviceInfo.TYPE_BLE_HEADSET || devType == AudioDeviceInfo.TYPE_BLE_BROADCAST)) {
                            return true
                        }
                    }
                    return false
                }
            } catch (_: Exception) {}
        }

        // 2. Check active media playback configurations (e.g. Apple Music, YouTube)
        // (audioDeviceInfo only exists on Android 12+; Android 10/11 use the fallback below)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            val activeConfigs = audioManager.activePlaybackConfigurations
            val mediaTrack = activeConfigs.firstOrNull { config ->
                config.audioAttributes.usage == android.media.AudioAttributes.USAGE_MEDIA &&
                config.audioDeviceInfo != null
            }
            if (mediaTrack?.audioDeviceInfo != null) {
                val devType = mediaTrack.audioDeviceInfo!!.type
                return devType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    devType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    devType == AudioDeviceInfo.TYPE_BLE_BROADCAST
            }
        } catch (_: Exception) {}

        // 3. Fallback: check if wired output is currently connected; if wired is connected, wired is default
        val hasWired = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { 
            it.type in WIRED_TYPES
        }
        if (hasWired) return false

        @Suppress("DEPRECATION")
        return audioManager.isBluetoothA2dpOn
    }

    /**
     * Finds the exact physical device Android is currently routing USAGE_MEDIA to.
     */
    @Suppress("DEPRECATION")
    fun getActiveMediaOutputDevice(audioManager: AudioManager, allDevices: List<OutputDevice>): OutputDevice? {
        // 1. Android 13+ public API
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            try {
                val mediaAttrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .build()
                val routedDevs = audioManager.getAudioDevicesForAttributes(mediaAttrs)
                for (routed in routedDevs) {
                    val match = allDevices.firstOrNull { it.id == routed.id || it.type == routed.type }
                    if (match != null) return match
                }
            } catch (_: Exception) {}
        }

        // 2. Active media playback configuration (e.g. Spotify, Apple Music, YouTube)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) try {
            val activeConfigs = audioManager.activePlaybackConfigurations
            val mediaConfig = activeConfigs.firstOrNull { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_MEDIA && it.audioDeviceInfo != null }
            val mediaDev = mediaConfig?.audioDeviceInfo
            if (mediaDev != null) {
                val match = allDevices.firstOrNull { it.id == mediaDev.id || it.type == mediaDev.type }
                if (match != null) return match
            }
        } catch (_: Exception) {}

        // 3. Fallback using isBluetoothMainOutput
        return if (isBluetoothMainOutput(audioManager)) {
            firstBluetooth(allDevices) ?: firstWired(allDevices)
        } else {
            firstWired(allDevices) ?: firstBluetooth(allDevices)
        }
    }

    /**
     * Resolves the real-time active audio roles: (Main Device, Mirrored Device).
     * Main device is the physical sink Android is currently playing media to.
     * Mirrored device is the secondary sink DualAudio should mirror to.
     */
    fun resolveActiveRoles(
        audioManager: AudioManager,
        allDevices: List<OutputDevice>,
        mirrorRoute: app.dualaudio.data.MirrorRoute
    ): Pair<OutputDevice?, OutputDevice?> {
        val wired = firstWired(allDevices)
        val bluetooth = firstBluetooth(allDevices)
        val btPair = bluetoothPair(allDevices)

        if (mirrorRoute == app.dualaudio.data.MirrorRoute.DUAL_BLUETOOTH) {
            val bt1 = btPair.first
            val bt2 = btPair.second
            return Pair(bt1, bt2)
        }

        // DualAudio feeds both outputs itself here, so keep Wired second: the delay and the "Wired"
        // volume always apply to the second output.
        if (mirrorRoute == app.dualaudio.data.MirrorRoute.BOTH_OUTPUTS && wired != null && bluetooth != null) {
            return Pair(bluetooth, wired)
        }

        // Check which device is the active media sink right now
        val activeMediaDev = getActiveMediaOutputDevice(audioManager, allDevices)

        // If the active media sink is Bluetooth, Main = Bluetooth, Mirrored = Wired
        // If the active media sink is Wired/USB, Main = Wired, Mirrored = Bluetooth
        return if (activeMediaDev?.kind == OutputKind.BLUETOOTH) {
            Pair(bluetooth ?: activeMediaDev, wired)
        } else {
            Pair(wired ?: activeMediaDev, bluetooth)
        }
    }

    /**
     * Resolves all three physical devices (Wired + BT 1 + BT 2) plus whichever device Android
     * currently uses for direct media output.
     */
    fun resolveTripleOutputs(
        audioManager: AudioManager,
        allDevices: List<OutputDevice>
    ): TripleOutputDevices {
        val wired = firstWired(allDevices)
        val btPair = bluetoothPair(allDevices)
        val activeMediaDev = getActiveMediaOutputDevice(audioManager, allDevices)
        return TripleOutputDevices(
            wired = wired,
            bluetooth1 = btPair.first,
            bluetooth2 = btPair.second,
            activeSystemDevice = activeMediaDev
        )
    }

    /** Categorizes an audio device type integer into an OutputKind. */
    fun kindOf(type: Int): OutputKind = when (type) {
        in WIRED_TYPES -> OutputKind.WIRED
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> OutputKind.BLUETOOTH
        else -> {
            val isBle = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
            val isBleSpeaker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                type == AudioDeviceInfo.TYPE_BLE_SPEAKER
            if (isBle || isBleSpeaker) OutputKind.BLUETOOTH else OutputKind.OTHER
        }
    }

    /**
     * Queries BluetoothProfile.A2DP so standby connected headsets are still discovered even when
     * Android's AudioPolicy only exposes 1 active A2DP sink to AudioManager.getDevices().
     */
    @SuppressLint("MissingPermission")
    fun queryConnectedA2dpNames(context: Context, onResult: (List<String>) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            onResult(emptyList())
            return
        }
        val btManager = context.getSystemService(BluetoothManager::class.java)
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onResult(emptyList())
            return
        }
        try {
            adapter.getProfileProxy(
                context.applicationContext,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        val names = try {
                            (proxy as? BluetoothA2dp)?.connectedDevices
                                ?.mapNotNull { dev -> dev.name?.trim()?.takeIf { it.isNotEmpty() } }
                                ?: emptyList()
                        } catch (_: SecurityException) {
                            emptyList()
                        } finally {
                            try {
                                adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                            } catch (_: Exception) {
                            }
                        }
                        onResult(names)
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit
                },
                BluetoothProfile.A2DP
            )
        } catch (_: Exception) {
            onResult(emptyList())
        }
    }

    /** Converts an Android AudioDeviceInfo type constant into a human-readable name. */
    fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Built-in Earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Speaker"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset (with mic)"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "3.5mm Wired Headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO (telephony only)"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP (media/music)"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio Device"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Headset"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB Accessory"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing Aid"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Remote Submix"
        else -> "Other (Type $type)"
    }
}
