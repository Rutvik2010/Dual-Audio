package app.dualaudio.ui

import android.os.Build
import app.dualaudio.audio.OutputDevice
import app.dualaudio.audio.TrackStatus

enum class EarResult(val label: String) {
    BOTH("I heard BOTH at the same time"),
    WIRED_ONLY("Only wired (low hum)"),
    BT_ONLY("Only Bluetooth (high beep)"),
    NEITHER("I heard nothing at all")
}

data class Verdict(
    val title: String,
    val explanation: String
)

/**
 * Computes an honest assessment comparing what Android audio drivers claim versus what the user actually heard.
 */
fun spikeVerdict(
    bothTestRan: Boolean,
    statuses: List<TrackStatus>,
    earResult: EarResult?
): Verdict {
    if (!bothTestRan) {
        return Verdict("Not Tested Yet", "Tap 'Test BOTH at once' to begin testing.")
    }
    if (earResult == null) {
        return Verdict("Awaiting Ear Confirmation 👂", "Listen carefully to both outputs and select what you heard above.")
    }

    val androidConfirmedRouting = statuses.size == 2 && statuses.all { it.routedMatches && it.error == null }

    return when {
        earResult == EarResult.NEITHER -> Verdict(
            "🔇 Silence Detected",
            "No sound heard on either output. Check device volume levels (adjust volume while the test tone is playing) and ensure neither device is muted."
        )

        earResult == EarResult.BOTH && androidConfirmedRouting -> Verdict(
            "✅ PASS: Dual Output Confirmed!",
            "Both outputs played simultaneously and Android's audio HAL confirmed distinct physical routing. Your Unisoc T760 device supports dual routing!"
        )

        earResult == EarResult.BOTH && !androidConfirmedRouting -> Verdict(
            "⚠️ Inconclusive / Unexpected",
            "You heard sound from both devices, but Android reported that audio was routed to the same or a different output. Tap 'Copy Report' and share the output."
        )

        androidConfirmedRouting -> Verdict(
            "❌ Hardware / HAL Driver Limitation",
            "Android accepted routing to both outputs, but only one physical path played sound. The phone's audio driver or DSP likely multiplexes media to a single DAC/A2DP stream."
        )

        else -> Verdict(
            "❌ Android Disallowed Dual Routing",
            "Android forcibly rerouted one or both AudioTracks away from the preferred device. The OS policy on this firmware restricts concurrent media streams."
        )
    }
}

/**
 * Builds a diagnostic plain-text report ready to be copied and shared.
 */
fun buildReport(
    devices: List<OutputDevice>,
    statuses: List<TrackStatus>,
    lastTest: String,
    earResult: EarResult?
): String = buildString {
    appendLine("=== DualAudio Phase 0 Diagnostic Report ===")
    appendLine("Manufacturer: ${Build.MANUFACTURER}")
    appendLine("Model: ${Build.MODEL} (${Build.DEVICE})")
    appendLine("Android Version: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("Hardware / Board: ${Build.HARDWARE} / ${Build.BOARD}")
    appendLine("\n--- Detected Audio Output Endpoints (${devices.size}) ---")
    devices.forEach { dev ->
        appendLine("• [Type ${dev.type}] ${dev.typeName} | ID: ${dev.id} | Product: ${dev.productName}")
    }
    appendLine("\n--- Last Executed Test: $lastTest ---")
    if (statuses.isEmpty()) {
        appendLine("No active track status recorded.")
    } else {
        statuses.forEach { s ->
            appendLine("• ${s.label}:")
            appendLine("    Requested: ${s.requested} (ID ${s.requestedId})")
            appendLine("    Preferred Accepted: ${s.preferredAccepted}")
            appendLine("    Routed To: ${s.routed ?: "None"} (ID ${s.routedId ?: -1})")
            appendLine("    Route Matches: ${s.routedMatches}")
            appendLine("    Underrun Count: ${s.underruns}")
            if (s.error != null) {
                appendLine("    Error: ${s.error}")
            }
        }
    }
    appendLine("\n--- Physical Ear Verification ---")
    appendLine("User reported: ${earResult?.label ?: "No response selected"}")
    appendLine("============================================")
}
