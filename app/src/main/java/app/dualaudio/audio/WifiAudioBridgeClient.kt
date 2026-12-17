package app.dualaudio.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import kotlin.math.abs
import kotlin.math.max

/** The host answered but turned us away; [message] is shown to the user as is. */
private class BridgeRefusedException(message: String) : IOException(message)

interface OnBridgeReceiverListener {
    fun onBridgeConnected(displayUrl: String)
    fun onBridgePcm(bytesWritten: Int, peakAmplitude: Float)
    fun onBridgeDisconnected(reason: String?)
}

/**
 * Native WebSocket client for joining a host phone's [WifiAudioBridgeServer] from inside Dual Audio.
 * Receives 48 kHz 16-bit stereo PCM frames and plays them through a low-latency [AudioTrack],
 * allowing the 2nd phone to stay in the background / screen-off via [DualAudioService].
 */
class WifiAudioBridgeClient(
    private val rawUrl: String,
    private val listener: OnBridgeReceiverListener
) {
    @Volatile
    private var isRunning = false

    /** While true (phone call) incoming audio is read and dropped, so playback resumes live afterwards. */
    @Volatile
    var muted = false

    private var socket: Socket? = null
    private var audioTrack: AudioTrack? = null
    private var workerThread: Thread? = null

    fun start() {
        if (isRunning) return
        isRunning = true
        workerThread = Thread({ runClient() }, "WifiBridgeReceiverThread").apply {
            start()
        }
    }

    fun stop() {
        isRunning = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null

        workerThread?.interrupt()
        try {
            workerThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        workerThread = null

        releaseAudioTrack()
    }

    private fun runClient() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val endpoint = parseEndpoint(rawUrl)
        if (endpoint == null) {
            isRunning = false
            listener.onBridgeDisconnected("Invalid link. Enter an address like 192.168.x.x:8765")
            return
        }
        val (host, port) = endpoint
        val displayUrl = "http://$host:$port"

        var disconnectReason: String? = null
        try {
            val sock = Socket()
            socket = sock
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(host, port), 5000)
            sock.soTimeout = 10000

            val out = sock.getOutputStream()
            val input = BufferedInputStream(sock.getInputStream())
            performHandshake(host, port, input, out)
            sock.soTimeout = 15000

            val track = createAudioTrack()
            audioTrack = track
            listener.onBridgeConnected(displayUrl)

            readFramesLoop(input, out, track)
        } catch (e: BridgeRefusedException) {
            disconnectReason = e.message
        } catch (e: IOException) {
            if (isRunning) {
                Log.w("DualAudio", "Wi-Fi Bridge receiver connection ended", e)
                disconnectReason = "Couldn't reach the other phone. Check that it is still sharing and both are on the same Wi-Fi."
            }
        } catch (e: Exception) {
            if (isRunning) {
                Log.e("DualAudio", "Wi-Fi Bridge receiver failed", e)
                disconnectReason = "The connection failed: ${e.message}"
            }
        } finally {
            isRunning = false
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
            releaseAudioTrack()
            listener.onBridgeDisconnected(disconnectReason)
        }
    }

    private fun performHandshake(
        host: String,
        port: Int,
        input: BufferedInputStream,
        out: OutputStream
    ) {
        val keyBytes = ByteArray(16)
        SecureRandom().nextBytes(keyBytes)
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)

        val request = (
            "GET /ws?pin=${parsePin(rawUrl).orEmpty()} HTTP/1.1\r\n" +
                "Host: $host:$port\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $wsKey\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        out.write(request)
        out.flush()

        val headerBuf = ByteArrayOutputStream()
        var matched = 0
        while (headerBuf.size() < 8192) {
            val b = input.read()
            if (b == -1) throw EOFException("Server closed connection during handshake")
            headerBuf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val statusLine = headerBuf.toString(Charsets.US_ASCII.name()).lineSequence().firstOrNull().orEmpty()
        when (statusLine.split(' ').getOrNull(1)) {
            "101" -> Unit
            "403" -> throw BridgeRefusedException("That code is wrong. Type the 6 digits shown on the other phone.")
            "429" -> throw BridgeRefusedException("Too many wrong codes. Stop sharing on the other phone, then start again for a new code.")
            else -> throw IOException("Unexpected server response: $statusLine")
        }
    }

    private fun readFramesLoop(input: BufferedInputStream, out: OutputStream, track: AudioTrack) {
        while (isRunning) {
            val b0 = input.read()
            if (b0 == -1) break
            val b1 = input.read()
            if (b1 == -1) break

            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var payloadLen = (b1 and 0x7F).toLong()

            if (payloadLen == 126L) {
                val hi = input.read()
                val lo = input.read()
                if (hi == -1 || lo == -1) break
                payloadLen = ((hi shl 8) or lo).toLong()
            } else if (payloadLen == 127L) {
                val lenBytes = readExact(input, 8)
                payloadLen = 0L
                for (i in 0 until 8) {
                    payloadLen = (payloadLen shl 8) or (lenBytes[i].toLong() and 0xFFL)
                }
            }

            if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) {
                throw IOException("Invalid WebSocket frame size: $payloadLen")
            }

            val maskKey = if (masked) readExact(input, 4) else null
            val payload = readExact(input, payloadLen.toInt())
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                }
            }

            when (opcode) {
                0x08 -> break // Close
                0x09 -> sendMaskedControlFrame(out, 0x8A, payload) // Ping -> Pong
                0x02, 0x00 -> {
                    val usable = payload.size - (payload.size % 4)
                    if (usable > 0 && !muted) {
                        writeToAudioTrack(track, payload, usable)
                        val peak = computePeak(payload, usable)
                        listener.onBridgePcm(usable, peak)
                    }
                }
            }
        }
    }

    private fun writeToAudioTrack(track: AudioTrack, data: ByteArray, length: Int) {
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
            try {
                track.play()
            } catch (_: Exception) {
            }
        }
        var offset = 0
        while (offset < length && isRunning) {
            val written = track.write(data, offset, length - offset)
            if (written > 0) {
                offset += written
            } else {
                break
            }
        }
    }

    private fun computePeak(buffer: ByteArray, length: Int): Float {
        var maxSample = 0
        var i = 0
        while (i < length - 1) {
            val sample = (buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)
            val absVal = abs(sample.toShort().toInt())
            if (absVal > maxSample) maxSample = absVal
            i += 2
        }
        return (maxSample.toFloat() / Short.MAX_VALUE).coerceIn(0f, 1f)
    }

    private fun sendMaskedControlFrame(out: OutputStream, firstByte: Int, payload: ByteArray) {
        val mask = ByteArray(4)
        SecureRandom().nextBytes(mask)
        val len = payload.size.coerceAtMost(125)
        out.write(firstByte)
        out.write(0x80 or len)
        out.write(mask)
        for (i in 0 until len) {
            out.write(payload[i].toInt() xor mask[i % 4].toInt())
        }
        out.flush()
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw EOFException("Unexpected end of stream")
            offset += n
        }
        return buf
    }

    private fun createAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = max(minBuf * 2, 8192)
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
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track.play()
        return track
    }

    private fun releaseAudioTrack() {
        audioTrack?.let { track ->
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
        audioTrack = null
    }

    companion object {
        private const val SAMPLE_RATE = 48000
        private const val MAX_FRAME_BYTES = 256 * 1024

        private val PIN_IN_URL = Regex("[?&]pin=(\\d{6})(?!\\d)")

        /** Returns the 6-digit PIN carried in a bridge link (`http://host:port/?pin=123456`), or null. */
        fun parsePin(url: String): String? = PIN_IN_URL.find(url)?.groupValues?.get(1)

        fun parseEndpoint(input: String): Pair<String, Int>? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val normalized = if (trimmed.contains("://")) trimmed else "http://$trimmed"
            return try {
                val uri = URI(normalized)
                val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
                val port = if (uri.port > 0) uri.port else WifiAudioBridgeServer.DEFAULT_PORT
                host to port
            } catch (_: Exception) {
                null
            }
        }
    }
}
