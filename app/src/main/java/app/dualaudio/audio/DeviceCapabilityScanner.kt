package app.dualaudio.audio

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import app.dualaudio.data.MirrorRoute
import kotlin.math.max

enum class DualBtSupportStatus {
    DUAL_BT_SUPPORTED,
    SINGLE_BT_LIMIT_CONFIRMED,
    SINGLE_BT_LIKELY
}

/**
 * Snapshot of what this Android phone's audio/Bluetooth stack supports so new users know
 * immediately whether 2 Bluetooth headsets work directly or need Wi-Fi Bridge.
 */
data class DeviceCapabilityReport(
    val dualBtStatus: DualBtSupportStatus,
    val headline: String,
    val details: String,
    val recommendedRoute: MirrorRoute,
    val hasWiredOrUsbSupport: Boolean,
    val leAudioSupported: Boolean,
    val auracastSupported: Boolean,
    val activeBtCount: Int,
    val connectedA2dpCount: Int
)

object DeviceCapabilityScanner {

    fun scan(
        context: Context,
        audioManager: AudioManager,
        connectedDevices: List<OutputDevice> = OutputDevices.list(audioManager),
        connectedA2dpNames: List<String> = emptyList()
    ): DeviceCapabilityReport {
        val activeBtCount = OutputDevices.allBluetooth(connectedDevices).size
        val connectedA2dpCount = max(activeBtCount, connectedA2dpNames.size)
        val hasAudioOutputFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)

        var leAudioSupported = false
        var auracastSupported = false
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                leAudioSupported = adapter.isLeAudioSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
            } catch (_: Exception) {
            }
            try {
                auracastSupported = adapter.isLeAudioBroadcastSourceSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
            } catch (_: Exception) {
            }
        }

        val status: DualBtSupportStatus
        val headline: String
        val details: String
        val recommendedRoute: MirrorRoute

        when {
            activeBtCount >= 2 || auracastSupported -> {
                status = DualBtSupportStatus.DUAL_BT_SUPPORTED
                headline = "Dual Bluetooth Supported"
                details = if (activeBtCount >= 2) {
                    "This phone already exposes $activeBtCount active Bluetooth audio streams simultaneously. Dual BT works directly."
                } else {
                    "This phone supports Bluetooth LE Audio Broadcast (Auracast). Compatible LE Audio earbuds can play simultaneously, or use Wired + BT / Wi-Fi Bridge."
                }
                recommendedRoute = MirrorRoute.DUAL_BLUETOOTH
            }

            connectedA2dpCount >= 2 && activeBtCount <= 1 -> {
                status = DualBtSupportStatus.SINGLE_BT_LIMIT_CONFIRMED
                headline = "1 Active Bluetooth Limit Detected"
                details = "$connectedA2dpCount Bluetooth headsets are connected, but this phone's OS only allows 1 active classic Bluetooth stream at once. Use Wired + BT directly, or Wi-Fi Bridge for 2 wireless headsets."
                recommendedRoute = MirrorRoute.WIFI_BRIDGE
            }

            else -> {
                status = DualBtSupportStatus.SINGLE_BT_LIKELY
                headline = "Phone Audio Scan Complete"
                val leNote = if (leAudioSupported) {
                    "LE Audio is present, but Auracast multi-stream broadcast is not enabled."
                } else {
                    "No LE Audio Broadcast / Auracast detected."
                }
                details = "Wired + 1 Bluetooth works directly on this phone. $leNote For 2 wireless headsets simultaneously, use Wi-Fi Bridge with a 2nd phone (unless your OEM has built-in Dual Audio)."
                recommendedRoute = MirrorRoute.BLUETOOTH_ONLY
            }
        }

        return DeviceCapabilityReport(
            dualBtStatus = status,
            headline = headline,
            details = details,
            recommendedRoute = recommendedRoute,
            hasWiredOrUsbSupport = hasAudioOutputFeature,
            leAudioSupported = leAudioSupported,
            auracastSupported = auracastSupported,
            activeBtCount = activeBtCount,
            connectedA2dpCount = connectedA2dpCount
        )
    }
}
