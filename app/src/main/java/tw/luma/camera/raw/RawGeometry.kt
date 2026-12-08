package tw.luma.camera.raw

import kotlin.math.hypot
import kotlin.math.max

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
