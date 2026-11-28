package app.dualaudio.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

data class OutputTrackTelemetry(
    val label: String,
    val targetDeviceId: Int,
    val targetName: String,
    val preferredAccepted: Boolean,
    val routedDeviceId: Int?,
    val routedName: String?,
    val isRunning: Boolean,
    val bytesWritten: Long,
    val underruns: Int,
    val queueFillPercent: Int,
    val delayMs: Int,
    val volumePercent: Int,
    val lastError: String?
)

/**
 * Thread-safe circular delay line for 48kHz 16-bit stereo PCM audio (192 bytes per millisecond).
 * Frame-aligned to 4 bytes for stereo 16-bit PCM.
 */
class AudioDelayBuffer(private val capacityBytes: Int = 192000) {
    private val buffer = ByteArray(capacityBytes)
    private var readPos = 0
    private var writePos = 0
    private var availableBytes = 0

    @Synchronized
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        require(offset >= 0 && length >= 0 && offset + length <= data.size) {
            "write range ($offset, $length) is outside the source array (${data.size})"
        }
        if (length == 0) return

        // The ring can never hold more than its capacity. If a single write is larger than the
        // whole buffer, keep only the newest capacityBytes so availableBytes cannot exceed it.
        var toWrite = length
        var srcOffset = offset
        if (toWrite > capacityBytes) {
            srcOffset += toWrite - capacityBytes
            toWrite = capacityBytes
        }

        val spaceLeft = capacityBytes - availableBytes
        if (toWrite > spaceLeft) {
            discard(toWrite - spaceLeft)
        }
        while (toWrite > 0) {
            val chunk = minOf(toWrite, capacityBytes - writePos)
            System.arraycopy(data, srcOffset, buffer, writePos, chunk)
            writePos = (writePos + chunk) % capacityBytes
            srcOffset += chunk
            toWrite -= chunk
            availableBytes += chunk
        }
    }

    @Synchronized
    fun read(dest: ByteArray, offset: Int = 0, length: Int = dest.size): Int {
        if (offset < 0 || length < 0 || offset + length > dest.size) {
            throw IndexOutOfBoundsException(
                "read range ($offset, $length) is outside the destination array (${dest.size})"
            )
        }
        val toRead = minOf(length, availableBytes)
        if (toRead <= 0) return 0

        var remaining = toRead
        var dstOffset = offset
        while (remaining > 0) {
            val chunk = minOf(remaining, capacityBytes - readPos)
            System.arraycopy(buffer, readPos, dest, dstOffset, chunk)
            readPos = (readPos + chunk) % capacityBytes
            dstOffset += chunk
            remaining -= chunk
            availableBytes -= chunk
        }
        return toRead
    }

    @Synchronized
    fun discard(bytesToDiscard: Int) {
        // Discard must always be aligned to 4-byte frames (16-bit stereo = 4 bytes)
        val alignedDiscard = (bytesToDiscard + 3) and -4
        val count = minOf(alignedDiscard, availableBytes)
        readPos = (readPos + count) % capacityBytes
        availableBytes -= count
    }

    @Synchronized
    fun available(): Int = availableBytes

    @Synchronized
    fun clear() {
        readPos = 0
        writePos = 0
        availableBytes = 0
    }
}

/**
 * Dedicated player thread feeding an AudioTrack pinned to a specific physical audio endpoint.
 * Supports real-time delay synchronization and volume gain control.
 */
