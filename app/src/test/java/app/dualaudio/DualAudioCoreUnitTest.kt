package app.dualaudio

import android.media.AudioFormat
import app.dualaudio.audio.AudioDelayBuffer
import app.dualaudio.audio.LocalAudioPlayer
import app.dualaudio.audio.OutputDevices
import app.dualaudio.audio.WifiAudioBridgeClient
import app.dualaudio.audio.WifiAudioBridgeServer
import app.dualaudio.audio.splitSignedDelay
import app.dualaudio.data.AudioCaptureState
import app.dualaudio.data.CaptureMode
import app.dualaudio.data.GuidedSync
import app.dualaudio.data.MirrorRoute
import app.dualaudio.data.isNewerVersion
import app.dualaudio.ui.qrMatrix
import com.google.zxing.qrcode.decoder.Decoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.nio.ByteBuffer

class DualAudioCoreUnitTest {

    @Test
    fun delayBufferPreservesOrderAcrossWrapAround() {
        val buffer = AudioDelayBuffer(capacityBytes = 16)
        val first = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        buffer.write(first)
        assertEquals(12, buffer.available())

        val firstOut = ByteArray(8)
        assertEquals(8, buffer.read(firstOut))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), firstOut)

        // Write 12 more bytes so writePos wraps past capacityBytes (4 + 12 = 16).
        val second = byteArrayOf(21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32)
        buffer.write(second)
        assertEquals(16, buffer.available())

        val allOut = ByteArray(16)
        assertEquals(16, buffer.read(allOut))
        assertArrayEquals(
            byteArrayOf(9, 10, 11, 12, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32),
            allOut
        )
        assertEquals(0, buffer.available())
    }

    @Test
    fun delayBufferAlignsDiscardsToFourByteFrames() {
        val buffer = AudioDelayBuffer(capacityBytes = 32)
        buffer.write(ByteArray(20) { it.toByte() })

        // Requesting a 5-byte discard should round up to 8 bytes (2 stereo 16-bit frames).
        buffer.discard(5)
        assertEquals(12, buffer.available())

        val tail = ByteArray(12)
        buffer.read(tail)
        assertEquals(8.toByte(), tail[0])
    }

    @Test
    fun delayBufferCapsOversizedSingleWriteToLatestCapacity() {
        val buffer = AudioDelayBuffer(capacityBytes = 8)
        buffer.write(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12))
        assertEquals(8, buffer.available())

        val out = ByteArray(8)
        buffer.read(out)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12), out)
    }

    /** A 10 ms chunk whose frames are numbered, so a delayed frame shows when it went in. */
    private fun numberedChunk(tick: Int): ByteArray {
        val bytes = ByteBuffer.allocate(480 * 4)
        repeat(480) { bytes.putInt(tick * 480 + it) }
        return bytes.array()
    }

    @Test
    fun delayLineHoldsAudioBackByExactlyTheRequestedTime() {
        for (delayMs in listOf(0, 1, 5, 10, 11, 120, 155, 500)) {
            val line = AudioDelayBuffer()
            var heard = 0
            for (tick in 0 until 60) {
                val out = line.delay(numberedChunk(tick), delayMs) ?: continue
                heard++
                assertEquals("delay=$delayMs", tick * 480 - delayMs * 48, ByteBuffer.wrap(out).int)
            }
            assertTrue("delay=$delayMs never played", heard > 0)
        }
    }

    @Test
    fun delayLineFollowsTheSliderWhilePlaying() {
        val line = AudioDelayBuffer()
        var tick = 0
        for (delayMs in listOf(100, 30, 200, 0, 7)) {
            var out: ByteArray? = null
            repeat(40) { out = line.delay(numberedChunk(tick++), delayMs) }
            assertEquals((tick - 1) * 480 - delayMs * 48, ByteBuffer.wrap(out!!).int)
        }
    }

    @Test
    fun hiResPcmKeepsTheTop16Bits() {
        // Left 0x1234xx, right 0x8001xx (negative), little-endian, after 2 bytes that must be skipped.
        val pcm24 = byteArrayOf(9, 9, 0x56, 0x34, 0x12, 0x7F, 0x01, 0x80.toByte())
        val pcm32 = byteArrayOf(9, 9, 0x78, 0x56, 0x34, 0x12, 0x00, 0x7F, 0x01, 0x80.toByte())
        val expected = shortArrayOf(0x1234, 0x8001.toShort())
        assertArrayEquals(
            expected,
            LocalAudioPlayer.convertToStereoShorts(ByteBuffer.wrap(pcm24), 2, 6, AudioFormat.ENCODING_PCM_24BIT_PACKED, 2)
        )
        assertArrayEquals(
            expected,
            LocalAudioPlayer.convertToStereoShorts(ByteBuffer.wrap(pcm32), 2, 8, AudioFormat.ENCODING_PCM_32BIT, 2)
        )
        assertArrayEquals(
            shortArrayOf(0x1234, 0x1234),
            LocalAudioPlayer.convertToStereoShorts(ByteBuffer.wrap(pcm24), 2, 3, AudioFormat.ENCODING_PCM_24BIT_PACKED, 1)
        )
    }

    @Test
    fun bridgeFindsCloseFramesOnlyAtFrameBoundaries() {
        val mask = byteArrayOf(1, 2, 3, 4)
        // Payload full of 0x88, which looks like a Close frame when read from the middle.
        val longText = byteArrayOf(0x81.toByte(), 0xFE.toByte(), 0x01, 0x2C) + mask + ByteArray(300) { 0x88.toByte() }
        val pong = byteArrayOf(0x8A.toByte(), 0x80.toByte()) + mask
        val close = byteArrayOf(0x88.toByte(), 0x80.toByte()) + mask
        val input = ByteArrayInputStream(longText + pong + close)

        assertEquals(0x1, WifiAudioBridgeServer.skipFrame(input))
        assertEquals(0xA, WifiAudioBridgeServer.skipFrame(input))
        assertEquals(WifiAudioBridgeServer.OPCODE_CLOSE, WifiAudioBridgeServer.skipFrame(input))
        assertThrows(EOFException::class.java) { WifiAudioBridgeServer.skipFrame(input) }
    }

    @Test
    fun parseBridgeEndpointHandlesSchemesAndDefaults() {
        assertEquals("192.168.43.1" to 9001, WifiAudioBridgeClient.parseEndpoint("http://192.168.43.1:9001"))
        assertEquals("192.168.1.25" to 8765, WifiAudioBridgeClient.parseEndpoint("192.168.1.25"))
        assertEquals("10.0.0.4" to 8888, WifiAudioBridgeClient.parseEndpoint(" 10.0.0.4:8888 "))
        assertNull(WifiAudioBridgeClient.parseEndpoint("   "))
    }

    @Test
    fun parsePinNeedsExactlySixDigits() {
        assertEquals("012345", WifiAudioBridgeClient.parsePin("http://10.0.0.4:8765/?pin=012345"))
        assertEquals("10.0.0.4" to 8765, WifiAudioBridgeClient.parseEndpoint("http://10.0.0.4:8765/?pin=012345"))
        assertNull(WifiAudioBridgeClient.parsePin("http://10.0.0.4:8765"))
        assertNull(WifiAudioBridgeClient.parsePin("/ws?pin=12345"))
        assertNull(WifiAudioBridgeClient.parsePin("/ws?pin=1234567"))
    }

    @Test
    fun bridgeRejectsWrongPinsAndThenLocks() {
        val server = WifiAudioBridgeServer()
        val good = "/ws?pin=${server.pin}"
        val wrong = "/ws?pin=" + if (server.pin == "000000") "000001" else "000000"

        assertEquals(101, server.authorize(good))
        assertEquals(403, server.authorize("/ws"))
        repeat(WifiAudioBridgeServer.MAX_WRONG_PINS - 1) { assertEquals(403, server.authorize(wrong)) }
        assertEquals(429, server.authorize(wrong))
        assertEquals(429, server.authorize(good))
    }

    @Test
    fun positiveDelayHoldsBackSecondDevice() {
        assertEquals(0 to 120, splitSignedDelay(120))
        assertEquals(80 to 0, splitSignedDelay(-80))
        assertEquals(0 to 0, splitSignedDelay(0))
    }

    @Test
    fun onlyHigherVersionsCountAsUpdates() {
        assertTrue(isNewerVersion("v1.1.0", "1.0.0"))
        assertTrue(isNewerVersion("v1.10.0", "1.9.3"))
        assertTrue(isNewerVersion("1.1.1", "1.1"))
        assertFalse(isNewerVersion("v1.1.0", "1.1.0"))
        assertFalse(isNewerVersion("v1.1", "1.1.0"))
        assertFalse(isNewerVersion("v1.0.9", "1.1.0"))
        assertFalse(isNewerVersion("latest", "1.1.0"))
    }

    @Test
    fun guidedSyncFindsTheRealDelayFromWhichClickCameFirst() {
        for (low in listOf(0, -300)) {
            for (target in low..300 step 7) {
                var sync = GuidedSync(low, 300)
                var answers = 0
                val promised = sync.answersLeft
                while (!sync.isDone) {
                    // Too little delay means the second device is still heard first.
                    sync = sync.heardFirst(secondDevice = sync.delayMs < target)
                    answers++
                }
                assertTrue("target=$target got=${sync.delayMs}", kotlin.math.abs(sync.delayMs - target) <= 6)
                assertTrue("promised=$promised took=$answers", kotlin.math.abs(promised - answers) <= 1)
            }
        }
    }

    @Test
    fun routeFollowsWhatIsConnected() {
        assertEquals(MirrorRoute.BLUETOOTH_ONLY, OutputDevices.automaticRoute(hasWired = true, bluetoothCount = 1))
        assertEquals(MirrorRoute.DUAL_BLUETOOTH, OutputDevices.automaticRoute(hasWired = false, bluetoothCount = 2))
        assertEquals(MirrorRoute.TRIPLE_OUTPUT, OutputDevices.automaticRoute(hasWired = true, bluetoothCount = 2))
    }

    @Test
    fun qrCodeReadsBackAsTheLink() {
        val link = "http://192.168.43.1:8765/?pin=042317"
        val withMargin = qrMatrix(link)
        // The decoder wants the code alone, without the white margin around it.
        val box = withMargin.enclosingRectangle
        val code = com.google.zxing.common.BitMatrix(box[2])
        for (x in 0 until box[2]) for (y in 0 until box[2]) if (withMargin[box[0] + x, box[1] + y]) code.set(x, y)
        assertEquals(link, Decoder().decode(code).text)
        assertTrue("needs a white margin to scan", box[0] >= 4)
    }

    @Test
    fun audioCaptureStateStartsIdleWithResetLocalControls() {
        val state = AudioCaptureState()
        assertEquals(CaptureMode.IDLE, state.mode)
        assertEquals(MirrorRoute.BLUETOOTH_ONLY, state.mirrorRoute)
        assertFalse(state.isRunning)
        assertEquals(0L, state.localDurationMs)
        assertEquals(0L, state.localPositionMs)
        assertFalse(state.isLocalPaused)
    }
}
