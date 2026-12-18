package app.dualaudio.data

import android.os.Bundle
import app.dualaudio.audio.OutputTrackTelemetry

enum class CaptureMode {
    IDLE,
    SYSTEM_CAPTURE,
    LOCAL_FILE,
    WIFI_RECEIVER
}

enum class MirrorRoute {
    WIRED_ONLY,      // Mirrors to Wired (best when other app plays to Bluetooth)
    BLUETOOTH_ONLY,  // Mirrors to Bluetooth (best when other app plays to Wired)
    BOTH_OUTPUTS,    // Streams to both (used for Local Audio File / Wired + BT)
    DUAL_BLUETOOTH,  // Streams to two Bluetooth devices simultaneously
    TRIPLE_OUTPUT,   // Streams to Wired + two Bluetooth devices simultaneously
    WIFI_BRIDGE      // Plays on active BT/Wired and streams over local Wi-Fi/Hotspot to 2nd phone
}

/**
 * Observable snapshot of the live audio capture and foreground service engine.
 */
data class AudioCaptureState(
    val mode: CaptureMode = CaptureMode.IDLE,
    val isRunning: Boolean = false,
    val mirrorRoute: MirrorRoute = MirrorRoute.BLUETOOTH_ONLY,
    val wiredDelayMs: Int = 0,
    val wiredVolumePercent: Int = 100,
    val bluetoothVolumePercent: Int = 80,
    val thirdVolumePercent: Int = 100,
    val isBluetoothMain: Boolean = true,
    val totalBytesProcessed: Long = 0L,
    val peakAmplitude: Float = 0f, // 0.0 to 1.0 for real-time audio VU meter
    val selectedLocalFileName: String? = null,
    val wiredDeviceId: Int? = null,
    val bluetoothDeviceId: Int? = null,
    val secondBluetoothDeviceId: Int? = null,
    val primaryDeviceName: String? = null,
    val mirroredDeviceName: String? = null,
    val secondBluetoothDeviceName: String? = null,
    val wiredTelemetry: OutputTrackTelemetry? = null,
    val bluetoothTelemetry: OutputTrackTelemetry? = null,
    val thirdTelemetry: OutputTrackTelemetry? = null,
    val bridgeUrl: String? = null,
    val bridgeClientCount: Int = 0,
    val localDurationMs: Long = 0L,
    val localPositionMs: Long = 0L,
    val isLocalPaused: Boolean = false,
    val statusMessage: String = "Ready to start",
    val errorMessage: String? = null,
    /** When the sleep timer stops playback, in elapsed realtime, or null when it is off. */
    val sleepAtMs: Long? = null
) {
    companion object {
        const val STATUS_IN_CALL = "Paused for a phone call"
        const val STATUS_SILENT = "No sound yet. Press play in your app. Some apps block sharing."
    }
}

/**
 * Packs/unpacks [AudioCaptureState] into a [Bundle] so the `:audio` service process can push
 * live telemetry and state updates to the UI process without extra dependencies.
 */
object AudioCaptureStateCodec {
    private const val K_MODE = "mode"
    private const val K_RUNNING = "running"
    private const val K_ROUTE = "route"
    private const val K_DELAY = "delay"
    private const val K_WIRED_VOL = "wired_vol"
    private const val K_BT_VOL = "bt_vol"
    private const val K_THIRD_VOL = "third_vol"
    private const val K_BT_MAIN = "bt_main"
    private const val K_BYTES = "bytes"
    private const val K_PEAK = "peak"
    private const val K_FILE_NAME = "file_name"
    private const val K_WIRED_ID = "wired_id"
    private const val K_BT_ID = "bt_id"
    private const val K_BT2_ID = "bt2_id"
    private const val K_PRIMARY_NAME = "primary_name"
    private const val K_MIRROR_NAME = "mirror_name"
    private const val K_BT2_NAME = "bt2_name"
    private const val K_WIRED_TEL = "wired_tel"
    private const val K_BT_TEL = "bt_tel"
    private const val K_THIRD_TEL = "third_tel"
    private const val K_BRIDGE_URL = "bridge_url"
    private const val K_BRIDGE_CLIENTS = "bridge_clients"
    private const val K_LOCAL_DUR = "local_dur"
    private const val K_LOCAL_POS = "local_pos"
    private const val K_LOCAL_PAUSED = "local_paused"
    private const val K_STATUS = "status"
    private const val K_ERROR = "error"
    private const val K_SLEEP_AT = "sleep_at"

    fun toBundle(state: AudioCaptureState): Bundle = Bundle().apply {
        putString(K_MODE, state.mode.name)
        putBoolean(K_RUNNING, state.isRunning)
        putString(K_ROUTE, state.mirrorRoute.name)
        putInt(K_DELAY, state.wiredDelayMs)
        putInt(K_WIRED_VOL, state.wiredVolumePercent)
        putInt(K_BT_VOL, state.bluetoothVolumePercent)
        putInt(K_THIRD_VOL, state.thirdVolumePercent)
        putBoolean(K_BT_MAIN, state.isBluetoothMain)
        putLong(K_BYTES, state.totalBytesProcessed)
        putFloat(K_PEAK, state.peakAmplitude)
        putString(K_FILE_NAME, state.selectedLocalFileName)
        state.wiredDeviceId?.let { putInt(K_WIRED_ID, it) }
        state.bluetoothDeviceId?.let { putInt(K_BT_ID, it) }
        state.secondBluetoothDeviceId?.let { putInt(K_BT2_ID, it) }
        putString(K_PRIMARY_NAME, state.primaryDeviceName)
        putString(K_MIRROR_NAME, state.mirroredDeviceName)
        putString(K_BT2_NAME, state.secondBluetoothDeviceName)
        state.wiredTelemetry?.let { putBundle(K_WIRED_TEL, telemetryToBundle(it)) }
        state.bluetoothTelemetry?.let { putBundle(K_BT_TEL, telemetryToBundle(it)) }
        state.thirdTelemetry?.let { putBundle(K_THIRD_TEL, telemetryToBundle(it)) }
        putString(K_BRIDGE_URL, state.bridgeUrl)
        putInt(K_BRIDGE_CLIENTS, state.bridgeClientCount)
        putLong(K_LOCAL_DUR, state.localDurationMs)
        putLong(K_LOCAL_POS, state.localPositionMs)
        putBoolean(K_LOCAL_PAUSED, state.isLocalPaused)
        putString(K_STATUS, state.statusMessage)
        putString(K_ERROR, state.errorMessage)
        state.sleepAtMs?.let { putLong(K_SLEEP_AT, it) }
    }

