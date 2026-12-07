package tw.luma.camera.raw

import kotlin.math.log2
import kotlin.math.roundToInt

/** Noise reduction strength (0–100) and what it means for the luma and chroma filters. */
object RawDenoise {
    /** [lumaSigma] scales the bilateral range from the noise model; [chromaRadius] is the chroma Gaussian sigma in pixels. */
    data class Params(val lumaSigma: Float, val chromaRadius: Float)

    /** ISO 100 → 15, 800 → 45, 6400 → 75, linear in stops between and held outside; unknown ISO → 35. */
    fun defaultStrength(iso: Int?): Int {
        if (iso == null || iso <= 0) return 35
        return (15 + 10 * log2(iso / 100.0)).coerceIn(15.0, 75.0).roundToInt()
    }

    /** [scale] 2 is the half-size editor preview, where the same blur covers half the pixels. */
    fun params(strength: Int, scale: Int = 1): Params {
        val s = strength.coerceIn(0, 100).toFloat()
        return Params(0.03f * s, 0.08f * s / scale)
    }

    /** Noise variance ≈ S·signal + O. Without a NoiseProfile, a typical phone sensor at base ISO; with one, its channel average. */
    fun noiseModel(profile: DoubleArray?): Pair<Float, Float> {
        if (profile == null || profile.size < 2) return 2e-4f to 1e-6f
        val pairs = profile.size / 2
        return (0 until pairs).sumOf { profile[it * 2] }.div(pairs).toFloat() to (0 until pairs).sumOf { profile[it * 2 + 1] }.div(pairs).toFloat()
    }
}
