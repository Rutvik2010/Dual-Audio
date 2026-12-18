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
                headline = "Plays to two Bluetooth headphones"
                details = if (activeBtCount >= 2) {
                    "Both of your Bluetooth headphones can play from this phone at the same time."
                } else {
                    "This phone supports Auracast, so two pairs of compatible earbuds can play at once. Wired and Bluetooth together works too."
                }
                recommendedRoute = MirrorRoute.DUAL_BLUETOOTH
            }

            connectedA2dpCount >= 2 && activeBtCount <= 1 -> {
                status = DualBtSupportStatus.SINGLE_BT_LIMIT_CONFIRMED
                headline = "Plays to one Bluetooth headphone at a time"
                details = "You can still use one wired and one Bluetooth pair together. For two Bluetooth pairs, share with a second phone."
                recommendedRoute = MirrorRoute.WIFI_BRIDGE
            }

            else -> {
                status = DualBtSupportStatus.SINGLE_BT_LIKELY
                headline = "Plays to wired and Bluetooth together"
                details = "Use one wired and one Bluetooth pair. Many phones can't play to two Bluetooth pairs at once. If yours can't, share with a second phone."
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
