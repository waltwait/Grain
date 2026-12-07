package tw.luma.camera.raw

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The RAW development steps on the CPU, for small images only: the specification the GPU shaders follow, checked by unit
 * tests and compared with the GPU on a device. Pixels are interleaved RGB, row-major.
 */
object RawReference {
    // Malvar–He–Cutler 5×5 kernels, ×8.
    private val G_AT_RB = floatArrayOf(0f, 0f, -1f, 0f, 0f, 0f, 0f, 2f, 0f, 0f, -1f, 2f, 4f, 2f, -1f, 0f, 0f, 2f, 0f, 0f, 0f, 0f, -1f, 0f, 0f)
    /** The colour whose samples sit left and right of this green. */
    private val ROW_AT_G = floatArrayOf(0f, 0f, .5f, 0f, 0f, 0f, -1f, 0f, -1f, 0f, -1f, 4f, 5f, 4f, -1f, 0f, -1f, 0f, -1f, 0f, 0f, 0f, .5f, 0f, 0f)
    /** The colour whose samples sit above and below this green. */
    private val COLUMN_AT_G = FloatArray(25) { ROW_AT_G[(it % 5) * 5 + it / 5] }
    private val DIAGONAL = floatArrayOf(0f, 0f, -1.5f, 0f, 0f, 0f, 2f, 0f, 2f, 0f, -1.5f, 0f, 6f, 0f, -1.5f, 0f, 2f, 0f, 2f, 0f, 0f, 0f, -1.5f, 0f, 0f)

    /** Mirror about the edge pixel, which keeps the colour filter phase. */
    private fun reflect(i: Int, n: Int): Int {
        var v = i
        while (v < 0 || v >= n) v = if (v < 0) -v else 2 * (n - 1) - v
        return v
    }

    /** Black-subtracted, white-scaled, demosaiced camera RGB. */
    fun demosaic(raw: DngRaw): FloatArray {
        val w = raw.width
        val h = raw.height
        val normalized = FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val black = raw.blackLevel[(y and 1) * 2 + (x and 1)]
            max(0f, ((raw.pixels.get(i).toInt() and 0xFFFF) - black) / (raw.whiteLevel - black))
        }
        fun convolve(kernel: FloatArray, x: Int, y: Int): Float {
            var sum = 0f
            for (j in 0 until 5) for (i in 0 until 5) {
                val k = kernel[j * 5 + i]
                if (k != 0f) sum += k * normalized[reflect(y + j - 2, h) * w + reflect(x + i - 2, w)]
            }
            return sum / 8f
        }
        val out = FloatArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val o = (y * w + x) * 3
            val c = raw.cfa.colorAt(x, y)
            out[o + c] = normalized[y * w + x]
            if (c == 1) {
                out[o + raw.cfa.colorAt(x + 1, y)] = convolve(ROW_AT_G, x, y)
                out[o + raw.cfa.colorAt(x, y + 1)] = convolve(COLUMN_AT_G, x, y)
            } else {
                out[o + 1] = convolve(G_AT_RB, x, y)
                out[o + 2 - c] = convolve(DIAGONAL, x, y)
            }
        }
        return out
    }

    /** Calibration, then white balance gains, then each channel held at 1 so clipped highlights stay neutral white. */
    fun whiteBalance(rgb: FloatArray, t: RawTransform): FloatArray {
        val out = FloatArray(rgb.size)
        val m = t.inverseCalibration
        for (p in 0 until rgb.size / 3) {
            val r = rgb[p * 3]; val g = rgb[p * 3 + 1]; val b = rgb[p * 3 + 2]
            for (c in 0..2) out[p * 3 + c] = min(1f, t.gains[c] * (m[c * 3] * r + m[c * 3 + 1] * g + m[c * 3 + 2] * b))
        }
        return out
    }

    /**
     * Luma Y = (R + 2G + B) / 4 gets a 5×5 bilateral filter (spatial sigma 1.5 px, range sigma lumaSigma·√(S·Y + O));
     * chroma R − G and B − G a separable Gaussian of sigma chromaRadius. Edges clamp.
     */
    fun denoise(rgb: FloatArray, width: Int, height: Int, p: RawDenoise.Params, noise: Pair<Float, Float>): FloatArray {
        val n = width * height
        val luma = FloatArray(n) { (rgb[it * 3] + 2 * rgb[it * 3 + 1] + rgb[it * 3 + 2]) / 4 }
        var cr = FloatArray(n) { rgb[it * 3] - rgb[it * 3 + 1] }
        var cb = FloatArray(n) { rgb[it * 3 + 2] - rgb[it * 3 + 1] }
        fun at(x: Int, y: Int) = y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)

        val y2 = if (p.lumaSigma <= 0f) luma else FloatArray(n) { i ->
            val x = i % width
            val y = i / width
            val center = luma[i]
            val range = max(1e-6f, p.lumaSigma * sqrt(max(0f, noise.first * max(center, 0f) + noise.second)))
            var sum = 0f
            var weights = 0f
            for (dy in -2..2) for (dx in -2..2) {
                val v = luma[at(x + dx, y + dy)]
                val d = v - center
                val wgt = exp(-(dx * dx + dy * dy) / (2 * 1.5f * 1.5f)) * exp(-(d * d) / (2 * range * range))
                sum += wgt * v
                weights += wgt
            }
            sum / weights
        }

        if (p.chromaRadius > 0f) {
            val radius = min(12, ceil(2 * p.chromaRadius).toInt())
            val kernel = FloatArray(radius * 2 + 1) { exp(-((it - radius) * (it - radius)) / (2 * p.chromaRadius * p.chromaRadius)) }
            val total = kernel.sum()
            fun blur(src: FloatArray, horizontal: Boolean) = FloatArray(n) { i ->
                val x = i % width
                val y = i / width
                var sum = 0f
                for (k in kernel.indices) sum += kernel[k] * src[if (horizontal) at(x + k - radius, y) else at(x, y + k - radius)]
                sum / total
            }
            cr = blur(blur(cr, true), false)
            cb = blur(blur(cb, true), false)
        }

        val out = FloatArray(rgb.size)
        for (i in 0 until n) {
            val g = y2[i] - (cr[i] + cb[i]) / 4
            out[i * 3] = cr[i] + g
            out[i * 3 + 1] = g
            out[i * 3 + 2] = cb[i] + g
        }
        return out
    }

    /** Linear light with sRGB primaries; not clipped, so negatives and values above 1 remain. */
    fun toLinearSrgb(rgb: FloatArray, t: RawTransform, exposure: Float): FloatArray {
        val m = t.toLinearSrgb
        val out = FloatArray(rgb.size)
        for (p in 0 until rgb.size / 3) {
            val r = rgb[p * 3]; val g = rgb[p * 3 + 1]; val b = rgb[p * 3 + 2]
            for (c in 0..2) out[p * 3 + c] = (m[c * 3] * r + m[c * 3 + 1] * g + m[c * 3 + 2] * b) * exposure
        }
        return out
    }
}
