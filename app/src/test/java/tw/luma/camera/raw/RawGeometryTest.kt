package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
