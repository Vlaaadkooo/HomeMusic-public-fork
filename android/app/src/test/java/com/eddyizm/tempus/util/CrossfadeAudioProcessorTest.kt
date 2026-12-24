package com.eddyizm.tempus.util

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pipeline-level tests for the true overlapping crossfade. The processor is
 * driven the way DefaultAudioSink drives it: configure -> flush -> queueInput
 * (per buffer) -> queueEndOfStream -> flush -> queueInput.
 */
class CrossfadeAudioProcessorTest {

    private val processor = CrossfadeAudioProcessor()

    private val format16 =
        AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_16BIT)
    private val formatFloat =
        AudioProcessor.AudioFormat(SAMPLE_RATE, CHANNELS, C.ENCODING_PCM_FLOAT)
    private val otherRate16 =
        AudioProcessor.AudioFormat(SAMPLE_RATE * 2, CHANNELS, C.ENCODING_PCM_16BIT)

    @Before
    fun resetSharedProcessorState() {
        // The ReplayGain processor is a process-wide singleton; a previous
        // test may have left a boundary suppression pending.
        ReplayGainUtil.getAudioProcessor().restoreSmartFadeForBoundary()
    }

    /** Enables a 1 s crossfade (100 frames at the 100 Hz test rate). */
    private fun enabled(durationSeconds: Int = 1) {
        processor.configureCrossfade(
            true, durationSeconds, CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS
        )
    }

    /** The sink's startup sequence for a fresh stream. */
    private fun startStream(format: AudioProcessor.AudioFormat) {
        processor.configure(format)
        processor.flush()
    }

    /** Feeds interleaved frames and returns the output, one entry per sample. */
    private fun feed(samples: FloatArray, encoding: Int = C.ENCODING_PCM_16BIT): FloatArray {
        val input = if (encoding == C.ENCODING_PCM_16BIT) pcm16(samples) else pcmFloat(samples)
        processor.queueInput(input)
        // Note: ByteBuffer.duplicate() resets the byte order to BIG_ENDIAN on
        // this JVM, so re-apply the native order before reading samples.
        val out = processor.getOutput().duplicate().also {
            it.order(ByteOrder.nativeOrder())
            it.position(0)
        }
        val bytesPerSample = if (encoding == C.ENCODING_PCM_16BIT) 2 else 4
        val count = out.remaining() / bytesPerSample
        val result = FloatArray(count)
        for (i in 0 until count) {
            result[i] = if (encoding == C.ENCODING_PCM_16BIT) out.short / 32768f else out.float
        }
        return result
    }

    private fun pcm16(samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) buffer.putShort((s * 32767f).toInt().toShort())
        buffer.flip()
        return buffer
    }

    private fun pcmFloat(samples: FloatArray): ByteBuffer {
        val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.nativeOrder())
        for (s in samples) buffer.putFloat(s)
        buffer.flip()
        return buffer
    }

    /** Interleaved stereo frames, every frame carrying the same value. */
    private fun constant(value: Float, frames: Int): FloatArray =
        FloatArray(frames * CHANNELS) { value }

    /** Asserts the left channel of the given output frame. */
    private fun assertFrameEquals(expected: Float, actual: Float, delta: Float = 0.002f) {
        assertEquals(expected, actual, delta)
    }

    @Test
    fun capturesOnlyTheLastCrossfadeSecondsOfTheOutgoingTrack() {
        enabled()
        startStream(format16)

        // 2.5 s of Track A: the first 1.5 s is loud (0.9), the last 1 s (the
        // crossfade window) is 0.5. A correct ring buffer drops the 0.9 part.
        feed(constant(0.9f, 150) + constant(0.5f, 100))
        processor.queueEndOfStream()
        processor.flush()

        // Track B starts at full level. Frame 0 of the mix must be A's tail
        // (0.5); if the buffer had captured the older 0.9 region it would
        // replay 0.9.
        val out = feed(constant(1f, 120))
        assertFrameEquals(0.5f, out[0])
        assertFrameEquals(0.5f, out[1])
        assertFrameEquals(0.75f, out[50 * CHANNELS]) // halfway: 0.5 * 1 + 0.5 * 0.5
        assertFrameEquals(0.995f, out[99 * CHANNELS])
        // After the crossfade, Track B passes through untouched.
        assertFrameEquals(1f, out[100 * CHANNELS])
        assertFrameEquals(1f, out[119 * CHANNELS])
    }

    @Test
    fun mixesTailFadeOutAndIncomingFadeInSimultaneously() {
        enabled()
        startStream(format16)
        feed(constant(0.5f, 100))
        processor.queueEndOfStream()
        processor.flush()

        val out = feed(constant(1f, 100))
        for (frame in 0 until 100) {
            val t = frame / 100f
            // out = incoming * t + tail * (1 - t)
            assertFrameEquals(1f * t + 0.5f * (1f - t), out[frame * CHANNELS])
        }
    }

    @Test
    fun quietTailIsHardCutWithoutAnyTailReplay() {
        enabled()
        startStream(format16)
        feed(constant(0f, 250))
        processor.queueEndOfStream()

        // The quiet outro must not suppress the smart fade: Prompt 1 stays in
        // charge of the boundary.
        assertFalse(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())

        processor.flush()
        val out = feed(constant(1f, 100))
        for (frame in 0 until 100) {
            assertFrameEquals(1f, out[frame * CHANNELS])
        }
    }

    @Test
    fun seekFlushClearsTheTailAndDoesNotArmACrossfade() {
        enabled()
        startStream(format16)
        feed(constant(0.9f, 250))

        // Seek near the end of the track: the service reports the skip and
        // the sink flushes. The first post-seek frames must play as they are,
        // not mixed with the pre-seek tail.
        processor.notifyBoundarySkip()
        processor.flush()
        val afterSeek = feed(constant(0.5f, 100))
        assertFrameEquals(0.5f, afterSeek[0])
        assertFrameEquals(0.5f, afterSeek[50 * CHANNELS])

        // The track then plays on and ends normally: the boundary crossfade
        // must use only the post-seek tail (0.5), never the stale 0.9 audio.
        feed(constant(0.5f, 150))
        processor.queueEndOfStream()
        processor.flush()
        val out = feed(constant(1f, 100))
        assertFrameEquals(0.5f, out[0])
        assertFrameEquals(0.75f, out[50 * CHANNELS])
    }

    @Test
    fun pauseDiscardsTheTailWithoutAFlush() {
        enabled()
        startStream(format16)
        feed(constant(0.9f, 250))

        // A pause does not flush the pipeline; the service reports it so the
        // stale tail cannot survive a resume.
        processor.notifyBoundarySkip()
        feed(constant(0.5f, 100))
        processor.queueEndOfStream()
        processor.flush()

        val out = feed(constant(1f, 100))
        assertFrameEquals(0.5f, out[0])
        assertFrameEquals(0.75f, out[50 * CHANNELS])
    }

    @Test
    fun formatMismatchFallsBackToNormalPlayback() {
        enabled()
        startStream(format16)
        feed(constant(0.5f, 100))
        processor.queueEndOfStream()
        assertTrue(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())

        // Track B arrives with a different sample rate: the tail cannot be
        // mixed, so B plays untouched.
        processor.configure(otherRate16)
        processor.flush()
        val out = feed(constant(1f, 100))
        for (frame in 0 until 100) {
            assertFrameEquals(1f, out[frame * CHANNELS])
        }
    }

    @Test
    fun shortTailLeavesTheBoundaryToTheSmartFade() {
        enabled()
        startStream(format16)
        feed(constant(0.5f, 50)) // shorter than the 100-frame crossfade window
        processor.queueEndOfStream()
        assertFalse(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())

        processor.flush()
        val out = feed(constant(1f, 100))
        for (frame in 0 until 100) {
            assertFrameEquals(1f, out[frame * CHANNELS])
        }
    }

    @Test
    fun floatPcmIsCrossfadedLikeSixteenBit() {
        enabled()
        startStream(formatFloat)
        feed(constant(0.5f, 100), C.ENCODING_PCM_FLOAT)
        processor.queueEndOfStream()
        processor.flush()

        val out = feed(constant(1f, 120), C.ENCODING_PCM_FLOAT)
        assertFrameEquals(0.5f, out[0])
        assertFrameEquals(0.75f, out[50 * CHANNELS])
        assertFrameEquals(1f, out[100 * CHANNELS])
    }

    @Test
    fun suppressSmartFadeOnlyWhileTheCrossfadeIsPlanned() {
        enabled()
        startStream(format16)
        feed(constant(0.5f, 100))
        processor.queueEndOfStream()
        assertTrue(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())

        // Backing out (seek, pause, stop, repeat) restores Prompt 1.
        processor.notifyBoundarySkip()
        assertFalse(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())
    }

    @Test
    fun disabledProcessorIsAPassThroughAndNeverSuppresses() {
        processor.configureCrossfade(false, 1, CrossfadeMath.QUIET_TAIL_THRESHOLD_RMS)
        startStream(format16)
        feed(constant(0.5f, 100))
        processor.queueEndOfStream()
        assertFalse(ReplayGainUtil.getAudioProcessor().isSmartFadeSuppressedForBoundary())

        processor.flush()
        val out = feed(constant(1f, 100))
        for (frame in 0 until 100) {
            assertFrameEquals(1f, out[frame * CHANNELS])
        }
    }

    private companion object {
        const val SAMPLE_RATE = 100
        const val CHANNELS = 2
    }
}
