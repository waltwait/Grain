package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luma.camera.camera.FrameAspect
import tw.luma.camera.camera.PhotoCrop

class RawGeometryTest {
    private fun apply(m: FloatArray, u: Float, v: Float) = (m[0] * u + m[1] * v + m[2]) to (m[3] * u + m[4] * v + m[5])

    @Test fun uprightCornersForEveryOrientation() {
        val expected = mapOf(
            1 to listOf(0f to 0f, 1f to 0f), 2 to listOf(1f to 0f, 0f to 0f), 3 to listOf(1f to 1f, 0f to 1f), 4 to listOf(0f to 1f, 1f to 1f),
            5 to listOf(0f to 0f, 0f to 1f), 6 to listOf(0f to 1f, 0f to 0f), 7 to listOf(1f to 1f, 1f to 0f), 8 to listOf(1f to 0f, 1f to 1f))
        for ((orientation, corners) in expected) {
            val m = RawGeometry.uprightToStored(orientation)
            assertEquals("orientation $orientation top-left", corners[0], apply(m, 0f, 0f))
            assertEquals("orientation $orientation top-right", corners[1], apply(m, 1f, 0f))
            assertArrayEquals(floatArrayOf(0f, 0f, 1f), m.copyOfRange(6, 9), 0f)
        }
        // Unknown values are treated as upright.
        assertArrayEquals(RawGeometry.uprightToStored(1), RawGeometry.uprightToStored(0), 0f)
    }

    @Test fun orientationsFiveToEightSwapSize() {
        assertEquals(3060 to 4080, RawGeometry.uprightSize(6, 4080, 3060))
        assertEquals(3060 to 4080, RawGeometry.uprightSize(8, 4080, 3060))
        assertEquals(4080 to 3060, RawGeometry.uprightSize(3, 4080, 3060))
        assertEquals(4080 to 3060, RawGeometry.uprightSize(1, 4080, 3060))
    }

    @Test fun identityWarpKeepsEveryPixel() {
        val identity = WarpRectilinear(listOf(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0)), 0.5, 0.5)
        assertArrayEquals(doubleArrayOf(10.0, 20.0), RawGeometry.warpSource(identity, 10.0, 20.0, 100, 80), 1e-9)
        assertArrayEquals(doubleArrayOf(0.0, 79.0), RawGeometry.warpSource(identity, 0.0, 79.0, 100, 80), 1e-9)
    }

    @Test fun barrelWarpLeavesTheCenterAndPullsCorners() {
        val barrel = WarpRectilinear(listOf(doubleArrayOf(1.0, 0.05, 0.0, 0.0, 0.0, 0.0)), 0.5, 0.5)
        assertArrayEquals(doubleArrayOf(50.0, 40.0), RawGeometry.warpSource(barrel, 50.0, 40.0, 100, 80), 1e-9)
        val corner = RawGeometry.warpSource(barrel, 0.0, 0.0, 100, 80)
        assertTrue("x ${corner[0]}", corner[0] < 0)
        assertTrue("y ${corner[1]}", corner[1] < 0)
        // A later plane is used when asked for; a missing one falls back to the last.
        val twoPlanes = WarpRectilinear(listOf(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 0.0), doubleArrayOf(1.0, 0.05, 0.0, 0.0, 0.0, 0.0)), 0.5, 0.5)
        assertArrayEquals(corner, RawGeometry.warpSource(twoPlanes, 0.0, 0.0, 100, 80, plane = 1), 1e-9)
        assertArrayEquals(corner, RawGeometry.warpSource(barrel, 0.0, 0.0, 100, 80, plane = 2), 1e-9)
    }

    @Test fun aStoredRectangleTurnsWithThePicture() {
        // The stored image's left half, top half and top-left quarter.
        val left = floatArrayOf(0f, 0f, .5f, 1f)
        assertArrayEquals(left, RawGeometry.uprightRect(left, 1), 1e-6f)
        assertArrayEquals(floatArrayOf(.5f, 0f, 1f, 1f), RawGeometry.uprightRect(left, 3), 1e-6f)
        // Turned a quarter clockwise for viewing (6), the stored left half is the upright top half.
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, .5f), RawGeometry.uprightRect(left, 6), 1e-6f)
        assertArrayEquals(floatArrayOf(0f, .5f, 1f, 1f), RawGeometry.uprightRect(left, 8), 1e-6f)
        val corner = floatArrayOf(0f, 0f, .5f, .5f)
        assertArrayEquals(floatArrayOf(.5f, 0f, 1f, .5f), RawGeometry.uprightRect(corner, 6), 1e-6f)
        // Every orientation sends the rectangle back to where uprightToStored reads it.
        for (orientation in 1..8) {
            val r = RawGeometry.uprightRect(floatArrayOf(.1f, .2f, .4f, .9f), orientation)
            val m = RawGeometry.uprightToStored(orientation)
            val (x0, y0) = apply(m, r[0], r[1])
            val (x1, y1) = apply(m, r[2], r[3])
            assertArrayEquals("orientation $orientation", floatArrayOf(.1f, .2f, .4f, .9f),
                floatArrayOf(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)), 1e-6f)
        }
    }

    @Test fun theFrameIsTheDngCropThenTheAspect() {
        assertEquals(PhotoCrop(0, 0, 4000, 3000), RawGeometry.frameCrop(null, 1, null, 4000, 3000))
        assertEquals(FrameAspect.RATIO_1_1.centerCrop(4000, 3000), RawGeometry.frameCrop(null, 1, FrameAspect.RATIO_1_1, 4000, 3000))
        // A 2× zoom keeps the middle 2000 × 1500, and a square inside that.
        val zoomed = floatArrayOf(.25f, .25f, .75f, .75f)
        assertEquals(PhotoCrop(1000, 750, 2000, 1500), RawGeometry.frameCrop(zoomed, 1, null, 4000, 3000))
        assertEquals(PhotoCrop(1250, 750, 1500, 1500), RawGeometry.frameCrop(zoomed, 1, FrameAspect.RATIO_1_1, 4000, 3000))
        // Upright output of a sideways sensor: 3000 wide, 4000 tall.
        assertEquals(PhotoCrop(750, 1000, 1500, 2000), RawGeometry.frameCrop(zoomed, 6, null, 3000, 4000))
        assertEquals(PhotoCrop(750, 1000, 1500, 2000), RawGeometry.frameCrop(zoomed, 6, FrameAspect.RATIO_4_3, 3000, 4000))
        // An off-centre crop follows the turn: the stored left half is the upright top.
        assertEquals(PhotoCrop(0, 0, 3000, 2000), RawGeometry.frameCrop(floatArrayOf(0f, 0f, .5f, 1f), 6, null, 3000, 4000))
    }
}
