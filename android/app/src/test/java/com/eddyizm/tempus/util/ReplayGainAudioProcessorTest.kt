package com.eddyizm.tempus.util

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * JVM tests for the ReplayGain smart-fade envelope. Audio is driven through
 * configure -> flush -> queueInput the same way DefaultAudioSink drives it.
 *
 * The envelope counters advance once per frame (all channels share one gain),
 * while rolling RMS keeps accumulating per sample.
 */
class ReplayGainAudioProcessorTest {

    private val processor = ReplayGainAudioProcessor()

    private fun configureAndFlush(
        sampleRate: Int,
        crossfadeEnabled: Boolean,
        crossfadeDurationSeconds: Int = 1,
        encoding: Int = C.ENCODING_PCM_FLOAT
    ) {
        processor.configureCrossfade(
            crossfadeEnabled,
            crossfadeDurationSeconds,
            CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS
        )
        processor.configure(
            AudioProcessor.AudioFormat(sampleRate, CHANNELS, encoding)
        )
        processor.flush()
    }

    /** Feeds interleaved frames and returns the output, one entry per sample. */
    private fun feed(
        samples: FloatArray,
        encoding: Int = C.ENCODING_PCM_FLOAT
    ): FloatArray {
        val input = if (encoding == C.ENCODING_PCM_16BIT) pcm16(samples) else pcmFloat(samples)
        processor.queueInput(input)
        val out = processor.getOutput().duplicate().also {
            it.order(ByteOrder.nativeOrder())
            it.position(0)
        }
        val bytesPerSample = if (encoding == C.ENCODING_PCM_16BIT) 2 else 4
        val count = out.remaining() / bytesPerSample
        val result = FloatArray(count)
        for (i in 0 until count) {
            result[i] = if (encoding == C.ENCODING_PCM_16BIT) {
                out.short / 32768f
            } else {
                out.float
            }
        }
        return result
    }

