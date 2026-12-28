package com.music.bitchord.playback.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Independent, custom DSP tuning stage ("BitNick-Her • Golden Tuning") operating
 * in-place on Float32 [AudioBlock]s.
 *
 * Signal flow when enabled:
 * 1. 5-band RBJ biquad cascade in series (Double precision, Direct Form II Transposed,
 *    independent per-channel state):
 *    - Band 1: High-Pass (Butterworth), f0 = 25.0 Hz, Q = 0.7071
 *    - Band 2: Low-Shelf, f0 = 45.0 Hz, gain = +4.5 dB, S = 1.0
 *    - Band 3: Peaking, f0 = 95.0 Hz, Q = 1.0, gain = +2.0 dB
 *    - Band 4: Peaking, f0 = 280.0 Hz, Q = 1.2, gain = -2.0 dB
 *    - Band 5: High-Shelf, f0 = 6500.0 Hz, gain = +1.5 dB, S = 1.0
 * 2. Preamp gain (0.0 dB when Auto Preamp is ON, or manual -6.0..+4.0 dB when OFF).
 * 3. Stereo-linked soft limiter with -0.3 dBFS ceiling, ~1.5 ms attack, ~70 ms release,
 *    and smooth tanh soft-clip safety for extreme transients.
 *
 * When disabled, [process] returns immediately without touching a single sample so
 * bit-exact / bit-perfect paths remain unaffected.
 */
class GoldenTuningProcessor : FloatAudioProcessor {

    @Volatile
    var isEnabled: Boolean = true
        private set

    @Volatile
    private var autoPreamp: Boolean = true

    @Volatile
    private var manualPreampDb: Float = 0.0f

    @Volatile
    private var activePreampLinear: Double = 1.0

    @Volatile
    private var pendingStateReset: Boolean = false

    private var sampleRate: Int = DEFAULT_SAMPLE_RATE
    private var channelCount: Int = AudioBlock.DEFAULT_CHANNELS

    // Normalized biquad coefficients for the 5 bands in Double precision.
    private val b0 = DoubleArray(BAND_COUNT)
    private val b1 = DoubleArray(BAND_COUNT)
    private val b2 = DoubleArray(BAND_COUNT)
    private val a1 = DoubleArray(BAND_COUNT)
    private val a2 = DoubleArray(BAND_COUNT)

    // Direct Form II Transposed state per (band, channel): index = band * channelCount + ch.
    private var z1 = DoubleArray(BAND_COUNT * AudioBlock.DEFAULT_CHANNELS)
    private var z2 = DoubleArray(BAND_COUNT * AudioBlock.DEFAULT_CHANNELS)

    // Stereo-linked limiter envelope state and time-constant coefficients.
    private var limiterGain: Double = 1.0
    private var attackCoeff: Double = 0.0
    private var releaseCoeff: Double = 0.0

    init {
        recomputeCoefficients(DEFAULT_SAMPLE_RATE)
    }

