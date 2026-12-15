package app.dualaudio.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Controller managing test tones and live ear-calibration clicks for output sync tuning.
 * - Wired target: 440 Hz steady tone (A4)
 * - Bluetooth target: 880 Hz pulsating beep (A5)
 * - Sync Ping: Periodic crisp click fed through the configured delay offset to both outputs
 */
class SpikePlayer {
    private val activeTracks = mutableListOf<ToneTrack>()

    @Volatile
    private var pingRunning = false

    @Volatile
    private var pingDelayMs = 0

    private var pingThread: Thread? = null
    private var pingTrack1: AudioTrack? = null
    private var pingTrack2: AudioTrack? = null

    @Synchronized
    fun start(wiredDevice: AudioDeviceInfo?, bluetoothDevice: AudioDeviceInfo?) {
        stop()

        wiredDevice?.let { dev ->
            activeTracks.add(
                ToneTrack(
                    label = "Wired (Low Hum)",
                    device = dev,
                    frequencyHz = 440.0,
                    beeping = false
                )
            )
        }

        bluetoothDevice?.let { dev ->
            activeTracks.add(
                ToneTrack(
                    label = "Bluetooth (High Beep)",
                    device = dev,
                    frequencyHz = 880.0,
                    beeping = true
                )
            )
        }

        activeTracks.forEach { it.start() }
    }

    /**
     * Plays a synchronized click every 600 ms to [device1] and [device2], applying [delayMs] in
     * the same direction as [DualOutputDispatcher] (positive delays [device2]) so users can tune the slider until both clicks merge into a single clean beat.
     */
    @Synchronized
    fun startSyncPing(device1: AudioDeviceInfo?, device2: AudioDeviceInfo?, delayMs: Int) {
        stop()
        if (device1 == null && device2 == null) return

        pingDelayMs = delayMs.coerceIn(-300, 300)
        pingTrack1 = device1?.let { buildPingTrack(it) }
        pingTrack2 = device2?.let { buildPingTrack(it) }
        pingRunning = true

        pingThread = Thread({ runPingLoop() }, "SyncPingThread").apply {
            start()
        }
    }

    fun updateSyncPingDelay(delayMs: Int) {
        pingDelayMs = delayMs.coerceIn(-300, 300)
    }

    fun isSyncPingRunning(): Boolean = pingRunning

    @Synchronized
    fun stop() {
        pingRunning = false
        pingThread?.interrupt()
        try {
            pingThread?.join(300)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        pingThread = null
        releasePingTrack(pingTrack1)
        releasePingTrack(pingTrack2)
        pingTrack1 = null
        pingTrack2 = null

        activeTracks.forEach { it.stop() }
        activeTracks.clear()
    }

    private fun buildPingTrack(device: AudioDeviceInfo): AudioTrack? {
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                PING_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(PING_SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(minBuf * 2, 8192))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build().apply {
                    setPreferredDevice(device)
                    play()
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun releasePingTrack(track: AudioTrack?) {
        if (track == null) return
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (_: Exception) {
        }
        try {
            track.release()
        } catch (_: Exception) {
        }
    }

    private fun runPingLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val t1 = pingTrack1
        val t2 = pingTrack2
        val chunkFrames = PING_SAMPLE_RATE / 100 // 10 ms = 480 frames
        val chunkBytes = chunkFrames * 4
        val silenceChunk = ByteArray(chunkBytes)
        val delayBuf1 = AudioDelayBuffer(capacityBytes = 192000)
        val delayBuf2 = AudioDelayBuffer(capacityBytes = 192000)
        val scratch1 = ByteArray(chunkBytes)
        val scratch2 = ByteArray(chunkBytes)
        val out1 = ByteArray(chunkBytes)
        val out2 = ByteArray(chunkBytes)

        var frameCounter = 0L
        val periodFrames = (PING_SAMPLE_RATE * 0.65).toLong()
        val clickFrames = PING_SAMPLE_RATE / 40 // 25 ms click

        while (pingRunning) {
            for (f in 0 until chunkFrames) {
                val posInPeriod = (frameCounter % periodFrames).toInt()
                val sample: Short = if (posInPeriod < clickFrames) {
                    val env = 1.0 - (posInPeriod.toDouble() / clickFrames.toDouble())
                    val phase = 2.0 * PI * 920.0 * posInPeriod / PING_SAMPLE_RATE
                    (sin(phase) * env * 0.45 * Short.MAX_VALUE).toInt().toShort()
                } else {
                    0
                }
                val lo = (sample.toInt() and 0xFF).toByte()
                val hi = ((sample.toInt() ushr 8) and 0xFF).toByte()
                val idx = f * 4
                scratch1[idx] = lo
                scratch1[idx + 1] = hi
                scratch1[idx + 2] = lo
                scratch1[idx + 3] = hi
                frameCounter++
            }
            System.arraycopy(scratch1, 0, scratch2, 0, chunkBytes)

            val (delay1Ms, delay2Ms) = splitSignedDelay(pingDelayMs)
            val delay1Bytes = delay1Ms * 192
            val delay2Bytes = delay2Ms * 192

            val chunk1 = routePingBuffer(delayBuf1, scratch1, delay1Bytes, out1, silenceChunk)
            val chunk2 = routePingBuffer(delayBuf2, scratch2, delay2Bytes, out2, silenceChunk)

            try {
                t1?.write(chunk1, 0, chunk1.size)
                t2?.write(chunk2, 0, chunk2.size)
            } catch (_: Exception) {
                pingRunning = false
                break
            }
        }
    }

    private fun routePingBuffer(
        delayBuffer: AudioDelayBuffer,
        input: ByteArray,
        targetBytes: Int,
        out: ByteArray,
        silenceChunk: ByteArray
    ): ByteArray {
        if (targetBytes <= 0) {
            delayBuffer.clear()
            return input
        }
        delayBuffer.write(input, 0, input.size)
        val avail = delayBuffer.available()
        if (avail > targetBytes + input.size) {
            delayBuffer.discard(avail - targetBytes - input.size)
        }
        if (delayBuffer.available() < targetBytes) {
            return silenceChunk
        }
        delayBuffer.read(out, 0, out.size)
        return out
    }

    @Synchronized
    fun getStatuses(): List<TrackStatus> = activeTracks.map { it.getStatus() }

    companion object {
        private const val PING_SAMPLE_RATE = 48000
    }
}
