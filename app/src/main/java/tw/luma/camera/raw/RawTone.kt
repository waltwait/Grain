package tw.luma.camera.raw

import kotlin.math.exp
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
}
