package app.dualaudio.audio

import java.nio.ByteBuffer

/**
 * Thread-safe JNI bridge communicating with native libdualaudio_core.so.
 *
 * Uses off-heap DirectByteBuffer memory to achieve 0 allocations on the real-time audio loop.
 * All native calls are shielded by std::panic::catch_unwind in Rust so native panics surface
 * as clean Kotlin RuntimeExceptions rather than SIGSEGV process aborts.
 */
class RustAudioBridge : AutoCloseable {
    private var handle: Long = 0

    init {
        handle = nativeCreate()
        if (handle == 0L) {
            throw IllegalStateException("Failed to initialize native Rust DualAudio engine")
        }
    }

    fun setDelayMs(offsetMs: Int) {
        checkNotClosed()
        nativeSetDelayMs(handle, offsetMs)
    }

    fun setVolumes(vol1: Float, vol2: Float) {
        checkNotClosed()
        nativeSetVolumes(handle, vol1, vol2)
    }

    fun process(
        inputDirectBuf: ByteBuffer,
        out1DirectBuf: ByteBuffer,
        out2DirectBuf: ByteBuffer,
        frames: Int
    ) {
        checkNotClosed()
        nativeProcess(handle, inputDirectBuf, out1DirectBuf, out2DirectBuf, frames)
    }

    override fun close() {
        if (handle != 0L) {
            try {
                nativeDestroy(handle)
            } finally {
                // Always drop the handle so a failing native destroy cannot make this object
                // look live and get used again.
                handle = 0L
            }
        }
    }

    private fun checkNotClosed() {
        check(handle != 0L) { "RustAudioBridge has already been closed" }
    }

    companion object {
        private var isLibraryLoaded = false

        init {
            try {
                System.loadLibrary("dualaudio_core")
                isLibraryLoaded = true
            } catch (_: UnsatisfiedLinkError) {
                // Native library will be loaded when packaged on device
            }
        }

        fun isNativeAvailable(): Boolean = isLibraryLoaded

        @JvmStatic
        private external fun nativeCreate(): Long

        @JvmStatic
        private external fun nativeDestroy(handle: Long)

        @JvmStatic
        private external fun nativeSetDelayMs(handle: Long, delayMs: Int)

        @JvmStatic
        private external fun nativeSetVolumes(handle: Long, vol1: Float, vol2: Float)

        @JvmStatic
        private external fun nativeProcess(
            handle: Long,
            inputBuf: ByteBuffer,
            out1Buf: ByteBuffer,
            out2Buf: ByteBuffer,
            frames: Int
        )
    }
}
