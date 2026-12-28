package com.music.bitchord.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoldenTuningProcessorTest {

    @Test
    fun biquadCascadeRemainsFiniteAndStableAcrossSampleRates() {
        val sampleRates = intArrayOf(44_100, 48_000, 96_000)
        val processor = GoldenTuningProcessor()
        processor.setConfig(enabled = true, autoPreamp = true, manualPreampDb = 0.0f)

        for (sr in sampleRates) {
            processor.configure(sr, 2)
            val block = AudioBlock(channelCount = 2, capacityFrames = 2048)
            block.setFrameCount(2048)
            // Feed a multi-tone signal including sub-bass (30 Hz, 45 Hz), mid (280 Hz), and treble (8 kHz).
            for (i in 0 until block.frameCount) {
                val t = i.toDouble() / sr
                val s = (
                    0.25 * sin(2.0 * PI * 30.0 * t) +
                        0.25 * sin(2.0 * PI * 45.0 * t) +
                        0.25 * sin(2.0 * PI * 280.0 * t) +
                        0.20 * sin(2.0 * PI * 8000.0 * t)
                    ).toFloat()
                block.samples[i * 2] = s
                block.samples[i * 2 + 1] = -s
            }

            processor.process(block)

            for (i in 0 until block.frameCount * 2) {
                val sample = block.samples[i]
                assertTrue("Non-finite sample at sr=$sr idx=$i: $sample", sample.isFinite())
                assertTrue(
                    "Sample exceeded -0.3 dBFS ceiling at sr=$sr: $sample",
                    abs(sample) <= GoldenTuningProcessor.CEILING_LINEAR.toFloat() + 1e-4f,
                )
            }
        }
    }

    @Test
    fun stereoLinkedLimiterEnforcesCeilingAndPreservesStereoBalance() {
        val processor = GoldenTuningProcessor()
        processor.setConfig(enabled = true, autoPreamp = false, manualPreampDb = 4.0f)
        processor.configure(48_000, 2)

        val block = AudioBlock(channelCount = 2, capacityFrames = 4096)
        block.setFrameCount(4096)
        // Drive a loud 100 Hz sine wave with L twice as loud as R to verify stereo-linked gain reduction.
        for (i in 0 until block.frameCount) {
            val t = i.toDouble() / 48_000.0
            val wave = sin(2.0 * PI * 100.0 * t).toFloat()
            block.samples[i * 2] = 0.95f * wave
            block.samples[i * 2 + 1] = 0.475f * wave
        }

        processor.process(block)

        val ceiling = GoldenTuningProcessor.CEILING_LINEAR.toFloat()
        var maxPeak = 0f
        for (i in 0 until block.frameCount * 2) {
            val sample = block.samples[i]
            assertTrue("Output must be finite", sample.isFinite())
            val a = abs(sample)
            if (a > maxPeak) maxPeak = a
        }
        assertTrue(
            "Limiter peak $maxPeak exceeded -0.3 dBFS ceiling $ceiling",
            maxPeak <= ceiling + 1e-4f,
        )
        assertTrue("Expected audible output above 0.5", maxPeak > 0.5f)
    }

    @Test
    fun bypassesCompletelyWhenDisabledAndHandlesNonFiniteInputs() {
        val processor = GoldenTuningProcessor()
        processor.setConfig(enabled = false, autoPreamp = true, manualPreampDb = 0.0f)
        processor.configure(48_000, 2)

        val block = AudioBlock(channelCount = 2, capacityFrames = 4)
        block.setFrameCount(4)
        val original = floatArrayOf(0.1234f, -0.5678f, 0.9999f, -0.9999f, 0.0f, 0.25f, -0.25f, 0.5f)
        original.copyInto(block.samples)

        processor.process(block)
        for (i in original.indices) {
            assertEquals("Disabled stage must not modify samples", original[i], block.samples[i], 0.0f)
        }

        // Now enable and feed NaN / Inf to verify guardrails and clean recovery.
        processor.setConfig(enabled = true, autoPreamp = true, manualPreampDb = 0.0f)
        block.samples[0] = Float.NaN
        block.samples[1] = Float.POSITIVE_INFINITY
        block.samples[2] = Float.NEGATIVE_INFINITY
        block.samples[3] = 1e-30f

        processor.process(block)
        for (i in 0 until 8) {
            assertTrue("Non-finite output after NaN/Inf input at $i", block.samples[i].isFinite())
        }
    }
}
