package tw.luma.camera.raw

import tw.luma.camera.camera.ColorMatrix
import tw.luma.camera.camera.Illuminants
import tw.luma.camera.camera.SensorColorCalibration
import tw.luma.camera.camera.WhitePoint
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * How camera RGB becomes linear light with sRGB primaries: per-channel [gains] (smallest 1) applied after
 * [inverseCalibration], clipped at 1, then [toLinearSrgb]. Every matrix is 3×3, row-major.
 */
class RawTransform(val gains: FloatArray, val inverseCalibration: FloatArray, val toLinearSrgb: FloatArray, val kelvin: Int)

/** DNG colour maths: white balance neutral, its colour temperature, and the camera → linear sRGB transform. */
object RawColor {
    /** XYZ (D50) to linear sRGB, Bradford adapted. */
    private val D50_TO_SRGB = doubleArrayOf(3.1338561, -1.6168667, -0.4906146, -0.9787684, 1.9161415, 0.0334540, 0.0719453, -0.2289914, 1.4052427)
    private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
    private const val MIN_KELVIN = 2000
    private const val MAX_KELVIN = 10000

    private fun interpolated(first: DoubleArray?, second: DoubleArray?, color: DngColor, kelvin: Int): DoubleArray =
        SensorColorCalibration(first ?: IDENTITY, Illuminants.kelvin(color.illuminant1),
            second?.takeIf { first != null }, Illuminants.kelvin(color.illuminant2)).at(kelvin)

    /** XYZ → camera at [kelvin]: CameraCalibration · ColorMatrix, interpolated in 1/K between the two illuminants. */
    private fun xyzToCamera(color: DngColor, kelvin: Int): DoubleArray {
        val first = ColorMatrix.multiply(color.cameraCalibration1 ?: IDENTITY, color.colorMatrix1)
        val second = color.colorMatrix2?.let { ColorMatrix.multiply(color.cameraCalibration2 ?: color.cameraCalibration1 ?: IDENTITY, it) }
        return SensorColorCalibration(first, Illuminants.kelvin(color.illuminant1), second, Illuminants.kelvin(color.illuminant2)).at(kelvin)
    }

    private fun normalizeGreen(v: DoubleArray) = DoubleArray(3) { v[it] / v[1] }

    /**
     * The camera's neutral, green = 1 before [tint]. Without [kelvin] it is the shot's AsShotNeutral; [tint] (−50..50,
     * positive greener) moves green against red and blue the same way the camera's manual white balance does.
     */
    fun neutral(color: DngColor, kelvin: Int?, tint: Int): DoubleArray {
        val base = if (kelvin != null) {
            val k = kelvin.coerceIn(MIN_KELVIN, MAX_KELVIN)
            ColorMatrix.vector(xyzToCamera(color, k), WhitePoint.xyz(k))
        } else color.asShotNeutral ?: ColorMatrix.vector(xyzToCamera(color, 5500), WhitePoint.xyz(5500))
        val n = normalizeGreen(base)
        val shift = tint.coerceIn(-50, 50) / 50.0
        val g = 2.0.pow(0.36 * shift)
        val rb = 2.0.pow(-0.18 * shift)
        return doubleArrayOf(n[0] * rb, n[1] * g, n[2] * rb)
    }

    /** The colour temperature (2000–10000 K) whose neutral has the same red/blue balance as [neutral]. */
    fun kelvinOf(color: DngColor, neutral: DoubleArray): Int {
        fun balance(inverseKelvin: Double): Double {
            val k = (1 / inverseKelvin).roundToInt()
            val n = ColorMatrix.vector(xyzToCamera(color, k), WhitePoint.xyz(k))
            return ln(n[0] / n[2])
        }
        val target = ln(neutral[0] / neutral[2])
        var cool = 1.0 / MAX_KELVIN
        var warm = 1.0 / MIN_KELVIN
        if (target >= balance(warm)) return MIN_KELVIN
        if (target <= balance(cool)) return MAX_KELVIN
        repeat(64) {
            val mid = (cool + warm) / 2
            if (balance(mid) < target) cool = mid else warm = mid
        }
        return (2 / (cool + warm)).roundToInt().coerceIn(MIN_KELVIN, MAX_KELVIN)
    }

    /**
     * The tint (−50..50) that [neutral] (−50..50, as [neutral]'s own `tint` means it) carries off the temperature curve:
     * how far its green sits from the neutral of the same red/blue balance, [kelvinOf], made with no tint.
     */
    fun tintOf(color: DngColor, neutral: DoubleArray): Int {
        val kelvin = kelvinOf(color, neutral)
        val curve = normalizeGreen(ColorMatrix.vector(xyzToCamera(color, kelvin), WhitePoint.xyz(kelvin)))
        val n = normalizeGreen(neutral)
        // neutral() moves green by +0.36 and red, blue by −0.18 stops per 50: red × blue by −1.08 stops against green.
        val shift = ln(curve[0] * curve[2] / (n[0] * n[2])) / ln(2.0) / 1.08
        return (shift * 50).roundToInt().coerceIn(-50, 50)
    }

    /**
     * The transform for a shot balanced to [neutral]. The neutral's scale does not matter: the reference neutral is scaled to
     * a largest channel of 1, so a fully exposed sensor maps to white (Adobe's DNG convention).
     */
    fun transform(color: DngColor, neutral: DoubleArray): RawTransform {
        val kelvin = kelvinOf(color, neutral)
        val calibration = interpolated(color.cameraCalibration1, color.cameraCalibration2, color, kelvin)
        val inverseCalibration = ColorMatrix.inverse(calibration) ?: IDENTITY
        val reference = ColorMatrix.vector(inverseCalibration, neutral)
        val largest = reference.max()
        val gains = FloatArray(3) { (largest / reference[it]).toFloat() }
        val forward = interpolated(color.forwardMatrix1, color.forwardMatrix2, color, kelvin)
        val toSrgb = ColorMatrix.multiply(D50_TO_SRGB, forward)
        return RawTransform(gains, FloatArray(9) { inverseCalibration[it].toFloat() }, FloatArray(9) { toSrgb[it].toFloat() }, kelvin)
    }
}