class OutputTrack(
    val label: String,
    val targetDevice: AudioDeviceInfo,
    private val queueCapacity: Int = 30 // ~300ms chunk headroom
) {
    @Volatile
    var delayMs: Int = 0

    @Volatile
    var volumeGain: Float = 1.0f
        set(value) {
            field = value.coerceIn(0f, 1.5f)
        }

    @Volatile
    private var isRunning = false

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var totalBytesWritten = 0L

    @Volatile
    private var preferredDeviceAccepted = false

    private val delayBuffer = AudioDelayBuffer(capacityBytes = 192000)
    private val chunkQueue = ArrayBlockingQueue<ByteArray>(queueCapacity)

    @Volatile
    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null

    private fun createAudioTrack(): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        // Allocate 2x minBufferSize (min 8192 bytes) for starvation headroom during song switches
        val bufferSize = kotlin.math.max(minBufferSize * 2, 8192)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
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
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()

        preferredDeviceAccepted = track.setPreferredDevice(targetDevice)
        try {
            track.setVolume(1.0f)
        } catch (_: Exception) {}
        track.play()
        return track
    }

    fun start() {
        if (isRunning) return

        try {
            val track = createAudioTrack()
            audioTrack = track
            isRunning = true

            playbackThread = Thread({ playLoop(track) }, "OutputTrack-$label").apply {
                start()
            }
        } catch (e: Exception) {
            lastError = "Track initialization failed: ${e.message}"
            stop()
        }
    }

    /**
     * Enqueue a live PCM chunk. If delayMs > 0, chunks pass through the delay buffer.
     */
    fun enqueueChunk(chunk: ByteArray) {
        if (!isRunning) return

        val targetDelay = delayMs
        if (targetDelay <= 0) {
            // Direct mode: flush any leftover buffered delay data and send directly
            if (delayBuffer.available() > 0) {
                delayBuffer.clear()
            }
            val data = applySoftwareGain(chunk, volumeGain)
            sendToQueue(data)
            return
        }

        // Target bytes to hold in delay buffer:
        // 48kHz * 2 channels * 2 bytes = 192 bytes per ms
        // Frame alignment: always multiple of 4
        val targetBytes = (targetDelay * 192) and -4

        delayBuffer.write(chunk, 0, chunk.size)

        val currentAvailable = delayBuffer.available()

        // If the user decreased the delay, discard excess audio immediately
        if (currentAvailable > targetBytes + chunk.size) {
            val excess = currentAvailable - targetBytes - chunk.size
            delayBuffer.discard(excess)
        }

        // Once the buffer is primed up to targetBytes, output chunks of size chunk.size
        if (delayBuffer.available() >= targetBytes) {
            val outputChunk = ByteArray(chunk.size)
            val bytesRead = delayBuffer.read(outputChunk, 0, outputChunk.size)
            if (bytesRead > 0) {
                val data = applySoftwareGain(outputChunk, volumeGain)
                sendToQueue(data)
            }
        }
    }

    private fun applySoftwareGain(data: ByteArray, gain: Float): ByteArray {
        if (gain == 1.0f) return data.clone()
        val scaledData = ByteArray(data.size)
        if (gain <= 0.0f) return scaledData // All zeros = pure silence / mute

        val byteBuffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val shortBuffer = byteBuffer.asShortBuffer()
        val outBuffer = ByteBuffer.wrap(scaledData).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()

        val sampleCount = shortBuffer.remaining()
        for (i in 0 until sampleCount) {
            val sample = shortBuffer.get()
            val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outBuffer.put(scaled)
        }
        return scaledData
    }

    private fun sendToQueue(data: ByteArray) {
        if (!chunkQueue.offer(data)) {
            // Queue full: consumer dropped behind; drop oldest to maintain real-time sync
            chunkQueue.poll()
            chunkQueue.offer(data)
        }
    }

    private fun playLoop(initialTrack: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var activeTrack: AudioTrack? = initialTrack

        while (isRunning) {
            try {
                val chunk = chunkQueue.poll(100, TimeUnit.MILLISECONDS)
                if (chunk == null) {
                    // During inter-song silence, if the hardware track underran into PAUSED, resume it
                    activeTrack?.let { track ->
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            try {
                                track.play()
                            } catch (_: Exception) {
                            }
                        }
                    }
                    continue
                }

                // Rebuild the hardware track if a previous write invalidated it. A failed rebuild
                // must not kill this thread: retry on the next chunk instead.
                val track = activeTrack ?: try {
                    createAudioTrack().also {
                        audioTrack = it
                        activeTrack = it
                        lastError = null
                    }
                } catch (e: Exception) {
                    lastError = "Track recovery failed: ${e.message}"
                    Thread.sleep(50)
                    continue
                }

                // Check that track is in PLAYING state before writing
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    try {
                        track.play()
                    } catch (_: Exception) {
                    }
                }

                // AudioTrack.write() can legally return fewer bytes than requested. Dropping the
                // remainder would produce audible gaps, so keep writing until the chunk is done.
                var offset = 0
                var failures = 0
                while (offset < chunk.size && isRunning && failures < MAX_WRITE_FAILURES) {
                    val written = try {
                        track.write(chunk, offset, chunk.size - offset)
                    } catch (e: IllegalStateException) {
                        // The native track was released underneath us.
                        lastError = "AudioTrack is no longer valid: ${e.message}"
                        AudioTrack.ERROR_DEAD_OBJECT
                    }
                    if (written > 0) {
                        offset += written
                        totalBytesWritten += written
                        failures = 0
                    } else {
                        failures++
                        lastError = "AudioTrack write error: $written"
                        // If the native track is dead or invalidated by AudioFlinger (e.g. after song skip)
                        if (written == AudioTrack.ERROR_DEAD_OBJECT ||
                            written == AudioTrack.ERROR_INVALID_OPERATION
                        ) {
                            safelyReleaseTrack(track)
                            audioTrack = null
                            activeTrack = null
                            // Drop the rest of this chunk; the next one rebuilds the track.
                            break
                        } else {
                            Thread.sleep(20)
                        }
                    }
                }

                // If the retry budget was exhausted without the track reporting a dead object, the
                // track is wedged (writes keep failing). Release it so the next chunk rebuilds a
                // fresh AudioTrack instead of silently writing into a broken one forever.
                if (offset < chunk.size && failures >= MAX_WRITE_FAILURES && isRunning) {
                    safelyReleaseTrack(track)
                    audioTrack = null
                    activeTrack = null
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                // Never let a transient failure permanently stop this output.
                lastError = "Playback loop error: ${e.message}"
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun safelyReleaseTrack(track: AudioTrack) {
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (_: Exception) {}
        try {
            track.release()
        } catch (_: Exception) {}
    }

    fun stop() {
        isRunning = false
        try {
            playbackThread?.interrupt()
            playbackThread?.join(500)
        } catch (_: Exception) {}
        playbackThread = null

        audioTrack?.let { safelyReleaseTrack(it) }
        audioTrack = null
        chunkQueue.clear()
        delayBuffer.clear()
    }

    fun getTelemetry(): OutputTrackTelemetry {
        val routed = audioTrack?.routedDevice
        val queueFill = if (queueCapacity > 0) {
            ((chunkQueue.size.toFloat() / queueCapacity) * 100).toInt()
        } else 0

        return OutputTrackTelemetry(
            label = label,
            targetDeviceId = targetDevice.id,
            targetName = targetDevice.productName.toString(),
            preferredAccepted = preferredDeviceAccepted,
            routedDeviceId = routed?.id,
            routedName = routed?.productName?.toString(),
            isRunning = isRunning,
            bytesWritten = totalBytesWritten,
            underruns = audioTrack?.underrunCount ?: 0,
            queueFillPercent = queueFill,
            delayMs = delayMs,
            volumePercent = (volumeGain * 100).toInt(),
            lastError = lastError
        )
    }

    companion object {
        const val SAMPLE_RATE = 48000
        private const val MAX_WRITE_FAILURES = 25
    }
}
