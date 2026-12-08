package tw.luma.camera.raw

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RawColorTest {
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    private fun srgbCamera(asShot: DoubleArray? = doubleArrayOf(1.0, 1.0, 1.0)) = DngColor(
        colorMatrix1 = DngTestWriter.XYZ_D65_TO_SRGB, colorMatrix2 = null, cameraCalibration1 = null, cameraCalibration2 = null,
        forwardMatrix1 = DngTestWriter.SRGB_TO_XYZ_D50, forwardMatrix2 = null, illuminant1 = 21, illuminant2 = null, asShotNeutral = asShot)

    /** A camera calibrated under tungsten (17) and D65 (21) whose red and blue response shifts between the two. */
    private fun twoIlluminantCamera(): DngColor {
        val warm = DoubleArray(9) { DngTestWriter.XYZ_D65_TO_SRGB[it] * doubleArrayOf(1.3, 1.0, 0.7)[it / 3] }
        val warmForward = DoubleArray(9) { DngTestWriter.SRGB_TO_XYZ_D50[it] * doubleArrayOf(1.0, 1.0, 1.0, 0.98, 1.0, 1.0, 1.0, 1.0, 1.02)[it] }
        return DngColor(warm, DngTestWriter.XYZ_D65_TO_SRGB, null, null, warmForward, DngTestWriter.SRGB_TO_XYZ_D50, 17, 21, doubleArrayOf(0.5, 1.0, 0.6))
    }

    private fun develop(camera: FloatArray, t: RawTransform) =
        RawReference.toLinearSrgb(RawReference.whiteBalance(camera, t), t, 1f)

    @Test fun srgbLikeCameraIsIdentity() {
        val t = RawColor.transform(srgbCamera(), doubleArrayOf(1.0, 1.0, 1.0))
        assertArrayEquals(identity, t.toLinearSrgb, 1e-3f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), t.gains, 1e-6f)
        assertArrayEquals(identity, t.inverseCalibration, 1e-6f)
    }

    @Test fun greyStaysGreyUnderAnyNeutral() {
        for (color in listOf(srgbCamera(), twoIlluminantCamera())) {
            val neutral = doubleArrayOf(0.5, 1.0, 0.6)
            val t = RawColor.transform(color, neutral)
            val out = develop(floatArrayOf(0.2f, 0.4f, 0.24f), t)
            assertEquals(out[0], out[1], 1e-3f)
            assertEquals(out[2], out[1], 1e-3f)
            assertTrue(out[1] > 0.1f)
        }
    }

    @Test fun gainsAreAtLeastOneAndTheSmallestIsOne() {
        for (neutral in listOf(doubleArrayOf(0.5, 1.0, 0.6), doubleArrayOf(1.2, 1.0, 0.4), doubleArrayOf(2.0, 4.0, 3.0))) {
            val gains = RawColor.transform(twoIlluminantCamera(), neutral).gains
            assertTrue(gains.all { it >= 1f })
            assertEquals(1f, gains.min(), 1e-6f)
        }
    }

    @Test fun neutralScaleDoesNotChangeTheResult() {
        val a = RawColor.transform(twoIlluminantCamera(), doubleArrayOf(0.5, 1.0, 0.6))
        val b = RawColor.transform(twoIlluminantCamera(), doubleArrayOf(1.0, 2.0, 1.2))
        assertArrayEquals(a.gains, b.gains, 1e-6f)
        assertArrayEquals(a.toLinearSrgb, b.toLinearSrgb, 1e-6f)
    }

    @Test fun kelvinRoundTrips() {
        val camera = twoIlluminantCamera()
        for (kelvin in listOf(3000, 5500, 8000)) {
            val found = RawColor.kelvinOf(camera, RawColor.neutral(camera, kelvin, 0))
            assertTrue("$kelvin -> $found", abs(found - kelvin) <= kelvin * 0.02)
        }
        assertEquals(2000, RawColor.kelvinOf(camera, doubleArrayOf(50.0, 1.0, 0.01)))
        assertEquals(10000, RawColor.kelvinOf(camera, doubleArrayOf(0.01, 1.0, 50.0)))
    }

    @Test fun asShotIsUsedWithoutKelvin() {
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.6), RawColor.neutral(twoIlluminantCamera(), null, 0), 1e-9)
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.6), RawColor.neutral(srgbCamera(doubleArrayOf(0.25, 0.5, 0.3)), null, 0), 1e-9)
    }

    @Test fun positiveTintRaisesGreenNeutral() {
        val camera = twoIlluminantCamera()
        val plain = RawColor.neutral(camera, 5000, 0)
        val green = RawColor.neutral(camera, 5000, 25)
        assertTrue(green[1] / green[0] > plain[1] / plain[0])
        assertTrue(green[1] / green[2] > plain[1] / plain[2])
        val magenta = RawColor.neutral(camera, null, -25)
        assertTrue(magenta[1] / magenta[0] < 1.0 / 0.5)
    }

    @Test fun singleIlluminantIgnoresKelvin() {
        val camera = srgbCamera()
        val warm = RawColor.transform(camera, RawColor.neutral(camera, 3000, 0))
        val cool = RawColor.transform(camera, RawColor.neutral(camera, 8000, 0))
        assertArrayEquals(warm.toLinearSrgb, cool.toLinearSrgb, 0f)
        assertTrue(warm.kelvin < cool.kelvin)
    }

    @Test fun tintOfUndoesTheTintANeutralWasMadeWith() {
        val color = twoIlluminantCamera()
        for (kelvin in listOf(2800, 5000, 7500)) for (tint in -50..50 step 10)
            assertEquals("$kelvin K tint $tint", tint, RawColor.tintOf(color, RawColor.neutral(color, kelvin, tint)))
    }

    @Test fun aNeutralOnTheTemperatureCurveHasNoTint() {
        val color = twoIlluminantCamera()
        assertEquals(0, RawColor.tintOf(color, RawColor.neutral(color, 4300, 0)))
    }
}
