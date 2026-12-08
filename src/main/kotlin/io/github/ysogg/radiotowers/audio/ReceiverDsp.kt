package io.github.ysogg.radiotowers.audio

import java.util.concurrent.ThreadLocalRandom
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Received signal has a slight hiss to it that increases as signal weakens before fully cutting out.
 * Dropouts near the edge of range, and a short burst of static when a transmission ends.
 */
class ReceiverDsp {
    // High-pass (one pole) state.
    private var hpPrevIn = 0.0
    private var hpPrevOut = 0.0
    private val hpAlpha = run {
        val rc = 1.0 / (2 * PI * 140.0)
        val dt = 1.0 / SAMPLE_RATE
        rc / (rc + dt)
    }

    // Low-pass (biquad, Butterworth) coefficients and state.
    private val lp = biquadLowPass(6500.0)
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    // Static is white noise smoothed a little so it sounds like hiss rather than fizz.
    private var noiseState = 0.0
    private var dropoutFrames = 0
    private var tailFrames = 0
    private var tailSample = 0
    private var tailLevel = 0.0

    // The strength we actually play, eased toward the link's real strength so a portable radio stepping behind a
    // hill fades into hiss instead of snapping (propagation only updates about once a second, in steps).
    // NaN = no signal yet: the next transmission starts at its real strength.
    private var smoothStrength = Double.NaN
    // Last frame's levels, so each frame ramps from them instead of jumping at its first sample.
    private var lastNoiseAmp = Double.NaN
    private var lastGain = Double.NaN

    /**
     * Shapes [signal] (summed received audio, unclipped) in place.
     * [strength] is the best link's 0..1 signal; [filter] and [static] mirror the config.
     */
    fun receive(signal: IntArray, strength: Double, filter: Boolean, static: Boolean) {
        val rnd = ThreadLocalRandom.current()
        val target = strength.coerceIn(0.0, 1.0)
        smoothStrength = if (smoothStrength.isNaN()) target else {
            val rate = if (target < smoothStrength) FADE_WORSE else FADE_BETTER
            smoothStrength + (target - smoothStrength) * rate
        }
        val heard = smoothStrength
        val weakness = 1.0 - heard
        val signalGain = 0.5 + 0.5 * heard
        val noiseAmp = if (static) 220.0 + 9000.0 * weakness.pow(2.2) else 0.0

        if (dropoutFrames > 0) {
            dropoutFrames--
        } else if (static && heard < 0.3 && rnd.nextDouble() < (0.3 - heard) * 1.2) {
            dropoutFrames = rnd.nextInt(1, 5)
        }
        // Dropouts stay abrupt on purpose: that's the choppy sound of a signal on the edge.
        val muted = dropoutFrames > 0
        val dropoutBoost = if (muted) 1.6 else 1.0

        val fromNoise = if (lastNoiseAmp.isNaN()) noiseAmp else lastNoiseAmp
        val fromGain = if (lastGain.isNaN()) signalGain else lastGain
        val n = signal.size
        for (i in signal.indices) {
            val t = (i + 1).toDouble() / n
            val gain = fromGain + (signalGain - fromGain) * t
            val amp = (fromNoise + (noiseAmp - fromNoise) * t) * dropoutBoost
            var s = if (muted) 0.0 else signal[i] * gain
            if (amp > 0) {
                noiseState = noiseState * 0.55 + (rnd.nextDouble() * 2 - 1) * 0.45
                s += noiseState * amp * 1.8
            }
            signal[i] = (if (filter) filterSample(s) else s).toInt()
        }
        lastNoiseAmp = noiseAmp
        lastGain = signalGain
        tailLevel = (noiseAmp * dropoutBoost).coerceAtLeast(2500.0)
    }

    /** The transmission ended: forget the eased strength so the next one starts at its own level. */
    fun signalEnded() {
        smoothStrength = Double.NaN
        lastNoiseAmp = Double.NaN
        lastGain = Double.NaN
    }

    /** Call when the signal stops; the next few frames from [tail] are the squelch "kssh". */
    fun startTail() { tailFrames = TAIL_FRAMES; tailSample = 0 }

    fun hasTail(): Boolean = tailFrames > 0

    fun tail(out: IntArray, filter: Boolean, gain: Double = 1.0) {
        val rnd = ThreadLocalRandom.current()
        tailFrames--
        val total = TAIL_FRAMES * FRAME_SAMPLES
        for (i in out.indices) {
            val attack = (tailSample.toDouble() / TAIL_ATTACK_SAMPLES).coerceAtMost(1.0)
            val envelope = attack * (1.0 - tailSample.toDouble() / total).pow(3)
            tailSample++
            noiseState = noiseState * 0.4 + (rnd.nextDouble() * 2 - 1) * 0.6
            val s = noiseState * tailLevel * 2.2 * envelope * gain
            out[i] += (if (filter) filterSample(s) else s).toInt()
        }
    }

    fun reset() {
        hpPrevIn = 0.0; hpPrevOut = 0.0
        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
        dropoutFrames = 0; tailFrames = 0
        signalEnded()
    }

    private fun filterSample(input: Double): Double {
        val hp = hpAlpha * (hpPrevOut + input - hpPrevIn)
        hpPrevIn = input
        hpPrevOut = hp
        val y = lp[0] * hp + lp[1] * x1 + lp[2] * x2 - lp[3] * y1 - lp[4] * y2
        x2 = x1; x1 = hp
        y2 = y1; y1 = y
        return y
    }

    companion object {
        private const val TAIL_FRAMES = 18
        private const val TAIL_ATTACK_SAMPLES = 240

        /** Seconds for the heard strength to get ~63% of the way to a weaker / stronger signal. */
        private const val FADE_WORSE_SECONDS = 0.8
        private const val FADE_BETTER_SECONDS = 0.4
        private const val FRAME_SECONDS = 0.02
        /** Per-frame easing factors for those time constants. */
        private val FADE_WORSE = 1.0 - exp(-FRAME_SECONDS / FADE_WORSE_SECONDS)
        private val FADE_BETTER = 1.0 - exp(-FRAME_SECONDS / FADE_BETTER_SECONDS)

        /** b0, b1, b2, a1, a2 for a Butterworth low-pass at [cutoff] Hz. */
        private fun biquadLowPass(cutoff: Double): DoubleArray {
            val w0 = 2 * PI * cutoff / SAMPLE_RATE
            val alpha = sin(w0) / (2 * sqrt(0.5))
            val c = cos(w0)
            val a0 = 1 + alpha
            return doubleArrayOf(
                (1 - c) / 2 / a0,
                (1 - c) / a0,
                (1 - c) / 2 / a0,
                -2 * c / a0,
                (1 - alpha) / a0,
            )
        }
    }
}
