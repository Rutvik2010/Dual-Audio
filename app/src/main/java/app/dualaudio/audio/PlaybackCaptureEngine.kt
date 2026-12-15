package app.dualaudio.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.max

/**
 * Listener receiving live PCM 16-bit stereo chunks from the system audio capture engine.
 */
interface OnAudioChunkCapturedListener {
    fun onAudioChunk(buffer: ByteArray, length: Int, peakAmplitude: Float)
    fun onCaptureError(message: String)

    /** Called when a finite source (local file playback) reaches the end of the stream. */
    fun onPlaybackCompleted() {}

    /** Called periodically during local file playback with current timestamp, duration, and pause state. */
    fun onPlaybackProgress(positionMs: Long, durationMs: Long, isPaused: Boolean) {}
}

/**
 * AudioPlaybackCapture engine (Android 10+ / API 29+).
 * Captures audio output from other apps (media, games) via the MediaProjection token.
 *
 * The engine is resilient to the AudioRecord being torn down by the system (which can happen when
 * the screen turns off or another capture session steals the input): [restart] rebuilds the
 * AudioRecord from the still-valid MediaProjection token.
 */
class PlaybackCaptureEngine(
    private val mediaProjection: MediaProjection,
    private val listener: OnAudioChunkCapturedListener
) {
    @Volatile
    var isRecording = false
        private set

    /** Elapsed-realtime timestamp of the last successful read, used by the service watchdog. */
    @Volatile
    var lastChunkElapsedMs: Long = 0L
        private set

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (isRecording) return

        var created: AudioRecord? = null
        try {
            // 1. Build capture configuration allowing Media, Game, and Unknown audio streams
            // Exclude our own app's UID so we don't capture our own AudioTrack playback!
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()

            // 2. Compute minimum buffer size for 48kHz 16-bit Stereo
            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = max(minBufferSize * 2, 4096)

            // 3. Instantiate AudioRecord using AudioPlaybackCaptureConfiguration
            val record = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
            created = record

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                listener.onCaptureError(
                    "AudioRecord initialization failed. Android may still consider the capture " +
                        "session busy — stop and start DualAudio again."
                )
                record.release()
                return
            }

            record.startRecording()
            audioRecord = record
            isRecording = true
            lastChunkElapsedMs = SystemClock.elapsedRealtime()

            captureThread = Thread({ readLoop(record) }, "AudioCaptureEngineThread").apply {
                start()
            }
        } catch (e: Exception) {
            listener.onCaptureError("Failed to start audio playback capture: ${e.message}")
            // If the record never became the active instance, release it here or it leaks a
            // native audio input until the process dies.
            if (created != null && created !== audioRecord) {
                try {
                    created.release()
                } catch (_: Exception) {
                }
            }
            stop()
        }
    }

    /**
     * Tears the AudioRecord down and immediately builds a fresh one using the same MediaProjection.
     * Returns true when a new recording session is live.
     */
    @Synchronized
    fun restart(): Boolean {
        Log.w("DualAudio", "PlaybackCaptureEngine.restart()")
        stop()
        start()
        return isRecording
    }

    private fun readLoop(record: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        // Read in 10ms chunks (480 stereo frames * 4 bytes = 1920 bytes) for minimal latency
        val chunkSize = 1920
        val audioBuffer = ByteArray(chunkSize)
        var consecutiveErrors = 0

        while (isRecording) {
            val bytesRead = try {
                record.read(audioBuffer, 0, audioBuffer.size, AudioRecord.READ_BLOCKING)
            } catch (e: IllegalStateException) {
                Log.w("DualAudio", "AudioRecord.read threw", e)
                AudioRecord.ERROR_INVALID_OPERATION
            }

            if (bytesRead > 0) {
                consecutiveErrors = 0
                lastChunkElapsedMs = SystemClock.elapsedRealtime()

                // Calculate normalized peak amplitude (0.0 to 1.0) for visual feedback
                var maxSample = 0
                var i = 0
                while (i < bytesRead - 1) {
                    val sample = (audioBuffer[i + 1].toInt() shl 8) or (audioBuffer[i].toInt() and 0xFF)
                    val absSample = abs(sample.toShort().toInt())
                    if (absSample > maxSample) {
                        maxSample = absSample
                    }
                    i += 2
                }
                val peak = (maxSample.toFloat() / Short.MAX_VALUE).coerceIn(0f, 1f)

                listener.onAudioChunk(audioBuffer, bytesRead, peak)
            } else if (bytesRead == 0) {
                // No data available yet: never spin the CPU at 100%.
                try {
                    Thread.sleep(2)
                } catch (_: InterruptedException) {
                    break
                }
            } else {
                consecutiveErrors++
                Log.w("DualAudio", "AudioRecord read error code=$bytesRead (attempt $consecutiveErrors)")
                if (consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                    if (isRecording) {
                        listener.onCaptureError(
                            "Audio capture stopped (code $bytesRead). DualAudio will try to " +
                                "re-open the audio input automatically."
                        )
                    }
                    break
                }
                try {
                    Thread.sleep(10)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        isRecording = false

        // Stop AudioRecord first so a blocking read can finish before joining the thread.
        audioRecord?.let { rec ->
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: IllegalStateException) {
            }
        }
        captureThread?.interrupt()
        try {
            captureThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        captureThread = null

        audioRecord?.release()
        audioRecord = null
    }

    companion object {
        const val SAMPLE_RATE = 48000
        private const val MAX_CONSECUTIVE_READ_ERRORS = 5
    }
}