    fun fromBundle(bundle: Bundle): AudioCaptureState {
        val mode = try {
            CaptureMode.valueOf(bundle.getString(K_MODE, CaptureMode.IDLE.name))
        } catch (_: Exception) {
            CaptureMode.IDLE
        }
        val route = try {
            MirrorRoute.valueOf(bundle.getString(K_ROUTE, MirrorRoute.BLUETOOTH_ONLY.name))
        } catch (_: Exception) {
            MirrorRoute.BLUETOOTH_ONLY
        }
        return AudioCaptureState(
            mode = mode,
            isRunning = bundle.getBoolean(K_RUNNING, false),
            mirrorRoute = route,
            wiredDelayMs = bundle.getInt(K_DELAY, 0),
            wiredVolumePercent = bundle.getInt(K_WIRED_VOL, 100),
            bluetoothVolumePercent = bundle.getInt(K_BT_VOL, 80),
            thirdVolumePercent = bundle.getInt(K_THIRD_VOL, 100),
            isBluetoothMain = bundle.getBoolean(K_BT_MAIN, true),
            totalBytesProcessed = bundle.getLong(K_BYTES, 0L),
            peakAmplitude = bundle.getFloat(K_PEAK, 0f),
            selectedLocalFileName = bundle.getString(K_FILE_NAME),
            wiredDeviceId = if (bundle.containsKey(K_WIRED_ID)) bundle.getInt(K_WIRED_ID) else null,
            bluetoothDeviceId = if (bundle.containsKey(K_BT_ID)) bundle.getInt(K_BT_ID) else null,
            secondBluetoothDeviceId = if (bundle.containsKey(K_BT2_ID)) bundle.getInt(K_BT2_ID) else null,
            primaryDeviceName = bundle.getString(K_PRIMARY_NAME),
            mirroredDeviceName = bundle.getString(K_MIRROR_NAME),
            secondBluetoothDeviceName = bundle.getString(K_BT2_NAME),
            wiredTelemetry = bundle.getBundle(K_WIRED_TEL)?.let(::telemetryFromBundle),
            bluetoothTelemetry = bundle.getBundle(K_BT_TEL)?.let(::telemetryFromBundle),
            thirdTelemetry = bundle.getBundle(K_THIRD_TEL)?.let(::telemetryFromBundle),
            bridgeUrl = bundle.getString(K_BRIDGE_URL),
            bridgeClientCount = bundle.getInt(K_BRIDGE_CLIENTS, 0),
            localDurationMs = bundle.getLong(K_LOCAL_DUR, 0L),
            localPositionMs = bundle.getLong(K_LOCAL_POS, 0L),
            isLocalPaused = bundle.getBoolean(K_LOCAL_PAUSED, false),
            statusMessage = bundle.getString(K_STATUS, "Ready to start"),
            errorMessage = bundle.getString(K_ERROR),
            sleepAtMs = if (bundle.containsKey(K_SLEEP_AT)) bundle.getLong(K_SLEEP_AT) else null
        )
    }

    private fun telemetryToBundle(t: OutputTrackTelemetry): Bundle = Bundle().apply {
        putString("label", t.label)
        putInt("targetId", t.targetDeviceId)
        putString("targetName", t.targetName)
        putBoolean("accepted", t.preferredAccepted)
        t.routedDeviceId?.let { putInt("routedId", it) }
        putString("routedName", t.routedName)
        putBoolean("running", t.isRunning)
        putLong("bytes", t.bytesWritten)
        putInt("underruns", t.underruns)
        putInt("fill", t.queueFillPercent)
        putInt("delay", t.delayMs)
        putInt("vol", t.volumePercent)
        putString("err", t.lastError)
    }

    private fun telemetryFromBundle(b: Bundle): OutputTrackTelemetry = OutputTrackTelemetry(
        label = b.getString("label", ""),
        targetDeviceId = b.getInt("targetId", 0),
        targetName = b.getString("targetName", ""),
        preferredAccepted = b.getBoolean("accepted", false),
        routedDeviceId = if (b.containsKey("routedId")) b.getInt("routedId") else null,
        routedName = b.getString("routedName"),
        isRunning = b.getBoolean("running", false),
        bytesWritten = b.getLong("bytes", 0L),
        underruns = b.getInt("underruns", 0),
        queueFillPercent = b.getInt("fill", 0),
        delayMs = b.getInt("delay", 0),
        volumePercent = b.getInt("vol", 100),
        lastError = b.getString("err")
    )
}
