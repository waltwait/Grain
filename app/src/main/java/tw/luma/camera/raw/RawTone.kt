package tw.luma.camera.raw

import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow

/** The scene-linear tone choices shared by the GPU shader and the CPU reference. */
object RawTone {
    /** Linear values above this roll off softly towards 1 instead of clipping. Tuned on the phone with a grey card. */
    const val KNEE = 0.8f
    /** Added to the DNG's BaselineExposure so RAW mid grey matches the camera JPEG. Tuned on the phone with a grey card. */
    const val BASE_EXPOSURE_EV = 0f

    /** Identity up to [KNEE], then an exponential shoulder with slope 1 at the knee that never reaches 1. */
    fun shoulder(x: Float): Float =
        if (x <= KNEE) x else KNEE + (1 - KNEE) * (1 - exp(-(x - KNEE) / (1 - KNEE)))

    fun exposureScale(baselineExposure: Double): Float = 2f.pow((baselineExposure + BASE_EXPOSURE_EV).toFloat())

    /** The editor's highlights and shadows pivot on this linear luminance, which they never move. */
    const val MID_GREY = 0.18f
    /** Highlights or shadows at ±100 brighten or darken by this many stops where they act fully. */
    const val TONE_EV = 1.5f
    /** Shadows act fully this many stops below [MID_GREY], easing in from it. */
    const val SHADOW_STOPS = 4f
    /**
     * Highlights act fully this many stops above [MID_GREY], easing in from it. Wide enough that at −100 the brights
     * keep at least 0.4 stop of contrast per stop, so a sky does not flatten into bands.
     */
    const val HIGHLIGHT_STOPS = 3.75f

    /**
     * The factor the editor's [highlights] and [shadows] (−100..100) multiply a pixel of linear luminance [y] by.
     * Each acts only on its own side of mid grey with a smoothstep weight gentle enough that
     * contrast never drops below 0.4 of the original.
     */
    fun toneGain(y: Float, highlights: Float, shadows: Float): Float {
        val stops = log2(max(y, 1e-6f) / MID_GREY)
        val shadowWeight = smooth((-stops / SHADOW_STOPS).coerceIn(0f, 1f))
        val highlightWeight = smooth((stops / HIGHLIGHT_STOPS).coerceIn(0f, 1f))
        return 2f.pow(TONE_EV * (shadows / 100f * shadowWeight + highlights / 100f * highlightWeight))
    }

    private fun smooth(t: Float) = t * t * (3 - 2 * t)
}
