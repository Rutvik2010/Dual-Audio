package app.dualaudio.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

/**
 * Secondary mode: decodes a user-selected audio file (MP3, WAV, AAC, FLAC, OGG...) into raw PCM.
 *
 * The decoder always produces 48 kHz / 16-bit / stereo PCM chunks, because the whole downstream
 * pipeline (dual output tracks, latency delay line and native delay buffer) assumes that format.
 *
 * Chunks are emitted **paced to real time**. Without pacing the decoder would run thousands of
 * times faster than playback, overflow the 300 ms output queue and drop nearly every chunk, which
 * sounds like a stuttering/chopped file that "finishes" in a couple of seconds.
 */
class LocalAudioPlayer(
    private val context: Context,
    private val uri: Uri,
    private val listener: OnAudioChunkCapturedListener,
    private val initialPositionMs: Long = 0L
) {
    @Volatile
    private var isPlaying = false

    @Volatile
    private var isPaused = false

    @Volatile
    private var pendingSeekMs: Long? = if (initialPositionMs > 0L) initialPositionMs else null

    @Volatile
    private var durationMs: Long = 0L

    @Volatile
    private var currentPositionMs: Long = initialPositionMs.coerceAtLeast(0L)

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val pauseLock = Object()
    private var playbackThread: Thread? = null

    fun isPlaybackPaused(): Boolean = isPaused

    fun pause() {
        isPaused = true
        listener.onPlaybackProgress(currentPositionMs, durationMs, true)
    }

    fun resume() {
        isPaused = false
        synchronized(pauseLock) {
            pauseLock.notifyAll()
        }
        listener.onPlaybackProgress(currentPositionMs, durationMs, false)
    }

    fun togglePause(): Boolean {
        if (isPaused) resume() else pause()
        return isPaused
    }

    fun seekTo(targetMs: Long) {
        val clamped = if (durationMs > 0L) targetMs.coerceIn(0L, durationMs) else targetMs.coerceAtLeast(0L)
        pendingSeekMs = clamped
        currentPositionMs = clamped
        synchronized(pauseLock) {
            pauseLock.notifyAll()
        }
    }

    fun start() {
        if (isPlaying) return
        isPlaying = true

        playbackThread = Thread({ decodeLoop() }, "LocalAudioDecoderThread").apply {
            start()
        }
    }

    @Suppress("DEPRECATION")
    private fun decodeLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var codecStarted = false

        try {
            extractor = MediaExtractor().apply {
                setDataSource(context, uri, null)
            }

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = trackFormat
                    break
                }
            }

            if (audioTrackIndex == -1 || inputFormat == null) {
                listener.onCaptureError("Selected file does not contain a supported audio track.")
                listener.onPlaybackCompleted()
                return
            }

            extractor.selectTrack(audioTrackIndex)
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            durationMs = (durationUs / 1000L).coerceAtLeast(0L)
            if (durationMs > 0L) {
                currentPositionMs = currentPositionMs.coerceIn(0L, durationMs)
            }
            listener.onPlaybackProgress(currentPositionMs, durationMs, isPaused)

            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            codecStarted = true

            var sourceRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, SAMPLE_RATE)
            var sourceChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            val resampler = StereoResampler(SAMPLE_RATE, sourceRate)
            val outChunk = ShortArray(CHUNK_FRAMES * 2)
            var outFilledFrames = 0
            var deadlineNs = 0L
            var progressChunkCounter = 0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            fun emit(frames: Int) {
                if (frames <= 0) return
                val bytes = ByteArray(frames * 4)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    .put(outChunk, 0, frames * 2)

                var maxSample = 0
                for (i in 0 until frames * 2) {
                    val value = abs(outChunk[i].toInt())
                    if (value > maxSample) maxSample = value
                }
                val peak = (maxSample.toFloat() / Short.MAX_VALUE).coerceIn(0f, 1f)

                listener.onAudioChunk(bytes, bytes.size, peak)
                currentPositionMs += (frames.toLong() * 1000L) / SAMPLE_RATE
                if (durationMs > 0L) {
                    currentPositionMs = currentPositionMs.coerceAtMost(durationMs)
                }
                progressChunkCounter++
                if (progressChunkCounter >= 25) {
                    progressChunkCounter = 0
                    listener.onPlaybackProgress(currentPositionMs, durationMs, isPaused)
                }

                // Pace to real time: every emitted frame must occupy 1/48000 s of wall clock.
                if (deadlineNs == 0L) deadlineNs = System.nanoTime()
                deadlineNs += (frames.toLong() * 1_000_000_000L) / SAMPLE_RATE
                val sleepNs = deadlineNs - System.nanoTime()
                if (sleepNs > 0L) {
                    Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                } else if (sleepNs < -250_000_000L) {
                    // More than 250 ms behind (e.g. the process was frozen). Resync instead of
                    // dumping a huge burst of audio at once.
                    deadlineNs = System.nanoTime()
                }
            }

            fun drainResampler() {
                while (isPlaying && !isPaused && pendingSeekMs == null) {
                    val read = resampler.read(
                        outChunk,
                        outFilledFrames,
                        CHUNK_FRAMES - outFilledFrames
                    )
                    if (read <= 0) break
                    outFilledFrames += read
                    if (outFilledFrames == CHUNK_FRAMES) {
                        emit(CHUNK_FRAMES)
                        outFilledFrames = 0
                    }
                }
            }

            while (isPlaying && !outputDone) {
                val seekTargetMs = pendingSeekMs
                if (seekTargetMs != null) {
                    pendingSeekMs = null
                    extractor.seekTo(seekTargetMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    resampler.clear()
                    outFilledFrames = 0
                    inputDone = false
                    outputDone = false
                    deadlineNs = 0L
                    val actualMs = (extractor.sampleTime / 1000L).coerceAtLeast(0L)
                    currentPositionMs = if (actualMs > 0L || seekTargetMs == 0L) actualMs else seekTargetMs
                    listener.onPlaybackProgress(currentPositionMs, durationMs, isPaused)
                }

                if (isPaused) {
                    synchronized(pauseLock) {
                        while (isPlaying && isPaused && pendingSeekMs == null) {
                            pauseLock.wait(250)
                        }
                    }
                    deadlineNs = 0L
                    continue
                }
                // Feed compressed input
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        val sampleSize = if (inputBuffer != null) {
                            extractor.readSampleData(inputBuffer, 0)
                        } else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, sampleSize, extractor.sampleTime, 0
                            )
                            extractor.advance()
                        }
                    }
                }

                // Drain decoded PCM
                when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = codec.outputFormat
                        sourceRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, sourceRate)
                        sourceChannels =
                            outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, sourceChannels)
                        pcmEncoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        resampler.setSourceRate(sourceRate)
                        Log.i(
                            "DualAudio",
                            "Decoder output: ${sourceRate}Hz, $sourceChannels ch, enc=$pcmEncoding"
                        )
                    }

                    MediaCodec.INFO_TRY_AGAIN_LATER,
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit

                    else -> {
                        if (outputIndex >= 0) {
                            val outputBuffer = codec.getOutputBuffer(outputIndex)
                            if (outputBuffer != null && info.size > 0) {
                                val stereo = convertToStereoShorts(
                                    outputBuffer,
                                    info.offset,
                                    info.size,
                                    pcmEncoding,
                                    sourceChannels
                                )
                                if (stereo.isNotEmpty()) {
                                    resampler.append(stereo, stereo.size / 2)
                                }
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }

                drainResampler()
            }

            // Flush any partially filled trailing chunk so the last fraction of a second is heard.
            if (isPlaying) {
                drainResampler()
                if (outFilledFrames > 0) {
                    emit(outFilledFrames)
                    outFilledFrames = 0
                }
            }

            if (isPlaying && outputDone) {
                listener.onPlaybackCompleted()
            }
        } catch (e: InterruptedException) {
            // Normal stop path.
        } catch (e: Exception) {
            if (isPlaying) {
                Log.e("DualAudio", "Local file decode failed", e)
                listener.onCaptureError("This file could not be played: ${e.message}")
                listener.onPlaybackCompleted()
            }
        } finally {
            if (codecStarted) {
                try {
                    codec?.stop()
                } catch (_: Exception) {
                }
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor?.release()
            } catch (_: Exception) {
            }
            isPlaying = false
        }
    }

    fun stop() {
        isPlaying = false
        isPaused = false
        synchronized(pauseLock) {
            pauseLock.notifyAll()
        }
        playbackThread?.interrupt()
        try {
            playbackThread?.join(800)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        playbackThread = null
    }

    /**
     * Streaming linear-interpolation resampler that converts interleaved stereo PCM at an
     * arbitrary source rate into [targetRate].
     */
    private class StereoResampler(
        private val targetRate: Int,
        initialSourceRate: Int
    ) {
        private var data = ShortArray(16_384)
        private var headFrame = 0
        private var frameCount = 0
        private var sourceRate = if (initialSourceRate > 0) initialSourceRate else targetRate
        private var position = 0.0

        fun setSourceRate(rate: Int) {
            if (rate <= 0 || rate == sourceRate) return
            sourceRate = rate
            position = 0.0
        }

        fun clear() {
            headFrame = 0
            frameCount = 0
            position = 0.0
        }

        fun append(source: ShortArray, frames: Int) {
            if (frames <= 0) return
            ensureCapacity(frameCount + frames)
            System.arraycopy(
                source, 0, data, (headFrame + frameCount) * 2, frames * 2
            )
            frameCount += frames
        }

        private fun ensureCapacity(neededFrames: Int) {
            val capacityFrames = data.size / 2
            if (headFrame + neededFrames <= capacityFrames) return

            if (neededFrames <= capacityFrames) {
                // Compact: move the live window back to index 0.
                System.arraycopy(data, headFrame * 2, data, 0, frameCount * 2)
                headFrame = 0
                return
            }

            var newCapacityFrames = capacityFrames
            while (newCapacityFrames < neededFrames) newCapacityFrames *= 2
            val grown = ShortArray(newCapacityFrames * 2)
            System.arraycopy(data, headFrame * 2, grown, 0, frameCount * 2)
            data = grown
            headFrame = 0
        }

        /**
         * Writes up to [maxFrames] frames into [dest] starting at frame [destFrameOffset].
         * Returns the number of frames produced.
         */
        fun read(dest: ShortArray, destFrameOffset: Int, maxFrames: Int): Int {
            if (frameCount <= 0 || maxFrames <= 0) return 0

            if (sourceRate == targetRate) {
                val count = min(maxFrames, frameCount)
                System.arraycopy(data, headFrame * 2, dest, destFrameOffset * 2, count * 2)
                headFrame += count
                frameCount -= count
                return count
            }

            val step = sourceRate.toDouble() / targetRate.toDouble()
            var produced = 0
            while (produced < maxFrames) {
                val index = position.toInt()
                if (index + 1 >= frameCount) break

                val fraction = position - index
                val leftA = data[(headFrame + index) * 2]
                val rightA = data[(headFrame + index) * 2 + 1]
                val leftB = data[(headFrame + index + 1) * 2]
                val rightB = data[(headFrame + index + 1) * 2 + 1]

                val outIndex = (destFrameOffset + produced) * 2
                dest[outIndex] = (leftA + (leftB - leftA) * fraction).toInt().toShort()
                dest[outIndex + 1] = (rightA + (rightB - rightA) * fraction).toInt().toShort()

                produced++
                position += step
            }

            val consumed = position.toInt().coerceAtMost(frameCount)
            if (consumed > 0) {
                headFrame += consumed
                frameCount -= consumed
                position -= consumed
            }
            if (frameCount <= 0) {
                headFrame = 0
                position = 0.0
            }
            return produced
        }
    }

    companion object {
        const val SAMPLE_RATE = 48000
        private const val CHUNK_FRAMES = 480 // 10 ms per chunk

        /** Converts any decoded PCM layout into interleaved 16-bit stereo at the source sample rate. */
        internal fun convertToStereoShorts(
            buffer: ByteBuffer,
            offset: Int,
            size: Int,
            encoding: Int,
            channelCount: Int
        ): ShortArray {
            val channels = channelCount.coerceAtLeast(1)
            val bytesPerSample = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
                else -> 2
            }
            val frameCount = size / (bytesPerSample * channels)
            if (frameCount <= 0) return ShortArray(0)

            val out = ShortArray(frameCount * 2)
            val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            view.position(offset)
            view.limit((offset + frameCount * bytesPerSample * channels).coerceAtMost(buffer.capacity()))
            val slice = view.slice().order(ByteOrder.LITTLE_ENDIAN)

            when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> {
                    for (frame in 0 until frameCount) {
                        val base = frame * channels
                        val left = ((slice.get(base).toInt() and 0xFF) - 128) shl 8
                        val right = if (channels > 1) {
                            ((slice.get(base + 1).toInt() and 0xFF) - 128) shl 8
                        } else {
                            left
                        }
                        out[frame * 2] = left.toShort()
                        out[frame * 2 + 1] = right.toShort()
                    }
                }

                AudioFormat.ENCODING_PCM_FLOAT -> {
                    val floats = slice.asFloatBuffer()
                    for (frame in 0 until frameCount) {
                        val base = frame * channels
                        val left = (floats.get(base).coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
                        val right = if (channels > 1) {
                            (floats.get(base + 1).coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
                        } else {
                            left
                        }
                        out[frame * 2] = left.toShort()
                        out[frame * 2 + 1] = right.toShort()
                    }
                }

                AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT -> {
                    // Little-endian, so the top 16 bits are the last two bytes of each sample.
                    fun sample(index: Int) = slice.getShort((index + 1) * bytesPerSample - 2)
                    for (frame in 0 until frameCount) {
                        val base = frame * channels
                        val left = sample(base)
                        out[frame * 2] = left
                        out[frame * 2 + 1] = if (channels > 1) sample(base + 1) else left
                    }
                }

                else -> {
                    val shorts = slice.asShortBuffer()
                    for (frame in 0 until frameCount) {
                        val base = frame * channels
                        val left = shorts.get(base)
                        val right = if (channels > 1) shorts.get(base + 1) else left
                        out[frame * 2] = left
                        out[frame * 2 + 1] = right
                    }
                }
            }
            return out
        }
    }
}