    /**
     * Updates runtime configuration from settings. Thread-safe to call from UI/main thread
     * while [process] runs on the audio render thread.
     */
    fun setConfig(enabled: Boolean, autoPreamp: Boolean, manualPreampDb: Float) {
        val clampedDb = manualPreampDb.coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)
        val wasEnabled = this.isEnabled
        this.autoPreamp = autoPreamp
        this.manualPreampDb = clampedDb
        val effectiveDb = if (autoPreamp) 0.0 else clampedDb.toDouble()
        this.activePreampLinear = 10.0.pow(effectiveDb / 20.0)
        this.isEnabled = enabled
        if (wasEnabled != enabled) {
            pendingStateReset = true
        }
    }

    override fun configure(sampleRate: Int, channelCount: Int) {
        val validRate = if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE
        val validChannels = if (channelCount > 0) channelCount else AudioBlock.DEFAULT_CHANNELS

        if (validRate != this.sampleRate) {
            this.sampleRate = validRate
            recomputeCoefficients(validRate)
        }
        if (validChannels != this.channelCount || z1.size != BAND_COUNT * validChannels) {
            this.channelCount = validChannels
            z1 = DoubleArray(BAND_COUNT * validChannels)
            z2 = DoubleArray(BAND_COUNT * validChannels)
        }
        clearFilterAndLimiterState()
    }

    /** Called on gapless track boundaries to clear filter & limiter histories cleanly. */
    fun onStreamBoundary() {
        pendingStateReset = true
    }

    override fun flush() {
        pendingStateReset = true
    }

    override fun reset() {
        pendingStateReset = false
        clearFilterAndLimiterState()
    }

    override fun process(block: AudioBlock) {
        if (!isEnabled || block.frameCount <= 0) return

        val channels = block.channelCount
        if (channels <= 0) return

        if (block.sampleRate > 0 && block.sampleRate != this.sampleRate) {
            this.sampleRate = block.sampleRate
            recomputeCoefficients(block.sampleRate)
        }
        if (channels != this.channelCount || z1.size != BAND_COUNT * channels) {
            this.channelCount = channels
            z1 = DoubleArray(BAND_COUNT * channels)
            z2 = DoubleArray(BAND_COUNT * channels)
            clearFilterAndLimiterState()
        } else if (pendingStateReset) {
            pendingStateReset = false
            clearFilterAndLimiterState()
        }

        val samples = block.samples
        val frameCount = block.frameCount
        val preamp = activePreampLinear

        if (channels == 2) {
            processStereo(samples, frameCount, preamp)
        } else {
            processGeneric(samples, frameCount, channels, preamp)
        }
    }

    private fun processStereo(samples: FloatArray, frameCount: Int, preamp: Double) {
        val b0 = this.b0
        val b1 = this.b1
        val b2 = this.b2
        val a1 = this.a1
        val a2 = this.a2
        val z1 = this.z1
        val z2 = this.z2

        var gain = this.limiterGain
        val att = this.attackCoeff
        val rel = this.releaseCoeff
        val oneMinusAtt = 1.0 - att
        val oneMinusRel = 1.0 - rel

        var idx = 0
        for (frame in 0 until frameCount) {
            val rawL = samples[idx].toDouble()
            val rawR = samples[idx + 1].toDouble()
            var l = if (rawL.isFinite()) rawL else 0.0
            var r = if (rawR.isFinite()) rawR else 0.0

            // 5-band RBJ biquad cascade in series, independent L/R state.
            for (band in 0 until BAND_COUNT) {
                val cb0 = b0[band]
                val cb1 = b1[band]
                val cb2 = b2[band]
                val ca1 = a1[band]
                val ca2 = a2[band]

                val idxL = band * 2
                val idxR = idxL + 1

                val yL = cb0 * l + z1[idxL]
                var nz1L = cb1 * l - ca1 * yL + z2[idxL]
                var nz2L = cb2 * l - ca2 * yL
                if (abs(nz1L) < DENORMAL_FLOOR) nz1L = 0.0
                if (abs(nz2L) < DENORMAL_FLOOR) nz2L = 0.0
                z1[idxL] = nz1L
                z2[idxL] = nz2L
                l = yL

                val yR = cb0 * r + z1[idxR]
                var nz1R = cb1 * r - ca1 * yR + z2[idxR]
                var nz2R = cb2 * r - ca2 * yR
                if (abs(nz1R) < DENORMAL_FLOOR) nz1R = 0.0
                if (abs(nz2R) < DENORMAL_FLOOR) nz2R = 0.0
                z1[idxR] = nz1R
                z2[idxR] = nz2R
                r = yR
            }

            // Preamp gain after EQ cascade.
            l *= preamp
            r *= preamp

            // Stereo-linked soft limiter (-0.3 dBFS ceiling, peak from max(|L|, |R|)).
            val peak = max(abs(l), abs(r))
            val targetGain = if (peak > CEILING_LINEAR) CEILING_LINEAR / peak else 1.0
            gain = if (targetGain < gain) {
                att * gain + oneMinusAtt * targetGain
            } else {
                rel * gain + oneMinusRel * targetGain
            }
            if (!gain.isFinite() || gain > 1.0) gain = 1.0
            if (gain < 0.0) gain = 0.0

            l = softClipSafety(l * gain)
            r = softClipSafety(r * gain)

            samples[idx] = if (l.isFinite()) l.toFloat() else 0.0f
            samples[idx + 1] = if (r.isFinite()) r.toFloat() else 0.0f
            idx += 2
        }

        this.limiterGain = gain
    }

    private fun processGeneric(samples: FloatArray, frameCount: Int, channels: Int, preamp: Double) {
        val b0 = this.b0
        val b1 = this.b1
        val b2 = this.b2
        val a1 = this.a1
        val a2 = this.a2
        val z1 = this.z1
        val z2 = this.z2

        var gain = this.limiterGain
        val att = this.attackCoeff
        val rel = this.releaseCoeff
        val oneMinusAtt = 1.0 - att
        val oneMinusRel = 1.0 - rel

        val frameWork = DoubleArray(channels)
        var baseIdx = 0
        for (frame in 0 until frameCount) {
            var peak = 0.0
            for (ch in 0 until channels) {
                val raw = samples[baseIdx + ch].toDouble()
                var x = if (raw.isFinite()) raw else 0.0

                for (band in 0 until BAND_COUNT) {
                    val stateIdx = band * channels + ch
                    val y = b0[band] * x + z1[stateIdx]
                    var nz1 = b1[band] * x - a1[band] * y + z2[stateIdx]
                    var nz2 = b2[band] * x - a2[band] * y
                    if (abs(nz1) < DENORMAL_FLOOR) nz1 = 0.0
                    if (abs(nz2) < DENORMAL_FLOOR) nz2 = 0.0
                    z1[stateIdx] = nz1
                    z2[stateIdx] = nz2
                    x = y
                }

                x *= preamp
                frameWork[ch] = x
                val a = abs(x)
                if (a > peak) peak = a
            }

            val targetGain = if (peak > CEILING_LINEAR) CEILING_LINEAR / peak else 1.0
            gain = if (targetGain < gain) {
                att * gain + oneMinusAtt * targetGain
            } else {
                rel * gain + oneMinusRel * targetGain
            }
            if (!gain.isFinite() || gain > 1.0) gain = 1.0
            if (gain < 0.0) gain = 0.0

            for (ch in 0 until channels) {
                val out = softClipSafety(frameWork[ch] * gain)
                samples[baseIdx + ch] = if (out.isFinite()) out.toFloat() else 0.0f
            }
            baseIdx += channels
        }

        this.limiterGain = gain
    }

    /**
     * Smooth soft-clip safety net: completely linear below [SOFT_KNEE_START], and
     * smoothly saturates extreme transient overshoots asymptotically up to [CEILING_LINEAR]
     * (-0.3 dBFS) without hard clipping.
     */
    private fun softClipSafety(x: Double): Double {
        if (!x.isFinite()) return 0.0
        val ax = abs(x)
        if (ax <= SOFT_KNEE_START) return x
        val excess = ax - SOFT_KNEE_START
        val shaped = SOFT_KNEE_START + SOFT_KNEE_HEADROOM * tanh(excess / SOFT_KNEE_HEADROOM)
        return if (x >= 0.0) shaped else -shaped
    }

    private fun clearFilterAndLimiterState() {
        z1.fill(0.0)
        z2.fill(0.0)
        limiterGain = 1.0
    }

    private fun recomputeCoefficients(sr: Int) {
        val fs = sr.toDouble()
        val maxF0 = fs * 0.49

        // Band 0: High-Pass (Butterworth) f0 = 25.0 Hz, Q = 0.7071
        computeHighPass(0, 25.0.coerceAtMost(maxF0), 0.7071, fs)
        // Band 1: Low-Shelf f0 = 45.0 Hz, gain = +4.5 dB, S = 1.0
        computeLowShelf(1, 45.0.coerceAtMost(maxF0), 4.5, 1.0, fs)
        // Band 2: Peaking f0 = 95.0 Hz, Q = 1.0, gain = +2.0 dB
        computePeaking(2, 95.0.coerceAtMost(maxF0), 1.0, 2.0, fs)
        // Band 3: Peaking f0 = 280.0 Hz, Q = 1.2, gain = -2.0 dB
        computePeaking(3, 280.0.coerceAtMost(maxF0), 1.2, -2.0, fs)
        // Band 4: High-Shelf f0 = 6500.0 Hz, gain = +1.5 dB, S = 1.0
        computeHighShelf(4, 6500.0.coerceAtMost(maxF0), 1.5, 1.0, fs)

        attackCoeff = exp(-1.0 / (LIMITER_ATTACK_SEC * fs))
        releaseCoeff = exp(-1.0 / (LIMITER_RELEASE_SEC * fs))
    }

    private fun computeHighPass(band: Int, f0: Double, q: Double, fs: Double) {
        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val rb0 = (1.0 + cosW0) * 0.5
        val rb1 = -(1.0 + cosW0)
        val rb2 = (1.0 + cosW0) * 0.5
        val ra0 = 1.0 + alpha
        val ra1 = -2.0 * cosW0
        val ra2 = 1.0 - alpha

        storeNormalized(band, rb0, rb1, rb2, ra0, ra1, ra2)
    }

    private fun computeLowShelf(band: Int, f0: Double, gainDb: Double, slope: Double, fs: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 * 0.5) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val rb0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val rb1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
        val rb2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val ra0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        val ra1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
        val ra2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha

        storeNormalized(band, rb0, rb1, rb2, ra0, ra1, ra2)
    }

    private fun computePeaking(band: Int, f0: Double, q: Double, gainDb: Double, fs: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val rb0 = 1.0 + alpha * a
        val rb1 = -2.0 * cosW0
        val rb2 = 1.0 - alpha * a
        val ra0 = 1.0 + alpha / a
        val ra1 = -2.0 * cosW0
        val ra2 = 1.0 - alpha / a

        storeNormalized(band, rb0, rb1, rb2, ra0, ra1, ra2)
    }

    private fun computeHighShelf(band: Int, f0: Double, gainDb: Double, slope: Double, fs: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 * 0.5) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val rb0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val rb1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
        val rb2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val ra0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        val ra1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
        val ra2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha

        storeNormalized(band, rb0, rb1, rb2, ra0, ra1, ra2)
    }

    private fun storeNormalized(
        band: Int,
        rb0: Double,
        rb1: Double,
        rb2: Double,
        ra0: Double,
        ra1: Double,
        ra2: Double,
    ) {
        val invA0 = 1.0 / ra0
        b0[band] = rb0 * invA0
        b1[band] = rb1 * invA0
        b2[band] = rb2 * invA0
        a1[band] = ra1 * invA0
        a2[band] = ra2 * invA0
    }

    companion object {
        private const val BAND_COUNT = 5
        private const val DEFAULT_SAMPLE_RATE = 48_000
        private const val DENORMAL_FLOOR = 1e-25

        const val MIN_PREAMP_DB = -6.0f
        const val MAX_PREAMP_DB = 4.0f
        const val CEILING_DB = -0.3
        val CEILING_LINEAR: Double = 10.0.pow(CEILING_DB / 20.0)
        private val SOFT_KNEE_START: Double = CEILING_LINEAR * 0.96
        private val SOFT_KNEE_HEADROOM: Double = CEILING_LINEAR - SOFT_KNEE_START

        private const val LIMITER_ATTACK_SEC = 0.0015 // 1.5 ms
        private const val LIMITER_RELEASE_SEC = 0.070 // 70 ms
    }
}
