package app.dualaudio.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlin.math.PI
import kotlin.math.sin

/**
 * Diagnostic status for an active or completed AudioTrack.
 */
data class TrackStatus(
    val label: String,
    val requested: String,
    val requestedId: Int,
    val preferredAccepted: Boolean,
    val routed: String?,
    val routedId: Int?,
    val underruns: Int,
    val error: String?,
) {
    val routedMatches: Boolean
        get() = routedId == requestedId
}

/**
 * Generates and streams a synthetic PCM tone (sine wave) directly to an assigned AudioDeviceInfo.
 *
 * @param label Human-friendly label (e.g. "Wired" or "Bluetooth")
 * @param device Target physical output device
 * @param frequencyHz Frequency of sine wave (e.g. 440.0 for low hum, 880.0 for high beep)
 * @param beeping If true, pulses sound (0.25s on / 0.25s off) to differentiate from steady hum
 */
class ToneTrack(
    private val label: String,
    private val device: AudioDeviceInfo,
    private val frequencyHz: Double,
    private val beeping: Boolean,
) {
    @Volatile
    private var isRunning = false

    @Volatile
    private var errorMessage: String? = null

    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null
    private var preferredDeviceAccepted = false

    fun start() {
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBufferSize * 2)
                .build()

            // Crucial check: setPreferredDevice asks Android's audio router to direct this track to our selected device.
            preferredDeviceAccepted = track.setPreferredDevice(device)
            track.play()

            audioTrack = track
            isRunning = true

            playbackThread = Thread({ writeLoop(track) }, "ToneTrack-$label").apply {
                start()
            }
        } catch (e: Exception) {
            errorMessage = "Failed to initialize track: ${e.message}"
            stop()
        }
    }

    /**
     * Synthesis and write loop running on a high-priority background audio thread.
     */
    private fun writeLoop(track: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

        val buffer = ShortArray(FRAMES_PER_CHUNK * 2) // Stereo: left + right channels interleaved
        val phaseStep = 2.0 * PI * frequencyHz / SAMPLE_RATE
        var phase = 0.0
        var totalFrames = 0L

        while (isRunning) {
            for (i in 0 until FRAMES_PER_CHUNK) {
                // When beeping is enabled, alternate sound every quarter-second (SAMPLE_RATE / 4 frames)
                val soundActive = !beeping || ((totalFrames / (SAMPLE_RATE / 4)) % 2 == 0L)
                val sampleValue: Short = if (soundActive) {
                    (sin(phase) * AMPLITUDE * Short.MAX_VALUE).toInt().toShort()
                } else {
                    0
                }

                // Interleaved stereo channels
                buffer[2 * i] = sampleValue
                buffer[2 * i + 1] = sampleValue

                phase += phaseStep
                if (phase >= 2.0 * PI) {
                    phase -= 2.0 * PI
                }
                totalFrames++
            }

            // Write blocking buffer to AudioTrack
            val written = try {
                track.write(buffer, 0, buffer.size)
            } catch (e: IllegalStateException) {
                // The track can be stopped/released from another thread while we are writing.
                errorMessage = "AudioTrack no longer valid: ${e.message}"
                break
            }
            if (written < 0) {
                errorMessage = "AudioTrack write failed with code: $written"
                isRunning = false
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            playbackThread?.join(500)
        } catch (_: InterruptedException) {
        }
        playbackThread = null

        audioTrack?.let { track ->
            try {
                track.stop()
            } catch (_: IllegalStateException) {
            }
            track.release()
        }
        audioTrack = null
    }

    fun getStatus(): TrackStatus {
        val routed = audioTrack?.routedDevice
        return TrackStatus(
            label = label,
            requested = "${OutputDevices.typeName(device.type)} – ${device.productName}",
            requestedId = device.id,
            preferredAccepted = preferredDeviceAccepted,
            routed = routed?.let { "${OutputDevices.typeName(it.type)} – ${it.productName}" },
            routedId = routed?.id,
            underruns = audioTrack?.underrunCount ?: 0,
            error = errorMessage,
        )
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val FRAMES_PER_CHUNK = 480 // 10ms per chunk at 48kHz
        private const val AMPLITUDE = 0.15        // Gentle amplitude to avoid clipping or hearing fatigue
    }
}
