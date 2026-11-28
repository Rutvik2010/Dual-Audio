package app.dualaudio.audio

import android.content.Context
import android.media.AudioDeviceInfo
import app.dualaudio.data.MirrorRoute
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Coordinates playback to two or three physical outputs (Wired + BT, Dual Bluetooth, or Wired + 2x BT).
 * Supports zero-allocation RustAudioBridge with off-heap DirectByteBuffers for 2-device routes,
 * and per-track Kotlin AudioDelayBuffer for 3-device mode or fallback.
 */
class DualOutputDispatcher(
    private val context: Context,
    device1: AudioDeviceInfo?,
    device2: AudioDeviceInfo?,
    val mirrorRoute: MirrorRoute = MirrorRoute.BOTH_OUTPUTS,
    initialDelayMs: Int = 0,
    initialVolume1Percent: Int = 100,
    initialVolume2Percent: Int = 100,
    device3: AudioDeviceInfo? = null,
    initialVolume3Percent: Int = 100,
    activeSystemDeviceId: Int? = null,
    forceAllTracks: Boolean = false,
    private val wifiBridge: WifiAudioBridgeServer? = null
) {
    private var track1: OutputTrack? = null
    private var track2: OutputTrack? = null
    private var track3: OutputTrack? = null
    private var bridgeDelayBuffer: AudioDelayBuffer? = if (wifiBridge != null) AudioDelayBuffer(capacityBytes = 192000) else null

    // Rust audio bridge (zero-allocation native delay + soft-clip volume for 2-channel routes)
    private var rustBridge: RustAudioBridge? = null
    private var directInputBuf: ByteBuffer? = null
    private var directOut1Buf: ByteBuffer? = null
    private var directOut2Buf: ByteBuffer? = null
    private var maxDirectBufCapacity = 0

    @Volatile
    private var currentDelayMs = initialDelayMs.coerceIn(-300, 500)

    @Volatile
    private var volume1Gain = (initialVolume1Percent.coerceIn(0, 150) / 100f)

    @Volatile
    private var volume2Gain = if (mirrorRoute == MirrorRoute.BLUETOOTH_ONLY ||
                                 mirrorRoute == MirrorRoute.DUAL_BLUETOOTH ||
                                 mirrorRoute == MirrorRoute.WIFI_BRIDGE) {
        (initialVolume1Percent.coerceIn(0, 150) / 100f)
    } else {
        (initialVolume2Percent.coerceIn(0, 150) / 100f)
    }

    @Volatile
    private var volume3Gain = (initialVolume3Percent.coerceIn(0, 150) / 100f)

    // Backwards compatibility constructor
    constructor(
        context: Context,
        wiredDevice: AudioDeviceInfo?,
        bluetoothDevice: AudioDeviceInfo?,
        mirrorRoute: MirrorRoute = MirrorRoute.BOTH_OUTPUTS,
        initialWiredDelayMs: Int = 0,
        initialWiredVolumePercent: Int = 100
    ) : this(
        context = context,
        device1 = wiredDevice,
        device2 = bluetoothDevice,
        mirrorRoute = mirrorRoute,
        initialDelayMs = initialWiredDelayMs,
        initialVolume1Percent = initialWiredVolumePercent,
        initialVolume2Percent = initialWiredVolumePercent
    )

    init {
        if (mirrorRoute == MirrorRoute.TRIPLE_OUTPUT) {
            // device1 = Wired, device2 = BT 1, device3 = BT 2.
            // Skip whichever device Android's music app is already playing to directly during System Capture.
            if (device1 != null && device1.id != activeSystemDeviceId) {
                track1 = OutputTrack(label = "Wired (Triple)", targetDevice = device1)
            }
            if (device2 != null && device2.id != activeSystemDeviceId) {
                track2 = OutputTrack(label = "Bluetooth 1 (Triple)", targetDevice = device2)
            }
            if (device3 != null && device3.id != activeSystemDeviceId) {
                track3 = OutputTrack(label = "Bluetooth 2 (Triple)", targetDevice = device3)
            }
        } else {
            // In BOTH_OUTPUTS (e.g. Local Audio File), DualAudio feeds both device1 and device2.
            // In live capture mirror modes, the music app already plays to device1 natively; DualAudio mirrors to device2 (or Wi-Fi bridge).
            val shouldInitTrack1 = forceAllTracks || (mirrorRoute == MirrorRoute.BOTH_OUTPUTS)
            val shouldInitTrack2 = (mirrorRoute != MirrorRoute.WIFI_BRIDGE)

            val track1Label = when (mirrorRoute) {
                MirrorRoute.DUAL_BLUETOOTH -> "Bluetooth 1 (Main)"
                MirrorRoute.WIFI_BRIDGE -> "Host Output"
                else -> "Main Output"
            }
            val track2Label = if (mirrorRoute == MirrorRoute.DUAL_BLUETOOTH) "Bluetooth 2 (Mirror)" else "Mirrored Output"

            if (shouldInitTrack1) {
                device1?.let { dev ->
                    track1 = OutputTrack(label = track1Label, targetDevice = dev)
                }
            }

            if (shouldInitTrack2) {
                device2?.let { dev ->
                    track2 = OutputTrack(label = track2Label, targetDevice = dev)
                }
            }

            if (RustAudioBridge.isNativeAvailable()) {
                try {
                    rustBridge = RustAudioBridge()
                } catch (_: Exception) {
                    rustBridge = null
                }
            }
        }

        applySettings()
    }

    /**
     * Sets bidirectional delay offset (-300ms to +300ms):
     * - Negative value delays Device 1
     * - Positive value delays Device 2 (or Wired in TRIPLE_OUTPUT)
     * - Zero value delivers audio in sync
     */
    fun setSignedDelay(offsetMs: Int) {
        currentDelayMs = offsetMs.coerceIn(-300, 500)
        applySettings()
    }

    fun setWiredDelay(delayMs: Int) {
        setSignedDelay(delayMs)
    }

    fun setWiredVolume(volumePercent: Int) {
        if (mirrorRoute == MirrorRoute.TRIPLE_OUTPUT) {
            setDevice1Volume(volumePercent)
            return
        }
        setMirroredVolume(volumePercent)
    }

    fun setBluetoothVolume(volumePercent: Int) {
        val gain = (volumePercent.coerceIn(0, 150) / 100f)
        volume2Gain = gain
        applySettings()
    }

    fun setDevice1Volume(volumePercent: Int) {
        val gain = (volumePercent.coerceIn(0, 150) / 100f)
        volume1Gain = gain
        applySettings()
    }

    fun setDevice2Volume(volumePercent: Int) {
        val gain = (volumePercent.coerceIn(0, 150) / 100f)
        volume2Gain = gain
        applySettings()
    }

    fun setThirdVolume(volumePercent: Int) {
        val gain = (volumePercent.coerceIn(0, 150) / 100f)
        volume3Gain = gain
        applySettings()
    }

    fun setMirroredVolume(volumePercent: Int) {
        val gain = (volumePercent.coerceIn(0, 150) / 100f)
        if (track1 != null && track2 == null && wifiBridge == null) {
            volume1Gain = gain
        } else {
            volume2Gain = gain
        }
        applySettings()
    }

    private fun applySettings() {
        val bridge = rustBridge
        if (bridge != null) {
            bridge.setDelayMs(currentDelayMs)
            bridge.setVolumes(volume1Gain, volume2Gain)
            track1?.delayMs = 0
            track2?.delayMs = 0
            track1?.volumeGain = 1.0f
            track2?.volumeGain = 1.0f
        } else if (mirrorRoute == MirrorRoute.TRIPLE_OUTPUT) {
            // In 3-device mode, delay Wired (track1) to align with wireless Bluetooth outputs
            track1?.delayMs = max(currentDelayMs, 0)
            track2?.delayMs = max(-currentDelayMs, 0)
            track3?.delayMs = 0
            track1?.volumeGain = volume1Gain
            track2?.volumeGain = volume2Gain
            track3?.volumeGain = volume3Gain
        } else {
            // Kotlin fallback mode for 2-device routes:
            track1?.delayMs = max(-currentDelayMs, 0)
            track2?.delayMs = max(currentDelayMs, 0)
            track1?.volumeGain = volume1Gain
            track2?.volumeGain = volume2Gain
        }
    }

    fun start() {
        track1?.start()
        track2?.start()
        track3?.start()
    }

    // Reusable output arrays so the real-time path does not allocate per chunk.
    private var outBytes1: ByteArray? = null
    private var outBytes2: ByteArray? = null

    @Volatile
    private var nativeFailureLogged = false

    @Volatile
    private var nativeDisabled = false

    /**
     * Broadcasts a live PCM chunk to active output queues.
     */
    fun dispatchChunk(buffer: ByteArray, offset: Int, length: Int) {
        val usableLength = length - (length % 4)
        if (usableLength <= 0) return
        if (offset < 0 || offset + usableLength > buffer.size) return

        val bridge = rustBridge
        if (bridge != null && !nativeDisabled) {
            try {
                dispatchNative(bridge, buffer, offset, usableLength)
                return
            } catch (e: Exception) {
                nativeDisabled = true
                if (!nativeFailureLogged) {
                    nativeFailureLogged = true
                    android.util.Log.w(
                        "DualAudio",
                        "Native audio bridge failed; falling back to Kotlin delay line",
                        e
                    )
                }
            }
        }

        val chunk = if (offset == 0 && usableLength == buffer.size) {
            buffer
        } else {
            buffer.copyOfRange(offset, offset + usableLength)
        }

        track1?.enqueueChunk(chunk)
        track2?.enqueueChunk(chunk)
        track3?.enqueueChunk(chunk)
        wifiBridge?.let { bridgeServer ->
            processBridgeFallback(chunk)?.let { bridgeServer.broadcastPcm(it) }
        }
    }

    private fun processBridgeFallback(chunk: ByteArray): ByteArray? {
        val delayMs = max(currentDelayMs, 0)
        val rawOut = if (delayMs <= 0) {
            bridgeDelayBuffer?.clear()
            chunk
        } else {
            val buf = bridgeDelayBuffer ?: return chunk
            val targetBytes = (delayMs * 192) and -4
            buf.write(chunk, 0, chunk.size)
            val avail = buf.available()
            if (avail > targetBytes + chunk.size) {
                buf.discard(avail - targetBytes - chunk.size)
            }
            if (buf.available() < targetBytes) return null
            ByteArray(chunk.size).also { out ->
                val read = buf.read(out, 0, out.size)
                if (read <= 0) return null
            }
        }
        return applyPcmGain(rawOut, volume2Gain)
    }

    private fun applyPcmGain(data: ByteArray, gain: Float): ByteArray {
        if (gain == 1.0f) return data
        val out = ByteArray(data.size)
        if (gain <= 0.0f) return out
        val src = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val dst = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until src.remaining()) {
            val scaled = (src.get() * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            dst.put(scaled)
        }
        return out
    }

    private fun dispatchNative(
        bridge: RustAudioBridge,
        buffer: ByteArray,
        offset: Int,
        length: Int
    ) {
        ensureDirectBuffers(length)
        val inBuf = directInputBuf ?: return
        val out1Buf = directOut1Buf ?: return
        val out2Buf = directOut2Buf ?: return

        inBuf.clear()
        inBuf.put(buffer, offset, length)
        inBuf.flip()

        out1Buf.clear()
        out2Buf.clear()

        val frames = length / 4
        bridge.process(inBuf, out1Buf, out2Buf, frames)

        val first = outBytes1?.takeIf { it.size == length } ?: ByteArray(length).also { outBytes1 = it }
        val second = outBytes2?.takeIf { it.size == length } ?: ByteArray(length).also { outBytes2 = it }
        out1Buf.get(first, 0, length)
        out2Buf.get(second, 0, length)

        track1?.enqueueChunk(first)
        track2?.enqueueChunk(second)
        wifiBridge?.broadcastPcm(second.copyOf())
    }

    private fun ensureDirectBuffers(requiredBytes: Int) {
        if (maxDirectBufCapacity < requiredBytes) {
            maxDirectBufCapacity = max(requiredBytes * 2, 8192)
            directInputBuf = ByteBuffer.allocateDirect(maxDirectBufCapacity).order(ByteOrder.nativeOrder())
            directOut1Buf = ByteBuffer.allocateDirect(maxDirectBufCapacity).order(ByteOrder.nativeOrder())
            directOut2Buf = ByteBuffer.allocateDirect(maxDirectBufCapacity).order(ByteOrder.nativeOrder())
        }
    }

    fun stop() {
        track1?.stop()
        track1 = null
        track2?.stop()
        track2 = null
        track3?.stop()
        track3 = null

        rustBridge?.close()
        rustBridge = null
        bridgeDelayBuffer?.clear()
        bridgeDelayBuffer = null
        directInputBuf = null
        directOut1Buf = null
        directOut2Buf = null
        outBytes1 = null
        outBytes2 = null
    }

    fun getTelemetry(): Pair<OutputTrackTelemetry?, OutputTrackTelemetry?> {
        return Pair(track1?.getTelemetry(), track2?.getTelemetry())
    }

    fun getTripleTelemetry(): Triple<OutputTrackTelemetry?, OutputTrackTelemetry?, OutputTrackTelemetry?> {
        return Triple(track1?.getTelemetry(), track2?.getTelemetry(), track3?.getTelemetry())
    }
}
