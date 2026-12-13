package tw.luma.camera.raw

import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.PhotoCrop
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where each upright output pixel comes from in the stored sensor image. */
object RawGeometry {
    /** EXIF orientations 5–8 turn the picture a quarter, so width and height swap. */
    fun uprightSize(orientation: Int, width: Int, height: Int): Pair<Int, Int> =
        if (orientation in 5..8) height to width else width to height

    /** Upright output UV (0..1) to stored-image UV; 3×3 row-major, last row 0, 0, 1. Unknown values count as upright. */
    fun uprightToStored(orientation: Int): FloatArray = when (orientation) {
        2 -> floatArrayOf(-1f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 1f)
        3 -> floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f)
        4 -> floatArrayOf(1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f, 1f)
        5 -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        6 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f, 0f, 0f, 1f)
        7 -> floatArrayOf(0f, -1f, 1f, -1f, 0f, 1f, 0f, 0f, 1f)
        8 -> floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f, 0f, 0f, 1f)
        else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }

    /**
     * A rectangle of the stored image (left, top, right, bottom as fractions) as the same rectangle of the upright
     * picture. The turns and flips of [uprightToStored] keep rectangles whole, and their inverse is their transpose.
     */
    fun uprightRect(stored: FloatArray, orientation: Int): FloatArray {
        val m = uprightToStored(orientation)
        fun x(sx: Float, sy: Float) = m[0] * (sx - m[2]) + m[3] * (sy - m[5])
        fun y(sx: Float, sy: Float) = m[1] * (sx - m[2]) + m[4] * (sy - m[5])
        val (x0, y0) = x(stored[0], stored[1]) to y(stored[0], stored[1])
        val (x1, y1) = x(stored[2], stored[3]) to y(stored[2], stored[3])
        return floatArrayOf(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
    }

    /**
     * The part of a [width] × [height] upright development that is the photo: the DNG's DefaultCrop [crop] (stored
     * fractions, [DngRaw.crop]; null keeps everything), then [aspect] from its middle.
     */
    fun frameCrop(crop: FloatArray?, orientation: Int, aspect: FrameAspect?, width: Int, height: Int): PhotoCrop {
        val area = crop?.let { uprightRect(it, orientation) }
        val left = area?.let { (it[0] * width).roundToInt().coerceIn(0, width - 1) } ?: 0
        val top = area?.let { (it[1] * height).roundToInt().coerceIn(0, height - 1) } ?: 0
        val right = area?.let { (it[2] * width).roundToInt().coerceIn(left + 1, width) } ?: width
        val bottom = area?.let { (it[3] * height).roundToInt().coerceIn(top + 1, height) } ?: height
        val inner = aspect?.centerCrop(right - left, bottom - top) ?: PhotoCrop(0, 0, right - left, bottom - top)
        return inner.copy(left = left + inner.left, top = top + inner.top)
    }

    /**
     * The stored pixel position read for stored output pixel ([x], [y]) under WarpRectilinear [plane] (the DNG spec's
     * inverse mapping). A plane the opcode does not list uses its last one.
     */
    fun warpSource(warp: WarpRectilinear, x: Double, y: Double, width: Int, height: Int, plane: Int = 0): DoubleArray {
        val k = warp.planes[plane.coerceAtMost(warp.planes.lastIndex)]
        val cx = warp.centerX * width
        val cy = warp.centerY * height
        val m = max(max(hypot(cx, cy), hypot(width - cx, cy)), max(hypot(cx, height - cy), hypot(width - cx, height - cy)))
        val dx = (x - cx) / m
        val dy = (y - cy) / m
        val r2 = dx * dx + dy * dy
        val f = k[0] + r2 * (k[1] + r2 * (k[2] + r2 * k[3]))
        return doubleArrayOf(
            cx + m * (f * dx + k[4] * 2 * dx * dy + k[5] * (r2 + 2 * dx * dx)),
            cy + m * (f * dy + k[5] * 2 * dx * dy + k[4] * (r2 + 2 * dy * dy)),
        )
    }
}