    private fun pcmFloat(samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.nativeOrder())
        for (s in samples) buffer.putFloat(s)
        buffer.flip()
        return buffer
    }

    private fun pcm16(samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) buffer.putShort((s * 32767f).toInt().toShort())
        buffer.flip()
        return buffer
    }

    private fun constant(value: Float, frames: Int): FloatArray =
        FloatArray(frames * CHANNELS) { value }

    private fun assertFrameEquals(expected: Float, actual: Float, delta: Float = 0.001f) {
        assertEquals(expected, actual, delta)
    }

    private fun assertStereoFrameEquals(expected: Float, out: FloatArray, frame: Int, delta: Float = 0.001f) {
        assertFrameEquals(expected, out[frame * CHANNELS], delta)
        assertFrameEquals(expected, out[frame * CHANNELS + 1], delta)
    }

    @Test
    fun stereoFadeInLastsFullFrameCountNotHalf() {
        val sampleRate = 100 // 1 s fade = 100 frames
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // Loud outgoing track so end-of-stream arms the smart fade boundary.
        feed(constant(0.5f, 150))
        processor.queueEndOfStream()
        processor.flush()

        val out = feed(constant(1f, 120))
        assertStereoFrameEquals(0f, out, 0)
        assertStereoFrameEquals(0.25f, out, 25)
        assertStereoFrameEquals(0.5f, out, 50)
        assertStereoFrameEquals(0.99f, out, 99)
        assertStereoFrameEquals(1f, out, 100)
        assertStereoFrameEquals(1f, out, 119)
    }

    @Test
    fun stereoReplayGainRampLastsTenMilliseconds() {
        val sampleRate = 1000 // 10 ms ramp = 10 frames
        configureAndFlush(sampleRate, crossfadeEnabled = false)
        processor.setGainImmediate(-6f)

        val target = 10.0.pow(-6.0 / 20.0).toFloat()
        val out = feed(constant(1f, 12))

        assertStereoFrameEquals(1f, out, 0, delta = 0.002f)
        val half = 1f + (target - 1f) * 0.5f
        assertStereoFrameEquals(half, out, 5, delta = 0.002f)
        val ninety = 1f + (target - 1f) * 0.9f
        assertStereoFrameEquals(ninety, out, 9, delta = 0.002f)
        assertStereoFrameEquals(target, out, 10, delta = 0.002f)
        assertStereoFrameEquals(target, out, 11, delta = 0.002f)

        // A per-sample ramp would already be at target by frame 5 on stereo.
        assertTrue(out[5 * CHANNELS] > target + 0.1f)
    }

    @Test
    fun armFadeOutForRemainingIgnoresRemainingLongerThanConfiguredFade() {
        val sampleRate = 100 // 1 s configured fade = 100 frames
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // 150 frames remain, more than the 100-frame fade: arming now would
        // finish early and jump back to unity before the track ends.
        processor.armFadeOutForRemaining(150)
        val out = feed(constant(1f, 150))

        for (frame in 0 until 150) {
            assertStereoFrameEquals(1f, out, frame, delta = 0.0001f)
        }
    }

    @Test
    fun armFadeOutForRemainingFitsFadeToTrackEnd() {
        val sampleRate = 100 // 1 s configured fade = 100 frames
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // Only 50 frames remain in the track: the fade must shrink to 50 frames.
        processor.armFadeOutForRemaining(50)
        val out = feed(constant(1f, 50))

        assertStereoFrameEquals(1f, out, 0)
        assertStereoFrameEquals(0.5f, out, 25)
        assertTrue(out[49 * CHANNELS] < 0.03f)
        assertFrameEquals(out[49 * CHANNELS], out[49 * CHANNELS + 1], 0.0001f)
    }

    @Test
    fun armFadeOutForRemainingMsConvertsMillisecondsToFrames() {
        val sampleRate = 100 // 100 frames per second
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        processor.armFadeOutForRemainingMs(500) // 50 frames
        val out = feed(constant(1f, 50))

        assertStereoFrameEquals(1f, out, 0)
        assertStereoFrameEquals(0.5f, out, 25)
        assertTrue(out[49 * CHANNELS] < 0.03f)
    }

    @Test
    fun quietTailWindowCountsStereoBlockLengthInSamples() {
        val sampleRate = 100 // 50 ms block = 5 frames = 10 stereo samples
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // 120 loud frames then 120 silent ones. The 2 s RMS window (200
        // frames) still holds loud audio, so the tail is not quiet and the
        // fade-out must arm. A block length counted in frames instead of
        // samples would make the window 1 s long, see only silence here and
        // hard-cut without a fade.
        feed(constant(0.5f, 120))
        feed(constant(0f, 120))
        processor.queueEndOfStream()

        val out = feed(constant(1f, 100))
        assertTrue(out[99 * CHANNELS] < 0.05f)
    }

    @Test
    fun armFadeOutForRemainingIsIdempotent() {
        val sampleRate = 100
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        processor.armFadeOutForRemaining(80)
        val first = feed(constant(1f, 20))
        assertStereoFrameEquals(1f, first, 0)
        assertStereoFrameEquals(1f - 19f / 80f, first, 19)

        // Repeated calls must not restart or shorten the already-running ramp.
        processor.armFadeOutForRemaining(60)
        processor.armFadeOutForRemaining(80)
        val second = feed(constant(1f, 60))
        assertStereoFrameEquals(1f - 20f / 80f, second, 0)
        assertStereoFrameEquals(1f - 79f / 80f, second, 59)
    }

    @Test
    fun completedFadeOutHoldsGainAtZeroUntilFlush() {
        val sampleRate = 100 // 1 s configured fade = 100 frames
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        processor.armFadeOutForRemaining(50)
        val fade = feed(constant(1f, 50))
        assertTrue(fade[49 * CHANNELS] < 0.03f)

        // Extra frames after the ramp completes must stay silent, not snap
        // back to 1.0 because of a slightly-off remaining estimate.
        val held = feed(constant(1f, 10))
        for (frame in 0 until 10) {
            assertStereoFrameEquals(0f, held, frame, delta = 0.0001f)
        }

        // A flush starts the next stream from baseline (unity), clearing the hold.
        processor.flush()
        val afterFlush = feed(constant(1f, 5))
        for (frame in 0 until 5) {
            assertStereoFrameEquals(1f, afterFlush, frame, delta = 0.0001f)
        }
    }

    @Test
    fun sixteenBitPathStepsStereoFramesLikeFloat() {
        val sampleRate = 100 // 1 s fade = 100 frames
        configureAndFlush(
            sampleRate,
            crossfadeEnabled = true,
            encoding = C.ENCODING_PCM_16BIT
        )

        processor.armFadeOutForRemaining(50)
        val out = feed(constant(1f, 50), C.ENCODING_PCM_16BIT)

        assertStereoFrameEquals(1f, out, 0, delta = 0.002f)
        assertStereoFrameEquals(0.5f, out, 25, delta = 0.002f)
        assertTrue(out[49 * CHANNELS] < 0.03f)
        assertFrameEquals(out[49 * CHANNELS], out[49 * CHANNELS + 1], 0.0001f)
    }

    @Test
    fun endOfStreamDoesNotRearmFadeOutForRemaining() {
        val sampleRate = 100
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // Loud audio so onQueueEndOfStream would normally arm a fresh fade.
        feed(constant(0.5f, 100))
        processor.armFadeOutForRemaining(50)

        val beforeEos = feed(constant(1f, 10))
        assertStereoFrameEquals(1f - 9f / 50f, beforeEos, 9)

        processor.queueEndOfStream()

        val afterEos = feed(constant(1f, 40))
        assertStereoFrameEquals(1f - 10f / 50f, afterEos, 0)
        assertStereoFrameEquals(1f - 49f / 50f, afterEos, 39)
    }

    @Test
    fun floatInputWithPartialFrameIsFullyConsumed() {
        val sampleRate = 100
        configureAndFlush(sampleRate, crossfadeEnabled = true)

        // Two complete stereo frames, one lone sample (half a frame) and
        // two stray bytes (half a sample): only the full frames may come out,
        // and no input byte may be left for DefaultAudioSink to re-queue.
        val input = ByteBuffer.allocate(2 * 2 * 4 + 4 + 2).order(ByteOrder.nativeOrder())
        input.putFloat(0.5f).putFloat(0.5f)
        input.putFloat(0.25f).putFloat(0.25f)
        input.putFloat(0.75f)
        input.putShort(0x1234)
        input.flip()

        processor.queueInput(input)

        assertEquals(0, input.remaining())
        val out = processor.getOutput().duplicate().also {
            it.order(ByteOrder.nativeOrder())
            it.position(0)
        }
        assertEquals(2 * 2 * 4, out.remaining())
        val values = FloatArray(4) { out.float }
        assertEquals(floatArrayOf(0.5f, 0.5f, 0.25f, 0.25f).toList(), values.toList())
    }

    @Test
    fun sixteenBitInputWithPartialFrameIsFullyConsumed() {
        val sampleRate = 100
        configureAndFlush(
            sampleRate,
            crossfadeEnabled = true,
            encoding = C.ENCODING_PCM_16BIT
        )

        // Two complete stereo frames, one lone sample and one stray byte.
        val input = ByteBuffer.allocate(2 * 2 * 2 + 2 + 1).order(ByteOrder.nativeOrder())
        input.putShort((0.5f * 32767f).toInt().toShort())
        input.putShort((0.5f * 32767f).toInt().toShort())
        input.putShort((-0.5f * 32767f).toInt().toShort())
        input.putShort((-0.5f * 32767f).toInt().toShort())
        input.putShort((0.75f * 32767f).toInt().toShort())
        input.put(0x7f)
        input.flip()

        processor.queueInput(input)

        assertEquals(0, input.remaining())
        val out = processor.getOutput().duplicate().also {
            it.order(ByteOrder.nativeOrder())
            it.position(0)
        }
        assertEquals(2 * 2 * 2, out.remaining())
        val values = FloatArray(4) { out.short / 32768f }
        assertEquals(0.5f, values[0], 0.001f)
        assertEquals(0.5f, values[1], 0.001f)
        assertEquals(-0.5f, values[2], 0.001f)
        assertEquals(-0.5f, values[3], 0.001f)
    }

    private companion object {
        const val CHANNELS = 2
    }
}
